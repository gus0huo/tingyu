package com.qiuyuxc.tingyu

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class LxPluginTest {
    @Test fun onlySupportedPlatformsCanBeDeclaredOrSelected() {
        assertEquals(listOf("wy", "kg"), LxSource.PLATFORMS.keys.toList())
        assertEquals(listOf("netease", "kugou"), MusicPlatform.entries.map { it.id })
        val mixed = JSONObject("""{"wy":{"actions":["musicUrl"],"qualitys":["128k"]},"unsupported":{"actions":["musicUrl"],"qualitys":["128k"]}}""")
        assertEquals(setOf("wy"), LxSource.supportedSources(mixed).keys().asSequence().toSet())
        assertNull(LxSource.quality(mixed, "unsupported", "128k"))
        val stored = LxSource("id", "plugin", "1", "", "", sources = mixed)
        assertEquals(setOf("wy"), LxSource.fromJson(stored.json()).sources.keys().asSequence().toSet())
    }

    @Test fun removedPlatformsNeverReappearAsLocalHistoryItems() {
        val old = JSONObject("""{"key":"platform:retired:42","title":"Song","platform":"retired","id":"42"}""")
        assertThrows(IllegalArgumentException::class.java) { HeardSong.from(old) }
        assertEquals(MusicPlatform.NETEASE, HeardSong.from(old.put("platform", "netease")).platform)
        assertNull(HeardSong.from(old.put("platform", JSONObject.NULL)).platform)
    }
    @Test fun sourceOrderingKeepsPreferredThenOtherScriptsThenBuiltin() {
        assertEquals(listOf("b", "a", "builtin"), SourceOrder.candidates("b", listOf("a", "b", "a"), true))
        assertEquals(listOf("builtin", "a", "b"), SourceOrder.candidates("builtin", listOf("a", "b"), true))
        assertEquals(listOf("a", "builtin"), SourceOrder.candidates("disabled", listOf("a"), true))
        assertEquals(listOf("a"), SourceOrder.candidates("builtin", listOf("a"), false))
    }
    @Test fun importPreservesRawScriptAndRequiresMetadataAndBoundedUtf8() {
        val raw = "/*\n * @name 测试音源\n * @version 1.0\n */\nconst x = '中文';"
        assertEquals(raw, LxSource.read(("\uFEFF" + raw).toByteArray().inputStream()))
        val parsed = LxSource.parse(raw)
        assertEquals("测试音源", parsed.name); assertEquals(64, parsed.id.length)
        assertEquals(parsed.id, LxSource.parse(raw).id)
        assertThrows(Exception::class.java) { LxSource.parse("console.log('missing header')") }
        assertThrows(Exception::class.java) { LxSource.read(byteArrayOf(0xc3.toByte(), 0x28).inputStream()) }
        assertThrows(Exception::class.java) { LxSource.read(ByteArray(LxSource.MAX_BYTES + 1).inputStream()) }
    }
    @Test fun capabilityAndQualityNeverUseUndeclaredPlatformOrRaisePreference() {
        val sources = JSONObject("""{"wy":{"actions":["musicUrl"],"qualitys":["128k","flac"]},"kg":{"actions":["lyric"],"qualitys":["128k"]}}""")
        assertEquals("128k", LxSource.quality(sources, "wy", "320k"))
        assertEquals("flac", LxSource.quality(sources, "wy", "flac24bit"))
        assertNull(LxSource.quality(sources, "kg", "128k")); assertNull(LxSource.quality(sources, "unsupported", "flac"))
    }
    @Test fun lyricsAndLiveVersionsNeverOutrankAnIdenticalRecording() {
        val original = AudioTrack("wy", "1", "歌名", "歌手", durationMs = 180000)
        val live = AudioTrack("kg", "2", "歌名 (Live)", "歌手", durationMs = 180000)
        val studio = AudioTrack("kg", "3", "歌名", "歌手", durationMs = 186000)
        val wrong = AudioTrack("kg", "4", "另一首", "歌手", durationMs = 180000)
        val result = CrossTrackMatcher.rank(original, listOf(live, studio, wrong, studio))
        assertEquals(listOf("3", "2"), result.map { it.track.id })
        assertTrue(result.first().sameVersion); assertFalse(result.last().sameVersion)
        assertFalse(CrossTrackMatcher.rank(original, listOf(studio.copy(durationMs = 186001))).single().sameVersion)
        assertFalse(CrossTrackMatcher.rank(original, listOf(studio.copy(artist = "翻唱者"))).single().sameVersion)
        assertFalse(CrossTrackMatcher.rank(original, listOf(studio.copy(durationMs = 0))).single().sameVersion)
    }
    @Test fun skipLimitsApplyToExhaustedSongsAndStopOnAuthenticationOrRepeatedQueue() {
        val rights = PlaybackSkipPolicy()
        assertTrue(rights.shouldSkip(OnlineFailureKind.RIGHTS, "a", true))
        assertTrue(rights.shouldSkip(OnlineFailureKind.RIGHTS, "b", true))
        assertFalse(rights.shouldSkip(OnlineFailureKind.RIGHTS, "c", true))
        val ordinary = PlaybackSkipPolicy()
        repeat(8) { assertTrue(ordinary.shouldSkip(OnlineFailureKind.ORDINARY, "$it", true)) }
        assertFalse(ordinary.shouldSkip(OnlineFailureKind.ORDINARY, "9", true))
        ordinary.reset(); assertFalse(ordinary.shouldSkip(OnlineFailureKind.AUTH, "x", true))
        ordinary.reset(); assertTrue(ordinary.shouldSkip(OnlineFailureKind.ORDINARY, "x", true))
        assertFalse(ordinary.shouldSkip(OnlineFailureKind.ORDINARY, "x", true))
        ordinary.reset(); assertFalse(ordinary.shouldSkip(OnlineFailureKind.ORDINARY, "x", false))
    }
    @Test fun playbackUrlValidationRejectsEmbeddedCredentialsAndNonHttpProtocols() {
        assertTrue(LxSource.httpUrl("https://example.com/music?id=1"))
        assertTrue(LxSource.httpUrl("https://example.com:8443/music"))
        assertEquals("https://example.com:8443/music", PlatformStream("https://example.com:8443/music").url)
        assertFalse(LxSource.httpUrl("https://example.com:99999/music"))
        assertFalse(LxSource.httpUrl("file:///data/data/app/secret"))
        assertFalse(LxSource.httpUrl("https://user:password@example.com/"))
        assertFalse(LxSource.httpUrl("javascript:alert(1)"))
    }
}
