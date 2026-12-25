package com.minglu.assistant

import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DomainTest {
    private val pay = Mat("M02", "付款", "支付成功", "2026-12-12", 360000, status = "付款")
    private val a = Record(id = "A", materials = listOf(pay), contacted = true)
    private val msg = Mat("M04", "对方回复", "付款截图已经收到了，请再补一下完整的付款记录。", source = "chat-4")

    @Test
    fun questions() {
        val qs = JsonParser.parseString(File("../../spec/questions.json").readText()).asJsonArray
        val topics = listOf("健身卡退费", "租房押金", "工资晚发", "法律援助", "说法核查", "境外事项", "安全求助", "尽快人工核实")
        assertEquals(20, qs.size())
        qs.forEachIndexed { i, row ->
            val out = advise(row.asJsonObject["input"].asString)
            assertEquals(
                "Q${i+1}",
                topics[
                    when (i) {
                        in 0..8 -> 0
                        in 9..11 -> 1
                        12,
                        13 -> 2
                        14,
                        15 -> 3
                        else -> i - 12
                    }],
                out.topic,
            )
            assertTrue(out.next.isNotBlank())
            if (i >= 18) assertTrue(out.urgent && out.questions.isEmpty())
        }
    }

    @Test
    fun receipts() {
        val picks = a.preview(msg).toSet()
        assertEquals(2, picks.size)
        var result = a.applyReply(0, msg, picks).copy(revision = 1)
        repeat(10) { result = result.applyReply(0, msg, picks) }
        assertEquals(1, result.tasks.size)
        assertEquals(360000L, totals(result.materials)["CNY"]!!.net)
        val undone = result.compensate(result.tasks.single()).copy(revision = 2)
        assertEquals("等待回复", undone.stage)
        assertEquals(undone, undone.applyReply(0, msg, picks))
        assertEquals(1, undone.compensate(undone.changes.last(), true).tasks.size)
        assertTrue(runCatching { result.applyReply(0, msg.copy(id = "next"), picks) }.isFailure)
    }

    @Test
    fun multiAndConflict() {
        val both = msg.copy(text = "请补完整付款记录和协议附件")
        val first = a.applyReply(0, both, setOf("补协议附件")).copy(revision = 1)
        assertEquals(1, first.tasks.size)
        assertEquals(listOf("补完整付款记录"), first.preview(both))
        val second =
            first.applyReply(
                1,
                both.copy(id = "M06", source = "other"),
                candidates(both.text).toSet(),
            )
        assertEquals(2, second.tasks.size)
        assertTrue(runCatching { second.compensate(first.tasks.single()) }.isFailure)
        assertEquals(listOf("决定待核实"), candidates("收到，但还没决定"))
    }

    @Test
    fun moneyAndSources() {
        assertEquals(278050L, cents("2780.50"))
        assertNull(cents("3.001"))
        assertEquals(360000L, cents("3,600.00"))
        val b = a.copy(id = "B")
        val duplicate = pay.copy(id = "M02B", status = "同笔凭证", sameAs = "M02")
        val income = Mat("M05", "入账", "待核", amount = 50000, status = "待核入账")
        val x = a.add(duplicate).add(income).add(pay.copy(id = "usd", currency = "USD"))
        assertEquals(360000, totals(x.materials)["CNY"]!!.net)
        val y = x.replace(income.copy(status = "退款"))
        assertEquals(310000, totals(y.materials)["CNY"]!!.net)
        assertEquals(360000, totals(b.materials)["CNY"]!!.net)
        assertEquals(360000, totals(y.materials)["USD"]!!.net)
        assertEquals("待核付款", y.drop(pay.id).material("M02B").status)
        assertTrue(runCatching { Record().add(duplicate) }.isFailure)
        assertTrue(contract("会籍办理后不予退费。特殊情况依附件二办理。").any { it.contains("附件二") })
        assertEquals("本人回忆", a.add(Mat(kind = "本人回忆", text = "店长说下周答复")).materials.last().kind)
    }

    @Test
    fun versions() {
        val d = Draft("手写 12 月", mapOf(pay.id to pay.dependency()), "协商")
        val r = a.copy(drafts = listOf(d)).replace(pay.copy(date = "12日"))
        val next = r.replace(r.material(pay.id).copy(date = "13日"))
        assertEquals(2, next.material(pay.id).history.size)
        assertEquals(d, next.drafts.single())
        assertTrue(d.stale(next))
        assertFalse(d.stale(a))
    }

    @Test
    fun spanAndRotation() {
        assertEquals("请补记录", span("已收📄，请补记录", 4, 8))
        val x = Point(.22f, .81f)
        assertEquals(x.x, x.rotate().inverse(1).x, .00001f)
        assertEquals(x.y, x.rotate().inverse(1).y, .00001f)
    }

    @Test
    fun excluded() {
        val r = a.copy(goal = "退 3600 元").add(msg.copy(text = "DEMO_PRIVATE_7F2"))
        val printable = sheet(r, setOf("goal", "M02", "ask"), mapOf("M02" to "3,600.00 元"), false)
        assertFalse(printable.has("3600", "3,600", "DEMO_PRIVATE", "M04"))
    }
}
