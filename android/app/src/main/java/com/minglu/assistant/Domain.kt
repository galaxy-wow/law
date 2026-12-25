package com.minglu.assistant

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.UUID

fun uid() = UUID.randomUUID().toString()

fun now() = OffsetDateTime.now().withNano(0).toString()

fun digest(bytes: ByteArray) =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

fun cents(s: String): Long? {
    if (!Regex("""(?:\d{1,12}|\d{1,3}(?:,\d{3}){1,3})(?:\.\d{1,2})?""").matches(s.trim()))
        return null
    return BigDecimal(s.trim().replace(",", "")).movePointRight(2).longValueExact()
}

fun money(n: Long) = BigDecimal.valueOf(n, 2).toPlainString()

fun span(s: String, start: Int, end: Int) =
    s.substring(s.offsetByCodePoints(0, start), s.offsetByCodePoints(0, end))

data class Point(val x: Float, val y: Float) {
    fun rotate() = Point(1 - y, x)

    fun inverse(turns: Int) = (0 until (4 - turns % 4) % 4).fold(this) { p, _ -> p.rotate() }
}

data class Line(val text: String, val box: List<Point>, val confidence: Float)

data class Mat(
    val id: String = uid(),
    val kind: String = "",
    val text: String = "",
    val date: String = "",
    val amount: Long? = null,
    val currency: String = "CNY",
    val status: String = "",
    val sameAs: String = "",
    val source: String = "",
    val file: String = "",
    val page: Int = 1,
    val lines: List<Line> = emptyList(),
    val turns: Int = 0,
    val version: Int = 1,
    val added: String = now(),
    val history: List<Mat> = emptyList(),
    val fingerprint: String = "",
    val mark: Int = -1,
) {
    val tag
        get() = id.take(6).uppercase()

    val label
        get() = if (amount == null) kind else "$kind  ${money(amount)} $currency"

    fun edit(next: Mat) =
        next.copy(
            id = id,
            added = added,
            version = version + 1,
            history = history + copy(history = emptyList()),
        )
}

data class Sum(val paid: Long, val refund: Long, val pending: Long) {
    val net
        get() = paid - refund
}

fun totals(rows: List<Mat>) =
    rows
        .filter { it.amount != null }
        .groupBy { it.currency }
        .mapValues { (_, items) ->
            fun sum(type: String) = items.filter { it.status == type }.sumOf { it.amount!! }
            Sum(sum("付款"), sum("退款"), sum("待核入账"))
        }

data class Draft(
    val text: String,
    val refs: Map<String, String>,
    val channel: String,
    val saved: String = now(),
)

data class Change(
    val msg: String,
    val target: String,
    val revision: Long,
    val time: String = now(),
    val undone: Boolean = false,
    val done: Boolean = false,
    val channel: String = "先行协商",
) {
    val key
        get() = "$msg/$target"
}

// v2 stores encrypted JSON. Older records use these defaults without rewriting ciphertext.
data class SavedTurn(
    val id: String = uid(), val question: String = "", val answer: String = "",
    val model: String = "", val task: String = "consult", val created: String = now(),
    val sources: Map<String, Int> = emptyMap()
) {
    override fun toString() = "SavedTurn($id)"
}

fun ownerNamespace(origin: String, owner: String?): String? {
    if (owner == null) return null
    require(owner.isNotBlank() && origin.isNotBlank())
    return digest((origin.trimEnd('/') + "|" + owner).toByteArray())
}

data class Record(
    val id: String = uid(),
    val name: String = "",
    val goal: String = "",
    val topic: String = "",
    val region: String = "",
    val demo: Boolean = false,
    val revision: Long = 0,
    val life: String = "处理中",
    val changed: String = now(),
    val materials: List<Mat> = emptyList(),
    val channel: String = "先行协商",
    val contacted: Boolean = false,
    val changes: List<Change> = emptyList(),
    val drafts: List<Draft> = emptyList(),
    val log: List<String> = emptyList(),
    val exports: List<String> = emptyList(),
    val finished: Boolean = false,
    val pinned: Boolean = false,
    val turns: List<SavedTurn> = emptyList(),
) {
    val active
        get() = life == "处理中"

    val current
        get() = changes.associateBy { it.key }.values.filter { !it.undone && it.channel == channel }

    val tasks
        get() = current.filter { it.target.startsWith("补") && !it.done }.distinctBy { it.target }

    val stage
        get() =
            when {
                !active -> life
                finished -> "已完成"
                tasks.isNotEmpty() -> "需要补件"
                current.any { !it.target.startsWith("补") && it.target != "对方称已收截图" } -> "待核实"
                contacted -> "等待回复"
                goal.isBlank() -> "确认目标"
                materials.isEmpty() -> "等待补充"
                materials.any { it.status.startsWith("待核") } -> "分析核对"
                else -> "准备沟通"
            }

    fun includeTurns(selected: List<SavedTurn>): Record {
        require(active && selected.isNotEmpty())
        val merged = (turns + selected).distinctBy { it.id }
        return if (merged.size == turns.size) this
        else copy(turns = merged).note("保存 ${merged.size - turns.size} 轮咨询 · 未写入事实或账目")
    }

    fun note(event: String) = copy(log = listOf("${now()}  $event") + log)

    fun material(id: String) = materials.single { it.id == id }

    fun add(m: Mat): Record {
        require(active && materials.none { it.id == m.id })
        require(
            m.sameAs.isBlank() ||
                materials.any {
                    it.id == m.sameAs &&
                        it.status == "付款" &&
                        it.currency == m.currency &&
                        it.amount == m.amount
                }
        )
        return copy(materials = materials + m).note("添加 ${m.tag} · ${m.kind}")
    }

    fun replace(m: Mat): Record {
        val old = material(m.id)
        require(old.kind != "对方回复" && old.version == m.version)
        require(
            materials.none { it.sameAs == m.id } ||
                old.amount == m.amount && old.status == m.status && old.currency == m.currency
        ) {
            "请先解除同笔关联"
        }
        require(
            m.sameAs.isEmpty() ||
                materials.any {
                    it.id == m.sameAs &&
                        it.id != m.id &&
                        it.status == "付款" &&
                        it.currency == m.currency &&
                        it.amount == m.amount
                }
        )
        return copy(materials = materials.map { if (it.id == m.id) old.edit(m) else it })
            .note("更正 ${m.tag}，旧版已保留")
    }

    fun drop(id: String): Record {
        val m = material(id)
        return copy(
                materials =
                    materials
                        .filterNot { it.id == id }
                        .map {
                            if (it.sameAs == id) it.edit(it.copy(sameAs = "", status = "待核付款"))
                            else it
                        },
                changes = changes.filterNot { it.msg == id },
                turns = turns.filterNot { it.sources.containsKey(id) },
                drafts = drafts.filterNot { it.refs.containsKey(id) },
            )
            .note("${m.tag} 原件已删除，相关引用失效")
    }

    fun preview(msg: Mat): List<String> {
        require(msg.text.isNotBlank() && msg.kind == "对方回复")
        val prior = materials.find { it.id == msg.id }
        require(
            prior == null ||
                prior.text == msg.text && prior.kind == msg.kind && prior.source == msg.source
        ) {
            "来源编号冲突，请核对原话"
        }
        return candidates(msg.text).filter { t ->
            changes.none { it.msg == msg.id && it.target == t }
        }
    }

    fun applyReply(base: Long, msg: Mat, picks: Set<String>): Record {
        require(active && picks.isNotEmpty() && candidates(msg.text).containsAll(picks))
        val todo = preview(msg).intersect(picks)
        if (todo.isEmpty()) return this
        check(revision == base) { "STALE_PREVIEW" }
        val updated = if (materials.any { it.id == msg.id }) this else add(msg)
        return updated
            .copy(
                changes =
                    changes + todo.map { Change(msg.id, it, revision + 1, channel = channel) },
                finished = false,
            )
            .note("确认回复 ${msg.tag} · ${todo.size} 项变化")
    }

    fun compensate(c: Change, redo: Boolean = false, complete: Boolean = false): Record {
        check(
            active &&
                channel == c.channel &&
                changes.lastOrNull { it.key == c.key } == c &&
                c.undone == redo
        )
        check(
            changes.none {
                it.channel == c.channel && it.target == c.target && it.revision > c.revision
            }
        ) {
            "有后续变更，请人工复核"
        }
        check(!c.done || complete) { "已办理的任务不能覆盖" }
        return copy(
                changes =
                    changes +
                        c.copy(
                            revision = revision + 1,
                            undone = !redo && !complete,
                            done = complete,
                            time = now(),
                        )
            )
            .note(
                (if (complete) "办结" else if (redo) "恢复" else "撤销") + "回复动作 · " + material(c.msg).tag
            )
    }
}

fun candidates(s: String) = buildList {
    if (s.has("截图") && s.has("已收", "收到", "收到了") && !s.has("没收", "未收", "还没", "没有收", "是否", "？"))
        add("对方称已收截图")
    if (s.has("补", "提供", "发来") && !s.has("不用补", "无需补", "不要补")) {
        if (s.has("付款记录", "支付记录", "流水", "补记录")) add("补完整付款记录")
        if (s.has("附件", "细则")) add("补协议附件")
    }
    when {
        s.has("没决定", "待定", "考虑", "未决定", "没同意", "还没", "不确定", "？") -> add("决定待核实")
        s.has("不同意", "拒绝", "不退") -> add("对方表示拒绝，需核实理由")
        s.has("部分", "只退") -> add("对方提及部分处理，核对范围")
        s.has("同意退款", "同意退费", "接受申请") -> add("对方提及同意，核实条件及履行")
        s.has("等待", "稍后", "审核中") -> add("对方要求等待")
        isEmpty() -> add("回复含义待核实")
    }
}

fun contract(text: String) = buildList {
    if (text.has("附件二", "附件2")) add("引用附件二 · 请索取完整细则，核实是否随协议交付。")
    if (text.has("不予退", "不退", "概不", "不可退")) add("退出限制 · 核对是否统一拟定、如何提示及有哪些例外。")
    if (text.has("扣", "费率", "违约金", "%")) add("费用 · 请列明计算基数、扣费顺序、赠送及舍入方式。")
    if (text.has("工作日", "天", "期限", "到期")) add("期限 · 核对起算点是收到申请还是审核通过，区分工作日和未注明口径的天数。")
    if (isEmpty()) add("尚未定位上述约定。请补充费用、期限、退出条款及上下文。")
}

fun Mat.dependency() = "$date|$currency|$amount|$status"

fun Draft.stale(r: Record) =
    refs.any { (k, v) -> r.materials.find { it.id == k }?.dependency() != v }

val channels = listOf("先行协商", "12348 公共法律咨询", "法律援助", "12315 消费投诉")
val kinds = listOf("本人回忆", "协议", "付款", "入账", "聊天原话", "对方说法", "其他材料")
