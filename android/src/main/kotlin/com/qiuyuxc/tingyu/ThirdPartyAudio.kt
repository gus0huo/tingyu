package com.qiuyuxc.tingyu

import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** 官方音源因权限不可用时的降级来源。实现不内置任何未授权源地址。 */
internal interface AudioFallback {
    /** 按标题/歌手/时长匹配第三方音源；不匹配返回 null，维持原有报错。 */
    fun resolve(track: PlatformTrack): FallbackStream?
}

/**
 * 第三方音源的解析结果。
 *
 * @param bitrate 码率（bps，如 320_000），0 表示未知。
 * @param ext 音频格式后缀（mp3 / flac 等）。
 * @param headers 播放该 URL 使用的请求头；null = 使用中性默认值。
 */
internal data class FallbackStream(
    val url: String,
    val bitrate: Int = 0,
    val ext: String = "",
    val headers: Map<String, String>? = null,
)

internal object ThirdPartyAudio {
    /** 设置页绑定实现后启用；null = 功能关闭，行为与原版完全一致。 */
    @Volatile
    var provider: AudioFallback? = null

    /** 试听片段也视为权限不足并触发降级。 */
    @Volatile
    var fallbackOnTrial: Boolean = true

    /** 中性请求头：不携带任何平台 Referer。 */
    private val NEUTRAL_HEADERS =
        mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36")

    /** 匹配缓存：track.key → 第三方结果，避免反复搜索与误匹配。 */
    private val resolved = ConcurrentHashMap<String, FallbackStream>()

    fun resolve(track: PlatformTrack): FallbackStream? {
        resolved[track.key]?.let { return it }
        val hit = provider?.resolve(track) ?: return null
        if (!valid(hit.url)) return null
        resolved[track.key] = hit
        return hit
    }

    /** 把第三方结果包装成播放管线消费的 PlatformStream。 */
    fun wrap(fb: FallbackStream): PlatformStream =
        PlatformStream(
            url = fb.url,
            trial = false,
            quality = null,
            bitrate = fb.bitrate,
            format = fb.ext.lowercase(),
            notice = "第三方音源",
            headers = fb.headers ?: NEUTRAL_HEADERS,
        )

    /** 与 PlatformStream 的 init 校验保持一致，坏地址不缓存、不替换原有报错。 */
    private fun valid(url: String): Boolean =
        runCatching {
                val address = URL(url)
                address.protocol in setOf("https", "http") &&
                    address.userInfo == null &&
                    address.port in setOf(-1, 80, 443) &&
                    address.host.isNotBlank()
            }
            .getOrDefault(false)
}

/** 第三方歌曲匹配规则：归一化标题、歌手交集、时长偏差容忍。 */
internal object TrackMatcher {
    /** 括号后缀噪声：Live、Remaster、版本标注、feat 等。 */
    private val bracketNoise =
        Regex(
            """\s*[($$](?:live|remaster(?:ed)?(?:\s*\d{4})?|mono|stereo|acoustic|unplugged|demo|edit|version|ver\.?|feat\.?[^)$$]*|翻唱|现场|伴奏)[^)\]]*[)\]]""",
            RegexOption.IGNORE_CASE,
        )

    /** 连字符后缀噪声：- Remastered、- Single Version 等。 */
    private val suffixNoise =
        Regex(
            """\s*-\s*(?:remaster(?:ed)?(?:\s*\d{4})?|live|single version|album version)\s*$""",
            RegexOption.IGNORE_CASE,
        )

    fun normalizeTitle(title: String): String {
        var text = title.trim().lowercase()
        while (true) {
            val next = suffixNoise.replace(bracketNoise.replace(text, ""), "")
            if (next == text) break
            text = next
        }
        return text.replace(Regex("""\s+"""), " ").trim(' ', '-', '—')
    }

    fun sameArtist(a: String, b: String): Boolean {
        val left = splitArtists(a)
        val right = splitArtists(b)
        return left.isNotEmpty() && right.isNotEmpty() && left.intersect(right).isNotEmpty()
    }

    /** 时长偏差在容忍范围内视为同一首；缺失时长不做限制。 */
    fun closeDuration(officialMs: Long, candidateMs: Long, toleranceMs: Long = 3000): Boolean {
        if (officialMs <= 0 || candidateMs <= 0) return true
        return abs(officialMs - candidateMs) <= toleranceMs
    }

    /** 三条规则全部通过才算匹配成功。 */
    fun matches(
        track: PlatformTrack,
        candidateTitle: String,
        candidateArtist: String,
        candidateMs: Long,
    ): Boolean =
        normalizeTitle(track.title) == normalizeTitle(candidateTitle) &&
            sameArtist(track.artist, candidateArtist) &&
            closeDuration(track.durationMs, candidateMs)

    private fun splitArtists(value: String): Set<String> =
        value.split(Regex("""[/、,&]""")).map { normalizeTitle(it) }.filter { it.isNotBlank() }.toSet()
}