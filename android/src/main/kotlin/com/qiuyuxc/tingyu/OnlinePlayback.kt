package com.qiuyuxc.tingyu

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.*
import org.json.JSONObject

/** Catalogue identity remains separate from the source chosen to play it. */
internal data class AudioTrack(
    val source: String, val id: String, val title: String, val artist: String = "",
    val album: String = "", val cover: String = "", val durationMs: Long = 0,
    val musicInfo: JSONObject = JSONObject(), val platformTrack: PlatformTrack? = null,
) {
    val key get() = "$source:$id"
    companion object {
        fun from(track: PlatformTrack) = AudioTrack(LxSource.source(track), track.id, track.title, track.artist,
            track.album, track.cover, track.durationMs, LxSource.musicInfo(track), track)
    }
}

internal data class OnlineAttempt(
    val track: AudioTrack, val sourceId: String, val stream: PlatformStream,
    val sameVersion: Boolean, val selectionRevision: Long, val client: PlatformLibraryClient? = null,
)

internal class OnlineExhausted(val kind: OnlineFailureKind) : IOException(
    when (kind) { OnlineFailureKind.AUTH -> "登录失效，请重新登录；已停止自动跳歌"
        OnlineFailureKind.RIGHTS -> "所有可用音源均无法播放，歌曲权益或版权受限"
        else -> "同平台音源与跨平台候选均播放失败" })

/** Retained for one queue item, including retries after decoder/network failures. */
internal interface OnlinePlaybackBackend {
    fun candidates(source: String): List<String>
    fun revision(source: String): Long
    fun resolve(track: AudioTrack, sourceId: String): Pair<PlatformStream, PlatformLibraryClient?>
    fun search(source: String, keyword: String): List<AudioTrack>
    fun remember(source: String, id: String, revision: Long)
}

internal class OnlinePlayback(private val appContext: Context?, original: PlatformTrack,
    private val backend: OnlinePlaybackBackend? = null) {
    private val context get() = requireNotNull(appContext)
    private val originalTrack = AudioTrack.from(original)
    private var target = CrossMatch(originalTrack, true, 100)
    private val attempted = mutableSetOf<String>()
    private var cross: Iterator<CrossMatch>? = null
    private var authFailure = false
    private var rightsFailure = false
    private var accepted = false
    private val selectionRevisions = LxSource.PLATFORMS.keys.associateWith {
        backend?.revision(it) ?: LxPluginStore.revision(context, it)
    }

    suspend fun next(): OnlineAttempt {
        while (true) {
            currentCoroutineContext().ensureActive()
            for (id in backend?.candidates(target.track.source) ?: LxPluginStore.candidates(context, target.track.source)) {
                if (!attempted.add("${target.track.key}:$id")) continue
                try {
                    val revision = selectionRevisions.getValue(target.track.source)
                    val result = runInterruptible(Dispatchers.IO) { resolve(target.track, id) }
                    currentCoroutineContext().ensureActive()
                    if (result.first.trial) {
                        rightsFailure = true
                        continue
                    }
                    accepted = false
                    return OnlineAttempt(target.track, id, result.first, target.sameVersion, revision, result.second)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { noteFailure(error) }
            }
            if (cross == null) cross = findCross().iterator()
            if (!requireNotNull(cross).hasNext()) throw OnlineExhausted(
                if (authFailure) OnlineFailureKind.AUTH else if (rightsFailure) OnlineFailureKind.RIGHTS else OnlineFailureKind.ORDINARY)
            target = requireNotNull(cross).next()
        }
    }

    fun started(attempt: OnlineAttempt) {
        if (accepted) return
        accepted = true
        if (backend != null) backend.remember(attempt.track.source, attempt.sourceId, attempt.selectionRevision)
        else LxPluginStore.rememberStarted(context, attempt.track.source, attempt.sourceId, attempt.selectionRevision)
    }
    private fun noteFailure(error: Exception) {
        val message = error.message.orEmpty()
        if (Regex("登录.*失效|重新.*扫码|重新.*登录|20018|未登录").containsMatchIn(message)) authFailure = true
        if (Regex("播放权限|会员|付费|试听|版权|权益").containsMatchIn(message)) rightsFailure = true
    }

    private fun resolve(track: AudioTrack, id: String): Pair<PlatformStream, PlatformLibraryClient?> {
        backend?.let { return it.resolve(track, id) }
        if (id == LxPluginStore.BUILTIN) {
            val platform = track.platformTrack?.platform
            if (platform != null) {
                val authorization = AccountStore.authorization(context, platform)
                if (authorization == null && platform == MusicPlatform.KUWO) {
                    return KuwoPlatformApi().stream(requireNotNull(track.platformTrack), AccountStore.quality(context, platform)) to null
                }
                if (authorization == null && platform == MusicPlatform.QQ) return ExtraPlatformCatalog.builtin(track) to null
                if (authorization == null) throw IOException("${platform.label}账号尚未连接")
                val client = PlatformLibraryClient(authorization.profile, authorization.session)
                val stream = client.stream(track.platformTrack, AccountStore.quality(context, platform),
                    AccountStore.membership(context, authorization.profile))
                return stream to client
            }
            return ExtraPlatformCatalog.builtin(track) to null
        }
        val plugin = LxPluginStore.list(context).firstOrNull { it.id == id && it.enabled }
            ?: throw IOException("插件已停用")
        val quality = LxSource.quality(plugin.sources, track.source, LxPluginStore.preferred(context))
            ?: throw IOException("插件不支持该平台或音质")
        val request = JSONObject().put("source", track.source).put("action", "musicUrl")
            .put("info", JSONObject().put("type", quality).put("musicInfo", track.musicInfo))
        val url = LxRuntime.call(context, id, request).getString("url")
        return PlatformStream(url, notice = "LX 音源 · ${plugin.name} · 请求音质 $quality",
            headers = mapOf("User-Agent" to "Tingyu-LX/1.0")) to null
    }

    private suspend fun findCross(): List<CrossMatch> = coroutineScope {
        LxSource.PLATFORMS.keys.filter { it != originalTrack.source }.map { source ->
            async {
                val tracks = try {
                    withTimeout(12_000) {
                        runInterruptible(Dispatchers.IO) {
                            backend?.let { return@runInterruptible it.search(source, originalTrack.title) }
                            val platform = requireNotNull(MusicPlatform.fromLx(source))
                            PlatformDiscoveryClient.forPlatform(context, platform).search(originalTrack.title.take(100))
                                .items.map(AudioTrack::from)
                        }
                    }
                } catch (_: TimeoutCancellationException) { emptyList() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { emptyList() }
                CrossTrackMatcher.rank(originalTrack, tracks).take(3)
            }
        }.awaitAll().flatten().sortedByDescending { it.score }
    }
}
