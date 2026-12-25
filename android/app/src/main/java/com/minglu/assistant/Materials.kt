package com.minglu.assistant

import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

@Composable
fun Workspace.ChooseCase(p: Page, all: List<Record>) {
    if (p.name == "收到分享") {
        Warn("仅处理你选中的一项，不会自动保存。")
        if (p["text"].isNotBlank())
            Panel {
                Txt(p["text"])
                Link("整理分享文字") {
                    go("整理材料") {
                        this["text"] = p["text"]
                        this["kind"] = "聊天原话"
                    }
                }
            }
        p.incoming.forEachIndexed { i, u ->
            Entry("查看文件 ${i+1}", "选择后只在本机打开") { go("整理材料") { uri = u } }
        }
        Link("放弃全部") { root(0) }
        return
    }
    val source = stack[stack.lastIndex - 1]
    Heading("选择保存位置")
    if (all.none { it.active }) Note("暂无可用事件。可先建档再添加。")
    all.filter { it.active }
        .forEach { r ->
            Entry((if (r.demo) "模拟 · " else "") + r.name, r.stage, "事件空间") {
                go(source.name, r) {
                    values.putAll(source.values)
                    image = source.image
                    lines = source.lines
                    this["ready"] = "false"
                }
            }
        }
    Link("新建事件并继续") { go("确认建档") { this["attach"] = "true" } }
}

@Composable
fun PictureView(pic: Picture, lines: List<Line>, idx: Int, onPick: (Int) -> Unit) {
    var zoom by remember(pic) { mutableFloatStateOf(1f) }
    var offset by remember(pic) { mutableStateOf(Offset.Zero) }
    Box(
        full
            .clip(shape)
            .background(soft)
            .aspectRatio(pic.bitmap.width.toFloat() / pic.bitmap.height)
            .clipToBounds()
            .pointerInput(pic) {
                detectTransformGestures { _, pan, scale, _ ->
                    zoom = (zoom * scale).coerceIn(1f, 5f)
                    val bound = Offset(size.width * (zoom - 1) / 2, size.height * (zoom - 1) / 2)
                    offset =
                        Offset(
                            (offset.x + pan.x).coerceIn(-bound.x, bound.x),
                            (offset.y + pan.y).coerceIn(-bound.y, bound.y),
                        )
                }
            }
    ) {
        Box(
            Modifier.matchParentSize().graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = offset.x
                translationY = offset.y
            }
        ) {
            Image(
                pic.bitmap.asImageBitmap(),
                "材料原页",
                Modifier.matchParentSize(),
                contentScale = ContentScale.FillBounds,
            )
            Canvas(Modifier.matchParentSize()) {
                lines.getOrNull(idx)?.box?.let { pts ->
                    val path = Path()
                    pts.forEachIndexed { i, pt ->
                        if (i == 0) path.moveTo(pt.x * size.width, pt.y * size.height)
                        else path.lineTo(pt.x * size.width, pt.y * size.height)
                    }
                    path.close()
                    drawPath(path, Color(0x44ffb32b))
                    drawPath(
                        path,
                        Color(0xffcc6500),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()),
                    )
                }
            }
        }
    }
    if (zoom > 1f)
        Link("还原大小") {
            zoom = 1f
            offset = Offset.Zero
        }
    if (lines.isNotEmpty()) {
        Note("点识别行定位原图，可双指缩放。")
        lines.forEachIndexed { i, l ->
            Txt(
                "${(l.confidence*100).toInt()}%  ${l.text}",
                15,
                if (i == idx) accent else ink,
                i == idx,
                full
                    .clip(shape)
                    .background(if (i == idx) soft else paper)
                    .clickable { onPick(i) }
                    .padding(10.dp),
            )
        }
    }
}

@Composable
fun Workspace.MaterialForm(p: Page, r: Record?, old: Mat?) {
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            if (it != null) load(p, it)
        }
    val camera =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            val file = p.camera
            p.camera = null
            if (file != null) {
                if (ok && p === top)
                    run(p) {
                        try {
                            val uri =
                                androidx.core.content.FileProvider.getUriForFile(
                                    app,
                                    app.packageName + ".camera",
                                    file,
                                )
                            val picture = withContext(Dispatchers.IO) { app.readPicture(uri, 1) }
                            if (p === top) {
                                p.image = picture
                                p.lines = emptyList()
                                p.uri = null
                                p["mark"] = ""
                                p["ocr"] = ""
                            }
                        } finally {
                            file.delete()
                        }
                    }
                else file.delete()
            }
        }
    LaunchedEffect(p) { if (p.uri != null && p.image == null) load(p, p.uri!!) }
    val kind = old?.kind ?: p["kind"].ifEmpty { "本人回忆" }
    val text = p.values["text"] ?: old?.text.orEmpty()
    val date = p.values["date"] ?: old?.date.orEmpty()
    if (old == null) {
        Heading("这份材料来自哪里？")
        p.Pick("kind", kinds)
        Act("选择图片或 PDF", false) {
            runCatching { pick.launch(arrayOf("image/*", "application/pdf")) }
                .onFailure { toast("请手动录入") }
        }
        Link("拍摄一页") {
            runCatching {
                    val folder = java.io.File(app.cacheDir, "capture").apply { mkdirs() }
                    val file = java.io.File.createTempFile("shot", ".jpg", folder)
                    p.camera = file
                    camera.launch(
                        androidx.core.content.FileProvider.getUriForFile(
                            app,
                            app.packageName + ".camera",
                            file,
                        )
                    )
                }
                .onFailure {
                    p.camera?.delete()
                    p.camera = null
                    toast("没有可用相机，请选择文件")
                }
        }
        Note("选择不超过 18 MB 的文件。PDF 仅保存所选页的渲染图。拍摄后请核对方向，必要时手动旋转。")
    }
    val pic = p.image
    if (pic != null) {
        if (pic.count > 1) {
            Note("第 ${pic.page} / ${pic.count} 页 · 切页前请核对此前手填的文字")
            p.Input("page", "要打开的页码", pic.page.toString())
            Link("打开此页") {
                val n = p["page"].toIntOrNull()
                if (n != null && n in 1..pic.count && p.uri != null) load(p, p.uri!!, n)
                else toast("请检查页码")
            }
        }
        PictureView(pic, p.lines, p["mark"].toIntOrNull() ?: -1) { i -> p["mark"] = i.toString() }
        Row(full, Arrangement.SpaceBetween) {
            Link("旋转 90°") {
                p.image = pic.rotated()
                p.lines = p.lines.map { it.copy(box = it.box.map(Point::rotate)) }
            }
            Link("本机文字识别") { scan(p) }
            Link("移除图片") {
                p.image = null
                p.lines = emptyList()
                p.uri = null
                p["ocr"] = ""
                p["mark"] = ""
            }
        }
        Note(p["ocr"].ifBlank { "PP-OCRv5 · 识别后请确认金额和日期，已有文字不会自动覆盖。" })
        p.lines.getOrNull(p["mark"].toIntOrNull() ?: -1)?.let { l ->
            Link("将选中行填入原句") { p["text"] = l.text }
            if (kind in listOf("付款", "入账"))
                Regex("""\d[\d,]*(?:\.\d{1,2})?""").findAll(l.text).forEach { match ->
                    Link("填入候选金额 ${match.value}") { p["amount"] = match.value }
                }
        }
    }
    p.Input("text", if (kind.startsWith("本人")) "本人回忆，未经佐证" else "原句 / 手工复核", old?.text.orEmpty(), 3)
    p.Input("date", "发生时间（可未知）", old?.date.orEmpty())
    p.Input("source", "来源或交易编号", old?.source.orEmpty())
    if (kind == "协议") {
        p.Pick("focus", listOf("费用", "期限", "退出"))
        p.Pick("edition", listOf("原稿", "建议稿", "待签稿", "已签版"), old?.status ?: "原稿")
        if (text.isNotBlank())
            Panel {
                Txt("优先核对 · " + p["focus"].ifBlank { "费用" }, 17, accent, true)
                contract(text)
                    .sortedByDescending { it.startsWith(p["focus"].ifBlank { "费用" }) }
                    .forEach { Warn(it) }
            }
    }
    val financial = kind == "付款" || kind == "入账"
    val amount =
        if (financial) cents(p.values["amount"] ?: old?.amount?.let(::money).orEmpty()) else null
    val unit = p["unit"].ifBlank { old?.currency ?: "CNY" }
    val modes = if (kind == "付款") listOf("待核付款", "付款") else listOf("待核入账", "退款", "其他入账")
    val status =
        when {
            financial ->
                p["$kind-mode"].ifEmpty { old?.status?.takeIf { it in modes } ?: modes.first() }
            kind == "协议" -> p["edition"].ifBlank { old?.status ?: "原稿" }
            else -> ""
        }
    if (financial) {
        p.Input("amount", "金额，最多两位小数", old?.amount?.let(::money).orEmpty())
        p.Pick("unit", listOf("CNY", "USD", "HKD", "EUR"), unit)
        p.Pick("$kind-mode", modes, status)
        if (amount == null) Warn("请输入有效金额，未知时请先作为普通材料保存。")
        if (old?.sameAs?.isNotBlank() == true) Warn("保存此更正会解除同笔关联，建议先保留待核。")
        if (
            kind == "付款" &&
                amount != null &&
                r?.materials?.any {
                    it.id != old?.id &&
                        it.status == "付款" &&
                        it.currency == unit &&
                        it.amount == amount
                } == true
        )
            Warn("已有同额付款。如可能是副本，请先选待核付款，在分析中确认同笔。")
    }
    if (old == null && text.isNotBlank()) {
        Act("只选文字带回咨询", false) {
            go("选择片段", r) { this["text"] = text; this["title"] = kind + " · 第 " + (pic?.page ?: 1) + " 页" }
        }
    }
    if (r == null) {
        Act("选择事件并预览保存") { go("选择事件") }
        return
    }
    val fingerprint = remember(pic) { pic?.let { digest(it.bytes) }.orEmpty() }
    val duplicate = pic != null && r.materials.any { it.fingerprint == fingerprint }
    if (duplicate) Warn("本事件已有该文件或页面，请在材料中查看。")
    if (old != null)
        Warn("保留旧版及手写内容。将复核本条事实、相关账目和 ${r.drafts.count{old.id in it.refs}} 份关联草稿，不改动其他事项。")
    Note("保存到 ${r.name}  ·  $kind $status  " + (amount?.let { money(it) + " " + unit } ?: ""))
    Act(
        if (old != null) "确认更正" else "确认保存材料",
        enabled =
            !duplicate &&
                !p.busy &&
                (text.isNotBlank() || pic != null || old?.file?.isNotBlank() == true) &&
                (!financial || amount != null),
    ) {
        val m =
            (old
                    ?: Mat(
                        id = p.key,
                        file = if (pic == null) "" else uid(),
                        page = pic?.page ?: 1,
                        lines = p.lines,
                        turns = pic?.turns ?: 0,
                        fingerprint = fingerprint,
                        mark = p["mark"].toIntOrNull() ?: -1,
                    ))
                .copy(
                    kind = kind,
                    text = text,
                    date = date,
                    amount = amount,
                    currency = unit,
                    status = status,
                    source = p.values["source"] ?: old?.source.orEmpty(),
                    sameAs = "",
                )
        save(p, r, "材料", image = pic?.let { m to it.bytes }) {
            if (old == null) it.add(m) else it.replace(m)
        }
    }
}

@Composable
fun Workspace.Original(p: Page, r: Record, m: Mat) {
    Heading("${m.tag}  ·  ${m.label}")
    Note("版本 ${m.version}  ·  第 ${m.page} 页  ·  ${m.date.ifBlank{"时间待核"}}  ${m.status}")
    if (m.source.isNotBlank()) Note("来源  " + m.source)
    if (m.file.isNotBlank()) {
        LaunchedEffect(p) {
            if (p.image == null)
                try {
                    p.image = withContext(Dispatchers.IO) { decodePage(repo.page(r, m), m.turns) }
                } catch (_: Exception) {
                    p["missing"] = "true"
                }
        }
        if (p.flag("missing")) Warn("原件缺失或无法解密，请核对外部原件。")
        p.image?.let {
            PictureView(it, m.lines, p["mark"].toIntOrNull() ?: m.mark) { i ->
                p["mark"] = i.toString()
            }
        }
    }
    Panel {
        Txt(m.text.ifBlank { "未补录文字" })
        Note("导入于 ${m.added}")
    }
    m.history.reversed().forEach { h ->
        Panel {
            Note("旧版 ${h.version}  ${h.date}  ${h.label}")
            Txt(h.text)
        }
    }
    if (!r.active) return
    if (m.kind != "对方回复") Act("更正记录", false) { go("更正材料", r, m) }
    Link("删除材料") { p["del"] = "true" }
    if (p.flag("del")) {
        Warn("永久删除原页、全部文字版本、相关回复动作、${r.turns.count{m.id in it.sources}} 轮关联咨询及 ${r.drafts.count{m.id in it.refs}} 份关联草稿。同笔引用将失效，外部副本不受影响。")
        Act("确认永久删除") { save(p, r, "材料") { it.drop(m.id) } }
    }
}
