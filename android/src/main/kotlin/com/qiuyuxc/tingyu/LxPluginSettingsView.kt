package com.qiuyuxc.tingyu

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*

internal class LxPluginSettingsView(private val act: MainActivity) {
    fun build(): View = UI.column(act).apply {
        addView(group("洛雪音源插件").apply {
            addView(hint("导入 LX 格式 .js 音源。插件可联网，请只使用你信任的脚本。"))
            addView(MiuixPreferenceView(act, "从文件导入", "选择 UTF-8 编码的 .js 文件") { act.importLxPlugin() })
            addView(MiuixPreferenceView(act, "从链接导入", "填写脚本的 HTTP(S) 下载地址") { importUrl() })
            addView(MiuixChoicePreferenceView(act, "插件音质", "按脚本声明选择，不代表实际音频规格",
                listOf("标准 128k", "高品 320k", "无损 FLAC", "Hi-Res FLAC"),
                LxSource.QUALITY.indexOf(LxPluginStore.preferred(act)).coerceAtLeast(0)) {
                LxPluginStore.setQuality(act, LxSource.QUALITY[it]); act.rebuild()
            })
            addView(MiuixSwitchPreferenceView(act, "启动时更新 GitHub 音源", "每次启动检查一次，失败保留旧脚本",
                LxPluginStore.autoUpdate(act)) { LxPluginStore.setAutoUpdate(act, it) })
            addView(MiuixPreferenceView(act, "手动刷新音源", "检查所有通过链接导入的脚本") {
                work("正在更新音源") {
                    val result = LxPluginStore.refresh(act)
                    "检查完成：${result.first} 个成功，${result.second} 个失败"
                }
            })
        })
        val plugins = LxPluginStore.list(act)
        addView(group("各平台首选音源").apply {
            LxSource.SETTINGS_PLATFORMS.forEach { (source, name) ->
                val available = plugins.filter { it.enabled && LxSource.quality(it.sources, source, LxPluginStore.preferred(act)) != null }
                val ids = (if (source != "qs") listOf(LxPluginStore.BUILTIN) else emptyList()) + available.map { it.id }
                val labels = (if (source != "qs") listOf("内置接口") else emptyList()) + available.map { it.name }
                if (ids.isEmpty()) addView(MiuixPreferenceView(act, name, "请导入声明支持该平台的插件") {})
                else addView(MiuixChoicePreferenceView(act, name,
                    if (source == "qs") "仅使用声明支持 qs 的插件" else "失败后依次尝试其他音源",
                    labels, ids.indexOf(LxPluginStore.selection(act, source)).coerceAtLeast(0)) {
                    LxPluginStore.select(act, source, ids[it]); act.rebuild()
                })
            }
        })
        if (plugins.isEmpty()) addView(group("已导入插件").apply { addView(hint("尚未导入插件。内置接口仍可正常使用。")) })
        plugins.forEach { plugin ->
            addView(group(plugin.name).apply {
                val support = LxSource.SETTINGS_PLATFORMS.filterKeys { LxSource.quality(plugin.sources, it, "flac24bit") != null }.values.joinToString("、")
                addView(hint(listOf(plugin.version, plugin.author, support).filter { it.isNotBlank() }.joinToString(" · ")))
                addView(MiuixSwitchPreferenceView(act, "启用此插件", "仅已启用且支持该平台的插件会参与播放", plugin.enabled) {
                    LxPluginStore.setEnabled(act, plugin.id, it); act.rebuild()
                })
                if (plugin.updateError.isNotBlank()) addView(hint(plugin.updateError))
                addView(MiuixPreferenceView(act, "检查插件", "重新验证初始化与声明的能力") {
                    work("正在检查插件") { LxRuntime.call(act, plugin.id); "插件初始化成功" }
                })
                addView(MiuixPreferenceView(act, "删除插件", "移出音源候选列表") {
                    LxPluginStore.remove(act, plugin.id); act.rebuild()
                })
            })
        }
        addView(hint("播放顺序：同平台首选 → 同平台其他音源 → 跨平台同版本 → 替代版本。替代版本从头播放，并显示切换提示。"))
    }
    private fun work(progress: String, action: () -> String) {
        Toast.makeText(act, progress, Toast.LENGTH_SHORT).show()
        act.lifecycleScope.launch {
            val result = try { runInterruptible(Dispatchers.IO, action) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { error.message ?: "插件操作失败" }
            Toast.makeText(act, result, Toast.LENGTH_LONG).show(); act.rebuild()
        }
    }
    private fun importUrl() {
        val dialog = ComponentDialog(act)
        val body = UI.column(act).apply {
            background = UI.surface(28f); setPadding(UI.dp(24), UI.dp(24), UI.dp(24), UI.dp(24))
        }
        body.addView(UI.strong(act, "从链接导入 LX 音源"))
        val input = UI.input(act, "https://example.com/source.js").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        body.addView(input)
        body.addView(MiuixActionView(act, "导入并检查") {
            val url = input.text.toString().trim()
            if (!LxSource.httpUrl(url)) { input.error = "请输入完整的 HTTP(S) 地址"; return@MiuixActionView }
            dialog.dismiss()
            work("正在下载并检查插件") { "已导入：${LxPluginStore.importUrl(act, url).name}" }
        })
        dialog.setContentView(body); dialog.show()
        dialog.window?.apply { setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(UI.dp(minOf(560, act.resources.configuration.screenWidthDp - 32).coerceAtLeast(240)), -2) }
    }
    private fun group(title: String): LinearLayout = UI.column(act).apply {
        UI.applySurface(this, UI.RADIUS_CARD.toFloat())
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = UI.dp(12) }
        addView(UI.strong(act, title).apply { setPadding(UI.dp(16), UI.dp(14), UI.dp(16), UI.dp(8)) })
    }
    private fun hint(text: String) = UI.muted(act, text).apply { setPadding(UI.dp(16), UI.dp(4), UI.dp(16), UI.dp(14)) }
}
