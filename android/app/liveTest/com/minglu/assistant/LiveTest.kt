package com.minglu.assistant

import android.graphics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.runner.RunWith

/** Opt-in on a dedicated AVD with explicit remote opt-in. Uses only newly created synthetic identities. */
@RunWith(AndroidJUnit4::class)
class LiveTest {
    @get:org.junit.Rule val ui = createAndroidComposeRule<MainActivity>()
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext
    private val dir get() = File(ctx.getExternalFilesDir(null),"cloud021").apply { mkdirs() }
    private lateinit var vm: Workspace
    private val name = "健身房关店协商"
    private val a = "a"+uid().take(10)+"@example.com"
    private val b = "b"+uid().take(10)+"@example.com"
    private val pass = uid()
    private fun waitFor(limit: Long = 15000, condition: () -> Boolean) {
        ui.waitUntil(limit) { ui.runOnUiThread { condition() } }
        ui.waitForIdle()
    }
    @Before fun start() {
        ui.runOnUiThread {
            vm = ViewModelProvider(ui.activity)[Workspace::class.java]
            ui.activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        waitFor { !vm.restoring || vm.restoreError }
        check(vm.session?.profile?.email?.endsWith("@example.com") != false)
    }
    private fun shot(file: String) {
        ui.waitForIdle()
        Thread.sleep(550)
        File(dir,"$file.png").writeBytes(ins.uiAutomation.takeScreenshot().png())
    }
    private fun tap(label: String) { ui.onNodeWithText(label).performClick(); ui.waitForIdle() }
    private fun click(label: String) { ui.onNodeWithText(label).performScrollTo().performClick(); ui.waitForIdle() }
    private fun icon(label: String) { ui.onNodeWithContentDescription(label).performClick(); ui.waitForIdle() }
    private fun menu(label: String) { icon("对话菜单"); tap(label) }
    private fun input(n: Int, value: String) {
        ui.onAllNodes(hasSetTextAction())[n].performScrollTo().performTextReplacement(value)
        ui.waitForIdle()
    }
    private fun guest() {
        if(vm.session != null) { menu("账号管理"); click("退出登录"); waitFor { vm.session == null } }
    }
    private fun login(email: String, register: Boolean = false) {
        menu("账号管理")
        if(register) {
            if(email==a) shot("02-login")
            click("还没有账号，去注册")
            if(email==a) shot("03-register")
            input(0,email); input(1,"模拟用户"); input(2,pass)
            click("注册")
            ui.waitUntil(12000) { ui.onAllNodesWithText("注册成功",true).fetchSemanticsNodes().isNotEmpty() }
        }
        input(0,email); input(1,pass)
        click("登录")
        waitFor { vm.session?.profile?.email == email }
    }
    private fun approve(q: String) {
        check(InstrumentationRegistry.getArguments().getString("allowRemote")=="yes")
        if(q.isNotEmpty()) ui.onNodeWithTag("composer").performTextReplacement(q)
        // Let the IME finish moving the composer before dispatching the touch.
        ui.waitForIdle()
        Thread.sleep(650)
        ui.onNodeWithTag("send").assertIsEnabled().assertIsDisplayed().performClick()
        ui.waitForIdle()
        shot(if (vm.conversation.selected.isEmpty()) "preview" else "selected")
        try {
            ui.waitUntil(30000) { ui.onAllNodes(hasText("仅发送这一次") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: Throwable) { shot("connection-error"); throw e }
        ui.onNodeWithText("经明路后端发送给 DeepSeek").assertExists()
        tap("仅发送这一次")
    }
    private fun send(q: String, n: Int) {
        val prev=vm.conversation.turns.size
        val start=System.currentTimeMillis()
        approve(q)
        try {
            if (n==1) {
                Thread.sleep(1300)
                shot("streaming")
            }
            waitFor(100000) { vm.conversation.turns.size > prev }
        } catch(error: Throwable) { shot("failed"); throw error }
        val turn=vm.conversation.turns.last()
        val time=System.currentTimeMillis()-start
        File(dir,"answers.txt").appendText("$n · ${turn.model} · $time ms\n问  ${turn.question}\n答  ${turn.answer}\n\n")
        check(turn.model in setOf("deepseek-flash","deepseek-v4-pro") && turn.answer.length>15)
        if(n==3) check(listOf("3000","17","书面").all { it in turn.answer.replace(",","") })
        if(n==4) check(listOf("已知","待核","下一步").all { it in turn.answer } && "未核实内容" !in turn.answer)
        shot("chat-$n")
    }
    private fun open(title: String = name) {
        icon("我的事件")
        ui.waitUntil(8000) { ui.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        if(title==name) shot("06-drawer")
        tap(title)
        waitFor { vm.conversation.caseId == vm.allRecords.single { it.name==title }.id }
    }

    @Test fun cloudSession() {
        guest()
        File(dir,"answers.txt").writeText("")
        check(!vm.conversation.dirty())
        shot("01-home")
        login(a,true)
        menu("账号管理"); input(0,"明路云端测试"); click("保存昵称")
        waitFor { vm.session?.profile?.displayName=="明路云端测试" }
        menu("账号管理"); shot("04-profile"); tap("返回咨询")
        send("我在健身房办了一张3000元的次卡，目前还剩17次，现在健身房突然宣布下个月关门，负责人说不能退款，我应该怎么办？",1)
        send("那我需要准备哪些证据？",2)
        icon("添加材料"); click("起草沟通消息")
        send("请帮我写一段可以直接发给健身房负责人的微信消息，写明之前提到的付款金额和剩余次数，要求对方提供书面解决方案。",3)
        tap("保存"); input(0,name); click("确认建档")
        waitFor { vm.allRecords.any { it.name==name && it.turns.size==3 } && vm.top.name=="首页" }
        val id=vm.conversation.caseId!!
        menu("打开事件"); click("材料"); click("＋  添加材料"); click("聊天原话")
        input(0,"商家回复：付款截图已经收到，但是还需要提供完整的订单记录，剩余次数需要门店经理核实。")
        click("确认保存材料")
        waitFor { vm.top.name=="事件详情" && vm.allRecords.single { it.id==id }.materials.isNotEmpty() }
        shot("05-material"); click("继续咨询")
        icon("添加材料"); click("选择 · 聊天原话"); click("带回咨询")
        send("请提取对方已经确认的内容、尚未核实的内容、需要补充的材料和下一步行动建议。",4)
        val facts=vm.conversation.turns.single()
        check(listOf("需补","订单","截图","次数").all { it in facts.answer } && facts.sources.size==1)
        tap("保存"); click("确认保存所选对话")
        waitFor { vm.allRecords.single { it.id==id }.turns.size==4 && vm.top.name=="首页" }
        guest()
        login(b,true)
        check(runBlocking { vm.repo.records.first() }.isEmpty())
        check(vm.allRecords.none { it.id==id } && !vm.conversation.dirty())
        icon("我的事件"); ui.onNodeWithText(name).assertDoesNotExist(); shot("account-b"); icon("关闭侧栏")
        menu("账号管理"); click("注销账号")
        ui.onNodeWithText("再次输入当前密码").performScrollTo().performTextReplacement(pass)
        click("确认永久注销"); waitFor { vm.session==null }
        login(a)
        waitFor { vm.allRecords.any { it.id==id } }
        check(vm.session!!.profile.displayName=="明路云端测试")
        open()
        check(vm.allRecords.single { it.id==id }.turns.last()==facts)
    }

    @Test fun cloudRestore() {
        check(vm.session?.profile?.displayName=="明路云端测试")
        waitFor { vm.allRecords.any { it.name==name } }
        open()
        val r=vm.allRecords.single { it.name==name }
        check(r.active && r.turns.size==4 && r.turns[2].answer.contains("17"))
        check(r.turns.last().sources.containsKey(r.materials.single().id))
        val ref=hasText("查看关联材料",true)
        ui.onNodeWithTag("messages").performScrollToNode(ref)
        ui.onNode(ref).performClick()
        waitFor { vm.top.name=="原文定位" && vm.top.mid==r.materials.single().id }
        shot("07-source"); icon("返回")
        menu("打开事件"); shot("08-case"); click("分析"); shot("09-review")
        click("继续咨询")
        icon("添加材料"); click("管理上下文"); click("最近 5 轮"); click("返回咨询")
        check(vm.conversation.historySize==5)
        send("结合之前的健身房纠纷和商家的补件要求，帮我整理一份咨询前的准备清单。只列需要带的材料和待问问题。",5)
        check(vm.conversation.turns.single().answer.contains("订单"))
        tap("保存"); click("确认保存所选对话")
        waitFor { vm.allRecords.single { it.name==name }.turns.size==5 && vm.top.name=="首页" }
    }

    @Test fun verifySaved() {
        check(vm.session?.profile?.displayName=="明路云端测试")
        waitFor { vm.allRecords.any { it.name==name } }
        open()
        val r=vm.allRecords.single { it.name==name }
        check(r.active && r.turns.size==5 && r.turns.last().answer.contains("订单"))
        check(r.turns[3].sources.containsKey(r.materials.single().id))
        shot("reopened")
    }

    @Test fun checkService() {
        check(vm.session!=null)
        shot("before-send")
        approve("我想了解租房押金问题，可以先准备什么材料？")
        icon("停止回复")
        Thread.sleep(1000)
        check(vm.conversation.turns.isEmpty() && vm.conversation.input.contains("押金"))
        shot("cancelled")
    }
    @Test fun journey() {
        guest()
        File(dir,"answers.txt").writeText("")
        ui.onNodeWithTag("send").assertIsNotEnabled()
        shot("01-home")
        val shared = Record(name="访客副本"+uid().take(4)).add(Mat(kind="聊天原话",text="模拟访客的收件记录"))
        runBlocking { vm.repo.create(shared) }
        login(a,true)
        menu("账号管理"); input(0,"小明测试"); click("保存昵称")
        waitFor { vm.session?.profile?.displayName=="小明测试" }
        menu("账号管理"); shot("04-profile"); tap("返回咨询")
        guest()
        login(a)
        check(vm.session!!.profile.displayName=="小明测试")
        menu("隐私与设置"); shot("05-settings")
        click("从访客空间复制事件"); click("我确认要在此设备查看本机访客事件")
        ui.waitUntil(8000) { ui.onAllNodesWithText(shared.name).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("选择这件事") and hasAnyAncestor(hasTestTag("guest-" + shared.id))).performScrollTo().performClick()
        click("确认复制"); waitFor { vm.allRecords.any { it.id==shared.id } }
        icon("返回"); icon("返回")
        shot("before-send")
        approve("我想了解租房押金问题，可以先准备什么材料？")
        icon("停止回复")
        check(vm.conversation.turns.isEmpty() && vm.conversation.input.contains("押金"))
        shot("cancelled")
        send("我在健身房办了一张3000元的次卡，现在还剩17次，健身房突然要关门了，负责人说不能退款，我应该怎么办？",1)
        send("那我现在应该先收集哪些证据？",2)
        icon("添加材料"); click("起草沟通消息")
        send("帮我写一段发给健身房负责人的微信消息，写明我之前说的办卡金额和剩余次数，要求对方给出书面解决方案。",3)
        tap("保存"); input(0,name); click("确认建档")
        waitFor { vm.allRecords.any { it.name==name && it.turns.size==3 } && vm.top.name=="首页" }
        val id=vm.conversation.caseId!!
        ui.onNodeWithTag("messages").performScrollToNode(hasText("编辑或复制草稿"))
        tap("编辑或复制草稿"); click("保存草稿")
        waitFor { vm.top.name=="事件详情" }
        click("材料"); click("＋  添加材料"); click("聊天原话")
        input(0,"负责人：门店即将停业，不能退款。"); click("确认保存材料")
        waitFor { vm.top.name=="事件详情" }
        click("继续咨询")
        guest()
        waitFor { vm.allRecords.any { it.id==shared.id } }
        check(vm.allRecords.none { it.id==id })
        login(b,true)
        val records = runBlocking { vm.repo.records.first() }
        check(records.isEmpty() && vm.allRecords.isEmpty() && !vm.conversation.dirty() && vm.conversation.caseId==null)
        icon("我的事件"); ui.onNodeWithText(name).assertDoesNotExist(); shot("account-b"); icon("关闭侧栏")
        menu("账号管理"); click("注销账号"); ui.onNodeWithText("再次输入当前密码").performScrollTo().performTextReplacement(pass); click("确认永久注销")
        waitFor { vm.session==null }
        login(a)
        waitFor { vm.allRecords.any { it.id==id } }
        val r=vm.allRecords.single { it.id==id }
        check(r.turns.size==3 && r.drafts.single().text==r.turns.last().answer && r.materials.single().text.contains("停业"))
        open(shared.name)
        open()
        check(vm.conversation.history(r).size==3)
    }

    @Test fun recover() {
        check(vm.session?.profile?.displayName=="小明测试")
        waitFor { vm.allRecords.any { it.name==name } }
        open()
        fun record()=vm.allRecords.single { it.name==name }
        check(record().turns.size==3 && vm.conversation.history(record()).last().answer.contains("17"))
        menu("打开事件")
        shot("07-case"); click("材料")
        if(record().materials.none { it.kind=="付款" }) {
            click("＋  添加材料"); click("付款")
            val image=Bitmap.createBitmap(1050,510,Bitmap.Config.ARGB_8888)
            val canvas=Canvas(image)
            canvas.drawColor(Color.WHITE)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.BLACK; textSize=54f }
            listOf("模拟支付凭证","健身次卡","金额 3000.00 元","交易编号 TEST-ONLY").forEachIndexed { i,t ->
                canvas.drawText(t,64f,92f+i*110f,paint)
            }
            val resolver=ctx.contentResolver
            val uri=resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                android.content.ContentValues().apply {
                    put("_display_name","minglu-test-"+uid()+".png")
                    put("mime_type","image/png")
                })!!
            try {
                resolver.openOutputStream(uri)!!.use { it.write(image.png()) }
                ui.runOnIdle { vm.load(vm.top,uri) }
                waitFor { vm.top.image!=null && !vm.top.busy }
                click("本机文字识别")
                waitFor(40000) { !vm.top.busy && vm.top.lines.isNotEmpty() }
                check(vm.top.lines.any { it.text.replace(",","").contains("3000") })
                shot("08-ocr")
                ui.onNodeWithText("原句 / 手工复核").performScrollTo().performTextReplacement("模拟支付凭证 健身次卡 3000.00 元 交易编号 TEST-ONLY")
                ui.onNodeWithText("金额，最多两位小数").performScrollTo().performTextReplacement("3000")
                click("确认保存材料")
                waitFor { vm.top.name=="事件详情" && record().materials.size==2 }
            } finally { resolver.delete(uri,null,null) }
        }
        shot("09-material")
        click("继续咨询")
        icon("添加材料"); click("选择 · 付款  3000.00 CNY")
        input(0,"多".repeat(1801))
        ui.onNodeWithText("带回咨询").assertIsNotEnabled()
        input(0,"模拟支付凭证 健身次卡 3000.00 元")
        click("带回咨询")
        icon("添加材料"); click("选择 · 聊天原话"); click("带回咨询")
        check(vm.conversation.selected.size==2 && vm.conversation.selected.none { "TEST-ONLY" in it.text })
        val before=record()
        send("",4)
        check(record()==before && vm.conversation.turns.single().sources.size==2)
        tap("保存"); click("确认保存所选对话")
        waitFor { record().turns.size==4 && vm.top.name=="首页" }
        val ref=hasText("查看关联材料",true) and hasText("付款",true)
        ui.onNodeWithTag("messages").performScrollToNode(ref)
        ui.onNode(ref).performClick()
        waitFor { vm.top.name=="原文定位" }
        check(vm.top.mid==record().materials.single { it.kind=="付款" }.id)
        shot("10-original")
        icon("返回"); menu("打开事件"); click("分析"); shot("11-analysis")
        click("管理"); input(1,"协商退回剩余次数对应费用"); click("保存修改")
        waitFor { vm.top.name=="事件详情" && record().goal.startsWith("协商") }
        click("管理"); click("归档事件")
        waitFor { vm.top.name=="事件详情" && record().life=="已归档" }
        click("管理"); click("恢复处理")
        waitFor { vm.top.name=="事件详情" && record().active }
        click("继续咨询")
        check(vm.conversation.history(record()).last().task=="facts")
        send("帮我整理一份向律师咨询前要准备的清单。",5)
    }

    @Test fun expired() {
        val token=checkNotNull(vm.session).accessToken
        runBlocking { vm.api.logout(token) }
        approve("退款协商应该先做什么？")
        waitFor { vm.session==null }
        check(!vm.conversation.dirty() && vm.allRecords.none { it.name==name })
        shot("expired")
    }
    @Test fun unavailable() {
        approve("遇到押金纠纷如何收集证据？")
        ui.waitUntil(10000) { ui.onAllNodesWithText("模型不可用",true).fetchSemanticsNodes().isNotEmpty() }
        check(vm.conversation.turns.isEmpty() && vm.conversation.input.contains("押金"))
        shot("model-unavailable")
    }

    @Test fun pinSearch() {
        waitFor { vm.allRecords.any { it.name==name } }
        icon("我的事件")
        ui.onNodeWithText("搜索已保存的事件").performTextInput("健身")
        ui.onNodeWithText(name).performTouchInput { longClick() }
        tap("置顶事件")
        waitFor { vm.allRecords.single { it.name==name }.pinned }
        shot("pinned")
    }
    @Test fun noConnection() {
        check(vm.restoreError)
        shot("offline")
    }
    @Test fun night() {
        shot("night-home")
        menu("隐私与设置")
        shot("night-settings")
    }
}
