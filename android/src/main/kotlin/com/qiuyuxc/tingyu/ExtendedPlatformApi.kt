package com.qiuyuxc.tingyu

import org.json.JSONArray
import org.json.JSONObject

/** Operations are exposed only when the corresponding platform has an implemented protocol. */
internal interface ExtendedPlatformApi {
    val platform: MusicPlatform
    fun profile(): PlatformProfile
    fun playlists(page: Int): PlatformPage<PlatformPlaylist>
    fun tracks(playlist: PlatformPlaylist, page: Int): PlatformPage<PlatformTrack>
    fun search(keyword: String, page: Int): PlatformPage<PlatformTrack>
    fun charts(): List<PlatformChart>
    fun chartSongs(chart: PlatformChart, page: Int, limit: Int): PlatformPage<PlatformTrack>
    fun recommendations(page: Int, radio: Boolean): List<PlatformTrack>
    fun details(tracks: List<PlatformTrack>): List<PlatformTrack> = tracks
    fun hotSearch(): List<String> = emptyList()
    fun membership(): PlatformMembership = PlatformMembership("平台未提供可核验的会员资料", null)
    fun stream(track: PlatformTrack, quality: AudioQuality): PlatformStream
    fun lyrics(track: PlatformTrack): String
    fun setFavorite(track: PlatformTrack, favorite: Boolean, library: PlatformLibrary) {
        error("${platform.shortName}暂未接入收藏写入，请在平台 App 操作后刷新")
    }
    fun comments(track: PlatformTrack, page: Int, hot: Boolean): CommentPage {
        error("${platform.shortName}暂未接入评论读取")
    }
    fun postComment(track: PlatformTrack, text: String, reply: PlatformComment?): PlatformComment? {
        error("${platform.shortName}暂未接入评论发表或回复")
    }
    fun likeComment(track: PlatformTrack, comment: PlatformComment, liked: Boolean): CommentLikeResult {
        error("${platform.shortName}暂未接入评论点赞")
    }
    companion object {
        fun create(platform: MusicPlatform, session: String, transport: PlatformHttpTransport = PlatformHttp.transport): ExtendedPlatformApi = when (platform) {
            MusicPlatform.QQ -> QqPlatformApi(session, transport)
            MusicPlatform.KUWO -> KuwoPlatformApi(session, transport)
            MusicPlatform.QISHUI -> QishuiPlatformApi(session, transport)
            else -> error("该平台使用现有原生接口")
        }
    }
}

internal object ExtendedJson {
    fun displayText(value: String): String = value.replace("&nbsp;", " ").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    fun objects(array: JSONArray?): List<JSONObject> = (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }
    fun array(json: JSONObject, vararg keys: String): JSONArray? = keys.firstNotNullOfOrNull { json.optJSONArray(it) }
    fun text(json: JSONObject, vararg keys: String): String = keys.firstNotNullOfOrNull {
        json.opt(it)?.takeUnless { value -> value == JSONObject.NULL }?.toString()?.takeIf(String::isNotBlank)
    }.orEmpty()
    fun qqTrack(raw: JSONObject): PlatformTrack? {
        val row = raw.optJSONObject("track_info") ?: raw.optJSONObject("songInfo") ?: raw.optJSONObject("songInfoDetail") ?: raw.optJSONObject("track") ?: raw
        val audio = ExtraPlatformCatalog.qqTrack(row) ?: return null
        val pay = row.optJSONObject("pay")
        val access = when (pay?.optInt("pay_play", pay.optInt("payplay", -1))) {
            0 -> TrackAccess.FREE; 1 -> TrackAccess.VIP; else -> TrackAccess.UNKNOWN
        }
        val files = row.optJSONObject("file") ?: JSONObject()
        val qualities = listOf("size_128mp3" to AudioQuality.STANDARD, "size_320mp3" to AudioQuality.HIGH,
            "size_flac" to AudioQuality.LOSSLESS, "size_hires" to AudioQuality.HIRES).mapNotNull { (field, quality) ->
            if (files.optLong(field) > 0) QualityAccess(quality, TrackAccess.UNKNOWN) else null
        }
        return PlatformTrack(MusicPlatform.QQ, audio.id, audio.title, audio.artist, audio.album, audio.cover, audio.durationMs,
            audio.musicInfo.optString("albumMid"), audio.musicInfo.optString("songId"), audio.musicInfo.optString("strMediaMid"), access, qualities)
    }
    fun kuwoTrack(row: JSONObject): PlatformTrack? {
        val id = text(row, "rid", "musicrid", "MUSICRID", "id").removePrefix("MUSIC_")
        if (id.toLongOrNull()?.let { it > 0 } != true) return null
        val title = displayText(text(row, "name", "SONGNAME")); if (title.isBlank()) return null
        return PlatformTrack(MusicPlatform.KUWO, id, title, displayText(text(row, "artist", "ARTIST")), displayText(text(row, "album", "ALBUM")),
            text(row, "pic", "albumpic", "web_albumpic"), text(row, "duration", "DURATION").toLongOrNull()?.times(1000) ?: 0,
            access = if (row.optBoolean("isListenFee", false)) TrackAccess.VIP else TrackAccess.UNKNOWN)
    }
    fun qishuiTrack(raw: JSONObject): PlatformTrack? {
        val entity = raw.optJSONObject("entity") ?: raw
        val row = entity.optJSONObject("track_wrapper")?.optJSONObject("track") ?: entity.optJSONObject("track")
            ?: entity.optJSONObject("media")?.optJSONObject("track_entity") ?: entity.optJSONObject("track_entity") ?: entity
        val audio = ExtraPlatformCatalog.qishuiTrack(row) ?: return null
        val vip = row.optJSONObject("label_info")?.optBoolean("only_vip_playable") == true ||
            row.optJSONObject("commerce_info")?.optBoolean("only_vip_playable") == true
        return PlatformTrack(MusicPlatform.QISHUI, audio.id, audio.title, audio.artist, audio.album, audio.cover, audio.durationMs,
            access = if (vip) TrackAccess.VIP else TrackAccess.UNKNOWN)
    }
    fun checked(json: JSONObject, platform: String, success: Int = 0): JSONObject {
        val code = json.optInt("code", Int.MIN_VALUE)
        if (code in setOf(1000, 104009, 301, 401)) error("${platform}登录已失效，请重新登录")
        require(code == success) { "${platform}接口返回错误（$code）" }
        return json
    }
}
