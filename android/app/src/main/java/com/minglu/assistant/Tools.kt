package com.minglu.assistant

import android.content.Intent
import android.provider.CalendarContract
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

@Composable
fun Workspace.Tools() {
    Heading("先核对，再决定怎么做")
    listOf(
            "说法核查" to "查找适用范围、条件与官方出处",
            "协议检查" to "核对费用、期限与退出",
            "整理材料" to "图片、PDF 选页或原话",
            "手工对账" to "按币种核对付款与入账",
            "沟通草稿" to "编辑后由你自行发送",
            "咨询准备单" to "选择内容，导出 PDF 或文字",
            "求助指引" to "公共咨询、法援与投诉",
        )
        .forEachIndexed { i, (s, h) ->
            Entry(s, h, listOf("核查", "原文", "事件空间", "工资", "消息", "原文", "咨询")[i]) {
                if (i == 1) go("整理材料") { this["kind"] = "协议" } else go(s)
            }
        }
}

@Composable
fun Workspace.Calculator(p: Page) {
    Heading("手工试算")
    p.Input("paid", "已确认付款")
    p.Input("refund", "已确认退款（没有请填 0）")
    p.Input("pending", "待核入账，不抵扣")
    p.Pick("unit", listOf("CNY", "USD", "EUR", "HKD"))
    val a = cents(p["paid"])
    val b = cents(p["refund"])
    if (a != null && b != null) {
        Panel(soft) {
            Note("净支付 · 不等同于应退金额")
            Txt(money(a - b) + "  " + p["unit"].ifBlank { "CNY" }, 26, accent, true)
        }
        Link("作为付款凭证待核录入") {
            go("整理材料") {
                this["kind"] = "付款"
                this["amount"] = p["paid"]
                this["unit"] = p["unit"].ifBlank { "CNY" }
                this["text"] = "手工试算的付款，原件待核"
            }
        }
    } else Note("请按同一币种填写付款及退款，不把缺失金额当成零。")
}

@Composable
fun Workspace.CheckClaim(p: Page) {
    p.Input("q", "粘贴待核实的说法", lines = 4)
    val q = p["q"]
    if (q.isNotBlank()) {
        val rule = advise(q).rule ?: if (q.has("会员", "健身", "退卡")) prepay else null
        Warn(
            if (rule == null) "资料未覆盖，无法判断真伪。"
            else if (q.has("所有", "一定", "绝对", "一律", "保证")) "可能遗漏条件，请对照原文。" else "找到相关规则，字句与版本仍需核实。"
        )
        rule?.let { Source(it) }
        Act("作为原话整理", false) {
            go("整理材料") {
                this["kind"] = "对方说法"
                this["text"] = q
            }
        }
    }
}

@Composable
fun Workspace.Settings(p: Page, all: List<Record>) {
    Panel {
        Heading("隐私与授权")
        Note(if (session == null) "访客空间 · 升级前的本机事件保留在这里。"
            else "已登录 · " + session!!.profile.displayName + "。仅当前账号可见。")
        Entry("全部事件与归档", "查找、恢复、导出或删除本机事件", "事件空间") { go("事件空间") }
        if (session != null) Entry("从访客空间复制事件", "逐件选择，原始记录保留在访客空间") { go("本机事件导入") }
        Entry("本机工具", "核对账目、检查协议、准备文书", "工具箱") { go("工具箱") }
        Entry("人工帮助与法律援助", icon = "咨询") { go("求助指引") }
        Note("事件加密保存在这台设备。卸载、清除数据或密钥失效可能无法恢复。临时咨询离开后不会建档。")
        if (BuildConfig.DEBUG)
            Check("允许逐次请求开发机核对", cloud) {
                cloud = it
                if (!it) cancel()
            }
        if (BuildConfig.DEBUG) Note("此开关只控制本机规则页的线上核对。AI 咨询另需每次确认，已发出的请求无法收回。")
        grants.forEach { Note(it) }
    }
    Panel {
        Heading("阅读与提醒")
        Check("大字号", large) { resize(it) }
        Note("答复页提供离线朗读。提醒默认关闭，可在下方打开系统日历自行设置。")
        Link("设置不含案情的日历提醒") {
            runCatching {
                    app.startActivity(
                        Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                            .putExtra(CalendarContract.Events.TITLE, "查看待办")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                .onFailure { toast("请在系统日历中手动设置") }
        }
    }
    if (BuildConfig.DEBUG) Entry("体验模拟事件", "与本人事件分开标识", "核查") { go("体验模拟事件") }
    if (all.any { it.demo }) {
        p.Tick("delete", "仅清除所有模拟资料，无法恢复")
        if (p.flag("delete"))
            Act("确认清除模拟资料", false) {
                run(p) {
                    all.filter { it.demo }.forEach { repo.remove(it) }
                    p["delete"] = "false"
                }
            }
    }
    Link("开源声明  ·  明路 0.2.0") { p["lic"] = (!p.flag("lic")).toString() }
    if (p.flag("lic")) {
        Note("AndroidX · Kotlin · Gson · OkHttp · PaddleOCR / PP-OCRv5 · OpenCV · ONNX Runtime")
        Note(
            remember {
                listOf("licenses/mobile-agent-LICENSE", "licenses/lucide-LICENSE", "ONNXRuntime.txt", "Paddle-LICENSE.txt").joinToString("\n") {
                    app.assets.open(it).bufferedReader().use { reader -> reader.readText() }
                }
            }
        )
    }
}

@Composable
fun Workspace.Guide(p: Page) {
    Entry("12348 公共法律咨询", "先咨询，无需填写经济条件问卷", "咨询") { open("tel:12348") }
    Link("打开中国法律服务网 ↗") { open("https://12348.moj.gov.cn/") }
    Heading("申请法律援助")
    p.Input("subject", "需要帮助的事项")
    p.Input("city", "事项所在地区")
    p.Pick("route", listOf("非诉讼", "诉讼", "不清楚"))
    Panel {
        Txt(
            when (p["route"]) {
                "诉讼" -> "先向办案机关所在地的法律援助机构核实。"
                "不清楚" -> "向 12348 核实办理地及当前程序。"
                else -> "先核实争议处理机关所在地或事由发生地的法律援助机构。"
            }
        )
        Note("准备身份、相关情况、已有文件及经济状况证明线索。若有紧迫期限，请先联系人工渠道。")
        if (p["city"].isNotBlank())
            Txt("咨询提纲  ·  我在" + p["city"] + "遇到" + p["subject"] + "，应向哪家机构申请，需要准备什么？")
        Link("查询法援机构 ↗") { open("https://12348.moj.gov.cn/") }
    }
    Source(aid)
    Entry("全国 12315 平台", "消费投诉 · 自行核对辖区和办理要求", "消息") { open("https://www.12315.cn/") }
    Warn("以上仅打开入口，不代为提交，不代表已联系或获得批准。")
}

@Composable
fun Workspace.Channel(p: Page, r: Record) {
    Heading("选择下一步")
    p.Pick("channel", channels, r.channel)
    val choice = p.values["channel"] ?: r.channel
    Panel {
        Txt(choice, 18, accent, true)
        Note("可沿用本事件 ${r.materials.size} 份材料供本机核对。")
        Txt(
            when (choice) {
                channels[0] -> "对照合同、付款与沟通记录，向对方核实明细。"
                channels[1] -> "准备首要问题和时间线，向 12348 咨询。"
                channels[2] -> "先核实地区、受理机构和所需证明。"
                else -> "准备经营者信息、交易凭证和诉求，自行核对平台要求。"
            }
        )
        Warn("切换后重新确认是否联系，不沿用原渠道办理状态。原草稿和回复保留。")
    }
    Act("确认切换", enabled = choice != r.channel) {
        save(p, r) {
            it.copy(channel = choice, contacted = false, finished = false).note("切换到 $choice")
        }
    }
    Link("查看人工与投诉入口") { go("求助指引") }
}

@Composable
fun Workspace.DraftForm(p: Page, r: Record?) {
    val topic = r?.topic ?: p["topic"].ifEmpty { "健身卡退费" }
    val channel = r?.channel ?: channels.first()
    if (r == null) Choices(listOf("健身卡退费", "租房押金", "工资晚发", "一般事项"), topic) { p["topic"] = it }
    else {
        Note("$channel  ·  ${r.name}")
        Link("选择渠道") { go("行动渠道", r) }
    }
    val choices = r?.materials.orEmpty().filter { it.date.isNotBlank() || it.amount != null }
    if (choices.isNotEmpty()) Note("可选引用，日期或金额更正后将提醒复核。")
    choices.forEach { m -> p.Tick(m.id, "${m.tag}  ${m.date}  ${m.label}") }
    val selected = choices.filter { p.flag(it.id) }
    val base = template(topic, channel) + selected.joinToString("") { "\n${it.date} ${it.label}" }
    p.Input("draft", "可编辑消息", base, 6)
    val text = p.values["draft"] ?: base
    Note("手写后不会自动替换正文。复制到剪贴板后其他应用可能读取。")
    if (r != null)
        Act("保存草稿", enabled = text.isNotBlank()) {
            save(p, r, "文书") {
                it.copy(
                        drafts =
                            it.drafts +
                                Draft(
                                    text,
                                    selected.associate { m -> m.id to m.dependency() },
                                    channel,
                                )
                    )
                    .note("保存草稿")
            }
        }
    else
        Link("附到已有事件") {
            p["draft"] = text
            go("选择事件")
        }
    val clip = LocalClipboardManager.current
    Act("复制文字，不代表已发送", false, text.isNotBlank()) {
        clip.setText(AnnotatedString(text))
        toast("已复制，尚未标记联系")
    }
    if (r != null && !r.contacted)
        Link("我已实际联系，开始等待") { save(p, r) { it.copy(contacted = true).note("本人确认已联系 · $channel") } }
}

@Composable
fun Workspace.Prepare(p: Page, r: Record?) {
    val model = r ?: Record(goal = p["goal"], id = "temp")
    val fields = fields(model)
    Note("只导出下方预览，不附原件。未选金额时会整段排除含数字、币种等内容的字段。请检查自由文字中的身份和金额。")
    p.Tick("money", "允许包含金额及数字")
    fields.forEach { f ->
        val k = "on/" + f.id
        p.Tick(k, f.label + "  " + f.date, !f.reply)
        if (p.flag(k, !f.reply)) p.Input("edit/" + f.id, "编辑 ${f.label}", f.value)
    }
    val allowed = fields.filter { p.flag("on/" + it.id, !it.reply) }.map { it.id }.toSet()
    val preview =
        sheet(
            model,
            allowed,
            fields.associate { it.id to (p.values["edit/" + it.id] ?: it.value) },
            p.flag("money"),
        )
    val fits = remember(preview) { wrapSheet(preview).size <= 37 }
    val clip = LocalClipboardManager.current
    val launcher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/pdf")
        ) { uri ->
            if (uri != null && top === p)
                run(p) {
                    val snapshot = p["export"]
                    withContext(Dispatchers.IO) {
                        requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use {
                            it.write(pdf(snapshot))
                        }
                    }
                    toast("已写入所选文件")
                    if (r != null)
                        repo.commit(r) {
                            it.copy(
                                exports =
                                    it.exports + ("PDF  ·  " + now() + "  ·  事件版本 " + it.revision)
                            )
                        }
                }
        }
    val txt =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
            uri ->
            if (uri != null && top === p)
                run(p) {
                    withContext(Dispatchers.IO) {
                        requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use {
                            it.write(p["export"].toByteArray())
                        }
                    }
                    toast("已导出文本")
                    if (r != null)
                        repo.commit(r) {
                            it.copy(
                                exports =
                                    it.exports + ("文本  ·  " + now() + "  ·  事件版本 " + it.revision)
                            )
                        }
                }
        }
    Heading("最终预览")
    Panel { Txt(preview, 15) }
    if (!fits) Warn("超过一页，请精简后导出 PDF，或选择完整文本。")
    Act("另存一页 PDF", enabled = fits) {
        p["export"] = preview
        runCatching { launcher.launch("consultation.pdf") }.onFailure { toast("未找到文件管理器") }
    }
    Act("另存纯文本", false) {
        p["export"] = preview
        runCatching { txt.launch("consultation.txt") }.onFailure { toast("未找到文件管理器") }
    }
    Link("复制预览文字") {
        clip.setText(AnnotatedString(preview))
        toast("已复制到系统剪贴板")
    }
}
