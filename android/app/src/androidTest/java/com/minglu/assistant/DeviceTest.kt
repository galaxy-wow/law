package com.minglu.assistant

import android.graphics.*
import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext
private fun sample():Bitmap{
    val bitmap=Bitmap.createBitmap(980,520,Bitmap.Config.ARGB_8888)
    val c=Canvas(bitmap);c.drawColor(Color.WHITE)
    val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=50f}
    c.drawText("模拟支付凭证",70f,90f,pen)
    c.drawText("健身次卡",70f,190f,pen)
    c.drawText("金额  3,600.00 元",70f,290f,pen)
    c.drawText("2026-12-12",70f,390f,pen)
    return bitmap
}
private fun output(name:String)=File(ctx.getExternalFilesDir(null),name)
@RunWith(AndroidJUnit4::class)
class DeviceTest{
    @Test fun database()=runBlocking{
        val name="test-"+uid()
        val dir=File(ctx.cacheDir,name)
        fun open()=CaseRepository(ctx,Room.databaseBuilder(ctx,LocalDB::class.java,name).addMigrations(migration).build(),dir)
        val r=Record(name="DEMO_PRIVATE_7F2",contacted=true)
        var repo=open()
        repo.create(r);repo.create(r)
        val msg=Mat(kind="对方回复",text="付款截图已经收到了，请再补一下完整的付款记录。")
        val todo=r.preview(msg).toSet()
        val jobs=(1..10).map{async(Dispatchers.IO){
            repo.commit(r,todo.map{msg.id+"/"+it}){it.applyReply(0,msg,todo)}
        }}
        jobs.awaitAll()
        val loaded=repo.records.first().single()
        assertEquals(1,loaded.tasks.size)
        assertEquals(1L,loaded.revision)
        assertTrue(runCatching{repo.commit(r){it.add(Mat())}}.isFailure)
        assertTrue(runCatching{repo.commit(loaded){error("rollback")}}.isFailure)
        repo.db.close()
        repo=open()
        assertEquals(loaded,repo.records.first().single())
        val pic=Mat(kind="付款",file=uid())
        repo.commit(loaded,image=pic to sample().png()){it.add(pic)}
        val v=repo.records.first().single()
        assertArrayEquals(sample().png(),repo.page(v,pic))
        assertFalse(File(dir,pic.file).readBytes().contentEquals(sample().png()))
        repo.commit(v){it.drop(pic.id)}
        assertFalse(File(dir,pic.file).exists())
        val w=repo.records.first().single()
        repo.commit(w,life=true){it.copy(life="已归档")}
        val archived=repo.records.first().single()
        assertTrue(runCatching{repo.commit(archived){it.add(Mat())}}.isFailure)
        repo.commit(archived,life=true){it.copy(life="处理中")}
        repo.db.close()
        ctx.openOrCreateDatabase(name,Context.MODE_PRIVATE,null).use{db->
            db.execSQL("DROP TABLE operations")
            db.execSQL("DROP TABLE room_master_table")
            db.version=1
        }
        repo=open()
        assertEquals(r.name,repo.records.first().single().name)
        repo.db.close()
        ctx.deleteDatabase(name)
        Unit
    }
    @Test fun ocr()=runBlocking{
        val b=sample()
        output("proof.png").writeBytes(b.png())
        val engine=PaddleOcrEngine(ctx)
        val start=System.currentTimeMillis()
        val result=try{engine.read(b)}finally{engine.close()}
        output("ocr.txt").writeText("PP-OCRv5 ${android.os.Build.MODEL} ${System.currentTimeMillis()-start} ms\n"+result.joinToString("\n"))
        val amount=result.single{it.text.replace(",","").contains("3600")}
        assertTrue(amount.box.all{it.x in 0f..1f&&it.y in 0f..1f})
        assertTrue(amount.box.first().y in .32f.. .65f)
        val upright=Picture(b,b.png()).rotated().rotated().rotated().rotated()
        assertEquals(b.width,upright.bitmap.width)
        val m=Mat(kind="付款",amount=360000,text=amount.text,lines=result,mark=result.indexOf(amount),status="付款")
        val fixed=Record().add(m).replace(m.copy(amount=cents("2780.50")))
        assertEquals(278050L,totals(fixed.materials)["CNY"]!!.net)
        assertEquals(amount,fixed.material(m.id).lines[m.mark])
        assertEquals(360000L,fixed.material(m.id).history.single().amount)
    }
    @Test fun pickedDocuments(){
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT>=29)
        if(android.os.Build.VERSION.SDK_INT<29)return
        val resolver=ctx.contentResolver
        for(isPdf in listOf(true,false)){
            val info=android.content.ContentValues().apply{
                put("_display_name","minglu-test-"+uid()+if(isPdf)".pdf" else ".png")
                put("mime_type",if(isPdf)"application/pdf" else "image/png")
            }
            val uri=resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,info)!!
            try{
                val bytes=if(isPdf)pdf("虚构凭证 3600 元") else sample().png()
                resolver.openOutputStream(uri)!!.use{it.write(bytes)}
                val pic=ctx.readPicture(uri,1)
                assertTrue(pic.bitmap.width>0&&pic.bitmap.height>0)
                assertEquals(1,pic.count)
                assertEquals(pic.bitmap.height,decodePage(pic.bytes,1).bitmap.width)
                assertEquals(digest(pic.bytes),digest(ctx.readPicture(uri,1).bytes))
                if(isPdf)assertTrue(runCatching{ctx.readPicture(uri,2)}.isFailure)
            }finally{resolver.delete(uri,null,null)}
            assertTrue(runCatching{ctx.readPicture(uri,1)}.isFailure)
        }
    }
    @Test fun export(){
        val r=Record(goal="核实退费条件",demo=true,materials=listOf(Mat("M04","对方回复","DEMO_PRIVATE_7F2"),
            Mat("M02","付款","3,600 元",amount=360000,status="付款")))
        val text=sheet(r,setOf("goal","ask","M02"),emptyMap(),false)
        output("consultation.txt").writeText(text)
        output("consultation.pdf").writeBytes(pdf(text))
        assertFalse(text.has("DEMO_PRIVATE","3600","3,600"))
        assertEquals("请补记录",span("已收📄，请补记录",4,8))
        assertEquals(0,requestBody("核对","unit").getJSONArray("excerpts").length())
        assertTrue(runCatching{parseResponse("{","unit")}.isFailure)
    }
}
@RunWith(AndroidJUnit4::class)
class FlowTest{
    @get:org.junit.Rule val ui=createAndroidComposeRule<MainActivity>()
    private fun click(label:String){ui.onNodeWithText(label).performScrollTo().performClick();ui.waitForIdle()}
    private fun capture(name:String){
        ui.waitForIdle()
        Thread.sleep(450)
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let{output(name+".png").writeBytes(it.png())}
    }
    private fun menu(label: String) {
        ui.onNodeWithContentDescription("对话菜单").performClick()
        ui.onNodeWithText(label).performClick()
    }

    private fun sendQuestion(question: String) {
        ui.onNodeWithTag("composer").performClick().performTextInput(question)
        ui.runOnUiThread {
            ui.activity.currentFocus?.let { view ->
                ui.activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    .hideSoftInputFromWindow(view.windowToken, 0)
            }
        }
        ui.onNodeWithTag("send").assertIsEnabled().performClick()
    }

    private fun askLocally(question: String) {
        ui.onNodeWithContentDescription("添加材料").performClick()
        click("本机提示")
        sendQuestion(question)
        ui.onNodeWithTag("messages").performScrollToNode(hasText("查看本机依据和限制"))
        ui.onNodeWithText("本机规则 · 未调用 AI").assertExists()
        click("查看本机依据和限制")
    }

    @Test fun accountScreens() {
        menu("账号管理")
        ui.onNodeWithText("登录明路").assertExists()
        ui.onNodeWithText("登录").assertIsNotEnabled()
        click("还没有账号，去注册")
        ui.onNodeWithText("创建明路账号").assertExists()
        ui.onNodeWithText("昵称（选填）").assertExists()
        ui.onNodeWithText("注册").assertIsNotEnabled()
        click("已有账号，去登录")
        ui.onNodeWithText("登录明路").assertExists()
        ui.onNodeWithText("返回咨询").performClick()
        ui.onNodeWithTag("send").assertIsNotEnabled()
        val question = "健身卡能退吗？"
        sendQuestion(question)
        ui.onNodeWithText("登录明路").assertExists()
        ui.onNodeWithText("返回咨询").performClick()
        ui.onNodeWithTag("composer").assertTextContains(question)
    }

    @Test fun developerService(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("server")=="yes")
        menu("隐私与设置")
        click("允许逐次请求开发机核对")
        ui.onNodeWithContentDescription("返回").performClick()
        askLocally("健身房说办卡一律不退，能退吗？")
        click("预览线上核对内容")
        click("已检查内容，授权本次发送")
        click("发送一次")
        ui.waitUntil(15000){ui.onAllNodesWithText("服务资料不足",substring=true).fetchSemanticsNodes().isNotEmpty()}
    }
    @Test fun recover(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("recover")=="yes")
        menu("隐私与设置")
        click("全部事件与归档")
        ui.waitUntil(8000){ui.onAllNodesWithText("模拟 · 健身次卡退费").fetchSemanticsNodes().isNotEmpty()}
        click("模拟 · 健身次卡退费")
        ui.onNodeWithText("需要补件").assertExists()
        click("分析")
        click("确认 M02B 与 M02 为同一笔")
        ui.waitUntil(8000){ui.onAllNodesWithText("同笔凭证",substring=true).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("3600.00").assertExists()
        click("确认 M05 属于退款")
        ui.waitUntil(8000){ui.onAllNodesWithText("3100.00").fetchSemanticsNodes().isNotEmpty()}
    }
    @Test fun small(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("small")=="yes")
        ui.runOnUiThread{ui.activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)}
        capture("small")
        ui.onNodeWithContentDescription("添加材料").performClick()
        click("本机工具")
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithContentDescription("返回").performClick()
        menu("隐私与设置")
        click("全部事件与归档")
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithContentDescription("返回").performClick()
        askLocally("工资晚发了")
        ui.onNodeWithText("实际安排工作和发薪的是哪家单位？").assertExists()
        capture("small_ask")
    }
    @Test fun flow(){
        ui.runOnUiThread{ui.activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)}
        capture("home")
        askLocally("健身房说办卡一律不退，能退吗？")
        capture("ask")
        click("不知道")
        click("保存为事件")
        click("取消，不保存")
        click("结束临时咨询，不保存")
        menu("隐私与设置")
        click("体验模拟事件")
        click("确认体验模拟事件")
        ui.waitUntil(8000){ui.onAllNodesWithText("准备沟通消息  →").fetchSemanticsNodes().isNotEmpty()}
        capture("case")
        click("准备沟通消息  →")
        click("保存草稿")
        ui.waitUntil(8000){ui.onAllNodesWithText("另存修改稿").fetchSemanticsNodes().isNotEmpty()}
        click("进展")
        click("我已实际联系，标记等待回复")
        ui.waitUntil(8000){ui.onAllNodesWithText("等待回复").fetchSemanticsNodes().isNotEmpty()}
        click("导入模拟回复 M04")
        click("预览更新")
        capture("receipt")
        click("确认并更新事件")
        ui.waitUntil(8000){ui.onAllNodesWithText("需要补件").fetchSemanticsNodes().isNotEmpty()}
        click("材料")
        click("M02  付款  3600.00 CNY")
        capture("source")
        ui.onNodeWithContentDescription("返回").performClick()
        click("文书")
        click("生成咨询准备单")
        ui.onNodeWithText("复制预览文字").performScrollTo()
        Thread.sleep(1800)
        capture("sheet")
    }
}
