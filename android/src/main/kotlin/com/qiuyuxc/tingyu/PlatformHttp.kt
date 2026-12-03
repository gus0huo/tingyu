package com.qiuyuxc.tingyu

import java.io.IOException
import java.net.HttpCookie
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject

/** Scoped native transport for account APIs; deliberately separate from the LX plugin HTTP bridge. */
internal data class PlatformHttpRequest(
    val url: String, val body: String? = null, val cookie: String = "",
    val type: String = "application/json", val headers: Map<String, String> = emptyMap(),
)
internal data class PlatformHttpResponse(val status: Int, val bytes: ByteArray, val headers: Map<String, List<String>>) {
    fun text(): String = bytes.toString(Charsets.UTF_8)
    fun json(): JSONObject = try { JSONObject(text()) } catch (_: org.json.JSONException) { throw IOException("平台接口返回了无效数据") }
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
    fun cookies(): Map<String, String> = headers.entries.filter { it.key.equals("Set-Cookie", true) }
        .flatMap { it.value }.flatMap { runCatching { HttpCookie.parse(it) }.getOrDefault(emptyList()) }
        .associate { it.name to it.value }
}
internal fun interface PlatformHttpTransport { fun execute(request: PlatformHttpRequest): PlatformHttpResponse }

internal object PlatformHttp {
    val transport = PlatformHttpTransport(::execute)
    val hosts = setOf("ssl.ptlogin2.qq.com", "ssl.ptlogin2.graph.qq.com", "xui.ptlogin2.qq.com", "graph.qq.com",
        "u.y.qq.com", "c.y.qq.com", "y.qq.com", "open.weixin.qq.com", "lp.open.weixin.qq.com",
        "www.kuwo.cn", "kuwo.cn", "m.kuwo.cn", "search.kuwo.cn", "ncomment.kuwo.cn", "mlyric.kuwo.cn",
        "open.qishui.com", "open.douyin.com", "open-client.douyin.com", "api.qishui.com", "beta-luna.douyin.com")

    fun validate(request: PlatformHttpRequest) {
        val uri = URI(request.url)
        require(uri.scheme == "https" && uri.host in hosts && uri.userInfo == null && uri.port == -1) { "平台接口地址不受信任" }
        require(request.cookie.length <= 32768 && '\r' !in request.cookie && '\n' !in request.cookie)
        request.headers.forEach { (name, value) ->
            require(name.matches(Regex("[A-Za-z0-9_-]+")) && value.length <= 32768 && '\r' !in value && '\n' !in value)
        }
    }
    fun execute(request: PlatformHttpRequest): PlatformHttpResponse {
        validate(request)
        val connection = URL(request.url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false; connection.connectTimeout = 12000; connection.readTimeout = 12000
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36")
            connection.setRequestProperty("Accept", "application/json, text/plain, */*")
            if (request.cookie.isNotEmpty()) connection.setRequestProperty("Cookie", request.cookie)
            request.headers.forEach(connection::setRequestProperty)
            request.body?.let {
                val bytes = it.toByteArray(); require(bytes.size <= 2 * 1024 * 1024)
                connection.requestMethod = "POST"; connection.doOutput = true
                connection.setRequestProperty("Content-Type", request.type)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { output -> output.write(bytes) }
            }
            val status = connection.responseCode
            val bytes = LxHttp.read(if (status >= 400) connection.errorStream else connection.inputStream, 8 * 1024 * 1024)
            if (status !in 200..399) throw IOException("平台接口请求失败（HTTP $status）")
            return PlatformHttpResponse(status, bytes, connection.headerFields.filterKeys { it != null })
        } catch (_: IOException) {
            // Session IDs may occur in official query strings. Never display a transport URL.
            throw IOException("平台接口网络连接失败，请稍后重试")
        } finally { connection.disconnect() }
    }
    fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    fun form(values: Map<String, String>) = values.entries.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }
    fun query(url: String, values: Map<String, String>) = url + (if ('?' in url) "&" else "?") + form(values)
    fun hash33(value: String, seed: Long = 5381): Long = value.fold(seed) { total, ch -> (total * 33 + ch.code) and 0x7fffffff }
}
