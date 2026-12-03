package com.qiuyuxc.tingyu

import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** LX sources resolve existing platform IDs; they are not a cross-platform search API. */
internal data class LxSource(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val sources: JSONObject = JSONObject(),
    val enabled: Boolean = true,
    val origin: String = "",
    val updateError: String = "",
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name)
        .put("version", version).put("author", author).put("description", description)
        .put("sources", sources).put("enabled", enabled).put("origin", origin).put("updateError", updateError)

    companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
        val QUALITY = listOf("128k", "320k", "flac", "flac24bit")
        val PLATFORMS = linkedMapOf("wy" to "网易云", "tx" to "QQ 音乐", "kg" to "酷狗", "kw" to "酷我", "qs" to "汽水")

        fun read(input: InputStream): String = input.use {
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                require(output.size() + count <= MAX_BYTES) { "插件文件不能超过 2 MB" }
                output.write(buffer, 0, count)
            }
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            decoder.decode(java.nio.ByteBuffer.wrap(output.toByteArray())).toString().removePrefix("\uFEFF")
        }

        fun parse(script: String): LxSource {
            require(script.toByteArray().size <= MAX_BYTES) { "插件文件不能超过 2 MB" }
            val header = Regex("\\A\\s*/\\*([\\s\\S]*?)\\*/").find(script)?.groupValues?.get(1)
                ?: error("缺少 LX 插件头部注释")
            fun field(key: String) = Regex("(?m)^\\s*\\*?\\s*@${key}\\s+([^\\r\\n]*)")
                .find(header)?.groupValues?.get(1)?.trim().orEmpty().take(512)
            val name = field("name")
            require(name.isNotBlank()) { "插件缺少 @name" }
            val id = MessageDigest.getInstance("SHA-256").digest(script.toByteArray())
                .joinToString("") { "%02x".format(it) }
            return LxSource(id, name, field("version"), field("author"), field("description"))
        }

        fun fromJson(json: JSONObject) = LxSource(json.getString("id"), json.getString("name"),
            json.optString("version"), json.optString("author"), json.optString("description"),
            json.optJSONObject("sources") ?: JSONObject(), json.optBoolean("enabled", true),
            json.optString("origin"), json.optString("updateError"))

        fun source(track: PlatformTrack) = track.platform.lxId

        fun musicInfo(track: PlatformTrack): JSONObject = JSONObject().apply {
            put("id", track.id); put("songmid", track.id); put("source", source(track))
            put("name", track.title); put("singer", track.artist); put("albumName", track.album)
            put("interval", "%02d:%02d".format(track.durationMs / 60000, track.durationMs / 1000 % 60))
            put("duration", track.durationMs / 1000.0)
            put("albumId", track.albumId); put("img", track.cover)
            if (track.platform == MusicPlatform.QQ) {
                put("songId", track.audioId.toLongOrNull() ?: 0L)
                put("strMediaMid", track.fileId.ifBlank { track.id }); put("mediaMid", track.fileId.ifBlank { track.id })
                put("albumMid", track.albumId)
            }
            if (track.platform == MusicPlatform.KUGOU) {
                put("hash", track.id); put("album_id", track.albumId)
                put("album_audio_id", track.audioId)
                put("_types", JSONObject().put("128k", JSONObject().put("hash", track.id)))
                put("types", JSONArray().put(JSONObject().put("type", "128k").put("hash", track.id)))
            }
        }

        fun quality(sources: JSONObject, source: String, preferred: String): String? {
            val entry = sources.optJSONObject(source) ?: return null
            val actions = entry.optJSONArray("actions") ?: return null
            if ((0 until actions.length()).none { actions.optString(it) == "musicUrl" }) return null
            val declared = entry.optJSONArray("qualitys") ?: return null
            val available = (0 until declared.length()).map { declared.optString(it) }.toSet()
            return QUALITY.take(QUALITY.indexOf(preferred).coerceAtLeast(0) + 1)
                .lastOrNull { it in available }
        }

        fun httpUrl(value: String): Boolean = runCatching {
            val uri = URI(value)
            uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null &&
                (uri.port == -1 || uri.port in 1..65535)
        }.getOrDefault(false)
    }
}
