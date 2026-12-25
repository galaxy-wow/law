package com.minglu.assistant

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.Call

val roots = listOf("首页", "事件空间", "工具箱", "我的")

class Page(val name: String, val caseId: String = "", val mid: String = "") {
    val key = uid()
    val values = mutableStateMapOf<String, String>()

    operator fun get(k: String) = values[k].orEmpty()

    operator fun set(k: String, v: String) {
        values[k] = v
    }

    fun flag(k: String, default: Boolean = false) = values[k]?.toBoolean() ?: default

    var image by mutableStateOf<Picture?>(null)
    var lines by mutableStateOf(emptyList<Line>())
    var uri: Uri? = null
    var camera: File? = null
    var base: Record? = null
    var pending by mutableStateOf<Mat?>(null)
    var incoming = emptyList<Uri>()
    var busy by mutableStateOf(false)
    var scroll = 0
}

class MainActivity : ComponentActivity() {
    private val vm by viewModels<Workspace>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (savedInstanceState == null) receive(intent)
        setContent { Minglu(vm) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    @Suppress("DEPRECATION")
    private fun receive(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE)
            return
        runCatching {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
                val list =
                    if (intent.action == Intent.ACTION_SEND_MULTIPLE)
                        intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                    else listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                require(text.length <= 50000 && list.size <= 40)
                require(
                    list.all {
                        it.scheme == "content" &&
                            it.authority != packageName + ".camera" &&
                            checkUriPermission(
                                it,
                                android.os.Process.myPid(),
                                android.os.Process.myUid(),
                                Intent.FLAG_GRANT_READ_URI_PERMISSION,
                            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    }
                )
                require(text.isNotBlank() || list.isNotEmpty())
                vm.push(
                    Page("收到分享").apply {
                        this["text"] = text
                        incoming = list.distinct()
                    }
                )
            }
            .onFailure { vm.toast("分享过大或无读取权限，请重新选取") }
    }
}

class Workspace(val app: Application) : AndroidViewModel(app) {
    val repo = CaseRepository(app)
    val ocr = PaddleOcrEngine(app)
    private val prefs = app.getSharedPreferences("options", 0)
    var large by mutableStateOf(prefs.getBoolean("large", false))
    var cloud by mutableStateOf(false)
    var grants by mutableStateOf(listOf<String>())
    var call: Call? = null
    var callJob: Job? = null
    val stack = mutableStateListOf(Page(roots[0]))
    val top
        get() = stack.last()

    var failure by mutableStateOf(false)
    val cases =
        repo.records
            .catch { failure = true }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            File(app.cacheDir, "capture")
                .listFiles()
                ?.filter { it.name.startsWith("shot") }
                ?.forEach { it.delete() }
            app.cacheDir
                .listFiles()
                ?.filter { it.name.startsWith("inbox") && it.extension == "pdf" }
                ?.forEach { it.delete() }
            runCatching { repo.clean() }.onFailure { failure = true }
        }
    }

    fun resize(value: Boolean) {
        large = value
        prefs.edit().putBoolean("large", value).apply()
    }

    fun cancel() {
        if (call != null) grants = listOf(now() + "  已撤回，丢弃结果") + grants
        callJob?.cancel()
        call?.cancel()
        call = null
        callJob = null
    }

    fun root(i: Int) {
        cancel()
        stack.clear()
        stack.add(Page(roots[i]))
    }

    fun push(page: Page) {
        cancel()
        stack.add(page)
    }

    fun go(name: String, r: Record? = null, m: Mat? = null, init: Page.() -> Unit = {}) =
        push(
            Page(name, r?.id.orEmpty(), m?.id.orEmpty()).apply {
                base = r
                init()
            }
        )

    fun detail(id: String, tab: String = "进展") {
        root(1)
        push(Page("事件详情", id).apply { this["tab"] = tab })
    }

    fun back() {
        cancel()
        if (stack.size > 1) stack.removeAt(stack.lastIndex) else root(0)
    }

    fun toast(message: String) {
        Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
    }

    fun run(p: Page, block: suspend () -> Unit) {
        if (p.busy || top !== p) return
        p.busy = true
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toast(
                    when (e.message) {
                        "STALE_PREVIEW" -> "事件已变化，请返回重新预览"
                        "有后续变更，请人工复核",
                        "请先解除同笔关联",
                        "事件文字较多，请拆分材料",
                        "来源编号冲突，请核对原话" -> e.message!!
                        else -> "未完成，请核对内容、文件权限和本机存储"
                    }
                )
            } finally {
                p.busy = false
            }
        }
    }

    fun save(
        p: Page,
        r: Record,
        tab: String = "进展",
        tokens: List<String> = listOf(p.key),
        life: Boolean = false,
        image: Pair<Mat, ByteArray>? = null,
        update: (Record) -> Record,
    ) {
        run(p) {
            repo.commit(p.base ?: r, tokens, life, image, update)
            if (top === p) {
                detail(r.id, tab)
                toast("已保存到本机")
            }
        }
    }

    fun load(p: Page, uri: Uri, n: Int = 1) =
        run(p) {
            val img = withContext(Dispatchers.IO) { app.readPicture(uri, n) }
            if (top === p) {
                p.image = img
                p.uri = uri
                p.lines = emptyList()
                p["mark"] = ""
                p["ocr"] = ""
            }
        }

    fun scan(p: Page) =
        run(p) {
            val bmp = p.image!!.bitmap
            val start = System.currentTimeMillis()
            try {
                val lines = withContext(Dispatchers.Default) { ocr.read(bmp) }
                if (top === p && p.image?.bitmap === bmp) {
                    p.lines = lines
                    p["mark"] = ""
                    p["ocr"] = "本机识别 ${lines.size} 行 · ${System.currentTimeMillis()-start} ms，请对照原件"
                    if (p["text"].isBlank()) p["text"] = lines.joinToString("\n") { it.text }
                }
            } catch (e: Throwable) {
                p["ocr"] = "识别不可用，请手工录入或重新拍摄。"
            }
        }

    override fun onCleared() {
        cancel()
        CoroutineScope(Dispatchers.IO).launch {
            ocr.close()
            repo.db.close()
        }
    }
}
