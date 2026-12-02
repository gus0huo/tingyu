package com.qiuyuxc.tingyu

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

/** No app session, cookie jar or cloud credentials are attached to plugin requests. */
internal class LxHttp {
    private val connections = ConcurrentHashMap<Int, HttpURLConnection>()
    private val cancelled = ConcurrentHashMap.newKeySet<Int>()
    @Volatile private var closed = false

    fun cancel(id: Int) { cancelled.add(id); connections.remove(id)?.disconnect() }
    fun close() { closed = true; connections.keys.toList().forEach(::cancel) }
    fun request(id: Int, address: String, options: JSONObject): JSONObject {
        var url = address
        var method = options.optString("method", "GET").uppercase(Locale.ROOT)
        require(method in setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"))
        val headers = options.optJSONObject("headers") ?: JSONObject()
        fun header(name: String) = headers.keys().asSequence().firstOrNull { it.equals(name, true) }
        var body: ByteArray? = null
        val form = options.optJSONObject("form")
        val multipart = options.optJSONObject("formData")
        if (form != null) {
            body = form.keys().asSequence().joinToString("&") {
                "${URLEncoder.encode(it, "UTF-8")}=${URLEncoder.encode(form.optString(it), "UTF-8")}"
            }.toByteArray()
            if (header("Content-Type") == null) headers.put("Content-Type", "application/x-www-form-urlencoded")
        } else if (multipart != null) {
            val boundary = "Tingyu${java.util.UUID.randomUUID()}"
            body = (multipart.keys().asSequence().joinToString("") {
                require('"' !in it && '\r' !in it && '\n' !in it)
                "--$boundary\r\nContent-Disposition: form-data; name=\"$it\"\r\n\r\n${multipart.optString(it)}\r\n"
            } + "--$boundary--\r\n").toByteArray()
            headers.put("Content-Type", "multipart/form-data; boundary=$boundary")
        } else if (options.has("body")) {
            body = options.get("body").toString().toByteArray()
            if (header("Content-Type") == null) headers.put("Content-Type", "application/json")
        }
        require((body?.size ?: 0) <= LxSource.MAX_BYTES) { "插件请求过大" }
        val timeout = options.optInt("timeout", 13000).coerceIn(1000, 20000)
        repeat(6) { redirect ->
            if (closed || id in cancelled || Thread.currentThread().isInterrupted) throw IOException("插件请求已取消")
            require(LxSource.httpUrl(url)) { "插件仅支持 HTTP(S) 请求" }
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method; instanceFollowRedirects = false
                connectTimeout = timeout; readTimeout = timeout; useCaches = false
                setRequestProperty("User-Agent", "Tingyu-LX/1.0")
                setRequestProperty("Accept", "application/json")
                headers.keys().forEach { key ->
                    val value = headers.optString(key)
                    require(key.matches(Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) && '\r' !in value && '\n' !in value)
                    setRequestProperty(key, value)
                }
            }
            connections[id] = connection
            try {
                if (closed || id in cancelled) throw IOException("插件请求已取消")
                body?.let { data ->
                    connection.doOutput = true; connection.setFixedLengthStreamingMode(data.size)
                    connection.outputStream.use { it.write(data) }
                }
                val code = connection.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    check(redirect < 5) { "重定向次数过多" }
                    val location = connection.getHeaderField("Location") ?: error("重定向缺少地址")
                    val target = URL(URL(url), location).toString()
                    require(!(url.startsWith("https:") && target.startsWith("http:"))) { "拒绝不安全的降级重定向" }
                    val before = URL(url); val after = URL(target)
                    if (before.host != after.host || before.port != after.port || before.protocol != after.protocol) {
                        headers.keys().asSequence().toList().filter { it.equals("Authorization", true) || it.equals("Cookie", true) }
                            .forEach(headers::remove)
                    }
                    if (code == 303 || (code in setOf(301, 302) && method == "POST")) { method = "GET"; body = null }
                    url = target
                } else {
                    val raw = read(if (code >= 400) connection.errorStream else connection.inputStream)
                    val binary = options.optBoolean("binary", false) || options.has("encoding") && options.isNull("encoding")
                    val text = raw.toString(Charsets.UTF_8)
                    val parsed = if (binary) android.util.Base64.encodeToString(raw, android.util.Base64.NO_WRAP)
                        else runCatching { org.json.JSONTokener(text).nextValue() }.getOrDefault(text)
                    val responseHeaders = JSONObject()
                    connection.headerFields.forEach { (key, values) ->
                        if (key != null) responseHeaders.put(key.lowercase(Locale.ROOT), values.joinToString(", "))
                    }
                    return JSONObject().put("body", parsed).put("headers", responseHeaders).put("statusCode", code)
                        .put("statusMessage", connection.responseMessage).put("url", url).put("binary", binary)
                }
            } finally { connections.remove(id, connection); connection.disconnect() }
        }
        throw IOException("重定向失败")
    }
    companion object {
        fun read(input: InputStream?, limit: Int = LxSource.MAX_BYTES): ByteArray {
            if (input == null) return ByteArray(0)
            return input.use {
                val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (true) {
                    val count = it.read(buffer); if (count < 0) break
                    if (output.size() + count > limit) throw IOException("插件响应过大")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        }
    }
}
