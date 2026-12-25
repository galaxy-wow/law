package com.minglu.assistant

import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

fun requestBody(question: String, id: String) =
    JSONObject().apply {
        put("request_id", id)
        put("question", question)
        put("region", "CN")
        put("as_of", LocalDate.now().toString())
        put("facts", JSONArray())
        put("excerpts", JSONArray())
        put("mode", "rules_only")
    }

fun parseResponse(s: String, id: String): String {
    val obj = JSONObject(s)
    require(obj.getString("request_id") == id && obj.getString("generated_by") == "template")
    return when (obj.getString("status")) {
        "NO_VERIFIED_SOURCE" -> "服务资料不足，暂时无法核实。请保留原话和相关协议。"
        "RULE_CONFLICT" -> "存在版本冲突，请人工核实。"
        "OK" -> {
            val citations = obj.getJSONArray("citations")
            require(citations.length() > 0)
            val item = citations.getJSONObject(0)
            val rule =
                listOf(prepay, housing, wages, aid).single {
                    it.url == item.getString("official_url")
                }
            require(item.getString("quote").isNotBlank() && item.getString("scope") == "CN")
            "查到相关来源 · " + rule.label + "\n" + rule.explanation
        }
        else -> error("无可靠结果")
    }
}

@Composable
fun Workspace.Cloud(p: Page) {
    Warn("开发机 127.0.0.1:8000 · 仅本次规则检索，限时 12 秒。请先移除身份及第三人信息。返回即撤回，已经发出的内容无法收回。")
    p.Input("q", "将发送的文字", lines = 4)
    Note("附带当天日期、中国大陆地区及随机请求编号。无材料、无历史、不调用外部模型。")
    p.Tick("grant", "已检查内容，授权本次发送")
    Act(
        "发送一次",
        enabled = cloud && BuildConfig.DEBUG && p.flag("grant") && !p.busy && p["q"].isNotBlank(),
    ) {
        val id = uid()
        val body =
            requestBody(p["q"], id).toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("http://127.0.0.1:8000/v1/ask").post(body).build()
        val work =
            OkHttpClient.Builder()
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .proxy(java.net.Proxy.NO_PROXY)
                .callTimeout(12, TimeUnit.SECONDS)
                .build()
                .newCall(request)
        call = work
        p["grant"] = "false"
        p.busy = true
        p["result"] = "等待本次核对…"
        grants = listOf(now() + "  开发机规则核对 · 单次授权") + grants
        callJob =
            viewModelScope.launch {
                val result =
                    runCatching {
                            withContext(Dispatchers.IO) {
                                work.execute().use { resp ->
                                    check(resp.isSuccessful)
                                    parseResponse(resp.body!!.string(), id)
                                }
                            }
                        }
                        .getOrDefault("未取得可靠结果，请继续使用本机规则。")
                if (top === p && work === call && cloud) {
                    p["result"] = result
                    call = null
                    p.busy = false
                }
            }
    }
    if (p.busy)
        Act("撤回授权", false) {
            cancel()
            p.busy = false
            p["result"] = "已撤回"
        }
    Note(p["result"])
}
