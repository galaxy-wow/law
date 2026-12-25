package com.minglu.assistant.upgrade

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Embed below the host toolbar. The host supplies one stable api instance and owns the session.
 * No password, token or email is written to SavedState, preferences, or logs by this screen.
 */
@Composable
fun AccountScreen(
    api: MingluApi,
    session: MingluSession?,
    onSessionChange: (MingluSession?) -> Unit,
    modifier: Modifier = Modifier
) {
    val update by rememberUpdatedState(onSessionChange)
    var notice by remember(api) { mutableStateOf("") }
    var error by remember(api) { mutableStateOf(false) }
    key(api, session) {
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var signingUp by remember { mutableStateOf(false) }
        var deleting by remember { mutableStateOf(false) }
        var email by remember { mutableStateOf("") }
        var name by remember { mutableStateOf(session?.profile?.displayName.orEmpty()) }
        var password by remember { mutableStateOf("") }
        fun perform(block: suspend () -> Unit) {
            if (busy) return
            busy = true
            notice = ""
            error = false
            scope.launch {
                try {
                    block()
                } catch (e: MingluError) {
                    if (e.status == 401 && session != null) update(null)
                    error = true
                    notice = e.message ?: "请求未完成。"
                } finally {
                    password = ""
                    busy = false
                }
            }
        }

        Column(
            modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                Modifier.widthIn(max = 440.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                val palette = MaterialTheme.colorScheme
                val type = MaterialTheme.typography
                val title = when {
                    session != null -> "账号管理"
                    signingUp -> "创建明路账号"
                    else -> "登录明路"
                }
                Text(title, style = type.headlineSmall)
                if (session == null) {
                    Text("登录后可向 AI 提问。事件留在这台设备上，退出后重新登录可查看。",
                        style = type.bodyMedium, color = palette.onSurfaceVariant)
                    OutlinedTextField(
                        value = email, onValueChange = { email = it }, enabled = !busy,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth(), label = { Text("邮箱") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email)
                    )
                } else {
                    Text(session.profile.email, style = type.bodyLarge)
                }
                if (signingUp || session != null) {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it },
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        label = { Text(if (session == null) "昵称（选填）" else "昵称") },
                        singleLine = true, enabled = !busy && !deleting, modifier = Modifier.fillMaxWidth()
                    )
                }
                if (deleting) {
                    HorizontalDivider()
                    Text("注销将永久删除此账号，所有登录会话都会失效。本机事件和材料不会被删除，但之后无法再次用原账号打开。请先返回导出所需资料，或删除不再保留的本机事件。",
                        style = type.bodyMedium, color = palette.error)
                }
                if (session == null || deleting) {
                    OutlinedTextField(
                        value = password, onValueChange = { password = it }, enabled = !busy,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        label = { Text(if (deleting) "再次输入当前密码" else "密码") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                    if (signingUp) Text("密码需为 10 至 128 个字符。", style = type.bodySmall)
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (notice.isNotEmpty()) Text(
                    notice, style = type.bodyMedium,
                    color = if (error) palette.error else palette.primary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                if (session == null) {
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && email.isNotBlank() && password.isNotBlank(),
                        onClick = {
                            perform {
                                if (signingUp) {
                                    api.register(email, password, name)
                                    signingUp = false
                                    notice = "注册成功，请用刚设置的密码登录。"
                                } else {
                                    val signedIn = api.login(email, password)
                                    notice = "已登录。"
                                    update(signedIn)
                                }
                            }
                        }
                    ) { Text(if (signingUp) "注册" else "登录") }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            signingUp = !signingUp
                            password = ""
                            notice = ""
                        }
                    ) { Text(if (signingUp) "已有账号，去登录" else "还没有账号，去注册") }
                } else if (deleting) {
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.error, contentColor = palette.onError),
                        enabled = !busy && password.isNotBlank(),
                        onClick = {
                            perform {
                                api.deleteAccount(session.accessToken, password)
                                notice = "账号已注销。"
                                update(null)
                            }
                        }
                    ) { Text("确认永久注销") }
                    TextButton(onClick = {
                        deleting = false
                        password = ""
                        notice = ""
                    }, enabled = !busy) { Text("取消") }
                } else {
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && name.isNotBlank() && name.trim() != session.profile.displayName,
                        onClick = {
                            perform {
                                val profile = api.rename(session.accessToken, name)
                                notice = "昵称已保存。"
                                update(MingluSession(session.accessToken, profile))
                            }
                        }
                    ) { Text("保存昵称") }
                    OutlinedButton(
                        enabled = !busy, modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            perform {
                                api.logout(session.accessToken)
                                notice = "已退出登录。"
                                update(null)
                            }
                        }
                    ) { Text("退出登录") }
                    if (error) TextButton(enabled = !busy, onClick = {
                        error = false
                        notice = "已从本机退出，服务端会话可能仍然有效。"
                        update(null)
                    }) { Text("仅从本机退出") }
                    TextButton(enabled = !busy, onClick = {
                        deleting = true
                        password = ""
                        notice = ""
                    }) { Text("注销账号", color = palette.error) }
                }
            }
        }
    }
}
