package com.minglu.assistant

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.minglu.assistant.upgrade.*

/** Only a user-confirmed save moves these objects into the encrypted repository. */
class ConversationBuffer(val caseId: String? = null) {
    val id = uid()
    var input by mutableStateOf("")
    var carry by mutableStateOf<String?>(null)
    var task by mutableStateOf("consult")
    var offline by mutableStateOf(false)
    var historySize by mutableIntStateOf(3)
    var turns by mutableStateOf(listOf<SavedTurn>())
    var selected by mutableStateOf(listOf<Clip>())
    var leaving by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    var generation by mutableStateOf(uid())
    fun context(r: Record?) = "$id/$generation/${r?.revision}"
    fun history(r: Record?) = (r?.turns.orEmpty() + turns).distinctBy { it.id }
        .filterNot { it.staleIn(r) || it.model == "local" }.takeLast(historySize)
    fun invalidate() { generation = uid() }
    fun done(turn: SavedTurn) {
        turns = turns + turn
        selected = emptyList()
        input = ""
        notice = null
        task = "consult"
        invalidate()
    }
    fun dirty() = input.isNotBlank() || turns.isNotEmpty() || selected.isNotEmpty()
}

class Clip(val id: String, val label: String, val text: String, val version: Int? = null)
private fun SavedTurn.staleIn(r: Record?) = sources.any { (id, version) ->
    r?.materials?.none { it.id == id && it.version == version } != false
}

fun Workspace.resumeCase(id: String?) {
    if (id == null || conversation.caseId != id) conversation = ConversationBuffer(id)
    root(0)
}

fun Workspace.requestSwitch(to: String?) {
    if (to != null && to == conversation.caseId) return
    if (conversation.dirty()) conversation.leaving = to.orEmpty()
    else resumeCase(to)
}

private class HostPort(
    private val vm: Workspace, private val buffer: ConversationBuffer, private val record: Record?,
) : CasePort {
    override fun newConsultation() = vm.requestSwitch(null)
    override fun openCase(id: String) = vm.requestSwitch(id)
    override fun pin(id: String, pinned: Boolean) {
        val r = vm.allRecords.find { it.id == id && it.active } ?: return
        vm.run(vm.top) { vm.repo.commit(r) { it.copy(pinned = pinned) } }
    }
    override fun archive(id: String) {
        val r = vm.allRecords.find { it.id == id && it.active } ?: return
        if (buffer.caseId == id && buffer.dirty()) {
            vm.toast("请先保存或结束当前咨询，再归档")
            return
        }
        vm.run(vm.top) {
            vm.repo.commit(r, life = true) { it.copy(life = "已归档") }
            if (buffer.caseId == id) vm.resumeCase(null)
        }
    }
    override fun caseOrSave() {
        if (record == null) vm.go("保存咨询") else vm.detail(record.id)
    }
    override fun settings() = vm.go("我的")
    override fun edit(value: String) { buffer.input = value; buffer.notice = null }
    override fun attach() = vm.go("咨询选项", record)
    override fun reviewSelection() = vm.go("整理待发送内容", record)
    override fun sessionChanged(session: MingluSession?) = vm.switchIdentity(session)

    override fun action(messageId: String) {
        if (messageId == "save") { vm.go("保存咨询", record); return }
        if (messageId.startsWith("source:") && record != null) {
            val source = record.materials.find { it.id == messageId.removePrefix("source:") } ?: return
            vm.go("原文定位", record, source)
            return
        }
        if (messageId == "status" && record != null) { vm.detail(record.id); return }
        val turn = (buffer.turns + record?.turns.orEmpty()).find { it.id == messageId } ?: return
        when {
            turn.task == "draft" -> vm.go("沟通草稿", record) {
                this["draft"] = turn.answer
                turn.sources.keys.forEach { this[it] = "true" }
            }
            turn.model == "local" -> vm.go("问明路") { this["q"] = turn.question }
            turn.task == "facts" && record != null -> vm.detail(record.id, "分析")
            buffer.input.isNotBlank() -> vm.toast("请先处理输入框中的文字")
            else -> {
                buffer.input = "根据刚才的情况，帮我写一段给对方的消息，说明诉求并请对方书面回复。"
                buffer.task = "draft"
                buffer.historySize = maxOf(1, buffer.historySize)
                buffer.invalidate()
            }
        }
    }

    override fun interceptSend(): Boolean {
        val q = buffer.input.trim()
        val a = advise(q)
        if (a.urgent) {
            vm.go("问明路") { this["q"] = q }
            return true
        }
        if (buffer.offline) {
            if (buffer.selected.isNotEmpty()) {
                vm.toast("本机提示只使用输入文字，请先移除所选片段或切换 AI")
                return true
            }
            buffer.done(SavedTurn(question = q, answer = a.brief + "\n\n" + a.next, model = "local"))
            return true
        }
        if (buffer.selected.any { clip ->
                clip.version != null && record?.materials?.none {
                    it.id == clip.id && it.version == clip.version
                } != false }) {
            vm.toast("所选材料已更正或移除，请重新选择")
            return true
        }
        return false
    }

    override fun accepted(ownerId: String, contextId: String, question: String, reply: MingluReply) {
        val current = vm.allRecords.find { it.id == buffer.caseId }
        if (vm.session?.profile?.id != ownerId || vm.conversation !== buffer ||
            contextId != buffer.context(current) || question != buffer.input.trim() ||
            vm.top.name != "首页" || buffer.caseId != null && current?.active != true ||
            buffer.turns.any { it.id == reply.requestId }) return
        // Follow references through follow-up questions, so a correction invalidates dependent advice too.
        val refs = buffer.history(current).flatMap { it.sources.toList() }.toMap() +
            buffer.selected.mapNotNull { c -> c.version?.let { c.id to it } }.toMap()
        buffer.done(SavedTurn(id = reply.requestId, question = question, answer = reply.answer,
            model = reply.model, task = buffer.task, sources = refs))
        vm.grants = (listOf(now() + "  AI · " + reply.model + " · 已收到回复") + vm.grants).take(20)
    }
}

@Composable
fun Workspace.ChatHome() {
    val b = conversation
    val r = allRecords.find { it.id == b.caseId }
    if (r != null && !r.active) {
        LaunchedEffect(b.id) { if (conversation === b) resumeCase(null) }
        return
    }
    val recent = allRecords.filter { it.active }.sortedByDescending { it.pinned }
    val allTurns = (r?.turns.orEmpty() + b.turns).distinctBy { it.id }
    val messages = buildList {
        if (r != null) {
            val summary = listOfNotNull(r.stage, r.goal.takeIf { it.isNotBlank() }?.take(100),
                r.tasks.firstOrNull()?.target, "${r.materials.size} 份材料").joinToString(" · ")
            add(Message("status", MessageRole.ASSISTANT, summary, "事件概览", "查看进展和原件"))
        }
        allTurns.forEachIndexed { i, t ->
            val local = t.model == "local"
            val old = t.staleIn(r)
            add(Message("q-" + t.id, MessageRole.USER, t.question))
            val label = when {
                local -> "本机规则 · 未调用 AI"
                old -> "AI 生成 · 材料有更新，请重新核对"
                t.task == "facts" && (!t.answer.contains("已知") || !t.answer.contains("待核")) ->
                    "AI 未区分已知与待核内容，请对照原话"
                t.model.startsWith("deepseek-") -> "DeepSeek 生成 · 法条未核验"
                else -> "AI 生成 · 法条未核验"
            }
            val action = when {
                i != allTurns.lastIndex || old -> null
                local -> "查看本机依据和限制"
                t.task == "draft" -> "编辑或复制草稿"
                t.task == "facts" && r != null -> "查看事件分析"
                else -> "帮我写给对方"
            }
            val links = r?.materials.orEmpty().filter { it.id in t.sources }.associate { m ->
                m.id to ("查看关联材料 · " + m.tag + " " + m.label +
                    if (m.version != t.sources[m.id]) "（已更新）" else "")
            }
            add(Message(t.id, MessageRole.ASSISTANT, t.answer, label, action,
                canSave = i == allTurns.lastIndex && b.turns.isNotEmpty(), references = links))
        }
    }
    val history = (if (b.task == "facts" && b.selected.isNotEmpty()) emptyList() else b.history(r)).flatMap { listOf(MingluMessage("user", it.question), MingluMessage("assistant", it.answer)) }
    BackHandler(b.caseId != null || b.dirty()) { requestSwitch(null) }
    val hint = when {
        failure -> "无法读取本机资料，请保留应用数据并检查设备。"
        b.caseId != null && r == null -> "正在读取事件，请稍候。"
        else -> b.notice
    }
    val shortIds = b.selected.map { it.id.take(6).uppercase() }
    val unique = shortIds.distinct().size == shortIds.size
    ConnectedConsultation(api, session, ConsultationState(
        contextId = b.context(r),
        conversations = recent.map { Conversation(it.id, (if (it.demo) "模拟 · " else "") + it.name, it.pinned) },
        current = r?.id, messages = messages, draft = b.input, task = b.task,
        selected = b.selected.mapIndexed { i, c -> MingluExcerpt(if (unique) shortIds[i] else c.id, c.text) }, history = history,
        localMode = b.offline, hint = hint
    ), HostPort(this, b, r), origin.ifBlank { "未配置服务" })
    b.carry?.let { draft ->
        AlertDialog(
            onDismissRequest = { b.carry = null },
            title = { Text("继续刚才的提问？") },
            text = { Text("仅把访客输入框的文字带入当前账号，不带入历史记录或材料。确认发送前不会调用 AI。") },
            confirmButton = { TextButton({ b.input = draft; b.carry = null }) { Text("带入文字") } },
            dismissButton = { TextButton({ b.carry = null }) { Text("放弃") } },
        )
    }
    b.leaving?.let { target ->
        AlertDialog(
            onDismissRequest = { b.leaving = null },
            title = { Text("离开这次咨询？") },
            text = { Text("未保存的对话、输入和选段会被丢弃。已保存的事件不受影响。") },
            confirmButton = { TextButton({ resumeCase(target.ifBlank { null }) }) { Text("丢弃并离开") } },
            dismissButton = { TextButton({ b.leaving = null }) { Text("继续编辑") } }
        )
    }
}

@Composable
fun Workspace.ChatOptions(p: Page) {
    val b = conversation
    val r = allRecords.find { it.id == b.caseId }
    Choices(listOf("AI 咨询", "本机提示"), if (b.offline) "本机提示" else "AI 咨询") {
        b.offline = it == "本机提示"
        b.task = "consult"
        b.invalidate()
        root(0)
    }
    if (b.turns.isNotEmpty() || r == null)
        Entry(if (r == null) "保存为事件" else "保存本次咨询", "先核对要保存的内容", "事件空间") { go("保存咨询", r) }
    if (r != null) {
        Entry("打开事件", r.name, "事件空间") { detail(r.id) }
        Entry("收到对方回复", "核对新进展，不自动入账", "消息") { go("收到回复", r) { this["text"] = b.input } }
    }
    Entry("图片、PDF 或原话", "本机识别后，可只选一段发送", "添加") { go("整理材料", r) }
    if (r != null) {
        val scope = p["scope"].split(",")
        r.materials.filter { it.text.isNotBlank() && (p["scope"].isBlank() || it.id in scope) }.forEach { m ->
            Entry("选择 · " + m.label, m.text.take(46)) {
                go("选择片段", r, m) { this["text"] = m.text; this["title"] = m.label }
            }
        }
    }
    Entry("管理上下文", "最近 ${b.historySize} 轮 · 已选 ${b.selected.size} 段") { go("整理待发送内容", r) }
    Entry("起草沟通消息", "生成后由你编辑和发送", "消息") {
        b.offline = false
        b.task = "draft"
        if (b.input.isBlank()) b.input = "请根据已知内容，帮我起草一段发给对方的协商消息。"
        b.invalidate()
        root(0)
    }
    Entry("本机工具", "协议核对、对账、文书及导出", "工具箱") { go("工具箱") }
    Entry("找人咨询与申请法援", icon = "咨询") { go("求助指引") }
    Voice(p)
}

@Composable
fun Workspace.SelectText(p: Page, r: Record?) {
    val b = conversation
    val m = r?.materials?.find { it.id == p.mid }
    if (r != null && (r.id != b.caseId || !r.active)) {
        Warn("当前咨询属于另一件事。请先在事件详情中点“继续咨询”，再从加号选择材料。")
        return
    }
    Heading(p["title"])
    Note("只保留需要讨论的文字。删除姓名、证件号、电话和无关细节。不会发送原图。")
    p.Input("text", "可编辑片段", lines = 6)
    Note("${p["text"].length} / 1800")
    Act("带回咨询", enabled = p["text"].isNotBlank() && p["text"].length <= 1800) {
        val ref = Clip(m?.id ?: uid(), p["title"], p["text"].trim(), m?.version)
        val items = b.selected.filterNot { it.id == ref.id } + ref
        if (items.size > 6) toast("一次最多选 6 段") else {
            b.selected = items
            b.offline = false
            b.task = "facts"
            if (b.input.isBlank()) b.input = "请整理这些材料，区分已经明确的内容和仍需核实的部分。"
            b.invalidate()
            root(0)
        }
    }
}

@Composable
fun Workspace.ReviewContext(p: Page) {
    val b = conversation
    Heading("随问题发送的上下文")
    if (b.task == "facts" && b.selected.isNotEmpty()) Note("材料整理只发送本轮问题和选段，不带历史。")
    Note("不选历史可单独提问。未核实的 AI 历史也会显示在发送预览中。")
    Choices(listOf("不带历史", "最近 1 轮", "最近 3 轮", "最近 5 轮"),
        if (b.historySize == 0) "不带历史" else "最近 ${b.historySize} 轮") {
        b.historySize = it.filter(Char::isDigit).toIntOrNull() ?: 0
        b.invalidate()
    }
    Heading("本轮用途")
    val choices = mapOf("咨询" to "consult", "起草消息" to "draft", "整理材料" to "facts")
    Choices(choices.keys.toList(), choices.entries.first { it.value == b.task }.key) {
        b.task = choices.getValue(it)
        b.offline = false
        b.invalidate()
    }
    b.selected.forEach { c ->
        Panel(soft) {
            Note(c.label)
            Txt(c.text)
            Link("移除片段") { b.selected = b.selected - c; b.invalidate() }
        }
    }
    Act("返回咨询") { root(0) }
}
