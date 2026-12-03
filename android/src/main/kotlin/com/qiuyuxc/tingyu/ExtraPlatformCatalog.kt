package com.qiuyuxc.tingyu

import java.io.IOException
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/** Public catalogue adapters used only after the current platform's playback candidates fail. */
internal object ExtraPlatformCatalog {
    private fun objects(array: JSONArray?) = (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }
    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    private fun request(url: String, body: JSONObject? = null, headers: JSONObject = JSONObject()): JSONObject {
        val http = LxHttp()
        try {
            val options = JSONObject().put("timeout", 10000).put("headers", headers)
            if (body != null) options.put("method", "POST").put("body", body)
            val response = http.request(1, url, options)
            check(response.getInt("statusCode") in 200..299) { "目录接口 HTTP ${response.optInt("statusCode")}" }
            return response.optJSONObject("body") ?: throw IOException("目录接口返回格式无效")
        } finally { http.close() }
    }
    fun search(source: String, keyword: String): List<AudioTrack> = when (source) {
        "tx" -> {
            val json = request("https://c.y.qq.com/soso/fcgi-bin/search_for_qq_cp?w=${encode(keyword)}&format=json&n=20&p=1&g_tk=5381",
                headers = JSONObject().put("Referer", "https://y.qq.com/"))
            objects(json.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list")).mapNotNull(::qqTrack)
        }
        "kw" -> {
            val json = request("https://search.kuwo.cn/r.s?all=${encode(keyword)}&pn=0&rn=20&ft=music&encoding=utf8&rformat=json&vermerge=1",
                headers = JSONObject().put("Referer", "https://m.kuwo.cn/"))
            objects(json.optJSONArray("abslist")).mapNotNull(::kuwoTrack)
        }
        "qs" -> qishui(keyword)
        else -> emptyList()
    }
    internal fun qqTrack(item: JSONObject): AudioTrack? {
        val id = item.optString("mid").ifBlank { item.optString("songmid") }
        if (id.isBlank()) return null
        val title = item.optString("name").ifBlank { item.optString("songname") }
        val artist = objects(item.optJSONArray("singer")).joinToString(" / ") { it.optString("name") }
        val album = item.optJSONObject("album")
        val albumId = album?.optString("mid").orEmpty().ifBlank { item.optString("albummid") }
        val albumName = album?.optString("name").orEmpty().ifBlank { item.optString("albumname") }
        val media = item.optJSONObject("file")?.optString("media_mid").orEmpty()
            .ifBlank { item.optString("strMediaMid") }.ifBlank { id }
        val duration = item.optLong("interval") * 1000
        val info = JSONObject().put("source", "tx").put("songmid", id)
            .put("songId", item.optLong("songid", item.optLong("id"))).put("strMediaMid", media)
            .put("mediaMid", media).put("albumMid", albumId).put("albumId", albumId)
            .put("name", title).put("singer", artist).put("albumName", albumName)
            .put("interval", "%02d:%02d".format(duration / 60000, duration / 1000 % 60))
        val cover = if (albumId.isBlank()) "" else "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albumId.jpg"
        return AudioTrack("tx", id, title, artist, albumName, cover, duration, info)
    }
    internal fun kuwoTrack(item: JSONObject): AudioTrack? {
        val id = item.optString("MUSICRID").removePrefix("MUSIC_")
        if (id.isBlank() || id.any { !it.isDigit() }) return null
        val title = item.optString("SONGNAME"); val artist = item.optString("ARTIST")
        val duration = item.optLong("DURATION") * 1000
        return AudioTrack("kw", id, title, artist, item.optString("ALBUM"), item.optString("web_albumpic"), duration,
            JSONObject().put("source", "kw").put("songmid", id).put("id", id).put("name", title).put("singer", artist)
                .put("albumName", item.optString("ALBUM")).put("interval", "%02d:%02d".format(duration / 60000, duration / 1000 % 60)))
    }
    private fun qishui(keyword: String): List<AudioTrack> {
        val device = "1" + java.security.SecureRandom().nextLong().toString().removePrefix("-").padStart(18, '0').take(18)
        fun url(host: String, path: String): String {
            val params = linkedMapOf("aid" to "765213", "app_id" to "765213", "app_name" to "byte_autoservice_lite",
                "version_code" to "100010", "version_name" to "1.0.10", "channel" to "bydSong", "sdk_aid" to "753999",
                "caller_name" to "luna_open_sdk", "sdk_version_code" to "100000100", "sdk_version_name" to "0.0.1",
                "sdk_channel" to "Test", "vehicle_type" to "BYD", "device_brand" to "BYD", "device_type" to "BYD",
                "device_platform" to "android", "resolution" to "1920x1080", "os_version" to "13", "ac" to "wifi",
                "device_id" to device, "did" to device, "iid" to device, "vehicle_id" to "qishui-$device",
                "_timestamp" to (System.currentTimeMillis() / 1000).toString(), "_nonce" to (System.nanoTime() % 65536).toString())
            return "https://$host/api/luna/v1/platform$path?" + params.entries.joinToString("&") { "${it.key}=${encode(it.value)}" }
        }
        val token = request(url("open.qishui.com", "/client/token/get/") + "&trigger_type=cold_start").getString("client_token")
        val result = request(url("open.douyin.com", "/search/"), JSONObject().put("q", keyword).put("cursor", "0")
            .put("search_id", java.util.UUID.randomUUID().toString()).put("from_search_id", "").put("search_method", "input")
            .put("search_type", "track").put("search_scene", "normal").put("scene_name", "search")
            .put("ab_param", "").put("last_viewed_media", JSONObject()), JSONObject().put("access-token", token))
        return objects(result.optJSONObject("data")?.optJSONArray("result_groups"))
            .filter { it.optString("id") == "tracks" }.flatMap { objects(it.optJSONArray("data")) }
            .mapNotNull { qishuiTrack(it.optJSONObject("entity")?.optJSONObject("track") ?: it) }
    }
    internal fun qishuiTrack(raw: JSONObject): AudioTrack? {
        val item = raw.optJSONObject("track_entity") ?: raw
        val base = item.optJSONObject("base_info") ?: item
        val id = base.optString("id"); if (id.isBlank()) return null
        val related = item.optJSONObject("related_info")
        val artist = objects(related?.optJSONArray("artist_links") ?: item.optJSONArray("artists"))
            .joinToString(" / ") { it.optString("name") }
        val duration = base.optLong("duration_ms", base.optLong("duration"))
        val title = base.optString("name")
        val album = related?.optJSONObject("album_link")?.optString("name").orEmpty()
        val cover = item.optJSONObject("display_info")?.optJSONObject("cover_url")?.optJSONArray("urls")?.optString(0).orEmpty()
        return AudioTrack("qs", id, title, artist, album, cover, duration,
            JSONObject().put("source", "qs").put("songmid", id).put("id", id).put("name", title)
                .put("singer", artist).put("albumName", album).put("duration", duration))
    }
    fun builtin(track: AudioTrack): PlatformStream = when (track.source) {
        "tx" -> {
            val query = JSONObject().put("comm", JSONObject().put("ct", 24).put("cv", 0).put("uin", "0"))
                .put("req_1", JSONObject().put("module", "vkey.GetVkeyServer").put("method", "CgiGetVkey")
                    .put("param", JSONObject().put("guid", "10000000").put("songmid", JSONArray().put(track.id))
                        .put("songtype", JSONArray().put(0)).put("uin", "0").put("loginflag", 1).put("platform", "20")))
            val data = request("https://u.y.qq.com/cgi-bin/musicu.fcg?data=${encode(query.toString())}")
                .optJSONObject("req_1")?.optJSONObject("data") ?: throw IOException("QQ 未返回播放地址")
            val path = data.optJSONArray("midurlinfo")?.optJSONObject(0)?.optString("purl").orEmpty()
            require(path.isNotBlank()) { "QQ 未提供当前歌曲的播放权限" }
            val base = data.optJSONArray("sip")?.optString(0).orEmpty().ifBlank { "https://isure.stream.qqmusic.qq.com/" }
            PlatformStream(java.net.URL(java.net.URL(base), path).toString(), notice = "QQ 内置音源",
                headers = mapOf("Referer" to "https://y.qq.com/"))
        }
        "kw" -> {
            val data = request("https://www.kuwo.cn/api/v1/www/music/playUrl?mid=${encode(track.id)}&type=music&httpsStatus=1",
                headers = JSONObject().put("Referer", "https://www.kuwo.cn/"))
            val url = data.optJSONObject("data")?.optString("url").orEmpty()
            require(url.isNotBlank()) { "酷我未提供当前歌曲的播放权限" }
            PlatformStream(url, notice = "酷我内置音源", headers = mapOf("Referer" to "https://www.kuwo.cn/"))
        }
        else -> throw IOException("该平台没有内置播放接口")
    }
}
