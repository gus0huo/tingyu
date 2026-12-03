package com.qiuyuxc.tingyu

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/** The account's ticket is bound to its login device and request path. */
internal class QishuiPlatformApi(private val session: String = "", private val transport: PlatformHttpTransport = PlatformHttp.transport) : ExtendedPlatformApi {
    override val platform = MusicPlatform.QISHUI
    private val account = if (session.isBlank()) null else JSONObject(session)
    private val device = account?.optString("device").orEmpty().ifBlank { publicDevice }
    private val playlistPages = mutableMapOf<Int, Pair<String, String>>()
    private val songCursors = mutableMapOf<String, MutableMap<Int, String>>()
    fun request(path: String, body: JSONObject, authenticated: Boolean = account != null): JSONObject {
        body.put("common_params", JSONObject().apply { if (authenticated) put("user_id", account!!.optString("userid")) })
        repeat(2) { attempt ->
        val headers = if (authenticated) {
            val state = requireNotNull(account) { "请先连接汽水音乐" }
            require(state.optLong("expires") > System.currentTimeMillis() / 1000) { "汽水登录已失效，请重新登录" }
            guardHeaders(state, path)
        } else mapOf("access-token" to (tokens[device] ?: run {
            val result = json(PlatformHttpRequest(query("open.qishui.com", "/client/token/get/", device, mapOf("trigger_type" to "cold_start"))))
            val token = result.optString("client_token").ifBlank { result.optJSONObject("data")?.optString("client_token").orEmpty() }
            require(token.isNotBlank()) { "汽水未返回客户端令牌" }; tokens[device] = token; token
        }))
        try {
            val result = json(PlatformHttpRequest(query("open.douyin.com", path, device), body.toString(), headers = headers))
            return result.optJSONObject("data") ?: error("汽水未返回接口数据")
        } catch (error: ApiError) {
            if (error.code !in setOf(28001003, 28001008)) throw error
            if (authenticated) error("汽水登录已失效，请重新登录")
            tokens.remove(device)
            if (attempt == 1) error("汽水公开目录授权暂不可用，请稍后重试")
        }
        }
        error("汽水接口暂不可用")
    }
    private class ApiError(val code: Int) : java.io.IOException("汽水接口返回错误（$code）")
    private fun json(request: PlatformHttpRequest): JSONObject {
        val result = transport.execute(request).json()
        val code = listOf(result.optInt("err_no"), result.optJSONObject("data")?.optInt("error_code") ?: 0).firstOrNull { it != 0 } ?: 0
        if (code != 0) throw ApiError(code)
        return result
    }
    override fun profile(): PlatformProfile {
        val info = request("/me/info/", JSONObject()).optJSONObject("my_info") ?: error("汽水未返回账号资料")
        val id = info.optString("id"); require(id.isNotBlank()) { "汽水未返回账号身份" }
        val image = info.optJSONObject("avatar")?.optJSONArray("urls")?.optString(0).orEmpty()
        return PlatformProfile(platform, id, info.optString("nickname").ifBlank { "汽水听友" }, PlatformLoginClient.safeAvatar(image))
    }
    override fun playlists(page: Int): PlatformPage<PlatformPlaylist> {
        require(account != null) { "请先连接汽水音乐" }
        if (page == 0) { playlistPages.clear(); playlistPages[0] = "" to "" }
        val cursors = playlistPages[page] ?: error("汽水歌单分页状态已变更，请刷新")
        val result = mutableListOf<PlatformPlaylist>()
        var more = false
        val next = mutableListOf<String>()
        listOf("/me/playlist/" to cursors.first, "/me/collection/mixed/" to cursors.second).forEachIndexed { index, (path, cursor) ->
            if (cursor == "__done__") { next += cursor; return@forEachIndexed }
            val data = request(path, JSONObject().put("cursor", cursor.ifBlank { "0" }).put("count", 30))
            val rows = ExtendedJson.array(data, if (index == 0) "playlists" else "mixed_collections", "playlist_list", "items", "list")
                ?: error("汽水未返回账号歌单列表")
            result += ExtendedJson.objects(rows).mapNotNull { playlist(it, index == 0) }
            val hasMore = data.optBoolean("has_more", false)
            val nextCursor = data.optString("next_cursor").ifBlank { data.optString("cursor") }
            require(!hasMore || nextCursor.isNotBlank() && nextCursor != cursor) { "汽水歌单分页没有前进" }
            next += if (hasMore) nextCursor else "__done__"; more = more || hasMore
        }
        playlistPages[page + 1] = next[0] to next[1]
        return PlatformPage(result.distinctBy { it.id }, more)
    }
    private fun playlist(raw: JSONObject, owned: Boolean): PlatformPlaylist? {
        val row = raw.optJSONObject("playlist") ?: raw.optJSONObject("entity")?.optJSONObject("playlist") ?: raw
        val base = row.optJSONObject("base_info") ?: row
        val id = base.optString("id"); if (id.isBlank()) return null
        val cover = row.optJSONObject("display_info")?.optJSONObject("url_cover")?.optJSONArray("urls")?.optString(0).orEmpty()
        return PlatformPlaylist(platform, id, ExtendedJson.text(base, "title", "name"), base.optInt("track_count"), cover, owned = owned, ownerId = base.optString("owner_id"))
    }
    override fun tracks(playlist: PlatformPlaylist, page: Int): PlatformPage<PlatformTrack> {
        val cursors = songCursors.getOrPut(playlist.id) { mutableMapOf(0 to "0") }
        if (page == 0) { cursors.clear(); cursors[0] = "0" }
        val cursor = cursors[page] ?: error("汽水歌曲分页状态已变化，请刷新")
        val data = request("/playlist/detail/", JSONObject().put("playlist_id", playlist.id).put("owner_id", playlist.ownerId)
            .put("cursor", cursor).put("count", 100).put("type", JSONObject.NULL))
        val rows = data.optJSONArray("media_entities") ?: error("汽水未返回歌单歌曲")
        val more = data.optBoolean("has_more")
        val next = data.optString("next_cursor")
        require(!more || next.isNotBlank() && next != cursor) { "汽水歌曲分页没有前进" }
        cursors[page + 1] = next
        return PlatformPage(ExtendedJson.objects(rows).mapNotNull(ExtendedJson::qishuiTrack), more)
    }
    override fun search(keyword: String, page: Int): PlatformPage<PlatformTrack> {
        val data = request("/search/", JSONObject().put("q", keyword).put("cursor", (page * 20).toString())
            .put("search_id", java.util.UUID.randomUUID().toString()).put("from_search_id", "").put("search_method", "input")
            .put("search_type", "track").put("search_scene", "normal").put("scene_name", "search")
            .put("ab_param", "").put("last_viewed_media", JSONObject()), authenticated = false)
        val group = ExtendedJson.objects(data.optJSONArray("result_groups")).firstOrNull { it.optString("id") == "tracks" }
            ?: error("汽水未返回歌曲搜索结果")
        val rows = group.optJSONArray("data") ?: error("汽水搜索结果格式错误")
        return PlatformPage(ExtendedJson.objects(rows).mapNotNull(ExtendedJson::qishuiTrack), group.optBoolean("has_more"))
    }
    override fun charts(): List<PlatformChart> = listOf(
        PlatformChart(platform, "7036274230471712007", "热歌榜"), PlatformChart(platform, "7060812597884869927", "新歌榜"),
        PlatformChart(platform, "7061475546400005410", "欧美榜"), PlatformChart(platform, "7415959718721494311", "音乐人歌曲榜"))
    override fun chartSongs(chart: PlatformChart, page: Int, limit: Int): PlatformPage<PlatformTrack> {
        require(chart.id.all(Char::isDigit) && limit > 0)
        val data = transport.execute(PlatformHttpRequest("https://api.qishui.com/luna/pc/charts/${chart.id}?aid=386088&app_name=luna_pc&version_code=3003000&version_name=3.3.0&device_platform=windows&channel=official")).json()
        val chartData = data.optJSONObject("chart") ?: data.optJSONObject("data")?.optJSONObject("chart") ?: data
        val rows = chartData.optJSONArray("track_ranks") ?: error("汽水未返回榜单歌曲")
        val tracks = ExtendedJson.objects(rows).mapNotNull { ExtendedJson.qishuiTrack(it.optJSONObject("track") ?: it) }
        return PlatformPage(tracks.drop(page * limit).take(limit), (page + 1) * limit < tracks.size)
    }
    override fun recommendations(page: Int, radio: Boolean): List<PlatformTrack> {
        val data = request("/feed/song-tab/", JSONObject().put("played_media", JSONArray()).put("is_first_request", page == 0)
            .put("with_client_cache", page != 0).put("is_did_first_request", false).put("count", 20)
            .put("feed_preference", JSONObject().put("scene_mode_id", JSONObject.NULL).put("scene_mode_select_time", JSONObject.NULL)
                .put("preference_mode", if (radio) JSONObject.NULL else "familiar").put("total_request_count", page + 1)
                .put("preference_mode_request_count", page + 1).put("current_mode_request_count", page + 1)))
        val rows = ExtendedJson.array(data, "items", "tracks") ?: error("汽水暂未返回推荐歌曲")
        return ExtendedJson.objects(rows).mapNotNull(ExtendedJson::qishuiTrack)
    }
    override fun stream(track: PlatformTrack, quality: AudioQuality): PlatformStream = error("汽水播放需要启用声明支持 qs 的 LX 音源")
    override fun lyrics(track: PlatformTrack): String {
        val result = transport.execute(PlatformHttpRequest(PlatformHttp.query("https://beta-luna.douyin.com/luna/h5/seo_track", mapOf(
            "track_id" to track.id, "device_platform" to "web")))).json()
        val text = result.optJSONObject("seo_track")?.optJSONObject("lyric")?.optString("content")
            ?: result.optJSONObject("lyric")?.optString("content").orEmpty()
        return normalizeLyrics(text)
    }
    companion object {
        const val PREFIX = "/api/luna/v1/platform"
        const val CLIENT = "aw4bbxfujo741d09"
        fun normalizeLyrics(text: String): String = text.lineSequence().map { line ->
            val match = Regex("^\\[(\\d+),(\\d+)\\](.*)$").matchEntire(line.trim()) ?: return@map line
            val ms = match.groupValues[1].toLongOrNull() ?: return@map line
            val content = match.groupValues[3].replace(Regex("<\\d+,\\d+,-?\\d+>"), "")
            "[%02d:%02d.%03d]%s".format(java.util.Locale.ROOT, ms / 60000, ms / 1000 % 60, ms % 1000, content)
        }.joinToString("\n")
        private val tokens = ConcurrentHashMap<String, String>()
        private val publicDevice = "1" + java.security.SecureRandom().nextLong().toString().removePrefix("-").padStart(18, '0').take(18)
        fun query(host: String, path: String, device: String, extra: Map<String, String> = emptyMap()): String = PlatformHttp.query("https://$host$PREFIX$path", linkedMapOf(
            "aid" to "765213", "app_id" to "765213", "app_name" to "byte_autoservice_lite", "version_code" to "100010", "version_name" to "1.0.10",
            "channel" to "bydSong", "sdk_aid" to "753999", "caller_name" to "luna_open_sdk", "sdk_version_code" to "100000100",
            "sdk_version_name" to "0.0.1", "sdk_channel" to "Test", "vehicle_type" to "BYD", "device_brand" to "BYD", "device_type" to "BYD",
            "device_platform" to "android", "resolution" to "1920x1080", "os_version" to "13", "ac" to "wifi", "device_id" to device,
            "did" to device, "iid" to device, "vehicle_id" to "qishui-$device", "_timestamp" to (System.currentTimeMillis() / 1000).toString(),
            "_nonce" to java.util.UUID.randomUUID().toString()) + extra)
        fun guardHeaders(state: JSONObject, path: String, timestamp: Long = System.currentTimeMillis() / 1000): Map<String, String> {
            val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(state.getString("key"))))
            val message = "ticket=${state.getString("ticket")}&path=$PREFIX$path&timestamp=$timestamp"
            val signature = Signature.getInstance("SHA256withECDSA").run { initSign(key); update(message.toByteArray()); sign() }
            val content = JSONObject().put("ts_sign", state.getString("ts_sign")).put("req_content", "ticket,path,timestamp")
                .put("req_sign", Base64.getEncoder().encodeToString(signature)).put("timestamp", timestamp)
            return mapOf("access-token" to state.getString("ticket"), "bd-ticket-guard-version" to "1",
                "bd-ticket-guard-client-cert" to state.getString("cert"), "bd-ticket-guard-client-data" to Base64.getEncoder().encodeToString(content.toString().toByteArray()))
        }
    }
}
