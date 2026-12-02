package com.qiuyuxc.tingyu

import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class OnlinePlaybackTest {
    private val original = PlatformTrack(MusicPlatform.NETEASE, "42", "Song", "Artist", durationMs = 180000)
    private class Backend : OnlinePlaybackBackend {
        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        var choices: Map<String, List<String>> = mapOf("wy" to listOf("primary", "backup", "builtin"))
        val results = mutableMapOf<String, PlatformStream>()
        var tracks: Map<String, List<AudioTrack>> = emptyMap()
        var revision = 0L
        var remembered = ""
        override fun candidates(source: String) = choices[source].orEmpty()
        override fun revision(source: String) = revision
        override fun resolve(track: AudioTrack, sourceId: String): Pair<PlatformStream, PlatformLibraryClient?> {
            calls += "resolve:${track.key}:$sourceId"
            return (results["${track.key}:$sourceId"] ?: throw IOException("source failed")) to null
        }
        override fun search(source: String, keyword: String): List<AudioTrack> {
            calls += "search:$source"; return tracks[source].orEmpty()
        }
        override fun remember(source: String, id: String, revision: Long) {
            if (revision == this.revision) remembered = id
        }
    }
    private fun stream() = PlatformStream("https://example.com/audio.mp3")
    @Test fun decoderFailureTriesNextSourceWithoutSearchingOtherPlatforms() = runBlocking {
        val backend = Backend().apply {
            results["wy:42:primary"] = stream(); results["wy:42:backup"] = stream()
        }
        val session = OnlinePlayback(null, original, backend)
        val first = session.next()
        assertEquals("primary", first.sourceId); assertEquals("", backend.remembered)
        // Simulate an engine error after obtaining a URL but before confirmed playback.
        val next = session.next()
        assertEquals("backup", next.sourceId); assertEquals("", backend.remembered)
        assertTrue(next.sameVersion)
        assertFalse(backend.calls.any { it.startsWith("search:") })
        session.started(next); assertEquals("backup", backend.remembered)
    }
    @Test fun crossSearchStartsOnlyAfterEverySamePlatformSourceFailedAndStudioPrecedesLive() = runBlocking {
        val backend = Backend().apply {
            choices = choices + mapOf("kg" to listOf("kg-plugin"), "kw" to listOf("kw-plugin"))
            tracks = mapOf("kg" to listOf(AudioTrack("kg", "studio", "Song", "Artist", durationMs = 180000)),
                "kw" to listOf(AudioTrack("kw", "live", "Song (Live)", "Artist", durationMs = 180000)))
            results["kg:studio:kg-plugin"] = stream(); results["kw:live:kw-plugin"] = stream()
        }
        val session = OnlinePlayback(null, original, backend)
        val first = session.next()
        assertEquals(listOf("resolve:wy:42:primary", "resolve:wy:42:backup", "resolve:wy:42:builtin"), backend.calls.take(3))
        assertEquals(4, backend.calls.count { it.startsWith("search:") })
        assertEquals("studio", first.track.id); assertTrue(first.sameVersion)
        val second = session.next()
        assertEquals("live", second.track.id); assertFalse(second.sameVersion)
        assertEquals(4, backend.calls.count { it.startsWith("search:") })
        val error = runCatching { session.next() }.exceptionOrNull()
        assertTrue(error is OnlineExhausted)
    }
    @Test fun manualSelectionDuringResolutionIsNeverOverwrittenByPlaybackConfirmation() = runBlocking {
        val backend = Backend().apply { results["wy:42:primary"] = stream() }
        val session = OnlinePlayback(null, original, backend)
        backend.revision++
        val attempt = session.next()
        session.started(attempt)
        assertEquals("", backend.remembered)
    }
    @Test fun cancellationDoesNotContinueToTheNextSourceOrCrossSearch() = runBlocking {
        val entered = java.util.concurrent.CountDownLatch(1)
        val calls = mutableListOf<String>()
        val backend = object : OnlinePlaybackBackend {
            override fun candidates(source: String) = listOf("one", "two")
            override fun revision(source: String) = 0L
            override fun resolve(track: AudioTrack, sourceId: String): Pair<PlatformStream, PlatformLibraryClient?> {
                synchronized(calls) { calls += sourceId }; entered.countDown()
                Thread.sleep(10000); error("should be interrupted")
            }
            override fun search(source: String, keyword: String): List<AudioTrack> = error("Unexpected cross search")
            override fun remember(source: String, id: String, revision: Long) = Unit
        }
        val job = launch(Dispatchers.Default) { OnlinePlayback(null, original, backend).next() }
        withContext(Dispatchers.IO) { entered.await() }
        job.cancelAndJoin()
        assertEquals(listOf("one"), calls)
    }
}
