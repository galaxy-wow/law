// Adapted for Minglu, modified 2026-12-25. Apache-2.0.
// KYRIE66nb/mobile-agent @ f4e1a59f7b8b3ce2867c8664d4ad9ff2ee008986
// Package and state bindings changed. No device automation, overlays or tool execution.
package com.minglu.assistant.upgrade

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** id 必须由宿主稳定生成。抽屉只接收当前身份主动保存的事件。 */
data class Conversation(val id: String, val title: String, val pinned: Boolean = false)
enum class MessageRole { USER, ASSISTANT }
class Message(val id: String, val role: MessageRole, val text: String,
    val label: String = "明路", val action: String? = null,
    val canSave: Boolean = false, val references: Map<String, String> = emptyMap())
class ChatState(
    val conversations: List<Conversation>, val current: String?,
    val messages: List<Message>, val draft: String, val accountLabel: String,
    val mode: String, val running: Boolean = false, val notice: String? = null,
    val attachmentLabel: String? = null, val loginRequired: Boolean = false,
)

/** 宿主检查身份与外发范围。事件、归档、入账由宿主向用户确认。 */
interface ChatActions {
    fun newConsultation()
    fun openCase(id: String)
    fun pin(id: String, pinned: Boolean)
    fun archive(id: String)
    fun account()
    fun caseOrSave()
    fun settings()
    fun edit(value: String)
    fun attach()
    fun reviewSelection()
    fun send()
    fun stop()
    fun action(messageId: String)
}

@Composable
fun MingluChat(state: ChatState, actions: ChatActions, modifier: Modifier = Modifier) {
    val sidebar = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var search by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    val current = state.current
    val title = state.conversations.firstOrNull { it.id == current }?.title ?: "新对话"
    fun close() { focus.clearFocus(); search = ""; scope.launch { sidebar.close() } }
    BackHandler(enabled = sidebar.isOpen) { close() }
    ModalNavigationDrawer(
        modifier = modifier.fillMaxSize(),
        drawerState = sidebar,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = LocalChatColors.current.background) {
                HistoryDrawer(
                    state.conversations, current, if (state.running) setOfNotNull(current) else emptySet(),
                    search, { search = it }, { close() }, { close(); actions.newConsultation() },
                    { close(); actions.openCase(it) }, actions::pin, actions::archive,
                    state.accountLabel, { close(); actions.account() }, { close(); actions.settings() }
                )
            }
        },
    ) {
        Scaffold(
            modifier = Modifier.imePadding(),
            topBar = {
                ChatTopBar(
                    title, state.running,
                    { focus.clearFocus(); scope.launch { sidebar.open() } },
                    actions::newConsultation, menu, { menu = it },
                    if (current == null) "保存为事件" else "打开事件",
                    { menu = false; actions.caseOrSave() },
                    { menu = false; actions.account() },
                    { menu = false; actions.settings() },
                    if (state.messages.any { it.canSave } && !state.running) {
                        { focus.clearFocus(); actions.action("save") }
                    } else null,
                )
            },
            bottomBar = {
                Box(Modifier.navigationBarsPadding()) { ChatComposer(state, actions) }
            },
        ) { insets ->
            key(current) {
                ChatTimeline(state.messages, state.notice, Modifier.padding(insets)
                    .consumeWindowInsets(insets).fillMaxSize(), actions::action)
            }
        }
    }
}

@Composable
fun ChatIcon(
    icon: Int,
    label: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Icon(painterResource(icon), label, modifier.size(21.dp), tint = tint)
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier = modifier,
        color = LocalChatColors.current.secondary,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatTopBar(
    title: String,
    running: Boolean,
    onHistory: () -> Unit,
    onNewConversation: () -> Unit,
    menu: Boolean,
    onMenuChange: (Boolean) -> Unit,
    caseLabel: String,
    onCase: () -> Unit,
    onAccountEntry: () -> Unit,
    onPreferences: () -> Unit,
    onSave: (() -> Unit)?,
) {
    val colors = LocalChatColors.current
    CenterAlignedTopAppBar(
        title = {
            Text(
                if (running) "正在回复" else if (title == "新对话") "明路" else title,
                modifier = if (caseLabel == "打开事件" && !running) Modifier.clickable(onClick = onCase) else Modifier,
                style = MaterialTheme.typography.titleSmall,
                color = if (running) colors.accent else colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            HeaderIcon(R.drawable.lucide_panel_left, "我的事件", onHistory)
        },
        actions = {
            if (onSave != null) TextButton(onClick = onSave) { Text("保存") }
            HeaderIcon(R.drawable.lucide_square_pen, "新咨询", onNewConversation)
            Box {
                HeaderIcon(R.drawable.lucide_ellipsis, "对话菜单") { onMenuChange(true) }
                DropdownMenu(
                    expanded = menu,
                    onDismissRequest = { onMenuChange(false) },
                    containerColor = colors.surfaceRaised,
                    shape = RoundedCornerShape(18.dp),
                    tonalElevation = 0.dp,
                    shadowElevation = 10.dp,
                ) {
                    DropdownMenuItem(text = { Text(caseLabel) }, onClick = onCase)
                    DropdownMenuItem(text = { Text("账号管理") }, onClick = onAccountEntry)
                    DropdownMenuItem(text = { Text("隐私与设置") }, onClick = onPreferences)
                }
            }
        },
        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = colors.background),
    )
}

@Composable
private fun HeaderIcon(icon: Int, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        ChatIcon(icon, label, Modifier.size(22.dp))
    }
}

@Composable
private fun MenuText(title: String, subtitle: String) {
    Column(Modifier.widthIn(min = 198.dp).padding(vertical = 2.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Text(subtitle, style = MaterialTheme.typography.labelSmall,
            color = LocalChatColors.current.secondary)
    }
}

@Composable
private fun HistoryDrawer(
    conversations: List<Conversation>,
    current: String?,
    active: Set<String>,
    search: String,
    onSearch: (String) -> Unit,
    onClose: () -> Unit,
    onNewConversation: () -> Unit,
    onSelect: (String) -> Unit,
    onSetPinned: (String, Boolean) -> Unit,
    onArchive: (String) -> Unit,
    accountLabel: String,
    onAccount: () -> Unit,
    onSettings: () -> Unit,
) {
    val colors = LocalChatColors.current
    val filtered = conversations.filter { it.title.contains(search, ignoreCase = true) }
    val pinned = filtered.filter(Conversation::pinned)
    val recent = filtered.filterNot(Conversation::pinned)
    var menuConversationId by remember { mutableStateOf<String?>(null) }
    var pendingArchive by remember { mutableStateOf<Conversation?>(null) }
    Column(Modifier.fillMaxHeight().padding(horizontal = 16.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(shape = RoundedCornerShape(12.dp), color = colors.accentSoft) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    ChatIcon(R.drawable.lucide_sparkles, null, Modifier.size(23.dp), colors.accent)
                }
            }
            Text(
                "明路",
                Modifier.weight(1f).padding(start = 10.dp),
                style = MaterialTheme.typography.titleMedium,
                color = colors.accent,
                fontWeight = FontWeight.SemiBold,
            )
            HeaderIcon(R.drawable.lucide_panel_left, "关闭侧栏", onClose)
        }

        Surface(
            modifier = Modifier.fillMaxWidth()
                .shadow(7.dp, RoundedCornerShape(28.dp), ambientColor = colors.text.copy(alpha = .05f),
                    spotColor = colors.text.copy(alpha = .07f))
                .clickable(onClick = onNewConversation),
            shape = RoundedCornerShape(28.dp),
            color = colors.surface,
            contentColor = colors.text,
            border = BorderStroke(1.dp, colors.divider),
        ) {
            Row(
                Modifier.height(54.dp).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                ChatIcon(R.drawable.lucide_square_pen, null, Modifier.size(20.dp))
                Text("新咨询", Modifier.padding(start = 9.dp), style = MaterialTheme.typography.bodyLarge)
            }
        }

        DrawerSearch(search, onSearch)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (pinned.isNotEmpty()) {
                item(key = "pinned_header") {
                    SectionLabel("置顶", Modifier.padding(start = 4.dp, top = 4.dp, bottom = 6.dp))
                }
                items(pinned, key = { it.id }) { conversation ->
                    ConversationRow(
                        conversation = conversation,
                        selected = conversation.id == current,
                        running = conversation.id in active,
                        menuExpanded = menuConversationId == conversation.id,
                        onClick = { onSelect(conversation.id) },
                        onLongClick = { menuConversationId = conversation.id },
                        onMenuDismiss = { menuConversationId = null },
                        onSetPinned = { pinnedValue -> onSetPinned(conversation.id, pinnedValue) },
                        onArchive = { pendingArchive = conversation },
                    )
                }
            }
            if (recent.isNotEmpty()) {
                item(key = "recent_header") {
                    SectionLabel("最近事件", Modifier.padding(start = 4.dp, top = 4.dp, bottom = 6.dp))
                }
                items(recent, key = { it.id }) { conversation ->
                    ConversationRow(
                        conversation = conversation,
                        selected = conversation.id == current,
                        running = conversation.id in active,
                        menuExpanded = menuConversationId == conversation.id,
                        onClick = { onSelect(conversation.id) },
                        onLongClick = { menuConversationId = conversation.id },
                        onMenuDismiss = { menuConversationId = null },
                        onSetPinned = { pinnedValue -> onSetPinned(conversation.id, pinnedValue) },
                        onArchive = { pendingArchive = conversation },
                    )
                }
            }
            if (filtered.isEmpty()) {
                item {
                    Text(if (search.isBlank()) "咨询后点右上角“保存”，就能在这里继续处理。" else "没有找到匹配的事件", Modifier.padding(18.dp), color = colors.secondary,
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(bottom = 14.dp).clickable(onClick = onAccount)
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(shape = CircleShape, color = colors.surfaceRaised) {
                Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                    ChatIcon(R.drawable.lucide_user_round, null, Modifier.size(21.dp), colors.secondary)
                }
            }
            Column(Modifier.weight(1f).padding(start = 11.dp)) {
                Text(accountLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text("事件仅保存在本机", color = colors.secondary, style = MaterialTheme.typography.labelSmall)
            }
            HeaderIcon(R.drawable.lucide_settings, "设置", onSettings)
        }
    }

    pendingArchive?.let { conversation ->
        AlertDialog(
            onDismissRequest = { pendingArchive = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = colors.surface,
            title = { Text("归档这个事件？") },
            text = { Text("“${conversation.title}”将从当前列表移除，可在设置中恢复。") },
            dismissButton = {
                TextButton(onClick = { pendingArchive = null }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingArchive = null
                    onArchive(conversation.id)
                }) { Text("归档", color = colors.error) }
            },
        )
    }
}

@Composable
private fun DrawerSearch(value: String, onChange: (String) -> Unit) {
    val colors = LocalChatColors.current
    Surface(
        Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp),
        shape = RoundedCornerShape(22.dp),
        color = colors.surfaceRaised,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.text),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            decorationBox = { inner ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ChatIcon(R.drawable.lucide_search, null, Modifier.size(18.dp), colors.secondary)
                    Box(Modifier.weight(1f).padding(start = 9.dp)) {
                        if (value.isBlank()) Text("搜索已保存的事件", color = colors.secondary,
                            style = MaterialTheme.typography.bodyMedium)
                        inner()
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    conversation: Conversation,
    selected: Boolean,
    running: Boolean,
    menuExpanded: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMenuDismiss: () -> Unit,
    onSetPinned: (Boolean) -> Unit,
    onArchive: () -> Unit,
) {
    val colors = LocalChatColors.current
    Box(Modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier.fillMaxWidth().combinedClickable(
                onClick = onClick,
                onLongClickLabel = "打开事件操作",
                onLongClick = onLongClick,
            ),
            shape = RoundedCornerShape(15.dp),
            color = if (selected) colors.accentSoft else Color.Transparent,
        ) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(
                    if (running) colors.accent else if (selected) colors.accent.copy(alpha = .52f) else colors.divider,
                    CircleShape,
                ))
                Column(Modifier.weight(1f).padding(start = 11.dp)) {
                    Text(conversation.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    val status = listOfNotNull(
                        "已置顶".takeIf { conversation.pinned },
                        "正在回复".takeIf { running },
                    ).joinToString(" · ")
                    if (status.isNotEmpty()) Text(status, color = if (running) colors.accent else colors.secondary,
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = onMenuDismiss,
            containerColor = colors.surfaceRaised,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 0.dp,
            shadowElevation = 10.dp,
        ) {
            DropdownMenuItem(
                text = {
                    MenuText(
                        if (conversation.pinned) "取消置顶" else "置顶事件",
                        if (conversation.pinned) "恢复按最近使用时间排序" else "固定在历史记录顶部",
                    )
                },
                onClick = {
                    onMenuDismiss()
                    onSetPinned(!conversation.pinned)
                },
            )
            DropdownMenuItem(
                text = {
                    MenuText(
                        "归档事件",
                        if (running) "请先停止当前回复" else "从列表隐藏，原材料保留",
                    )
                },
                enabled = !running,
                onClick = {
                    onMenuDismiss()
                    onArchive()
                },
            )
        }
    }
}

@Composable
private fun TimelineNotice(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = LocalChatColors.current.secondary)
}

@Composable
private fun ChatTimeline(
    messages: List<Message>, notice: String?, modifier: Modifier, onAction: (String) -> Unit
) {
    val list = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    LaunchedEffect(messages.lastOrNull()?.id, notice) {
        if (messages.isNotEmpty()) list.scrollToItem(if (notice != null) messages.size else messages.lastIndex)
    }
    Box(
        modifier.fillMaxWidth().pointerInput(Unit) {
            detectTapGestures(onTap = { focusManager.clearFocus() })
        },
    ) {
        if (messages.isEmpty()) {
            EmptyConversation(notice, Modifier.align(Alignment.CenterStart).offset(y = (-24).dp))
        } else {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().testTag("messages"),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                items(messages, key = { it.id }) { message ->
                    MessageRow(message, onAction)
                }
                if (notice != null) {
                    item { TimelineNotice(notice) }
                }
            }
        }
    }
}

@Composable
private fun EmptyConversation(notice: String?, modifier: Modifier) {
    val colors = LocalChatColors.current
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChatIcon(R.drawable.lucide_sparkles, null, Modifier.size(31.dp), colors.accent)
            Text(
                "遇到了什么事？",
                Modifier.padding(start = 12.dp),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Medium,
            )
        }
        notice?.let { TimelineNotice(it) }
    }
}

@Composable
private fun MessageRow(
    message: Message,
    onAction: (String) -> Unit,
) {
    val colors = LocalChatColors.current
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.role == MessageRole.USER) Alignment.End else Alignment.Start,
    ) {
        if (message.role == MessageRole.USER) {
            Surface(
                shape = RoundedCornerShape(topStart = 21.dp, topEnd = 7.dp, bottomStart = 21.dp, bottomEnd = 21.dp),
                color = colors.userBubble,
                modifier = Modifier.fillMaxWidth(.86f),
            ) {
                Column(Modifier.padding(horizontal = 15.dp, vertical = 12.dp)) {
                    // 与 AI 正文和思考内容保持一致：长按进入系统原生选区，可复制整段或局部文字。
                    SelectionContainer {
                        Text(message.text, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChatIcon(R.drawable.lucide_sparkles, null, Modifier.size(18.dp), colors.accent)
                Text(message.label, Modifier.padding(start = 7.dp), color = colors.secondary,
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(6.dp))
            SelectionContainer { Text(message.text, style = MaterialTheme.typography.bodyLarge) }
            if (message.id != "pending-a" && message.id != "status") {
                val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(message.text))
                    }) { Text("复制") }
                    if (message.canSave) TextButton(onClick = { onAction("save") }) { Text("保存咨询") }
                }
            }
            message.references.forEach { (id, label) ->
                TextButton(onClick = { onAction("source:" + id) }) {
                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            message.action?.let { title ->
                TextButton(onClick = { onAction(message.id) }) { Text(title) }
            }
        }
    }
}

@Composable
private fun ChatComposer(state: ChatState, actions: ChatActions) {
    val draft = state.draft
    val enabled = !state.running
    val canSend = draft.isNotBlank()
    val onSend = actions::send
    val onStop = actions::stop
    val colors = LocalChatColors.current
    val shape = RoundedCornerShape(28.dp)
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 12.dp)
            .shadow(16.dp, shape, ambientColor = colors.text.copy(alpha = .07f),
                spotColor = colors.text.copy(alpha = .10f)),
        shape = shape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.divider),
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 7.dp)) {
            state.attachmentLabel?.let {
                TextButton(onClick = actions::reviewSelection) {
                    Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            BasicTextField(
                value = draft,
                onValueChange = actions::edit,
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp, max = 160.dp)
                    .padding(horizontal = 10.dp, vertical = 10.dp).testTag("composer"),
                enabled = enabled,
                maxLines = 6,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.text),
                cursorBrush = SolidColor(colors.accent),
                decorationBox = { inner ->
                    Box {
                        if (draft.isEmpty()) {
                            Text("说说经过，或添加一份材料", color = colors.secondary,
                                style = MaterialTheme.typography.bodyLarge)
                        }
                        inner()
                    }
                },
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                ComposerIcon(R.drawable.lucide_plus, "添加材料", enabled, actions::attach, filled = true)
                Text(state.mode, Modifier.weight(1f).clickable(enabled = enabled) { if (state.loginRequired) actions.account() else actions.attach() }.padding(horizontal = 9.dp, vertical = 12.dp),
                    color = colors.secondary, style = MaterialTheme.typography.labelMedium,
                    overflow = TextOverflow.Ellipsis, maxLines = 2)
                if (state.running) {
                    FilledIconButton(
                        onClick = onStop,
                        modifier = Modifier.size(48.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = colors.text, contentColor = colors.background,
                        ),
                    ) { ChatIcon(R.drawable.lucide_square, "停止回复", Modifier.size(17.dp)) }
                } else {
                    FilledIconButton(
                        onClick = onSend,
                        enabled = enabled && canSend,
                        modifier = Modifier.size(48.dp).testTag("send"),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = colors.accent, contentColor = colors.onAccent,
                            disabledContainerColor = colors.muted, disabledContentColor = colors.secondary,
                        ),
                    ) { ChatIcon(R.drawable.lucide_arrow_up, "发送消息", Modifier.size(18.dp)) }
                }
            }
        }
    }
}

@Composable
private fun ComposerIcon(
    icon: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    filled: Boolean = false,
) {
    val colors = LocalChatColors.current
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        if (filled) {
            Surface(shape = CircleShape, color = colors.surfaceRaised) {
                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                    ChatIcon(icon, label, Modifier.size(20.dp))
                }
            }
        } else {
            ChatIcon(icon, label, Modifier.size(20.dp))
        }
    }
}
