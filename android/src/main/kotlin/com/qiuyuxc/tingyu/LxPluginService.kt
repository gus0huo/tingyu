package com.qiuyuxc.tingyu

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.os.*
import android.webkit.*
import java.io.ByteArrayInputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

/** WebView is only a JS engine. Its browser networking and file/content access are disabled. */
class LxPluginService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private var deadline: ScheduledFuture<*>? = null
    private var view: WebView? = null
    private var finished = AtomicBoolean(true)
    private var http = LxHttp()
    private var io = Executors.newFixedThreadPool(4)
    private var reply: Messenger? = null
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        when (message.what) {
            LxRuntime.RUN -> start(message)
            LxRuntime.CANCEL -> cleanup()
        }
        true
    })
    override fun onBind(intent: Intent?) = messenger.binder

    @SuppressLint("SetJavaScriptEnabled")
    private fun start(message: Message) {
        cleanup()
        reply = message.replyTo
        finished = AtomicBoolean(false)
        http = LxHttp(); io = Executors.newFixedThreadPool(4)
        val completion = finished
        deadline = watchdog.schedule({
            // This also terminates a script stuck in an infinite loop; the player is in another process.
            if (!completion.get()) Process.killProcess(Process.myPid())
        }, LxRuntime.TIMEOUT_MS, TimeUnit.MILLISECONDS)
        try {
            val id = requireNotNull(message.data.getString("id"))
            val raw = LxSource.read(LxPluginStore.file(this, id).inputStream())
            val info = LxSource.parse(raw)
            check(info.id == id) { "插件文件校验失败" }
            val job = message.data.getString("request")?.let(::JSONObject)
            val bootstrap = assets.open("lx-runtime.js").bufferedReader().use { it.readText() }
            if (Build.VERSION.SDK_INT >= 28 && !suffixSet) {
                WebView.setDataDirectorySuffix("lx-plugins"); suffixSet = true
            }
            val bridge = Bridge(completion, http)
            view = WebView(this).apply {
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false; settings.allowContentAccess = false
                settings.domStorageEnabled = false; settings.databaseEnabled = false
                settings.blockNetworkLoads = true; settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                addJavascriptInterface(bridge, "TingyuLx")
                webViewClient = object : WebViewClient() {
                    private var loaded = false
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?) =
                        WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                    override fun onPageFinished(webView: WebView, url: String?) {
                        if (loaded || completion.get()) return
                        loaded = true
                        webView.evaluateJavascript(bootstrap + "\n__tingyuStart(" + info.json() + "," +
                            JSONObject.quote(raw) + "," + (job?.toString() ?: "null") + ");", null)
                    }
                    override fun onRenderProcessGone(webView: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        complete(completion, JSONObject().put("error", "插件脚本引擎已退出")); return true
                    }
                }
                loadDataWithBaseURL(null, "<!doctype html><meta charset='utf-8'>", "text/html", "UTF-8", null)
            }
        } catch (error: Exception) { complete(completion, JSONObject().put("error", error.message ?: "插件初始化失败")) }
    }

    private fun complete(token: AtomicBoolean, result: JSONObject) {
        if (!token.compareAndSet(false, true)) return
        main.post {
            if (token !== finished) return@post
            runCatching { reply?.send(Message.obtain(null, LxRuntime.RESULT).apply {
                data = Bundle().apply {
                    if (result.has("error")) putString("error", result.optString("error").take(240))
                    else putString("result", result.toString())
                }
            }) }
            cleanup()
        }
    }

    private inner class Bridge(private val token: AtomicBoolean, private val requests: LxHttp) {
        @JavascriptInterface fun finish(result: String) {
            if (result.length > 32768) { complete(token, JSONObject().put("error", "插件结果过大")); return }
            complete(token, runCatching { JSONObject(result) }.getOrElse { JSONObject().put("error", "插件结果无效") })
        }
        @JavascriptInterface fun update(result: String) { /* Updates require an explicit managed URL, never script-provided code. */ }
        @JavascriptInterface fun cancel(id: Int) { requests.cancel(id) }
        @JavascriptInterface fun request(id: Int, url: String, options: String) {
            if (token.get() || url.length > 8192 || options.length > LxSource.MAX_BYTES) return
            io.execute {
                val response = runCatching { requests.request(id, url, JSONObject(options)) }
                if (!token.get()) main.post {
                    if (!token.get() && token === finished) {
                        val error = if (response.isFailure) JSONObject.quote("插件网络请求失败：" +
                            (response.exceptionOrNull()?.javaClass?.simpleName ?: "Error")) else "null"
                        view?.evaluateJavascript("__tingyuHttp($id,$error,${response.getOrNull() ?: "null"});", null)
                    }
                }
            }
        }
        @JavascriptInterface fun utility(action: String, data: String): String = try {
            check(!token.get() && data.length <= LxSource.MAX_BYTES)
            val args = JSONObject(data)
            fun decode(key: String) = android.util.Base64.decode(args.optString(key), android.util.Base64.DEFAULT)
            fun encode(value: ByteArray) = android.util.Base64.encodeToString(value, android.util.Base64.NO_WRAP)
            val value: Any = when (action) {
                "md5" -> MessageDigest.getInstance("MD5").digest(args.getString("value").toByteArray())
                    .joinToString("") { "%02x".format(it) }
                "random" -> encode(ByteArray(args.getInt("size").also { require(it in 0..65536) }).also { SecureRandom().nextBytes(it) })
                "aes" -> {
                    val mode = args.getString("mode").lowercase()
                    val transformation = when (mode) { "cbc", "aes-128-cbc" -> "AES/CBC/PKCS5Padding"
                        "ecb", "aes-128-ecb" -> "AES/ECB/NoPadding"; else -> error("不支持的 AES 模式") }
                    val cipher = Cipher.getInstance(transformation)
                    val key = SecretKeySpec(decode("key"), "AES")
                    if (transformation.contains("CBC")) cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(decode("iv")))
                    else cipher.init(Cipher.ENCRYPT_MODE, key)
                    encode(cipher.doFinal(decode("value")))
                }
                "rsa" -> {
                    val key = args.getString("key").replace(Regex("-----[^-]+-----|\\s"), "")
                    val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(
                        android.util.Base64.decode(key, android.util.Base64.DEFAULT)))
                    val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding")
                    cipher.init(Cipher.ENCRYPT_MODE, publicKey); encode(cipher.doFinal(decode("value")))
                }
                "inflate" -> encode(LxHttp.read(java.util.zip.InflaterInputStream(ByteArrayInputStream(decode("value")))))
                "deflate" -> {
                    val output = java.io.ByteArrayOutputStream()
                    java.util.zip.DeflaterOutputStream(output).use { it.write(decode("value")) }
                    encode(output.toByteArray())
                }
                else -> error("不支持的 LX 工具方法")
            }
            JSONObject().put("value", value).toString()
        } catch (_: Exception) { JSONObject().put("error", "LX 工具调用失败：$action").toString() }
    }
    private fun cleanup() {
        finished.set(true); deadline?.cancel(false); deadline = null
        http.close(); io.shutdownNow()
        view?.let { it.removeJavascriptInterface("TingyuLx"); it.stopLoading(); it.destroy() }
        view = null; reply = null
    }
    override fun onDestroy() { cleanup(); watchdog.shutdownNow(); super.onDestroy() }
    companion object { private var suffixSet = false }
}
