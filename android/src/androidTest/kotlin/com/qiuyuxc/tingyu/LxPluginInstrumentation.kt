package com.qiuyuxc.tingyu

import android.app.Instrumentation
import android.os.Bundle
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** Dependency-free device checks: am instrument -w ...test/...LxPluginInstrumentation */
class LxPluginInstrumentation : Instrumentation() {
    private var samplePath: String? = null
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); samplePath = arguments?.getString("script"); start() }
    private var passed = 0
    private fun verify(condition: Boolean, message: String) { check(condition) { message }; passed++ }
    private fun plugin(name: String, url: String = "https://example.com/test.mp3", extra: String = "") = """
        /**
         * @name $name
         * @version 1.0
         */
        const {on, send, EVENT_NAMES} = lx;
        $extra
        on(EVENT_NAMES.request, async ({info}) => {
          if (info.musicInfo.songmid !== '42') throw new Error('Incorrect song ID');
          return ${JSONObject.quote(url)};
        });
        send(EVENT_NAMES.inited, {sources:{wy:{type:'music',actions:['musicUrl'],qualitys:['128k','320k']}}});
    """.trimIndent()
    override fun onStart() {
        val context = targetContext
        // The test app has a distinct applicationId from production; restore even its previous state.
        val prefs = context.getSharedPreferences("lx-plugins", 0)
        val before = prefs.all
        val savedFiles = LxPluginStore.directory(context).listFiles()?.map { it.name }?.toSet().orEmpty()
        val summary = Bundle()
        var resultCode = android.app.Activity.RESULT_OK
        try {
            migrationFixture()
            iconFixture()
            prefs.edit().clear().commit()
            val first = LxPluginStore.import(context, plugin("LX fixture A").byteInputStream())
            verify(first.sources.has("wy"), "Initialization did not return sources")
            val job = JSONObject().put("source", "wy").put("action", "musicUrl").put("info",
                JSONObject().put("type", "320k").put("musicInfo", JSONObject().put("songmid", "42")))
            verify(LxRuntime.call(context, first.id, job).getString("url") == "https://example.com/test.mp3", "Promise resolution failed")
            val second = LxPluginStore.import(context, plugin("LX fixture B").byteInputStream())
            LxPluginStore.select(context, "wy", second.id)
            verify(LxPluginStore.candidates(context, "wy") == listOf(second.id, first.id, "builtin"), "Incorrect source order")
            val revision = LxPluginStore.revision(context, "wy")
            LxPluginStore.select(context, "wy", first.id)
            LxPluginStore.rememberStarted(context, "wy", second.id, revision)
            verify(LxPluginStore.selection(context, "wy") == first.id, "Automatic switch overwrote manual selection")
            LxPluginStore.rememberStarted(context, "wy", second.id, LxPluginStore.revision(context, "wy"))
            verify(LxPluginStore.selection(context, "wy") == second.id, "Started source was not remembered")
            LxPluginStore.setEnabled(context, second.id, false)
            verify(second.id !in LxPluginStore.candidates(context, "wy"), "Disabled source remains eligible")
            val failure = runCatching { LxPluginStore.import(context,
                "/** @name broken */\nthrow new Error('broken script')".byteInputStream()) }
            verify(failure.isFailure && LxPluginStore.list(context).size == 2, "Broken import damaged source library")
            val crypto = plugin("LX crypto", extra = """
                if (lx.utils.crypto.md5('abc') !== '900150983cd24fb0d6963f7d28e17f72') throw new Error('md5');
                if (lx.utils.buffer.bufToString(lx.utils.buffer.from('中文😀'), 'utf8') !== '中文😀') throw new Error('utf8');
                if (lx.utils.crypto.randomBytes(16).length !== 16) throw new Error('random');
            """.trimIndent())
            verify(LxPluginStore.import(context, crypto.byteInputStream()).name == "LX crypto", "LX utilities failed")
            networkFixture()
            engineFixture()
            samplePath?.let { path ->
                val sample = LxPluginStore.import(context, java.io.File(path).inputStream())
                verify(sample.sources.length() > 0, "Supplied LX sample did not initialize")
                summary.putString("sample", "${sample.name} ${sample.version}: ${sample.sources.keys().asSequence().toList()}")
            }
            // A runaway script must be terminated without killing the playback/app process.
            val start = System.currentTimeMillis()
            val runaway = runCatching { LxPluginStore.import(context,
                "/** @name runaway */\nwhile(true) {}".byteInputStream()) }
            verify(runaway.isFailure && System.currentTimeMillis() - start < 35000, "Infinite loop was not bounded")
            verify(LxRuntime.call(context, first.id, job).has("url"), "Worker did not recover after timeout")
            summary.putString("result", "$passed checks passed")
        } catch (error: Throwable) {
            summary.putString("error", android.util.Log.getStackTraceString(error))
            resultCode = android.app.Activity.RESULT_CANCELED
        } finally {
            prefs.edit().clear().apply {
                before.forEach { (key, value) -> when (value) {
                    is String -> putString(key, value); is Boolean -> putBoolean(key, value)
                    is Long -> putLong(key, value); is Int -> putInt(key, value)
                } }
            }.commit()
            LxPluginStore.directory(context).listFiles()?.filter { it.name !in savedFiles }?.forEach { it.delete() }
        }
        finish(resultCode, summary)
    }

    private fun migrationFixture() {
        val context = targetContext
        check(context.packageName.endsWith(".lxvalidation")) { "Migration tests require the isolated validation package" }
        val accounts = context.getSharedPreferences("music_accounts", 0)
        accounts.edit().putString("profile.retired", "old-profile").putString("quality.retired", "high")
            .putString("identitySource", "retired").putString("quality.netease", "high").commit()
        val directory = java.io.File(context.noBackupFilesDir, "platform-accounts").apply { mkdirs() }
        val removed = java.io.File(directory, "retired.bin").apply { writeText("old-session") }
        val retained = java.io.File(directory, "netease.bin").apply { writeText("retained-session") }
        val history = context.getSharedPreferences("history", 0)
        history.edit().putString("recent", """["platform:retired:42","platform:netease:42","/music/local.mp3"]""")
            .putBoolean("listening.imported", true).commit()
        AccountStore.removeUnsupported(context)
        verify(!accounts.contains("profile.retired") && !accounts.contains("quality.retired"), "Old account settings remain")
        verify(AccountStore.settings(context).source == IdentitySettings.LOCAL, "Old primary identity remains")
        verify(accounts.getString("quality.netease", "") == "high" && retained.readText() == "retained-session", "Supported account data changed")
        verify(!removed.exists(), "Old account session remains")
        verify(org.json.JSONArray(history.getString("recent", "[]")).length() == 2, "Old legacy history remains")
        retained.delete()
        accounts.edit().clear().commit()

        check(!context.getDatabasePath("listening.db").exists()) { "History migration requires a fresh isolated package" }
        context.openOrCreateDatabase("listening.db", 0, null).use { db ->
            db.execSQL("CREATE TABLE heard (song_key TEXT PRIMARY KEY, metadata TEXT NOT NULL, plays INTEGER NOT NULL DEFAULT 0, last_played INTEGER NOT NULL DEFAULT 0)")
            for ((key, platform) in listOf("old" to "retired", "kept" to "netease", "local" to "")) {
                val metadata = JSONObject().put("key", key).put("title", key).put("platform", platform.ifBlank { null })
                db.execSQL("INSERT INTO heard(song_key,metadata,plays,last_played) VALUES(?,?,1,1)", arrayOf(key, metadata.toString()))
            }
            db.version = 1
        }
        ListeningHistory.init(context)
        verify(ListeningHistory.entries().map { it.track.key }.toSet() == setOf("kept", "local"), "History migration removed valid songs or retained an old platform")

        val multiScript = plugin("LX supported fixture").replace("sources:{wy:", "sources:{unsupported:{type:'music',actions:['musicUrl'],qualitys:['128k']},wy:")
        val multi = LxSource.parse(multiScript).copy(sources = JSONObject("""{"wy":{"actions":["musicUrl"],"qualitys":["128k"]},"unsupported":{"actions":["musicUrl"],"qualitys":["128k"]}}"""))
        LxPluginStore.file(context, multi.id).writeText(multiScript)
        val oldScript = plugin("LX retired fixture").replace("sources:{wy:", "sources:{unsupported:")
        val old = LxSource.parse(oldScript).copy(sources = JSONObject("""{"unsupported":{"actions":["musicUrl"],"qualitys":["128k"]}}"""))
        LxPluginStore.file(context, old.id).writeText(oldScript)
        val settings = context.getSharedPreferences("lx-plugins", 0)
        settings.edit().clear().putString("list", org.json.JSONArray(listOf(multi.json(), old.json())).toString())
            .putString("selection.unsupported", old.id).putLong("revision.unsupported", 1)
            .putString("selection.wy", multi.id).commit()
        LxPluginStore.initialize(context)
        verify(!settings.contains("selection.unsupported") && !settings.contains("revision.unsupported"), "Old source selection remains")
        verify(LxPluginStore.list(context).map { it.id } == listOf(multi.id) && !LxPluginStore.file(context, old.id).exists(), "Unsupported-only source was retained")
        verify(LxPluginStore.selection(context, "wy") == multi.id, "Valid source preference was reset")
        verify(LxRuntime.call(context, multi.id).getJSONObject("sources").keys().asSequence().toSet() == setOf("wy"), "Worker exposed unsupported declarations")
        verify(runCatching { LxPluginStore.import(context, oldScript.byteInputStream()) }.isFailure, "Unsupported-only import was accepted")
        verify(LxPluginStore.candidates(context, "unsupported").isEmpty(), "Unsupported playback candidates remain")
    }

    private fun iconFixture() {
        for ((night, name, color) in listOf(
            Triple(android.content.res.Configuration.UI_MODE_NIGHT_NO, "launcher-light", android.graphics.Color.BLACK),
            Triple(android.content.res.Configuration.UI_MODE_NIGHT_YES, "launcher-dark", android.graphics.Color.WHITE))) {
            val config = android.content.res.Configuration(targetContext.resources.configuration).apply {
                uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            }
            val context = targetContext.createConfigurationContext(config)
            val bitmap = android.graphics.Bitmap.createBitmap(192, 192, android.graphics.Bitmap.Config.ARGB_8888)
            context.getDrawable(R.mipmap.ic_launcher_foreground)!!.apply {
                setBounds(0, 0, 192, 192); draw(android.graphics.Canvas(bitmap))
            }
            val pixels = IntArray(192 * 192).also { bitmap.getPixels(it, 0, 192, 0, 0, 192, 192) }
            val opaque = pixels.filter { android.graphics.Color.alpha(it) > 240 }
            verify(opaque.size > 1000 && opaque.all { (it and 0xffffff) == (color and 0xffffff) }, "Launcher theme color differs: $name")
            verify(android.graphics.Color.alpha(bitmap.getPixel(0, 0)) == 0, "Launcher background is not transparent")
            java.io.File(targetContext.filesDir, "$name.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
        verify(targetContext.getDrawable(R.mipmap.ic_launcher) is android.graphics.drawable.AdaptiveIconDrawable, "Adaptive launcher icon is missing")
    }

    private fun engineFixture() {
        LxPluginStore.list(targetContext).forEach { LxPluginStore.setEnabled(targetContext, it.id, false) }
        val server = ServerSocket(0)
        val samples = 48000 * 20
        val wav = java.nio.ByteBuffer.allocate(44 + samples * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(1); putInt(48000); putInt(96000); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(samples * 2)
            repeat(samples) { putShort(0) }
        }.array()
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val worker = Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    runCatching { socket.use {
                        it.soTimeout = 5000
                        val reader = it.getInputStream().bufferedReader()
                        val first = reader.readLine() ?: return@use
                        val path = first.split(' ').getOrElse(1) { "/bad" }
                        requests.add(path)
                        var range = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", true)) range = line.substringAfter("bytes=").substringBefore('-').toIntOrNull() ?: 0
                        }
                        val bytes = if (path.startsWith("/bad")) "not an audio file".toByteArray() else wav
                        val offset = range.coerceIn(0, bytes.size)
                        val header = (if (offset > 0) "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $offset-${bytes.size - 1}/${bytes.size}\r\n"
                            else "HTTP/1.1 200 OK\r\n") + "Content-Type: audio/wav\r\nAccept-Ranges: bytes\r\nContent-Length: ${bytes.size - offset}\r\nConnection: close\r\n\r\n"
                        it.getOutputStream().write(header.toByteArray()); it.getOutputStream().write(bytes, offset, bytes.size - offset)
                    } }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }
        val player = Player.get()
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val bad = LxPluginStore.import(targetContext, plugin("Engine bad", "$base/bad").byteInputStream())
            val good = LxPluginStore.import(targetContext, plugin("Engine good", "$base/good").byteInputStream())
            val recovery = LxPluginStore.import(targetContext, plugin("Engine recovery", "$base/recovery").byteInputStream())
            LxPluginStore.select(targetContext, "wy", bad.id)
            runOnMainSync {
                Player.init(targetContext)
                player.play(mutableListOf<Song?>(Song(PlatformTrack(MusicPlatform.NETEASE, "42", "Fixture", "Test", durationMs = 20000))), 0)
            }
            fun awaitPlayback(source: String) {
                val deadline = System.currentTimeMillis() + 20000
                var ready = false
                while (System.currentTimeMillis() < deadline) {
                    runOnMainSync { ready = player.isPlaying && LxPluginStore.selection(targetContext, "wy") == source }
                    if (ready) break
                    Thread.sleep(100)
                }
                verify(ready, "Engine did not confirm expected source: $source; requests=$requests; error=${player.lastError}; notice=${player.playbackNotice}")
            }
            awaitPlayback(good.id)
            verify(requests.any { it == "/bad" } && requests.any { it == "/good" }, "Decoder error did not trigger same-platform fallback")
            runOnMainSync { player.seekTo(4000) }
            Thread.sleep(350)
            runOnMainSync {
                val audio = Player::class.java.getDeclaredField("mp").apply { isAccessible = true }.get(player) as PlaybackAudio
                audio.listener?.onError(2001, 0)
            }
            awaitPlayback(recovery.id)
            var position = 0
            runOnMainSync { position = player.position() }
            verify(position >= 3500, "Playback progress was not recovered: $position")
        } finally {
            runOnMainSync { player.clear() }
            server.close(); worker.join(1000)
        }
    }
    private fun networkFixture() {
        val server = ServerSocket(0)
        val done = CountDownLatch(1)
        val worker = Thread {
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val reader = socket.getInputStream().bufferedReader()
                    var line = reader.readLine()
                    while (line != null && line.isNotEmpty()) line = reader.readLine()
                    val body = "{\"url\":\"https://example.com/network.mp3\"}"
                    socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body").toByteArray())
                }
            } finally { done.countDown() }
        }.apply { isDaemon = true; start() }
        try {
            val script = """
                /** @name LX network */
                lx.on(lx.EVENT_NAMES.request, () => new Promise((resolve,reject) => {
                  lx.request('http://127.0.0.1:${server.localPort}/', {}, (err,resp,body) => {
                    if (err) return reject(err);
                    if (resp.statusCode !== 200 || body.url !== resp.body.url) return reject(new Error('response contract'));
                    resolve(body.url);
                  });
                }));
                lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:'music',actions:['musicUrl'],qualitys:['128k']}}});
            """.trimIndent()
            val info = LxPluginStore.import(targetContext, script.byteInputStream())
            val job = JSONObject("""{"source":"wy","action":"musicUrl","info":{"type":"128k","musicInfo":{}}}""")
            verify(LxRuntime.call(targetContext, info.id, job).getString("url") == "https://example.com/network.mp3", "Native HTTP bridge failed")
            verify(done.await(5, TimeUnit.SECONDS), "Network fixture did not finish")
        } finally { server.close(); worker.join(1000) }
    }
}
