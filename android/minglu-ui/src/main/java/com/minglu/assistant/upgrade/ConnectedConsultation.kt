package com.minglu.assistant.upgrade

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Implement in the existing project. No automatic write to Room or transmission of source files. */
interface CasePort {
    fun interceptSend(): Boolean
    fun newConsultation()
    fun openCase(id: String)
    fun pin(id: String, pinned: Boolean)
    fun archive(id: String)
    fun caseOrSave()
    fun settings()
    fun edit(value: String)
    fun attach()
    fun reviewSelection()
    fun action(messageId: String)
    fun sessionChanged(session: MingluSession?)
    fun accepted(ownerId: String, contextId: String, question: String, reply: MingluReply)
}

/** contextId must change on new session, case/owner, selection or version change, even between guest chats. */
class ConsultationState(
    val contextId: String, val conversations: List<Conversation>, val current: String?,
    val messages: List<Message>, val draft: String,
    val task: String = "consult", val selected: List<MingluExcerpt> = emptyList(),
    val history: List<MingluMessage> = emptyList(),
    val localMode: Boolean = false, val hint: String? = null,
    val launchAccount: Boolean = false,
)

/** A short-lived snapshot. Only a completed, explicitly approved turn reaches accepted(). */
private class Preview(val question: String, val task: String, val messages: List<MingluMessage>,
    val excerpts: List<MingluExcerpt>, val id: String = UUID.randomUUID().toString())

@Composable
fun ConnectedConsultation(
    api: MingluApi, session: MingluSession?, state: ConsultationState, port: CasePort,
    destinationLabel: String, modifier: Modifier = Modifier
) {
    require(destinationLabel.isNotBlank())
    MingluTheme {
        key(session?.profile?.id, state.contextId, api, destinationLabel) {
            val scope = rememberCoroutineScope()
            var preview by remember { mutableStateOf<Preview?>(null) }
            var verifiedModel by remember { mutableStateOf<String?>(null) }
            var destinationError by remember { mutableStateOf<String?>(null) }
            fun checkModel(target: Preview) {
                verifiedModel = null
                destinationError = null
                preview = target
                scope.launch {
                    try {
                        val label = kotlinx.coroutines.withTimeoutOrNull(11000) { api.destination() }
                        if (preview === target) {
                            verifiedModel = label
                            if (label == null) destinationError = "连接超时，请检查后端服务。"
                        }
                    } catch (e: MingluError) {
                        if (preview === target) destinationError = e.message
                    }
                }
            }
            var pending by remember { mutableStateOf<Job?>(null) }
            val focus = androidx.compose.ui.platform.LocalFocusManager.current
            val context = androidx.compose.ui.platform.LocalContext.current
            var partial by remember { mutableStateOf("") }
            var currentId by remember { mutableStateOf<String?>(null) }
            var notice by remember { mutableStateOf<String?>(null) }
            var account by remember { mutableStateOf(state.launchAccount) }
            val activePort by rememberUpdatedState(port)
            fun cancel() {
                currentId = null
                preview = null
                pending?.cancel()
                pending = null
            }
            if (account) {
                BackHandler { account = false }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding()) {
                        TextButton(onClick = { account = false }) { Text("返回咨询") }
                        if (state.selected.isNotEmpty() || state.messages.any { it.canSave } ||
                            state.draft.isNotBlank() && (session != null || state.current != null)) {
                            Text("切换账号会清除未保存的对话和选段。需要保留时，请先返回咨询保存事件。",
                                Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                        }
                        AccountScreen(api, session, { next ->
                            cancel()
                            activePort.sessionChanged(next)
                            account = false
                        }, Modifier.weight(1f))
                    }
                }
            } else {
                val handler = object : ChatActions {
                    override fun newConsultation() { cancel(); port.newConsultation() }
                    override fun openCase(id: String) { cancel(); port.openCase(id) }
                    override fun pin(id: String, pinned: Boolean) = port.pin(id, pinned)
                    override fun archive(id: String) { cancel(); port.archive(id) }
                    override fun account() { cancel(); account = true }
                    override fun caseOrSave() { cancel(); port.caseOrSave() }
                    override fun settings() { cancel(); port.settings() }
                    override fun edit(value: String) { preview = null; notice = null; port.edit(value) }
                    override fun attach() { cancel(); port.attach() }
                    override fun reviewSelection() { cancel(); port.reviewSelection() }
                    override fun action(messageId: String) { cancel(); port.action(messageId) }
                    override fun send() {
                        if (pending != null || preview != null || state.draft.isBlank()) return
                        focus.clearFocus()
                        if (port.interceptSend()) return
                        if (session == null) { account = true; return }
                        val question = state.draft.trim()
                        val turns = state.history.toList() + MingluMessage("user", question)
                        if (turns.size > 11 || state.selected.size > 6 ||
                            turns.any { it.content.length > 4800 } || state.selected.any { it.text.length > 1800 } ||
                            turns.sumOf { it.content.length } + state.selected.sumOf { it.text.length } > 10000) {
                            notice = "内容较长，请缩短问题或减少选中的对话和材料。"
                            return
                        }
                        checkModel(Preview(question, state.task,
                            turns.map { MingluMessage(it.role, forCloud(it.content)) },
                            state.selected.map { MingluExcerpt(it.id, forCloud(it.text)) }))
                    }
                    override fun stop() { cancel(); notice = "已停止接收。已发出的内容无法撤回。" }
                }
                MingluChat(ChatState(
                    state.conversations, state.current, if (pending == null) state.messages else state.messages +
                        Message("pending-q", MessageRole.USER, state.draft) +
                        Message("pending-a", MessageRole.ASSISTANT, partial.ifBlank { "正在整理…" }, "DeepSeek 生成中 · 未核验"),
                    if (pending == null) state.draft else "",
                    session?.profile?.displayName ?: "登录或注册",
                    when {
                        state.localMode -> "本机规则 · 离线"
                        state.task == "facts" -> "AI · 整理材料"
                        state.task == "draft" -> "AI · 起草消息"
                        session == null -> "登录后使用 AI"
                        else -> "DeepSeek 咨询"
                    },
                    pending != null, notice ?: state.hint,
                    if (state.selected.isEmpty()) null else "查看已选的 " + state.selected.size + " 段材料",
                    loginRequired = session == null && !state.localMode && state.task == "consult"
                ), handler, modifier)
                val snapshot = preview
                if (snapshot != null && session != null) {
                    val model = verifiedModel
                    val issue = destinationError
                    AlertDialog(
                        onDismissRequest = { preview = null },
                        title = { Text("确认本次发送内容") },
                        text = {
                            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("经明路后端发送给 DeepSeek", style = MaterialTheme.typography.labelLarge)
                                Text(issue ?: model ?: "正在检查服务配置…",
                                    color = if (issue != null) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.primary)
                                if (issue != null) TextButton(onClick = { checkModel(snapshot) }) { Text("重新检查连接") }
                                Text(when (snapshot.task) {
                                    "draft" -> "用途 · 起草沟通文字"
                                    "facts" -> "用途 · 整理事实"
                                    else -> "用途 · 咨询"
                                })
                                snapshot.excerpts.forEach { Text(it.id + " · " + it.text) }
                                snapshot.messages.forEach { turn ->
                                    Text((if (turn.role == "user") "我 · " else "明路 · ") + turn.content)
                                }
                                Text("仅发送以上文字，不上传原件。自动遮盖可能遗漏，请核对姓名、号码和住址。", style = MaterialTheme.typography.bodySmall)
                            }
                        },
                        dismissButton = { TextButton(onClick = { preview = null }) { Text("返回修改") } },
                        confirmButton = {
                            Button(enabled = model != null, onClick = {
                                if (pending != null || preview !== snapshot) return@Button
                                preview = null
                                partial = ""
                                currentId = snapshot.id
                                notice = null
                                pending = scope.launch {
                                    try {
                                        val reply = api.chat(session.accessToken, snapshot.id, true, snapshot.task,
                                            snapshot.messages, snapshot.excerpts) { value ->
                                            scope.launch { if (currentId == snapshot.id) partial = value }
                                        }
                                        if (currentId == snapshot.id) {
                                            activePort.accepted(session.profile.id, state.contextId,
                                                snapshot.question, reply)
                                        }
                                    } catch (e: MingluError) {
                                        if (currentId == snapshot.id) {
                                            notice = e.message
                                            if (e.status == 401) {
                                                android.widget.Toast.makeText(context, e.message, android.widget.Toast.LENGTH_LONG).show()
                                                activePort.sessionChanged(null)
                                            }
                                        }
                                    } finally {
                                        if (currentId == snapshot.id) { currentId = null; pending = null }
                                    }
                                }
                            }) { Text("仅发送这一次") }
                        }
                    )
                }
            }
        }
    }
}
