package com.minglu.assistant

import android.content.Intent
import android.net.Uri
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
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
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.JSONObject

fun Workspace.open(url: String) {
    try {
        app.startActivity(
            Intent(
                    if (url.startsWith("tel:")) Intent.ACTION_DIAL else Intent.ACTION_VIEW,
                    Uri.parse(url),
                )
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) {
        toast("未找到可用应用，请手动打开")
    }
}

@Composable
fun Workspace.Home(p: Page, all: List<Record>) {
    val stackTools = LocalDensity.current.fontScale > 1.15f
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(
        full,
        horizontalArrangement = gap,
        verticalArrangement = gap,
        maxItemsInEachRow = if (stackTools) 1 else 2,
    ) {
        listOf("帮我看合同" to "找出要问清的约定", "整理一件事" to "按时间核对材料").forEachIndexed { i, item ->
            Panel(
                if (i == 0) soft else warm,
                Modifier.weight(1f).clip(shape).clickable {
                    if (i == 0) go("整理材料") { this["kind"] = "协议" } else go("确认建档")
                },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Glyph(if (i == 0) "原文" else "事件空间", ink, 19)
                    Txt(item.first, 16, ink, true)
                }
                Txt(item.second, 13, quiet)
            }
        }
    }
    all.firstOrNull { it.active }
        ?.let { r ->
            Heading("继续处理")
            Entry((if (r.demo) "模拟 · " else "") + r.name, r.stage + "  ·  " + r.channel, "事件空间") {
                detail(r.id)
            }
        }
    Heading("常见问题")
    listOf("工资晚发了，该先留什么？" to "工资", "退租时押金被扣了怎么办？" to "首页").forEach { (s, i) ->
        Entry(s, icon = i) { go("问明路") { this["q"] = s } }
    }
    Entry("找人咨询与申请法援", "了解渠道和需要准备的材料", "咨询") { go("求助指引") }
    Row(full, Arrangement.SpaceBetween) {
        Link("体验模拟事件") { go("体验模拟事件") }
        Voice(p)
    }
    if (p["q"].length > 500) Entry("改为整理长材料", "完整保留输入内容") { go("整理材料") { this["text"] = p["q"] } }
}

@Composable
fun Workspace.Voice(p: Page) {
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            it.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { s
                ->
                p["q"] = s
                toast("已填入首页，请核对后再提问")
            }
        }
    Link("语音输入") { p["voice"] = "true" }
    if (p.flag("voice"))
        AlertDialog(
            onDismissRequest = { p["voice"] = "false" },
            title = { Text("使用系统语音服务？") },
            text = { Text("系统服务可能会联网处理语音，请勿说出个人或第三人信息。转写后由你确认。") },
            confirmButton = {
                Link("继续") {
                    p["voice"] = "false"
                    runCatching {
                            launcher.launch(
                                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                    .putExtra(
                                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                                    )
                                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                            )
                        }
                        .onFailure { toast("未安装语音服务，请打字") }
                }
            },
            dismissButton = { Link("取消") { p["voice"] = "false" } },
        )
}

@Composable
fun Workspace.Source(rule: Rule) {
    Panel(soft) {
        Txt("依据与例外  ·  ${rule.label}", 15, accent, true)
        Note("${rule.article}  ·  中国大陆\n${rule.since} 施行版本 · 2026-12-25 核对")
        Txt(rule.explanation, 15)
        Warn("本机规则摘要，个案适用与时效待专业复核。")
        Link("打开官方原文 ↗") { open(rule.url) }
    }
}

@Composable
fun Workspace.ReadAloud(s: String) {
    var reader by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            reader?.stop()
            reader?.shutdown()
        }
    }
    Link(if (reader == null) "本机朗读" else "停止朗读") {
        if (reader != null) {
            reader?.shutdown()
            reader = null
        } else
            reader =
                TextToSpeech(app) { status ->
                    val t = reader
                    val voice =
                        t?.voices?.find {
                            it.locale.language == "zh" && !it.isNetworkConnectionRequired
                        }
                    if (status == TextToSpeech.SUCCESS && voice != null) {
                        t.voice = voice
                        t.speak(s, TextToSpeech.QUEUE_FLUSH, null, "advice")
                    } else {
                        toast("无离线中文语音")
                        t?.shutdown()
                        reader = null
                    }
                }
    }
}

@Composable
fun Workspace.Answer(p: Page) {
    val q = p["q"]
    val a = advise(q)
    val activity = LocalActivity.current
    if (a.urgent) {
        Panel(warm) {
            Heading(a.topic)
            Txt(a.brief, 18, ink, true)
            Note(a.why)
            if (a.topic == "安全求助") Act("打开 110 拨号界面") { open("tel:110") }
            else Act("找人咨询") { go("求助指引") }
            Act("快速退出", false) {
                root(0)
                activity?.finishAndRemoveTask()
            }
        }
        return
    }
    Row(full, Arrangement.End) { Panel(soft, Modifier.fillMaxWidth(.91f)) { Txt(q, 17) } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
        Glyph("核查")
        Txt("先说结论  ·  本机规则", 16, accent, true)
    }
    Txt(a.brief, 18)
    val show = p.flag("why")
    Link("为什么  ·  " + (a.rule?.label ?: "资料未覆盖") + if (show) "  −" else "  ＋") {
        p["why"] = (!show).toString()
    }
    if (show) {
        a.rule?.let { Source(it) } ?: Warn(a.why)
    }
    val index = a.questions.indexOfFirst { it !in p.values }
    a.questions
        .filter { it in p.values }
        .forEach { s ->
            Entry(s, p[s] + "  ·  点此更正", "消息") {
                p["answer"] = p[s]
                p.values.remove(s)
            }
        }
    if (a.questions.any { p[it] == "不知道" }) Warn("未知项先保留，可从账单、完整对话或合同中找线索。")
    Panel {
        Txt("还有什么要核实", 15, accent, true)
        if (index >= 0) {
            val ask = a.questions[index]
            Txt(ask, 18, ink, true)
            p.Input("answer", "补充情况")
            Row(full, gap) {
                Act("不知道", false, mod = Modifier.weight(1f)) {
                    p[ask] = "不知道"
                    p["answer"] = ""
                }
                Act("继续", enabled = p["answer"].isNotBlank(), mod = Modifier.weight(1f)) {
                    p[ask] = p["answer"]
                    p["answer"] = ""
                }
            }
        } else Note("已记录已知情况，具体处理仍需核对原件。")
        if (a.rule == prepay) {
            val same = a.questions.find { it.contains("相同") }?.let { p[it] }.orEmpty()
            val scope = a.questions.find { it.contains("同一商家") }?.let { p[it] }.orEmpty()
            when {
                scope.has("不", "否", "多家", "通用") && scope != "不知道" -> Warn("先核对发卡方与使用范围，多用途卡应另行咨询。")
                same.has("没有", "没用", "从未", "不是", "不同") || same == "否" ->
                    Note("先保留服务内容的对比，再核实付款和明确请求的时间，不能只凭这项回答确认退款。")
                same.has("是", "有", "过", "相同") -> Warn("若确为相同服务，七日规则可能存在例外。可另核对合同约定与是否停服。")
            }
        }
    }
    Txt("现在能做什么", 16, accent, true)
    Txt(a.next)
    Act("保存为事件") {
        go("确认建档") {
            this["topic"] = a.topic
            this["name"] = a.topic
            this["goal"] = a.next
            this["text"] =
                (listOf(q) + a.questions.filter { it in p.values }.map { it + "  " + p[it] })
                    .joinToString("\n")
        }
    }
    Row(full, Arrangement.SpaceBetween) {
        Link("换个说法") {
            root(0)
            top["q"] = q
        }
        Link("举例") { p["example"] = "true" }
        ReadAloud(a.brief + a.next)
    }
    if (p.flag("example"))
        Panel {
            Txt(template(a.topic, channels[0]))
            Note("可改写的询问示例，尚未发送。")
        }
    p.Input("check", "我这样理解对吗")
    if (p["check"].isNotBlank())
        Warn(if (p["check"].has("一定", "肯定", "保证", "全退")) "还不能下定论。" + a.why else "请对照条件复核。" + a.why)
    if (cloud && BuildConfig.DEBUG) Act("预览线上核对内容", false) { go("线上核对") { this["q"] = q } }
    Link("结束临时咨询，不保存") { root(0) }
}

@Composable
fun Workspace.Create(p: Page) {
    Heading("先确认要保存的内容")
    if (p.flag("attach")) Note("建档后继续核对刚才的内容，附件和草稿还需另行确认保存。")
    p.Input("name", "事件名称")
    p.Input("goal", "希望解决什么", lines = 2)
    p.Input("region", "所在地区（可留空）")
    p.Input("text", "本人自述 / 原话", lines = 3)
    if (p["text"].isNotBlank()) p.Tick("include", "保存这段自述，标记为待核实", true)
    Note("仅在本机保存已选内容。规则答复不会作为事实写入。")
    Act("确认建档", enabled = p["name"].isNotBlank() && !p.busy) {
        run(p) {
            val r =
                Record(
                    id = p.key,
                    name = p["name"].trim(),
                    goal = p["goal"],
                    topic = p["topic"].ifBlank { advise(p["name"] + p["goal"]).topic },
                    region = p["region"],
                )
            val text = p["text"].trim()
            require(text.length <= 50000)
            repo.create(
                if (text.isBlank() || !p.flag("include", true)) r
                else r.add(Mat(kind = "本人自述", text = text))
            )
            if (top === p) {
                val fromTool = if (p.flag("attach")) stack.getOrNull(stack.size - 3) else null
                detail(r.id)
                if (fromTool != null)
                    go(fromTool.name, r) {
                        values.putAll(fromTool.values)
                        image = fromTool.image
                        lines = fromTool.lines
                    }
            }
        }
    }
    Link("取消，不保存") { back() }
}

@Composable
fun Workspace.Demo(p: Page, all: List<Record>) {
    val data = remember {
        JSONObject(app.assets.open("demo_case.json").bufferedReader().use { it.readText() })
    }
    val items = data.getJSONArray("inputs")
    val list = (0 until items.length()).map { items.getJSONObject(it) }
    Heading("健身次卡退费")
    Warn("仅含虚构材料。确认后在事件空间单独标为模拟。")
    list
        .filter { it.getString("id") != "M04" }
        .forEach { Note(it.getString("id") + "  " + it.getString("text")) }
    Act("确认体验模拟事件") {
        run(p) {
            for (n in 0..1) {
                val c = data.getJSONArray("cases").getJSONObject(n)
                val r =
                    Record(
                        id = c.getString("case_id"),
                        name = c.getString("title"),
                        topic = "健身卡退费",
                        goal = c.optString("goal"),
                        demo = true,
                    )
                val mats =
                    list
                        .filter { it.getString("case_id") == r.id && it.getString("id") != "M04" }
                        .map { j ->
                            val id = j.getString("id")
                            val type =
                                when (id) {
                                    "M01" -> "协议"
                                    "M03" -> "聊天原话"
                                    "U01" -> "本人回忆"
                                    "M05" -> "入账"
                                    else -> "付款"
                                }
                            Mat(
                                id,
                                type,
                                j.getString("text"),
                                j.getString("date"),
                                if (j.has("amount_minor")) j.getLong("amount_minor") else null,
                                status =
                                    when (id) {
                                        "M02",
                                        "B01" -> "付款"
                                        "M02B" -> "待核付款"
                                        "M05" -> "待核入账"
                                        else -> ""
                                    },
                                page = j.optInt("page", 1),
                                source = j.optString("ref", j.optString("source_message_id")),
                            )
                        }
                repo.create(r.copy(materials = mats))
            }
            detail("DEMO-A")
        }
    }
    Note("同一模拟事件不会重复创建。M02B 等你确认同笔，M05 等你核对用途。进入进展可导入模拟回复。")
}

@Composable
fun Workspace.ListCases(p: Page, all: List<Record>) {
    p.Input("filter", "搜索本机事件和材料")
    val states = listOf("全部", "待确认", "处理中", "已暂停", "已归档")
    p.Pick("state", states)
    Act("＋  新建事件") { go("确认建档") }
    val rows =
        all.filter { r ->
            val state = p["state"]
            (state.isBlank() ||
                state == "全部" ||
                r.life == state ||
                state == "待确认" && r.active && r.stage in listOf("分析核对", "确认目标", "待核实", "需要补件")) &&
                (r.name + r.goal + r.materials.joinToString { it.text }).contains(p["filter"], true)
        }
    if (rows.isEmpty())
        Panel {
            Heading("这里还没有匹配的事件")
            Note("咨询默认不保存。确认建档后，材料和进展会留在本机。")
            Link("体验模拟事件") { go("体验模拟事件") }
        }
    rows.forEach { r ->
        Entry(
            (if (r.demo) "模拟 · " else "") + r.name,
            r.stage + "  ·  " + (r.log.firstOrNull()?.substringAfter("  ") ?: r.channel),
            "事件空间",
        ) {
            detail(r.id)
        }
    }
}
