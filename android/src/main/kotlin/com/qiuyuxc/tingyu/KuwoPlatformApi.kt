package com.qiuyuxc.tingyu

import org.json.JSONArray
import org.json.JSONObject

internal class KuwoPlatformApi(private val session: String = "", private val transport: PlatformHttpTransport = PlatformHttp.transport) : ExtendedPlatformApi {
    override val platform = MusicPlatform.KUWO
    private val account = if (session.isBlank()) JSONObject() else JSONObject(session)
    private val uid get() = account.optString("userid")
    private val sid get() = listOf("sid", "websid").map { account.optString(it) }.firstOrNull {
        it.isNotBlank() && it != "0" && it.length <= 1024 && it.none { ch -> ch.isWhitespace() || ch.isISOControl() || ch == ';' }
    }.orEmpty()
    private val cookie get() = if (uid.isBlank() || sid.isBlank()) "" else "userid=$uid; sid=$sid; websid=$sid"
    private fun requireAccount() { require(uid.toLongOrNull()?.let { it > 0 } == true && sid.isNotBlank()) { "酷我登录已失效，请重新登录" } }
    private fun get(url: String, authenticated: Boolean = false): JSONObject {
        val response = transport.execute(PlatformHttpRequest(url, cookie = if (authenticated) cookie else "", headers = mapOf("Referer" to "https://www.kuwo.cn/")))
        return response.json()
    }
    private fun mobile(path: String, authenticated: Boolean = false): JSONObject {
        val result = get("https://m.kuwo.cn/newh5app/wapi/api/www/$path", authenticated)
        ExtendedJson.checked(result, "酷我", 200)
        return result
    }
    override fun profile(): PlatformProfile {
        requireAccount()
        // The website supplied the identity; this route only checks access to its account feed.
        val result = mobile("rcm/index/playlist?loginUid=${PlatformHttp.encode(uid)}&loginSid=${PlatformHttp.encode(sid)}", true)
        require(result.optJSONObject("data")?.optJSONArray("list") != null) { "酷我未确认登录授权，请完成平台验证后重试" }
        return PlatformProfile(platform, uid, account.optString("nickname").ifBlank { account.optString("username").ifBlank { "酷我听友" } },
            PlatformLoginClient.safeAvatar(account.optString("avatar")))
    }
    override fun playlists(page: Int): PlatformPage<PlatformPlaylist> {
        requireAccount(); if (page > 0) return PlatformPage(emptyList(), false)
        val result = mobile("rcm/index/playlist?loginUid=${PlatformHttp.encode(uid)}&loginSid=${PlatformHttp.encode(sid)}", true)
        val rows = result.optJSONObject("data")?.optJSONArray("list") ?: error("酷我未返回账号歌单列表")
        return PlatformPage(ExtendedJson.objects(rows).mapNotNull { row ->
            val id = ExtendedJson.text(row, "id", "pid"); if (id.isBlank()) null else PlatformPlaylist(platform, id,
                ExtendedJson.text(row, "name", "title"), row.optInt("total", row.optInt("musicNum")), ExtendedJson.text(row, "img", "pic"),
                favorites = false,
                owned = ExtendedJson.text(row, "uid", "userId", "userid") == uid)
        }.distinctBy { it.id }, false)
    }
    private fun songs(path: String, page: Int, pageSize: Int = 30): PlatformPage<PlatformTrack> {
        val data = mobile(path).optJSONObject("data") ?: error("酷我未返回歌曲数据")
        val rows = data.optJSONArray("musicList") ?: error("酷我未返回歌曲列表")
        val total = data.optInt("total", data.optInt("totalNum", -1))
        return PlatformPage(ExtendedJson.objects(rows).mapNotNull(ExtendedJson::kuwoTrack),
            if (total >= 0) (page + 1) * pageSize < total else rows.length() == pageSize)
    }
    override fun tracks(playlist: PlatformPlaylist, page: Int) = songs("playlist/playListInfo?pid=${PlatformHttp.encode(playlist.id)}&pn=${page + 1}&rn=30", page)
    override fun search(keyword: String, page: Int): PlatformPage<PlatformTrack> {
        val json = get("https://search.kuwo.cn/r.s?all=${PlatformHttp.encode(keyword)}&pn=$page&rn=30&ft=music&encoding=utf8&rformat=json&vermerge=1")
        val rows = json.optJSONArray("abslist") ?: error("酷我未返回搜索结果")
        val total = json.optInt("TOTAL", rows.length())
        return PlatformPage(ExtendedJson.objects(rows).mapNotNull(ExtendedJson::kuwoTrack), (page + 1) * 30 < total)
    }
    override fun charts(): List<PlatformChart> {
        val result = mobile("bang/bang/bangMenu")
        return ExtendedJson.objects(result.optJSONArray("data")).flatMap { ExtendedJson.objects(it.optJSONArray("list")) }.mapNotNull { row ->
            val id = ExtendedJson.text(row, "sourceid", "id"); if (id.isBlank()) null else PlatformChart(platform, id, row.optString("name"), row.optString("pic"))
        }.distinctBy { it.id }
    }
    override fun chartSongs(chart: PlatformChart, page: Int, limit: Int) = songs("bang/bang/musicList?bangId=${PlatformHttp.encode(chart.id)}&pn=${page + 1}&rn=$limit", page, limit)
    override fun recommendations(page: Int, radio: Boolean): List<PlatformTrack> {
        val json = if (session.isNotBlank()) {
            requireAccount()
            mobile("rcm/index/playlist?loginUid=${PlatformHttp.encode(uid)}&loginSid=${PlatformHttp.encode(sid)}", true)
        } else mobile("classify/playlist/getRcmPlayList?pn=${page + 1}&rn=12&order=hot")
        val data = json.optJSONObject("data")
        val rows = data?.optJSONArray("list") ?: data?.optJSONArray("data") ?: json.optJSONArray("data")
        val playlists = ExtendedJson.objects(rows)
        val selected = playlists.getOrNull(page % playlists.size.coerceAtLeast(1)) ?: error("酷我暂未返回推荐歌单")
        val id = ExtendedJson.text(selected, "id", "pid"); require(id.isNotBlank())
        return tracks(PlatformPlaylist(platform, id, selected.optString("name"), 0), 0).items
    }
    override fun stream(track: PlatformTrack, quality: AudioQuality): PlatformStream {
        val result = get("https://www.kuwo.cn/api/v1/www/music/playUrl?mid=${PlatformHttp.encode(track.id)}&type=music&httpsStatus=1", session.isNotBlank())
        val url = result.optJSONObject("data")?.optString("url").orEmpty()
        require(url.isNotBlank()) { "酷我未提供这首歌的播放权限" }
        return PlatformStream(url, notice = "酷我内置音源 · 实际音质由平台返回", headers = PlatformAudioTransport.headers(platform))
    }
    override fun lyrics(track: PlatformTrack): String {
        val result = get("https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=${PlatformHttp.encode(track.id)}")
        val rows = result.optJSONObject("data")?.optJSONArray("lrclist") ?: return ""
        return ExtendedJson.objects(rows).joinToString("\n") { row ->
            val ms = ((row.optString("time").toDoubleOrNull() ?: 0.0) * 1000).toLong()
            "[%02d:%02d.%03d]%s".format(ms / 60000, ms / 1000 % 60, ms % 1000, row.optString("lineLyric"))
        }
    }
    override fun comments(track: PlatformTrack, page: Int, hot: Boolean): CommentPage {
        val type = if (hot) "get_rec_comment" else "get_comment"
        val json = get("https://ncomment.kuwo.cn/com.s?f=web&type=$type&aapiver=1&prod=kwplayer_ar_10.5.2.0&digest=15&sid=${PlatformHttp.encode(track.id)}&start=${page * 20}&msgflag=1&count=20&newver=3&uid=0")
        ExtendedJson.checked(json, "酷我评论", 200)
        val total = json.optLong(if (hot) "hot_comments_counts" else "comments_counts")
        val rows = json.optJSONArray(if (hot) "hot_comments" else "comments")
        val items = ExtendedJson.objects(rows).map { row -> PlatformComment(row.optString("id"), row.optString("u_name"), row.optString("msg"),
            PlatformLoginClient.safeAvatar(row.optString("u_pic")), row.optLong("like_num"), row.optLong("time") * 1000, authorId = row.optString("u_id")) }
        return CommentPage(items, (page + 1) * 20 < total, total)
    }
}
