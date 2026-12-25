package com.minglu.assistant

import android.app.Application
import com.minglu.assistant.upgrade.MingluApi
import com.minglu.assistant.upgrade.MingluSession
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
    val origin = app.getString(R.string.service_origin)
    val api = MingluApi(origin, allowLocalDebug = BuildConfig.DEBUG)
    var session by mutableStateOf<MingluSession?>(null)
        private set
    var conversation by mutableStateOf(ConversationBuffer())
    var repo = CaseRepository(app)
        private set
    var allRecords by mutableStateOf<List<Record>>(emptyList())
        private set
    private var observer: Job? = null
    private var jobs = SupervisorJob(viewModelScope.coroutineContext[Job])
    private fun observe(active: CaseRepository) {
        observer = viewModelScope.launch {
            launch(Dispatchers.IO) {
                try { active.clean() } catch (e: Exception) {
                    if (e !is CancellationException && repo === active) failure = true
                }
            }
            active.records.catch { if (repo === active) failure = true }
                .collect { if (repo === active) allRecords = it }
        }
    }

    private val identity = SessionVault(app, origin)
    var restoring by mutableStateOf(true)
        private set
    var restoreError by mutableStateOf(false)
        private set

    fun restoreIdentity() {
        restoreError = false
        viewModelScope.launch {
            val token = withContext(Dispatchers.IO) {
                runCatching { identity.read() }.getOrElse {
                    identity.replace(null)
                    null
                }
            }
            if (token != null) {
                try {
                    val profile = api.me(token)
                    val incoming = stack.filter { it.name == "收到分享" }
                    switchIdentity(MingluSession(token, profile))
                    stack.addAll(incoming)
                } catch (error: com.minglu.assistant.upgrade.MingluError) {
                    if (error.status != 401) {
                        restoreError = true
                        return@launch
                    }
                    identity.replace(null)
                    toast("登录已失效，请重新登录")
                }
            }
            restoring = false
        }
    }
    fun useGuest() {
        identity.replace(null)
        restoreError = false
        restoring = false
    }
    fun switchIdentity(next: MingluSession?) {
        if (next?.accessToken != session?.accessToken) {
            runCatching { identity.replace(next?.accessToken) }.onFailure {
                identity.replace(null)
                toast("未能安全保存登录状态，下次打开请重新登录")
            }
        }
        val prev = session
        if (prev?.profile?.id == next?.profile?.id) { session = next; return }
        val old = repo
        val newRepository = CaseRepository.scoped(app, origin, next?.profile?.id)
        val incoming = conversation.takeIf {
            prev == null && next != null && it.caseId == null && it.input.isNotBlank()
        }?.input
        val oldTasks = jobs
        oldTasks.cancel()
        jobs = SupervisorJob(viewModelScope.coroutineContext[Job])
        val oldObserver = observer
        oldObserver?.cancel()
        cancel()
        cloud = false
        grants = emptyList()
        failure = false
        allRecords = emptyList()
        conversation = ConversationBuffer().also { it.carry = incoming }
        root(0)
        repo = newRepository
        session = next
        observe(newRepository)
        viewModelScope.launch(NonCancellable + Dispatchers.IO) {
            oldTasks.join()
            oldObserver?.join()
            old.db.close()
        }
    }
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
    init {
        observe(repo)
        restoreIdentity()
        viewModelScope.launch(Dispatchers.IO) {
            File(app.cacheDir, "capture")
                .listFiles()
                ?.filter { it.name.startsWith("shot") }
                ?.forEach { it.delete() }
            app.cacheDir
                .listFiles()
                ?.filter { it.name.startsWith("inbox") && it.extension == "pdf" }
                ?.forEach { it.delete() }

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
        stack.add(Page(roots[0]))
        if (i != 0) stack.add(Page(roots[i]))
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
        root(0)
        if (conversation.caseId != id && !conversation.dirty() &&
            allRecords.none { it.id == id && !it.active }) conversation = ConversationBuffer(id)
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
        viewModelScope.launch(jobs) {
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
        jobs.cancel()
        observer?.cancel()
        CoroutineScope(Dispatchers.IO).launch {
            jobs.join()
            observer?.join()
            ocr.close()
            repo.db.close()
        }
    }
}
