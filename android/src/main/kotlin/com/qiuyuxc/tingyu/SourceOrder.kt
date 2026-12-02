package com.qiuyuxc.tingyu

internal object SourceOrder {
    fun candidates(preferred: String, enabled: List<String>, builtin: Boolean): List<String> {
        val scripts = enabled.distinct().filter { it != "builtin" }
        return if (preferred == "builtin") (if (builtin) listOf("builtin") else emptyList()) + scripts
        else scripts.filter { it == preferred } + scripts.filterNot { it == preferred } +
            if (builtin) listOf("builtin") else emptyList()
    }
}

internal enum class OnlineFailureKind { AUTH, RIGHTS, ORDINARY }

/** Only exhausted songs count, never individual failed sources. */
internal class PlaybackSkipPolicy {
    private var failures = 0
    private var rights = 0
    private val visited = mutableSetOf<String>()
    fun reset() { failures = 0; rights = 0; visited.clear() }
    fun shouldSkip(kind: OnlineFailureKind, key: String, hasNext: Boolean): Boolean {
        failures++
        rights = if (kind == OnlineFailureKind.RIGHTS) rights + 1 else 0
        val firstVisit = visited.add(key)
        return hasNext && firstVisit && kind != OnlineFailureKind.AUTH && rights < 3 && failures <= 8
    }
}

internal data class CrossMatch(val track: AudioTrack, val sameVersion: Boolean, val score: Int)

internal object CrossTrackMatcher {
    private val versions = Regex("live|现场|演唱会|翻唱|cover|伴奏|instrumental|remix|重混|acoustic|不插电|demo|重制|remaster", RegexOption.IGNORE_CASE)
    private val versionBrackets = Regex("[（(【\\[][^（()）】\\]]*(?:${versions.pattern})[^（()）】\\]]*[)）】\\]]", RegexOption.IGNORE_CASE)
    private fun normalize(value: String) = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
        .lowercase(java.util.Locale.ROOT).replace(Regex("[\\p{P}\\p{S}\\s]+"), "")
    private fun title(value: String) = normalize(Regex("\\s*[-—–]\\s*(?:${versions.pattern}).*$", RegexOption.IGNORE_CASE)
        .replace(versionBrackets.replace(value, ""), ""))
    private fun version(value: String) = versions.findAll(value).map { normalize(it.value) }.sorted().toList()
    fun rank(original: AudioTrack, candidates: List<AudioTrack>): List<CrossMatch> = candidates
        .distinctBy { it.key }.filter { title(original.title).isNotEmpty() && title(it.title) == title(original.title) }
        .map { track ->
            val artist = normalize(original.artist).isNotEmpty() && normalize(original.artist) == normalize(track.artist)
            val duration = original.durationMs > 0 && track.durationMs > 0 && kotlin.math.abs(original.durationMs - track.durationMs) <= 6000
            val same = artist && duration && version(original.title) == version(track.title)
            CrossMatch(track, same, (if (same) 100 else 0) + (if (artist) 20 else 0) +
                (if (normalize(original.title) == normalize(track.title)) 10 else 0) +
                (if (normalize(original.album) == normalize(track.album)) 3 else 0))
        }.sortedByDescending { it.score }
}
