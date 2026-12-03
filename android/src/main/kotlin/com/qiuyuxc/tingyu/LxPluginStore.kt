package com.qiuyuxc.tingyu

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal object LxPluginStore {
    const val BUILTIN = "builtin"
    private val updateStarted = AtomicBoolean()
    private val imports = java.util.concurrent.locks.ReentrantLock()
    private fun prefs(context: Context) = context.getSharedPreferences("lx-plugins", 0)
    fun directory(context: Context) = File(context.noBackupFilesDir, "lx-plugins").apply { mkdirs() }
    fun file(context: Context, id: String): File {
        require(id.matches(Regex("[0-9a-f]{64}")))
        return File(directory(context), "$id.js")
    }
    @Synchronized fun list(context: Context): List<LxSource> {
        val items = runCatching { JSONArray(prefs(context).getString("list", "[]")) }.getOrElse { JSONArray() }
        return (0 until items.length()).mapNotNull {
            runCatching { LxSource.fromJson(items.getJSONObject(it)) }.getOrNull()
        }.filter { runCatching { file(context, it.id).isFile }.getOrDefault(false) }
    }
    private fun save(context: Context, items: List<LxSource>) {
        check(prefs(context).edit().putString("list", JSONArray(items.map { it.json() }).toString()).commit()) { "插件保存失败" }
    }
    fun preferred(context: Context) = prefs(context).getString("quality", "320k") ?: "320k"
    fun setQuality(context: Context, quality: String) {
        require(quality in LxSource.QUALITY); prefs(context).edit().putString("quality", quality).apply()
    }
    fun autoUpdate(context: Context) = prefs(context).getBoolean("autoUpdate", false)
    fun setAutoUpdate(context: Context, value: Boolean) { prefs(context).edit().putBoolean("autoUpdate", value).apply() }
    fun selection(context: Context, source: String) = prefs(context).getString("selection.$source", BUILTIN) ?: BUILTIN
    fun revision(context: Context, source: String) = prefs(context).getLong("revision.$source", 0)
    @Synchronized fun select(context: Context, source: String, id: String) {
        require(source in LxSource.PLATFORMS)
        require(id == BUILTIN || list(context).any {
            it.id == id && it.enabled && LxSource.quality(it.sources, source, preferred(context)) != null
        })
        prefs(context).edit().putString("selection.$source", id)
            .putLong("revision.$source", revision(context, source) + 1).apply()
    }
    @Synchronized fun rememberStarted(context: Context, source: String, id: String, expectedRevision: Long) {
        if (source !in LxSource.PLATFORMS) return
        if (revision(context, source) != expectedRevision) return
        if (id != BUILTIN && list(context).none { it.id == id && it.enabled }) return
        prefs(context).edit().putString("selection.$source", id).apply()
    }
    @Synchronized fun setEnabled(context: Context, id: String, enabled: Boolean) {
        save(context, list(context).map { if (it.id == id) it.copy(enabled = enabled) else it })
    }
    fun candidates(context: Context, source: String): List<String> {
        if (source !in LxSource.PLATFORMS) return emptyList()
        val scripts = list(context).filter { it.enabled && LxSource.quality(it.sources, source, preferred(context)) != null }.map { it.id }
        return SourceOrder.candidates(selection(context, source), scripts, true)
    }

    fun import(context: Context, input: InputStream, origin: String = "", replacing: String? = null): LxSource {
        input.use {
            imports.lockInterruptibly()
            try { return importLocked(context, it, origin, replacing) }
            finally { imports.unlock() }
        }
    }
    private fun importLocked(context: Context, input: InputStream, origin: String, replacing: String?): LxSource {
        val script = LxSource.read(input); val info = LxSource.parse(script)
        val target = file(context, info.id); val existed = target.exists()
        if (!existed) {
            val atomic = AtomicFile(target); val output = atomic.startWrite()
            try { output.write(script.toByteArray()); atomic.finishWrite(output) }
            catch (error: Exception) { atomic.failWrite(output); throw error }
        }
        try {
            val sources = LxSource.supportedSources(LxRuntime.call(context, info.id).getJSONObject("sources"))
            require(LxSource.PLATFORMS.keys.any { LxSource.quality(sources, it, "flac24bit") != null }) {
                "插件未声明支持的平台 musicUrl 能力"
            }
            synchronized(this) {
                val before = list(context)
                val old = before.firstOrNull { it.id == replacing || origin.isNotEmpty() && it.origin == origin }
                if (replacing != null && old == null) error("原插件已删除，已取消更新")
                val saved = info.copy(sources = sources, origin = origin, enabled = old?.enabled ?: true)
                val items = before.filterNot { it.id == info.id || it.id == old?.id } + saved
                require(items.size <= 20) { "最多保存 20 个插件" }
                val edit = prefs(context).edit().putString("list", JSONArray(items.map { it.json() }).toString())
                if (old != null && old.id != saved.id) {
                    LxSource.PLATFORMS.keys.forEach { source ->
                        if (selection(context, source) == old.id) edit.putString("selection.$source", saved.id)
                    }
                }
                check(edit.commit()) { "插件保存失败" }
                return saved
            }
        } catch (error: Exception) {
            if (!existed) target.delete()
            throw error
        }
    }
    fun importUrl(context: Context, url: String, replacing: String? = null): LxSource {
        require(LxSource.httpUrl(url)) { "请输入 HTTP 或 HTTPS 插件地址" }
        val http = LxHttp()
        try {
            val response = http.request(1, url, JSONObject().put("binary", true))
            check(response.getInt("statusCode") in 200..299) { "插件下载失败（HTTP ${response.optInt("statusCode")}）" }
            val bytes = android.util.Base64.decode(response.getString("body"), android.util.Base64.DEFAULT)
            return import(context, bytes.inputStream(), url, replacing)
        } finally { http.close() }
    }
    @Synchronized fun remove(context: Context, id: String) {
        save(context, list(context).filterNot { it.id == id })
        LxSource.PLATFORMS.keys.filter { selection(context, it) == id }.forEach { source ->
            prefs(context).edit().remove("selection.$source").putLong("revision.$source", revision(context, source) + 1).apply()
        }
    }
    fun refresh(context: Context, githubOnly: Boolean = false): Pair<Int, Int> {
        var updated = 0; var failed = 0
        list(context).filter { LxSource.httpUrl(it.origin) && (!githubOnly || isGithub(it.origin)) }.forEach { plugin ->
            try { importUrl(context, plugin.origin, plugin.id); updated++ }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (interrupted: InterruptedException) { throw interrupted }
            catch (_: Exception) {
                failed++
                synchronized(this) { save(context, list(context).map {
                    if (it.id == plugin.id) it.copy(updateError = "更新失败，继续使用原脚本") else it
                }) }
            }
        }
        return updated to failed
    }
    fun isGithub(url: String): Boolean = runCatching {
        val parsed = java.net.URI(url)
        parsed.scheme == "https" && (parsed.host in setOf("github.com", "raw.githubusercontent.com") ||
            parsed.host == "gh-proxy.org" && parsed.path.startsWith("/raw.githubusercontent.com/"))
    }.getOrDefault(false)
    fun initialize(context: Context) {
        val app = context.applicationContext
        if (updateStarted.compareAndSet(false, true)) {
            val settings = prefs(app)
            val edit = settings.edit()
            settings.all.keys.filter { key ->
                (key.startsWith("selection.") || key.startsWith("revision.")) && key.substringAfter('.') !in LxSource.PLATFORMS
            }.forEach(edit::remove)
            check(edit.commit()) { "旧音源设置清理失败" }
            save(app, list(app).filter { plugin ->
                LxSource.PLATFORMS.keys.any { LxSource.quality(plugin.sources, it, "flac24bit") != null }
            })
            val currentFiles = list(app).map { "${it.id}.js" }.toSet()
            directory(app).listFiles()?.filter { it.name.endsWith(".js") && it.name !in currentFiles }?.forEach { it.delete() }
            if (autoUpdate(app)) CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { runCatching { refresh(app, githubOnly = true) } }
        }
    }
}
