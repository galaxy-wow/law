package com.minglu.assistant

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream

data class Field(
    val id: String,
    val label: String,
    val value: String,
    val reply: Boolean = false,
    val date: String = "",
)

fun fields(r: Record): List<Field> = buildList {
    add(Field("goal", "首要问题", r.goal.ifBlank { "核实可行的处理途径" }))
    r.materials.forEach { m ->
        add(Field(m.id, "${m.tag}  ${m.kind}", m.text, m.kind == "对方回复", m.date))
    }
    if (
        r.materials.any { it.kind == "协议" && it.text.has("附件二") } &&
            r.materials.none { it.kind != "协议" && it.text.contains("退费细则") }
    )
        add(Field("missing", "待补材料", "未见独立的附件二，请核实是否齐全。"))
    add(Field("ask", "想问的问题", "还需准备什么材料，有哪些期限需要立即核实？"))
}

private val financial =
    Regex(
        """[¥￥$€£]|元|块钱|[萬万亿千百佰仟圓圆角]|[零一二三四五六七八九十壹贰叁肆伍陆柒捌玖拾]{2,}分|[0-9０-９]|CNY|USD|EUR|HKD|金额|余额|净支付|人民币""",
        RegexOption.IGNORE_CASE,
    )

fun sheet(r: Record, selected: Set<String>, edits: Map<String, String>, amount: Boolean): String {
    val fields = fields(r)
    fun compact(s: String) = s.filter { it.isLetterOrDigit() }.lowercase()
    val excluded =
        fields
            .filter { it.id !in selected }
            .flatMap { listOf(it.value, edits[it.id].orEmpty()) }
            .map(::compact)
            .filter { it.isNotBlank() }
    val datePattern = Regex("""\d{4}-\d{2}-\d{2}""")
    val lines =
        fields
            .filter { it.id in selected }
            .mapNotNull { f ->
                val value = (edits[f.id] ?: f.value).trim()
                val safeDate =
                    f.date
                        .takeIf {
                            datePattern.matches(it) &&
                                runCatching { java.time.LocalDate.parse(it) }.isSuccess
                        }
                        .orEmpty()
                val content = listOf(safeDate, value).filter { it.isNotEmpty() }.joinToString("  ")
                if (
                    value.isEmpty() ||
                        (!amount && financial.containsMatchIn(value)) ||
                        excluded.any { compact(content).contains(it) }
                )
                    null
                else f.label + "  " + content
            }
    return buildList {
            add("明路  ·  咨询准备单" + if (r.demo) "（模拟资料）" else "")
            add("仅供咨询准备，原话与回忆仍需核实。")
            addAll(lines)
            if (amount)
                totals(r.materials.filter { it.id in selected }).forEach { (unit, s) ->
                    add(
                        "已选凭证  $unit  付款 ${money(s.paid)}  退款 ${money(s.refund)}  待核入账 ${money(s.pending)}"
                    )
                }
            add("信息辅助与行动指引，不构成法律意见。")
        }
        .joinToString("\n\n")
}

fun wrapSheet(text: String): List<String> {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f }
    return text.lines().flatMap { line ->
        if (line.isEmpty()) listOf("")
        else
            buildList {
                var i = 0
                while (i < line.length) {
                    val count = paint.breakText(line, i, line.length, true, 510f, null)
                    require(count > 0)
                    add(line.substring(i, i + count))
                    i += count
                }
            }
    }
}

fun pdf(text: String): ByteArray {
    val lines = wrapSheet(text)
    require(lines.size <= 37)
    val doc = PdfDocument()
    return try {
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        val ink =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 13f
                color = 0xff163735.toInt()
            }
        lines.forEachIndexed { i, s ->
            ink.isFakeBoldText = i == 0
            page.canvas.drawText(s, 42f, 54f + i * 20f, ink)
        }
        doc.finishPage(page)
        ByteArrayOutputStream().use {
            doc.writeTo(it)
            it.toByteArray()
        }
    } finally {
        doc.close()
    }
}
