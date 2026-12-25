package com.minglu.assistant

import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

val deep = Color(0xff0A2957)
val mint = Color(0xffe8edfa)
val ink
    @Composable get() = MaterialTheme.colorScheme.onSurface
val paper
    @Composable get() = MaterialTheme.colorScheme.surface
val accent
    @Composable get() = MaterialTheme.colorScheme.primary
val quiet
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val soft
    @Composable get() = MaterialTheme.colorScheme.primaryContainer
val warm
    @Composable get() = com.minglu.assistant.upgrade.LocalChatColors.current.warningSoft
val brown
    @Composable get() = com.minglu.assistant.upgrade.LocalChatColors.current.warning
val bg
    @Composable get() = MaterialTheme.colorScheme.background
val shape = RoundedCornerShape(18.dp)
val gap = Arrangement.spacedBy(10.dp)
val full = Modifier.fillMaxWidth()
val icons =
    mapOf(
        "首页" to "M3 10L12 3L21 10V21H15V14H9V21H3Z",
        "事件空间" to "M3 20V5H10L13 8H21V20ZM3 10H21",
        "工具箱" to "M3 3H10V10H3ZM14 3H21V10H14ZM3 14H10V21H3ZM17.5 14V21M14 17.5H21",
        "我的" to "M16 8A4 4 0 1 1 8 8A4 4 0 1 1 16 8M4 21C5 13 19 13 20 21",
        "原文" to "M5 3H14L19 8V21H5ZM14 3V9H19M9 13H15M9 17H13",
        "消息" to "M3 4H21V17H9L3 21ZM8 9H16M8 13H13",
        "工资" to "M3 5H21V19H3ZM9 8L12 12L15 8M9 13H15M12 12V16",
        "下一步" to "M9 5L16 12L9 19",
        "返回" to "M15 5L8 12L15 19",
        "发送" to "M4 12H20M14 6L20 12L14 18",
        "核查" to "M12 2L14.5 9.5L22 12L14.5 14.5L12 22L9.5 14.5L2 12L9.5 9.5Z",
        "咨询" to "M12 2L3 6V12Q4 18 12 22Q20 18 21 12V6ZM8 12L11 15L16 9",
        "添加" to "M12 4V20M4 12H20",
    )

@Composable
fun Glyph(name: String, color: Color = accent, size: Int = 22) {
    val path =
        remember(name) {
            PathParser().parsePathString(icons[name] ?: icons.getValue("原文")).toPath()
        }
    Canvas(Modifier.size(size.dp)) {
        val scaled =
            Path().apply {
                addPath(path)
                transform(
                    Matrix().apply {
                        scale(this@Canvas.size.width / 24, this@Canvas.size.height / 24)
                    }
                )
            }
        drawPath(
            scaled,
            color,
            style =
                androidx.compose.ui.graphics.drawscope.Stroke(
                    1.8.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
        )
    }
}

@Composable
fun Txt(s: String, n: Int = 16, c: Color = ink, b: Boolean = false, m: Modifier = Modifier) {
    Text(
        s,
        m,
        color = c,
        fontSize = n.sp,
        lineHeight = (n * 1.52f).sp,
        fontWeight = if (b) FontWeight.Bold else FontWeight.Normal,
    )
}

@Composable fun Note(s: String) = Txt(s, 14, quiet)

@Composable fun Warn(s: String) = Txt("!  $s", 14, brown)

@Composable fun Heading(s: String) = Txt(s, 19, ink, true, Modifier.padding(top = 5.dp))

@Composable
fun Panel(color: Color = paper, mod: Modifier = full, content: @Composable ColumnScope.() -> Unit) {
    Column(mod.clip(shape).background(color).padding(16.dp), gap, content = content)
}

@Composable
fun Act(
    s: String,
    primary: Boolean = true,
    enabled: Boolean = true,
    mod: Modifier = full,
    action: () -> Unit,
) {
    Button(
        action,
        mod.heightIn(min = 48.dp),
        enabled,
        shape = RoundedCornerShape(14.dp),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = if (primary) accent else soft,
                contentColor = if (primary) MaterialTheme.colorScheme.onPrimary else accent,
            ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(s, fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
fun Link(s: String, action: () -> Unit) {
    TextButton(action, contentPadding = PaddingValues(horizontal = 5.dp)) {
        Text(s, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Entry(title: String, hint: String = "", icon: String = "原文", action: () -> Unit) {
    Row(
        full.clip(shape).background(paper).clickable(onClick = action).padding(15.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Box(Modifier.clip(RoundedCornerShape(12.dp)).background(soft).padding(9.dp)) { Glyph(icon) }
        Column(Modifier.weight(1f)) {
            Txt(title, 16, ink, true)
            if (hint.isNotBlank()) Note(hint)
        }
        Glyph("下一步", quiet, 17)
    }
}

@Composable
fun Page.Input(
    k: String,
    label: String,
    initial: String = "",
    lines: Int = 1,
    change: (String) -> Unit = {},
) {
    OutlinedTextField(
        values[k] ?: initial,
        {
            this[k] = it
            change(it)
        },
        full,
        label = { Text(label) },
        shape = RoundedCornerShape(13.dp),
        minLines = lines,
        maxLines = maxOf(lines, 7),
    )
}

@Composable
fun Check(s: String, on: Boolean, action: (Boolean) -> Unit) {
    Row(full.clickable { action(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, action)
        Txt(s, 15, m = Modifier.weight(1f))
    }
}

@Composable
fun Page.Tick(k: String, s: String, default: Boolean = false) =
    Check(s, flag(k, default)) { this[k] = it.toString() }

@Composable
fun Choices(items: List<String>, selected: String, change: (String) -> Unit) {
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(full, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { s -> FilterChip(selected == s, { change(s) }, { Text(s) }) }
    }
}

@Composable
fun Page.Pick(k: String, items: List<String>, default: String = items.first()) =
    Choices(items, values[k] ?: default) { this[k] = it }

@Composable
fun Tabs(items: List<String>, selected: String, change: (String) -> Unit) {
    Row(full.clip(RoundedCornerShape(14.dp)).background(soft).padding(4.dp)) {
        items.forEach { s ->
            val on = s == selected
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (on) paper else Color.Transparent)
                    .semantics { this.selected = on }
                    .clickable { change(s) }
                    .heightIn(min = 44.dp),
                contentAlignment = Alignment.Center,
            ) {
                Txt(s, 15, if (on) accent else quiet, on)
            }
        }
    }
}

@Composable
fun Minglu(vm: Workspace) {
    val d = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(d.density, d.fontScale * (if (vm.large) 1.22f else 1f))
    ) {
        com.minglu.assistant.upgrade.MingluTheme { vm.Screen() }
    }
}

@Composable
private fun Workspace.Screen() {
    if (restoring) {
        Column(Modifier.fillMaxSize().background(bg).safeDrawingPadding().padding(24.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            if (restoreError) {
                Text("暂时无法验证登录状态。请检查明路服务和连接，或退出本机登录后以访客身份使用。")
                Button(onClick = ::restoreIdentity) { Text("重新连接") }
                TextButton(onClick = ::useGuest) { Text("退出本机登录，使用访客模式") }
            } else CircularProgressIndicator()
        }
        return
    }
    val p = top
    val all = allRecords
    if (p.name == roots[0]) {
        ChatHome()
        return
    }
    val r = all.find { it.id == p.caseId }
    BackHandler { if (!p.busy) back() }
    Column(
        Modifier.fillMaxSize().background(bg).safeDrawingPadding().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val wide = LocalConfiguration.current.screenWidthDp >= 760
        Column(Modifier.weight(1f).widthIn(max = if (wide) 940.dp else 610.dp).fillMaxWidth()) {
            Row(
                full.heightIn(min = 60.dp).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton({ if (!p.busy) back() }) {
                    Box(Modifier.semantics { contentDescription = "返回" }) { Glyph("返回") }
                }
                Text(if (p.name == "我的") "设置" else p.name,
                    Modifier.weight(1f), color = ink, fontSize = 18.sp, fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center)
                Spacer(Modifier.width(48.dp))
            }
            if (failure) Warn("无法读取本机密钥或资料。请保留应用数据，切勿卸载或清空。")
            if (p.busy) LinearProgressIndicator(full)
            key(p.key) {
                val scroll = remember { ScrollState(p.scroll) }
                DisposableEffect(p) { onDispose { p.scroll = scroll.value } }
                Row(full.weight(1f)) {
                    if (wide && r != null) {
                        Column(
                            Modifier.weight(.7f)
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            gap,
                        ) {
                            Heading("事件空间")
                            all.forEach { Entry(it.name, it.stage, "事件空间") { detail(it.id) } }
                        }
                    }
                    Column(
                        Modifier.weight(1f).verticalScroll(scroll).padding(bottom = 30.dp),
                        Arrangement.spacedBy(14.dp),
                    ) {
                        Column(full.padding(horizontal = 18.dp), Arrangement.spacedBy(13.dp)) {
                            when (p.name) {
                                "咨询选项" -> ChatOptions(p)
                                "保存咨询" -> SaveChat(p, r)
                                "选择片段" -> SelectText(p, r)
                                "本机事件导入" -> LocalImport(p)
                                "整理待发送内容" -> ReviewContext(p)
                                "问明路" -> Answer(p)
                                "确认建档" -> Create(p)
                                "事件空间" -> ListCases(p, all)
                                "工具箱" -> Tools()
                                "我的" -> Settings(p, all)
                                "求助指引" -> Guide(p)
                                "体验模拟事件" -> Demo(p, all)
                                "收到分享",
                                "选择事件" -> ChooseCase(p, all)
                                "线上核对" -> Cloud(p)
                                else ->
                                    if (r != null || p.caseId.isEmpty()) CasePage(p, r)
                                    else Note("正在读取本机事件，如已删除请返回。")
                            }
                            if (p.name == "问明路") Txt("信息辅助与行动指引，不构成法律意见", 12, quiet)
                        }
                    }
                }
            }
        }
    }
}
