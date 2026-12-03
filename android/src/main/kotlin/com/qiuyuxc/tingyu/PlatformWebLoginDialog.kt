package com.qiuyuxc.tingyu

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import org.json.JSONObject
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Login is performed by the user on Kuwo's own site; passwords never pass through app code. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun PlatformWebLoginDialog(dismiss: () -> Unit, connected: (AuthorizedAccount) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("在酷我官方网站完成登录，再点击下方连接账号。") }
    var webView by remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(Unit) { onDispose {
        webView?.apply { stopLoading(); destroy() }; webView = null
        clearKuwoWebSession()
    } }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val colors = MiuixTheme.colorScheme
        Column(Modifier.padding(16.dp).widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight(0.9f).background(colors.surfaceContainer).padding(16.dp)) {
            UiText("连接酷我音乐 · www.kuwo.cn", size = 17)
            Spacer(Modifier.height(8.dp))
            AndroidView(factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true; settings.domStorageEnabled = true
                    settings.allowFileAccess = false; settings.allowContentAccess = false
                    settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36"
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            if (request?.isForMainFrame != true) return false
                            return !trusted(request.url)
                        }
                    }
                    loadUrl("https://www.kuwo.cn/"); webView = this
                }
            }, modifier = Modifier.fillMaxWidth().weight(1f))
            Spacer(Modifier.height(8.dp)); UiText(status, size = 12, color = colors.onSurfaceVariantSummary)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MiuixButton("取消", Modifier.weight(1f), accent = false, onClick = dismiss)
                MiuixButton(if (busy) "正在验证…" else "已登录，连接账号", Modifier.weight(1f), enabled = !busy) {
                    val page = webView?.url?.let(Uri::parse)
                    if (page == null || !trusted(page)) { status = "请先回到酷我官方网站完成登录"; return@MiuixButton }
                    val cookies = PlatformLoginClient.cookieValues(CookieManager.getInstance().getCookie("https://www.kuwo.cn/").orEmpty())
                    val session = JSONObject().apply {
                        listOf("userid", "sid", "websid").forEach { name -> cookies[name]?.let { put(name, it) } }
                        put("nickname", cookies["username"] ?: cookies["uname"] ?: "酷我听友")
                    }.toString()
                    busy = true
                    scope.launch {
                        try {
                            val profile = runInterruptible(Dispatchers.IO) { KuwoPlatformApi(session).profile() }
                            connected(AuthorizedAccount(profile, session))
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) { status = error.message ?: "酷我尚未确认登录，请完成验证后重试" }
                        finally { busy = false }
                    }
                }
            }
        }
    }
}

private fun trusted(url: Uri) = url.scheme == "https" && url.host in setOf("www.kuwo.cn", "kuwo.cn") && url.userInfo == null && url.port == -1

/** Keep the imported session in AccountVault, rather than the WebView cookie database. */
internal fun clearKuwoWebSession() {
    val cookies = CookieManager.getInstance()
    for (host in listOf("www.kuwo.cn", "kuwo.cn")) {
        for (name in listOf("userid", "sid", "websid")) {
            for (domain in listOf("", "; Domain=kuwo.cn", "; Domain=www.kuwo.cn")) {
                cookies.setCookie("https://$host/", "$name=; Max-Age=0; Path=/; Secure$domain")
            }
        }
    }
    cookies.flush()
}
