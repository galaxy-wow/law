package com.minglu.assistant

import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
fun Workspace.CasePage(p: Page, r: Record?) {
    val m = r?.materials?.find { it.id == p.mid }
    when (p.name) {
        "整理材料",
        "更正材料" -> MaterialForm(p, r, m)
        "原文定位" -> if (m != null) Original(p, r, m) else Warn("原文已失效")
        "收到回复" -> Receipt(p, r!!)
        "沟通草稿" -> DraftForm(p, r)
        "咨询准备单" -> Prepare(p, r)
        "管理事件" -> Manage(p, r!!)
        "事件详情" -> Detail(p, r!!)
        "行动渠道" -> Channel(p, r!!)
        "手工对账" -> Calculator(p)
        "说法核查" -> CheckClaim(p)
    }
}

@Composable
fun Workspace.Detail(p: Page, r: Record) {
    Row(full, Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Txt(r.name, 24, ink, true, Modifier.weight(1f))
        if (r.active) Link("继续咨询") {
            root(0)
            if (conversation.caseId != r.id) requestSwitch(r.id)
        }
        Link("管理") { go("管理事件", r) }
    }
    Row(full, Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Txt((if (r.demo) "模拟资料  ·  " else "") + r.channel, 14, quiet, m = Modifier.weight(1f))
        Txt(
            r.stage,
            14,
            brown,
            true,
            Modifier.clip(RoundedCornerShape(9.dp)).background(warm).padding(8.dp),
        )
    }
    if (r.turns.isNotEmpty()) Note("已保存 ${r.turns.size} 轮咨询，在对话中查看。")
    val tab = p["tab"]
    Tabs(listOf("进展", "材料", "分析", "文书"), tab) { p["tab"] = it }
    if (!r.active) Warn("当前只读，请在管理中恢复。重开前核实规则变化。")
    when (tab) {
        "材料" -> {
            if (r.active) Act("＋  添加材料") { go("整理材料", r) }
            Note("原件请另外保留。导入和识别不能替代司法存证。")
            if (r.materials.isEmpty()) Note("暂时没有材料。可添加协议、账单、聊天原话或回忆。")
            r.materials.asReversed().forEach { m ->
                Entry(
                    "${m.tag}  ${m.label}",
                    "版本 ${m.version}  ·  ${m.date.ifBlank{"日期待核"}}  " + m.status,
                ) {
                    go("原文定位", r, m)
                }
            }
        }
        "分析" -> Analysis(p, r)
        "文书" -> {
            if (r.active) {
                Act("准备沟通消息") { go("沟通草稿", r) }
                Act("生成咨询准备单", false) { go("咨询准备单", r) }
            }
            Heading("已保存的草稿")
            if (r.drafts.isEmpty()) Note("暂无文书。复制和打开应用均不会标记为已联系。")
            r.drafts.reversed().forEach { d ->
                Panel {
                    Note("${d.channel} · ${d.saved.take(10)}")
                    if (d.stale(r)) Warn("引用的日期或账目已更正，请复核。手写内容保持原样。")
                    Txt(d.text)
                    if (r.active)
                        Link("另存修改稿") {
                            go("沟通草稿", r) {
                                this["draft"] = d.text
                                d.refs.keys.forEach { this[it] = "true" }
                            }
                        }
                }
            }
            Heading("导出记录")
            r.exports.forEach { Note(it) }
            Note("导出件由你保存在所选位置。事件变更不会改写外部副本。")
        }
        else -> Progress(p, r)
    }
}

@Composable
fun Workspace.Progress(p: Page, r: Record) {
    val contact = r.contacted
    val pending = r.tasks.firstOrNull()
    if (r.active)
        Panel(soft) {
            Txt("接下来  ·  ${r.channel}", 14, quiet)
            Txt(
                when {
                    r.finished -> "已标记完成"
                    pending != null -> pending.target
                    contact -> "核对对方的最新回复"
                    r.topic.contains("健身") && r.channel == channels.first() -> "向门店索取退费明细"
                    else -> "准备沟通内容"
                },
                21,
                ink,
                true,
            )
            Txt(r.goal.ifBlank { "先核对材料，确认要解决的问题。" }, 15, quiet)
            if (!r.finished)
                Act(
                    when {
                        pending != null -> "查看补件来源  →"
                        contact -> "收到回复  →"
                        else -> "准备沟通消息  →"
                    },
                    true,
                ) {
                    when {
                        pending != null -> go("原文定位", r, r.material(pending.msg))
                        contact -> go("收到回复", r)
                        else -> go("沟通草稿", r)
                    }
                }
        }
    if (r.active) {
        Row(full, Arrangement.SpaceBetween) {
            Link("选择渠道") { go("行动渠道", r) }
            Link("随手记") { go("整理材料", r) { this["kind"] = "本人回忆" } }
            Link("收到回复") { go("收到回复", r) }
        }
        if (!contact && !r.finished)
            Act("我已实际联系，标记等待回复", false) {
                save(p, r) { it.copy(contacted = true).note("本人确认已联系 · " + it.channel) }
            }
        if (BuildConfig.DEBUG && r.demo && r.id == "DEMO-A")
            Link("导入模拟回复 M04") {
                val arr =
                    JSONObject(
                            app.assets.open("demo_case.json").bufferedReader().use { it.readText() }
                        )
                        .getJSONArray("inputs")
                val j =
                    (0 until arr.length())
                        .map { arr.getJSONObject(it) }
                        .first { it.getString("id") == "M04" }
                go("收到回复", r) {
                    this["text"] = j.getString("text")
                    this["source"] = j.getString("source_message_id")
                    this["date"] = j.getString("date")
                }
            }
    }
    if (r.changes.isNotEmpty()) {
        Heading("回复与待办")
        r.changes
            .associateBy { it.key }
            .values
            .reversed()
            .forEach { c ->
                Panel {
                    Txt(
                        (if (c.undone) "已撤销 · " else if (c.done) "已办理 · " else "") + c.target,
                        16,
                        ink,
                        true,
                    )
                    Note(c.channel + "  ·  " + c.time.take(10))
                    Row(full, Arrangement.SpaceBetween) {
                        Link("回复原文") { go("原文定位", r, r.material(c.msg)) }
                        if (r.active && r.channel == c.channel && !c.done) {
                            if (!c.undone && c.target.startsWith("补"))
                                Link("已办理") { save(p, r) { it.compensate(c, complete = true) } }
                            Link(if (c.undone) "确认恢复" else "确认撤销") {
                                save(p, r) { it.compensate(c, c.undone) }
                            }
                        }
                    }
                }
            }
        Warn("收到材料不代表同意或受理。退款结果请另行核实。")
    }
    Heading("事件时间线")
    TimelineView(r)
    Link("变更记录  ·  ${r.log.size}") { p["log"] = (!p.flag("log")).toString() }
    if (p.flag("log")) r.log.forEach { Note(it) }
}

@Composable
fun Workspace.TimelineView(r: Record) {
    if (r.materials.isEmpty()) {
        Note("添加一条记录后，时间线会在这里显示。")
        return
    }
    Panel {
        r.materials
            .sortedByDescending { it.date }
            .forEach { m ->
                key(m.id) {
                    Row(full.height(IntrinsicSize.Min).clickable { go("原文定位", r, m) }, gap) {
                        Txt(
                            if (m.date.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")))
                                m.date.take(4) + "\n" + m.date.takeLast(5)
                            else m.date.ifBlank { "待核" },
                            13,
                            quiet,
                            true,
                            Modifier.width(54.dp),
                        )
                        Box(
                            Modifier.width(12.dp).fillMaxHeight(),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            Spacer(Modifier.width(2.dp).fillMaxHeight().background(soft))
                            Spacer(
                                Modifier.padding(top = 4.dp)
                                    .size(11.dp)
                                    .clip(shape)
                                    .background(accent)
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Txt(m.label, 16, ink, true)
                            Text(
                                m.text,
                                color = quiet,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Txt(
                                "查看 ${m.tag} 原文  ›",
                                14,
                                accent,
                                true,
                                Modifier.padding(vertical = 8.dp),
                            )
                        }
                    }
                }
            }
    }
}

@Composable
fun Workspace.Analysis(p: Page, r: Record) {
    Heading("选择核对范围")
    r.materials.forEach { m -> p.Tick(m.id, "${m.tag} · ${m.kind}  v${m.version}", true) }
    val mats = r.materials.filter { p.flag(it.id, true) }
    if (r.active && mats.any { it.text.isNotBlank() }) {
        Act("选择片段，请 AI 分析", false) {
            if (conversation.caseId != r.id && conversation.dirty()) {
                toast("请先保存或结束上一次咨询")
            } else {
                resumeCase(r.id)
                go("咨询选项", r) { this["scope"] = mats.map { it.id }.joinToString(",") }
            }
        }
    }
    Heading("手工对账")
    if (r.active)
        Row(full, gap) {
            listOf("付款", "入账").forEach { s ->
                Act("添加$s", false, mod = Modifier.weight(1f)) { go("整理材料", r) { this["kind"] = s } }
            }
        }
    totals(mats).forEach { (cur, sum) ->
        Panel(soft) {
            Note("净支付  ·  $cur")
            Txt(money(sum.net), 28, accent, true)
            Txt("付款 ${money(sum.paid)}   已确认退款 ${money(sum.refund)}", 14)
            Txt("待核入账 ${money(sum.pending)}", 14, brown)
        }
    }
    Note("仅统计所选已确认交易。待核付款和同笔副本不计入，净支付不代表应退金额。")
    mats
        .filter { it.amount != null }
        .forEach { m ->
            Entry(m.label, m.status + "  ·  " + m.tag + "  查看凭证", "工资") { go("原文定位", r, m) }
            if (r.active && m.status == "待核入账")
                Act("确认 ${m.tag} 属于退款", false) {
                    save(p, r, "分析") { it.replace(m.copy(status = "退款")) }
                }
            if (r.active && m.status == "待核付款") {
                mats
                    .filter {
                        it.status == "付款" && it.currency == m.currency && it.amount == m.amount
                    }
                    .forEach { other ->
                        Act("确认 ${m.tag} 与 ${other.tag} 为同一笔", false) {
                            save(p, r, "分析") {
                                it.replace(m.copy(status = "同笔凭证", sameAs = other.id))
                            }
                        }
                    }
                Link("确认 ${m.tag} 是独立付款") { save(p, r, "分析") { it.replace(m.copy(status = "付款")) } }
            }
        }
    Heading("协议与缺件")
    val agreements = mats.filter { it.kind == "协议" }
    if (agreements.isEmpty()) Warn("所选范围未见协议，无法核实扣费规则。")
    agreements.forEach { m ->
        Panel {
            Txt(m.text)
            contract(m.text).forEach { Warn(it) }
            if (m.text.has("附件二") && mats.none { it.id != m.id && it.text.has("退费细则", "附件二") })
                Warn("所选范围未见附件二，无法确定应退金额。")
            Link("回到 ${m.tag} 第 ${m.page} 页") { go("原文定位", r, m) }
        }
    }
    Heading("不同说法与材料")
    val claims = mats.filter { it.kind !in listOf("协议", "付款", "入账") }
    claims.forEach { m -> Entry(m.kind + " · " + m.tag, m.text, "消息") { go("原文定位", r, m) } }
    val text = mats.joinToString { it.text }
    when {
        text.has("不退", "不予退") && text.has("细则", "例外", "同意退") ->
            Warn("可能冲突 · 拒退说法和其他退费条件并存，请对照完整上下文。")
        claims.any { it.kind.startsWith("本人") } -> Warn("上下文不足 · 本人回忆和询问流程不能单独确认已提出正式请求。")
        else -> Note("未覆盖部分请补充完整对话。")
    }
    if (mats.any { it.status == "同笔凭证" && it.sameAs in mats.map { m -> m.id } })
        Note("支持 · 已确认同笔的两份凭证可供交叉核对。")
    advise(r.topic).rule?.let { Source(it) }
}

@Composable
fun Workspace.Receipt(p: Page, r: Record) {
    val base = p.base!!
    Heading("这条回复改变了什么？")
    val msg = p.pending
    if (msg == null) {
        p.Input("text", "对方原话", lines = 3)
        p.Input("source", "消息编号（同一条沿用，若有）")
        p.Input("date", "消息时间")
        p.Input("sender", "来源会话", base.channel)
        Note("没有编号时将结合会话、时间、原文查重。")
        Act("预览更新", enabled = p["text"].isNotBlank()) {
            val ext = p["source"].trim()
            val src = listOf(p.values["sender"] ?: base.channel, ext).joinToString("|")
            val match =
                base.materials.firstOrNull {
                    it.kind == "对方回复" &&
                        it.source == src &&
                        (ext.isNotEmpty() || it.date == p["date"] && it.text == p["text"])
                }
            if (match != null && ext.isBlank() && !p.flag("duplicate")) {
                p["match"] = "true"
            } else if (match != null && match.text != p["text"]) toast("同编号原话不同，请核对来源")
            else
                p.pending =
                    match
                        ?: Mat(
                            id =
                                if (
                                    base.demo &&
                                        ext == "chat-demo-4" &&
                                        base.materials.none { it.id == "M04" }
                                )
                                    "M04"
                                else uid(),
                            kind = "对方回复",
                            text = p["text"],
                            date = p["date"],
                            source = src,
                        )
        }
        if (p.flag("match")) {
            Warn("可能是同一条。若不同，请给新消息设置独立编号。")
            Link("确认为同一条，再预览") {
                p["duplicate"] = "true"
                p["match"] = "false"
            }
        }
    } else {
        Panel {
            Txt("对方原话  ·  ${msg.tag}", 15, accent, true)
            Txt("“${msg.text}”", 18)
        }
        Heading("更新预览")
        val picks = base.preview(msg)
        Panel {
            Note("原状态  ·  ${base.stage}")
            if (picks.isEmpty()) Warn("这条回复已处理。撤销后请从进展中明确恢复。")
            picks.forEach { t -> p.Tick(t, "新增  ·  " + t, true) }
            if ("对方称已收截图" in picks && base.demo && base.materials.any { it.id == "M02" })
                Note("所指凭证  ·  M02 付款截图（模拟）")
            Note("保持不变  ·  付款、协议、既有文书及退款状态")
            Warn("只记录这条说法，承诺和实际退款仍需核实。")
        }
        val selected = picks.filter { p.flag(it, true) }.toSet()
        Act("确认并更新事件", enabled = selected.isNotEmpty() && !p.busy) {
            save(p, r, tokens = selected.map { "${msg.id}/$it" }) {
                it.applyReply(base.revision, msg, selected)
            }
        }
        Link("修改原话") { p.pending = null }
    }
    Link("先不更新") { back() }
}

@Composable
fun Workspace.Manage(p: Page, r: Record) {
    if (r.active) {
        p.Input("name", "名称", r.name)
        p.Input("goal", "目标", r.goal)
        p.Input("region", "地区", r.region)
        Act("保存修改", enabled = (p.values["name"] ?: r.name).isNotBlank()) {
            save(p, r) {
                it.copy(
                        name = p.values["name"] ?: r.name,
                        goal = p.values["goal"] ?: r.goal,
                        region = p.values["region"] ?: r.region,
                    )
                    .note("更新名称与目标")
            }
        }
        Act(if (r.finished) "继续跟进" else "标记完成", false) {
            save(p, r) { it.copy(finished = !it.finished).note("更新完成状态") }
        }
        listOf("已暂停", "已归档").forEach { s ->
            Link(s.drop(1) + "事件") {
                if (conversation.caseId == r.id && conversation.dirty())
                    toast("请先保存或结束当前咨询")
                else save(p, r, life = true) { it.copy(life = s) }
            }
        }
    } else {
        Warn("重新打开后请核实时间和规则变化。")
        Act("恢复处理") { save(p, r, life = true) { it.copy(life = "处理中") } }
    }
    Heading("删除本机事件")
    Warn("将永久删除 ${r.materials.size} 份材料、${r.drafts.size} 份草稿、历史和待办。外部导出件需自行移除。")
    p.Tick("delete", "我了解无法恢复")
    if (p.flag("delete"))
        Act("永久删除这件事", false) {
            run(p) {
                repo.remove(r)
                if (conversation.caseId == r.id) conversation = ConversationBuffer()
                root(1)
            }
        }
}
