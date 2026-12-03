package com.qiuyuxc.tingyu

import java.security.MessageDigest
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal class QqPlatformApi(private val session: String = "", private val transport: PlatformHttpTransport = PlatformHttp.transport) : ExtendedPlatformApi {
    override val platform = MusicPlatform.QQ
    private val account = if (session.isBlank()) JSONObject() else JSONObject(session)
    private val uid get() = account.optString("userid")
    private val key get() = account.optString("musickey")
    private val cookie get() = if (uid.isBlank() || key.isBlank()) "" else
        "uin=$uid; qqmusic_uin=$uid; qm_keyst=$key; qqmusic_key=$key"
    private fun requireAccount() { require(uid.toLongOrNull()?.let { it > 0 } == true && key.isNotBlank() && key.length <= 4096 && key.none { it.isWhitespace() || it.isISOControl() || it == ';' }) { "QQ 音乐登录已失效，请重新登录" } }
    fun module(module: String, method: String, param: JSONObject, signed: Boolean = false, authenticated: Boolean = true, client: Int = 24): JSONObject {
        val payload = JSONObject().put("comm", JSONObject().put("ct", client).put("cv", 0).put("format", "json")
            .put("uin", if (authenticated) uid.ifBlank { "0" } else "0").apply {
                put("tmeLoginType", if (authenticated && key.startsWith("W_")) 1 else 2)
                if (authenticated && key.isNotBlank()) put("authst", key)
            }).put("req_1", JSONObject().put("module", module).put("method", method).put("param", param))
        val raw = payload.toString()
        val url = if (signed) "https://u.y.qq.com/cgi-bin/musics.fcg?sign=${sign(raw)}" else "https://u.y.qq.com/cgi-bin/musicu.fcg"
        val response = transport.execute(PlatformHttpRequest(url, raw, if (authenticated) cookie else "", headers = mapOf("Referer" to "https://y.qq.com/"))).json()
        val part = response.optJSONObject("req_1") ?: error("QQ 音乐未返回接口结果")
        ExtendedJson.checked(part, "QQ 音乐")
        return part.optJSONObject("data") ?: error("QQ 音乐未返回接口数据")
    }
    private fun get(path: String, values: Map<String, String>, authenticated: Boolean = true): JSONObject {
        val result = transport.execute(PlatformHttpRequest(PlatformHttp.query("https://c.y.qq.com$path", values + mapOf("format" to "json")),
            cookie = if (authenticated) cookie else "", headers = mapOf("Referer" to "https://y.qq.com/"))).json()
        return ExtendedJson.checked(result, "QQ 音乐")
    }
    override fun profile(): PlatformProfile {
        requireAccount()
        val data = get("/rsc/fcgi-bin/fcg_get_profile_homepage.fcg", mapOf("userid" to uid, "cid" to "205360838", "reqfrom" to "1"))
            .optJSONObject("data") ?: error("QQ 音乐没有返回账号资料")
        val info = data.optJSONObject("creator") ?: data
        val nickname = ExtendedJson.text(info, "nick", "hostname", "nickname").ifBlank { account.optString("nickname", "QQ 听友") }
        return PlatformProfile(platform, uid, nickname, PlatformLoginClient.safeAvatar(ExtendedJson.text(info, "headpic", "avatar")))
    }
    override fun playlists(page: Int): PlatformPage<PlatformPlaylist> {
        requireAccount(); require(page >= 0)
        val rows = if (page == 0) module("music.musicasset.PlaylistBaseRead", "GetPlaylistByUin", JSONObject().put("uin", uid), signed = true)
            .optJSONArray("v_playlist") ?: error("QQ 音乐未返回账号歌单") else JSONArray()
        val items = ExtendedJson.objects(rows).mapNotNull { row ->
            val dir = ExtendedJson.text(row, "dirId", "dirid")
            val favorite = dir == "201"
            val id = if (favorite) "201" else ExtendedJson.text(row, "tid", "dirId")
            if (id.isBlank() || id == "0") null else PlatformPlaylist(platform, id,
                ExtendedJson.text(row, "dirName", "diss_name", "title").ifBlank { "未命名歌单" },
                row.optInt("songNum", row.optInt("song_num")), ExtendedJson.text(row, "picurl", "cover"), favorite, true, dir.ifBlank { id })
        }
        val collected = get("/fav/fcgi-bin/fcg_get_profile_order_asset.fcg", mapOf("ct" to "20", "cid" to "205360956",
            "userid" to uid, "reqtype" to "3", "sin" to (page * 100).toString(), "ein" to ((page + 1) * 100).toString()))
            .optJSONObject("data") ?: error("QQ 音乐未返回收藏歌单数据")
        val saved = collected.optJSONArray("cdlist") ?: error("QQ 音乐未返回收藏歌单列表")
        val combined = items + ExtendedJson.objects(saved).mapNotNull { row ->
            val id = ExtendedJson.text(row, "dissid", "tid"); if (id.isBlank()) null else PlatformPlaylist(platform, id,
                ExtendedJson.text(row, "dissname", "diss_name"), row.optInt("songnum"), ExtendedJson.text(row, "logo", "picurl"))
        }
        return PlatformPage(combined.distinctBy { it.id }, (page + 1) * 100 < collected.optInt("totaldiss", saved.length()))
    }
    override fun tracks(playlist: PlatformPlaylist, page: Int): PlatformPage<PlatformTrack> {
        val param = JSONObject().put("disstid", playlist.id.toLongOrNull() ?: playlist.id).put("dirid", if (playlist.favorites) 201 else 0)
            .put("song_begin", page * 100).put("song_num", 100).put("tag", 1)
        if (playlist.favorites) {
            requireAccount()
            param.put("disstid", 0).put("uin", uid).put("enc_host_uin", account.optString("encrypt_uin").ifBlank {
                Base64.getEncoder().encodeToString(("\u0000\u0000\u0000" + uid).toByteArray())
            })
        }
        val data = module("music.srfDissInfo.DissInfo", "CgiGetDiss", param, signed = playlist.owned)
        val rows = data.optJSONArray("songlist") ?: error("QQ 音乐未返回歌单歌曲")
        return PlatformPage(ExtendedJson.objects(rows).mapNotNull(ExtendedJson::qqTrack), rows.length() == 100)
    }
    override fun search(keyword: String, page: Int): PlatformPage<PlatformTrack> {
        require(page >= 0 && keyword.isNotBlank())
        val data = try {
            get("/soso/fcgi-bin/search_for_qq_cp", mapOf("w" to keyword, "n" to "30", "p" to (page + 1).toString(), "g_tk" to "5381"), false)
                .optJSONObject("data")?.optJSONObject("song") ?: error("QQ 音乐未返回搜索数据")
        } catch (_: Exception) {
            module("music.adsense.SearchCgiService", "DoSearchForQmicMusic", JSONObject().put("search_type", 0).put("query", keyword)
                .put("page_num", page + 1).put("num_per_page", 30), signed = true, authenticated = false)
                .optJSONObject("body")?.optJSONObject("song") ?: error("QQ 音乐搜索暂不可用")
        }
        val rows = data.optJSONArray("list") ?: error("QQ 音乐搜索结果格式错误")
        return PlatformPage(ExtendedJson.objects(rows).mapNotNull(ExtendedJson::qqTrack), (page + 1) * 30 < data.optInt("totalnum", rows.length()))
    }
    override fun details(tracks: List<PlatformTrack>): List<PlatformTrack> = tracks.map { track ->
        val data = module("music.pf_song_detail_svr", "get_song_detail_yqq", JSONObject().put("song_type", 0).put("song_mid", track.id), authenticated = false)
        data.optJSONObject("track_info")?.let(ExtendedJson::qqTrack) ?: track
    }
    override fun charts(): List<PlatformChart> {
        val data = module("music.musicToplist.Toplist", "GetAll", JSONObject(), authenticated = false)
        return ExtendedJson.objects(data.optJSONArray("group")).flatMap { ExtendedJson.objects(it.optJSONArray("toplist")) }.mapNotNull { row ->
            val id = ExtendedJson.text(row, "topId", "topid"); if (id.isBlank()) null else
                PlatformChart(platform, id, ExtendedJson.text(row, "title", "name"), ExtendedJson.text(row, "frontPicUrl", "headPicUrl"))
        }.distinctBy { it.id }
    }
    override fun chartSongs(chart: PlatformChart, page: Int, limit: Int): PlatformPage<PlatformTrack> {
        val data = module("musicToplist.ToplistInfoServer", "GetDetail", JSONObject().put("topId", chart.id.toLong())
            .put("offset", page * limit).put("num", limit).put("period", ""), authenticated = false)
        val rows = data.optJSONArray("songInfoList") ?: data.optJSONArray("songlist") ?: error("QQ 音乐未返回榜单歌曲")
        val total = data.optJSONObject("data")?.optInt("totalNum") ?: data.optInt("totalNum", rows.length())
        return PlatformPage(ExtendedJson.objects(rows).mapNotNull(ExtendedJson::qqTrack), (page + 1) * limit < total)
    }
    override fun recommendations(page: Int, radio: Boolean): List<PlatformTrack> {
        requireAccount()
        val data = if (radio) module("music.radioProxy.MbTrackRadioSvr", "get_radio_track", JSONObject(), client = 19)
        else {
            val feed = module("music.recommend.RecommendFeed", "get_recommend_feed", JSONObject().put("direction", 0).put("page", page + 1)
                .put("v_cache", JSONArray()).put("v_uniq", JSONArray()).put("s_num", 0), client = 19)
            val card = ExtendedJson.objects(feed.optJSONArray("v_shelf")).flatMap { ExtendedJson.objects(it.optJSONArray("v_niche")) }
                .flatMap { ExtendedJson.objects(it.optJSONArray("v_card")) }.firstOrNull { it.optString("subtype") == "510" }
                ?: error("QQ 音乐暂未返回每日推荐")
            module("music.srfDissInfo.DissInfo", "CgiGetDiss", JSONObject().put("disstid", card.get("id")).put("dirid", 0)
                .put("song_begin", 0).put("song_num", 50).put("tag", 1), client = 19)
        }
        val rows = ExtendedJson.array(data, "songlist", "tracks", "track", "songList", "VecSongs") ?: error("QQ 音乐暂未返回推荐歌曲")
        return ExtendedJson.objects(rows).mapNotNull(ExtendedJson::qqTrack)
    }
    override fun stream(track: PlatformTrack, quality: AudioQuality): PlatformStream {
        requireAccount()
        val prefix = when (quality) { AudioQuality.HIRES -> "RS01"; AudioQuality.LOSSLESS -> "F000"; AudioQuality.HIGH -> "M800"; else -> "M500" }
        val ext = if (quality == AudioQuality.HIRES || quality == AudioQuality.LOSSLESS) "flac" else "mp3"
        val data = module("music.vkey.GetVkey", "UrlGetVkey", JSONObject().put("uin", uid).put("guid", "10000000")
            .put("songmid", JSONArray().put(track.id)).put("songtype", JSONArray().put(0)).put("ctx", 0).put("loginflag", 1)
            .put("platform", "20").put("xcdn", 1).put("filename", JSONArray().put("$prefix${track.fileId.ifBlank { track.id }}.$ext")), signed = true)
        val path = data.optJSONArray("midurlinfo")?.optJSONObject(0)?.optString("purl").orEmpty()
        require(path.isNotBlank()) { "QQ 音乐未提供当前歌曲或音质的播放权限" }
        val base = data.optJSONArray("sip")?.optString(0).orEmpty().ifBlank { "https://isure.stream.qqmusic.qq.com/" }
        return PlatformStream(java.net.URL(java.net.URL(base), path).toString(), notice = "QQ 音乐内置音源 · 请求${quality.label}",
            headers = PlatformAudioTransport.headers(platform))
    }
    override fun lyrics(track: PlatformTrack): String {
        val json = get("/lyric/fcgi-bin/fcg_query_lyric_new.fcg", mapOf("songmid" to track.id, "g_tk" to "5381", "nobase64" to "1"), false)
        return json.optString("lyric")
    }
    override fun setFavorite(track: PlatformTrack, favorite: Boolean, library: PlatformLibrary) {
        requireAccount()
        val dir = library.favoritePlaylist?.listId ?: error("尚未读取 QQ 音乐的喜欢歌单")
        val values = if (favorite) mapOf("midlist" to track.id, "typelist" to "13", "dirid" to dir, "addtype" to "", "formsender" to "4", "utf8" to "1")
        else mapOf("loginUin" to uid, "uin" to uid, "dirid" to dir, "ids" to track.audioId,
            "source" to "103", "types" to "3", "formsender" to "4", "flag" to "2", "utf8" to "1", "from" to "3")
        require(favorite || track.audioId.toLongOrNull()?.let { it > 0 } == true) { "QQ 曲目详情缺少数字 ID，请刷新后重试" }
        get(if (favorite) "/splcloud/fcgi-bin/fcg_music_add2songdir.fcg" else "/qzone/fcg-bin/fcg_music_delbatchsong.fcg",
            values + ("g_tk" to PlatformHttp.hash33(key).toString()))
    }
    override fun comments(track: PlatformTrack, page: Int, hot: Boolean): CommentPage {
        val resolved = if (track.audioId.toLongOrNull()?.let { it > 0 } == true) track else details(listOf(track)).first()
        require(resolved.audioId.toLongOrNull()?.let { it > 0 } == true) { "QQ 曲目详情缺少评论 ID" }
        val result = get("/base/fcgi-bin/fcg_global_comment_h5.fcg", mapOf("biztype" to "1", "topid" to resolved.audioId,
            "cmd" to if (hot) "6" else "8", "pagenum" to page.toString(), "pagesize" to "20", "reqtype" to "2", "cid" to "205360772"))
        val data = result.optJSONObject(if (hot) "hot_comment" else "comment") ?: result.optJSONObject("comment") ?: error("QQ 未返回评论列表")
        val total = data.optLong("commenttotal")
        val rows = ExtendedJson.objects(data.optJSONArray("commentlist"))
        val items = rows.map { row -> PlatformComment(ExtendedJson.text(row, "commentid", "rootcommentid"), row.optString("rootcommentnick").removePrefix("@"),
            row.optString("rootcommentcontent").replace("\\n", "\n"), PlatformLoginClient.safeAvatar(row.optString("avatarurl")), row.optLong("praisenum"),
            row.optLong("time") * 1000, resourceId = resolved.audioId) }
        return CommentPage(items, (page + 1) * 20 < total, total)
    }
    override fun postComment(track: PlatformTrack, text: String, reply: PlatformComment?): PlatformComment? {
        requireAccount(); require(reply == null) { "QQ 评论回复暂未接入" }; require(text.trim().length in 1..300)
        val id = if (track.audioId == "0" || track.audioId.isBlank()) details(listOf(track)).first().audioId else track.audioId
        get("/base/fcgi-bin/fcg_global_comment_h5.fcg", mapOf("g_tk" to PlatformHttp.hash33(key).toString(), "loginUin" to uid,
            "hostUin" to "0", "inCharset" to "utf8", "outCharset" to "utf8", "cmd" to "1", "reqtype" to "2", "biztype" to "1", "topid" to id, "content" to text.trim()))
        return null
    }
    override fun likeComment(track: PlatformTrack, comment: PlatformComment, liked: Boolean): CommentLikeResult {
        requireAccount()
        get("/base/fcgi-bin/fcg_global_comment_praise_h5.fcg", mapOf("g_tk" to PlatformHttp.hash33(key).toString(), "loginUin" to uid,
            "cmd" to if (liked) "1" else "2", "reqtype" to "2", "commentid" to comment.id))
        return CommentLikeResult(liked)
    }
    companion object {
        fun sign(raw: String): String {
            val bytes = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
            val hex = bytes.joinToString("") { "%02X".format(it) }
            fun pick(indices: List<Int>) = indices.mapNotNull { hex.getOrNull(it) }.joinToString("")
            val salt = intArrayOf(89,39,179,150,218,82,58,252,177,52,186,123,120,64,242,133,143,161,121,179)
            val mixed = bytes.mapIndexed { index, value -> (value.toInt() xor salt[index]).toByte() }.toByteArray()
            return ("zzc" + pick(listOf(23,14,6,36,16,40,7,19)) + Base64.getEncoder().encodeToString(mixed).replace(Regex("[/\\\\+=]"), "") +
                pick(listOf(16,1,32,12,19,27,8,5))).lowercase(java.util.Locale.ROOT)
        }
    }
}
