package com.minglu.assistant.upgrade

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.util.concurrent.TimeUnit
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// Ordinary classes avoid printing secrets and case material in generated data-class toString().
class MingluProfile(val id: String, val email: String, val displayName: String)
class MingluSession(val accessToken: String, val profile: MingluProfile)
class MingluMessage(val role: String, val content: String)
class MingluExcerpt(val id: String, val text: String)
class MingluReply(
    val requestId: String,
    val answer: String,
    val model: String,
    val provider: String,
    val mode: String,
    val legalBasis: String,
    val citations: JSONArray,
    val usage: JSONObject?
)
class MingluError(val status: Int, message: String) : IOException(message)

/** No cookie, password or token store. Supply a trusted service origin from the host build. */
class MingluApi(baseUrl: String, allowLocalDebug: Boolean = false) {
    private val origin = if (baseUrl.isEmpty()) null else URI(baseUrl.trimEnd('/')).also {
        require(!it.host.isNullOrBlank() && it.rawUserInfo == null && it.rawQuery == null &&
            it.rawFragment == null && it.rawPath.isNullOrEmpty() && (it.port == -1 || it.port in 1..65535))
        require(it.scheme == "https" ||
            (allowLocalDebug && it.scheme == "http" && it.host == "127.0.0.1"))
    }

    suspend fun destination(): String {
        val info = request("GET", "/health")
        if (info.optString("vendor") != "DeepSeek" || info.optString("provider") != "remote")
            throw MingluError(503, "请先更新电脑上的明路服务，确认接收方为 DeepSeek。")
        if (!info.optBoolean("configured")) throw cloudError(info.optString("ai_issue"))
        return "DeepSeek 官方云端 · " + info.field("model")
    }

    private fun cloudError(code: String) = MingluError(502, when (code) {
        "MODEL_NOT_CONFIGURED", "AI_DISABLED" -> "DeepSeek 尚未配置，请在电脑端配置后重启明路服务。账号与本机工具仍可用。"
        "MODEL_CONFIG_INVALID" -> "请检查电脑端 DeepSeek 官方地址和模型名称。"
        "DEEPSEEK_AUTH" -> "DeepSeek 密钥无效或已失效，请在电脑端更新密钥。"
        "DEEPSEEK_BALANCE" -> "DeepSeek 账户余额不足，请检查服务账户。"
        "DEEPSEEK_PARAMETERS" -> "DeepSeek 未接受本次参数，请缩短内容或检查模型配置。"
        "MINGLU_RATE_LIMIT", "DEEPSEEK_RATE_LIMIT" -> "请求太频繁，请稍后再试。"
        "TEST_BUDGET_EXHAUSTED" -> "本次联调额度已用完。"
        "DUPLICATE_REQUEST" -> "同一请求已经提交，请勿重复发送。"
        "DEEPSEEK_NETWORK", "DEEPSEEK_INTERRUPTED" -> "DeepSeek 连接中断，未保存不完整回复。请检查网络后重试。"
        "DEEPSEEK_UNAVAILABLE" -> "DeepSeek 服务暂时不可用，请稍后再试。"
        "MATERIAL_REVIEW_REQUIRED" -> "材料分类不完整，请核对选段后重试。"
        "UNVERIFIED_CONTENT" -> "回复含未核实的依据或数字，已拦截。请核对后重试。"
        "MODEL_TIMEOUT" -> "DeepSeek 响应超时，请稍后重试。"
        else -> "模型不可用或回复格式异常，请稍后重试。"
    })

    suspend fun register(email: String, password: String, displayName: String = ""): MingluProfile {
        if (password.isBlank() || password.codePointCount(0, password.length) !in 10..128)
            throw MingluError(422, "密码需为 10 至 128 个字符，且不能全为空格。")
        val body = JSONObject().put("email", email.trim()).put("password", password)
        if (displayName.isNotBlank()) body.put("display_name", displayName.trim())
        return request("POST", "/auth/register", body = body.toString()).profile()
    }

    suspend fun login(email: String, password: String): MingluSession {
        fun encode(text: String) = URLEncoder.encode(text, "UTF-8")
        val body = "username=" + encode(email.trim()) + "&password=" + encode(password)
        val token = request("POST", "/auth/login", body = body, form = true).field("access_token")
        return MingluSession(token, me(token))
    }

    suspend fun me(accessToken: String) = request("GET", "/users/me", accessToken).profile()

    suspend fun rename(accessToken: String, displayName: String) =
        request("POST", "/users/me/name", accessToken,
            JSONObject().put("display_name", displayName.trim()).toString()).profile()

    suspend fun logout(accessToken: String) {
        request("POST", "/auth/logout", accessToken, expectEmpty = true)
    }

    suspend fun deleteAccount(accessToken: String, password: String) {
        request("DELETE", "/users/me", accessToken,
            JSONObject().put("password", password).toString(), expectEmpty = true)
    }

    /** Invoke once per confirmed preview. Only send the messages and excerpts shown to the user. */
    suspend fun chat(
        accessToken: String,
        requestId: String,
        approved: Boolean,
        task: String,
        messages: List<MingluMessage>,
        excerpts: List<MingluExcerpt> = emptyList(),
        onPartial: (String) -> Unit = {}
    ): MingluReply {
        if (!approved) throw MingluError(403, "请先确认这次要发送的内容。")
        if (runCatching { UUID.fromString(requestId).toString() }.getOrNull() != requestId ||
            task !in setOf("consult", "draft", "facts") || messages.lastOrNull()?.role != "user" ||
            messages.any { it.role !in setOf("user", "assistant") || it.content.isBlank() } ||
            excerpts.any { it.id.isBlank() || it.text.isBlank() }) {
            throw MingluError(422, "请核对请求编号、任务、消息和材料。")
        }
        val turns = JSONArray()
        for (m in messages) turns.put(JSONObject().put("role", m.role).put("content", m.content))
        val snippets = JSONArray()
        for (e in excerpts) snippets.put(JSONObject().put("id", e.id).put("text", e.text))
        val body = JSONObject().put("request_id", requestId).put("approved", true)
            .put("task", task).put("messages", turns).put("excerpts", snippets)
        val data = stream(accessToken, requestId, body.toString(), onPartial)
        if (data.field("legal_basis") != "NO_VERIFIED_SOURCE" || data.optJSONArray("citations")?.length() != 0)
            invalidResponse()
        if (data.field("request_id") != requestId || data.field("mode") != "ai" || data.field("provider") != "remote") invalidResponse()
        return MingluReply(
            requestId, data.field("answer"), data.field("model"), data.field("provider"),
            "ai", data.field("legal_basis"), data.optJSONArray("citations") ?: invalidResponse(),
            data.optJSONObject("usage")
        )
    }

    private val client by lazy {
        OkHttpClient.Builder().retryOnConnectionFailure(false).followRedirects(false)
            .apply {
                if (origin?.host == "127.0.0.1") {
                    proxy(java.net.Proxy.NO_PROXY)
                    connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
                }
            }
            .callTimeout(95, TimeUnit.SECONDS).readTimeout(92, TimeUnit.SECONDS).build()
    }

    private suspend fun stream(token: String, id: String, json: String, partial: (String) -> Unit): JSONObject =
        suspendCancellableCoroutine { cont ->
            val url = origin?.resolve("/v1/chat") ?: throw MingluError(503, "未配置服务")
            val request = Request.Builder().url(url.toURL())
                .header("Authorization", "Bearer $token").header("Accept", "application/x-ndjson")
                .apply { if (origin?.host == "127.0.0.1") header("Connection", "close") }
                .header("Cache-Control", "no-store").post(json.toRequestBody("application/json".toMediaType())).build()
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(MingluError(0, "连接中断，请检查服务后重试。"))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            if (!it.isSuccessful) {
                                val error = runCatching { JSONObject(it.peekBody(4096).string()).optString("detail") }.getOrNull()
                                if (it.code in listOf(409,429,502,503,504) && !error.isNullOrBlank()) throw cloudError(error)
                                throw failure(it.code, "POST", "/v1/chat")
                            }
                            val source = it.body?.source() ?: invalidResponse()
                            var length = 0
                            while (cont.isActive && !source.exhausted()) {
                                val obj = JSONObject(source.readUtf8LineStrict(65536))
                                if (obj.has("error")) throw cloudError(obj.optString("error"))
                                obj.optJSONObject("final")?.let { final -> cont.resume(final); return }
                                if (obj.field("request_id") != id) invalidResponse()
                                val text = obj.field("partial")
                                if (text.length <= length || text.length > 9600) invalidResponse()
                                length = text.length
                                partial(text)
                            }
                            if (cont.isActive) invalidResponse()
                        }
                    } catch (e: MingluError) {
                        if (cont.isActive) cont.resumeWithException(e)
                    } catch (e: IOException) {
                        onFailure(call, e)
                    } catch (e: JSONException) {
                        if (cont.isActive) cont.resumeWithException(MingluError(0, "回复格式异常，请重试。"))
                    }
                }
            })
        }

    private fun JSONObject.field(name: String) =
        (opt(name) as? String)?.takeIf { it.isNotBlank() } ?: invalidResponse()
    private fun JSONObject.profile() = MingluProfile(field("id"), field("email"), field("display_name"))
    private fun invalidResponse(): Nothing = throw MingluError(0, "服务返回内容不完整或与请求不符。")

    private fun failure(status: Int, method: String, path: String) = MingluError(status, when {
        status == 401 -> "登录已失效，请重新登录。"
        status == 403 && method == "DELETE" -> "密码确认失败，账号未注销。"
        status == 403 -> "本次请求未获授权。"
        status == 400 && path == "/auth/login" -> "登录失败，请核对邮箱和密码。"
        status == 400 && path == "/auth/register" -> "无法注册，请检查资料或尝试登录。"
        status == 409 -> "请求冲突，请先检查此前操作的结果。"
        status == 422 -> "请检查邮箱、昵称长度或发送内容的格式。"
        status == 429 -> "请求过于频繁，请稍后再试。"
        status == 503 && path == "/v1/chat" -> "AI 服务未配置或暂不可用。"
        status == 502 && path == "/v1/chat" -> "模型未能给出可用回复，请修改问题或稍后再试。"
        status == 502 || status == 504 -> "上游服务未正常响应，本次操作未自动重试。"
        else -> "服务不可用（HTTP $status），请核对服务状态。"
    })

    private suspend fun request(
        method: String, path: String, token: String? = null, body: String? = null,
        form: Boolean = false, expectEmpty: Boolean = false
    ): JSONObject = withContext(Dispatchers.IO) {
        if (token != null && (token.isBlank() || token.any { it.code !in 33..126 }))
            throw MingluError(401, "请先登录。")
        var connection: HttpURLConnection? = null
        try {
            val target = origin ?: throw MingluError(503, "此版本没有配置服务器，请使用本机工具。")
            val url = target.resolve(path).toURL()
            val http = (if (target.host == "127.0.0.1") url.openConnection(java.net.Proxy.NO_PROXY)
                else url.openConnection()) as HttpURLConnection
            connection = http
            http.instanceFollowRedirects = false
            http.useCaches = false
            http.connectTimeout = 10_000
            http.readTimeout = if (path == "/health") 6_000 else 20_000
            http.requestMethod = method
            http.setRequestProperty("Accept", "application/json")
            http.setRequestProperty("Cache-Control", "no-store")
            // ADB reverse can leave a half-closed pooled connection after an idle period.
            if (target.host == "127.0.0.1") http.setRequestProperty("Connection", "close")
            if (token != null) http.setRequestProperty("Authorization", "Bearer $token")
            currentCoroutineContext().ensureActive()
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                http.doOutput = true
                http.setFixedLengthStreamingMode(bytes.size)
                val media = if (form) "application/x-www-form-urlencoded" else "application/json"
                http.setRequestProperty("Content-Type", "$media; charset=UTF-8")
                http.outputStream.use { it.write(bytes) }
            }
            val status = http.responseCode
            if (status !in 200..299) throw failure(status, method, path)
            currentCoroutineContext().ensureActive()
            if (expectEmpty) {
                if (status != 204) invalidResponse()
                JSONObject()
            } else {
                val text = http.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(4096)
                    val result = StringBuilder()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = reader.read(buffer)
                        if (n < 0) break
                        if (result.length + n > 1_048_576) invalidResponse()
                        result.append(buffer, 0, n)
                    }
                    result.toString()
                }
                JSONObject(text)
            }
        } catch (error: MingluError) {
            throw error
        } catch (_: JSONException) {
            invalidResponse()
        } catch (_: SocketTimeoutException) {
            throw MingluError(0, "请求超时，结果未知。请核对状态，本次未自动重试。")
        } catch (_: IOException) {
            val hint = if (origin?.host == "127.0.0.1")
                "请检查电脑上的明路服务和 USB 连接。离线可点加号选“本机提示”。"
            else "请检查网络和服务地址。"
            throw MingluError(0, "连接中断，操作结果未知。$hint")
        } finally {
            connection?.disconnect()
        }
    }
}
