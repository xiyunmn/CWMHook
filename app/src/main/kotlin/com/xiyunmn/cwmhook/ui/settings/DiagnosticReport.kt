package com.xiyunmn.cwmhook.ui.settings

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.xiyunmn.cwmhook.BuildConfig
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfigStore
import com.xiyunmn.cwmhook.config.popup.ContinueCard
import com.xiyunmn.cwmhook.config.startuptab.StartupTabConfigStore
import com.xiyunmn.cwmhook.core.logging.LogPrivacy
import com.xiyunmn.cwmhook.core.runtime.FrameworkInfo
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics.Feature
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics.Snapshot
import com.xiyunmn.cwmhook.core.runtime.SystemVersion
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class Group(val title: Int) {
    ATTENTION(R.string.diagnostics_attention),
    PENDING(R.string.diagnostics_pending),
    RECEIVED(R.string.diagnostics_received),
    INACTIVE(R.string.diagnostics_inactive),
}

internal val Feature.group: Group
    get() = when {
        missing.isNotEmpty() -> Group.ATTENTION
        installed == 0 -> Group.INACTIVE
        receivedCallback -> Group.RECEIVED
        else -> Group.PENDING
    }

internal const val MODULE = "CWMHook ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

internal data class DiagnosticEnvironment(
    val framework: String,
    val system: String,
    val device: String,
    val collected: String,
    val process: String,
    val options: Map<String, String>,
)

private fun timestamp(time: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date(time))

internal fun Feature.lastOperation(): String? = lastResult?.let { "${timestamp(it.time)} · ${it.summary}" }

// 明确列出可以分享的配置。禁止序列化草稿、账号、路径、规则内容和朗读源。
internal fun ModuleSettingsDraft.diagnosticOptions(strings: Resources): Map<String, String> {
    fun flag(on: Boolean) = strings.getString(if (on) R.string.diagnostics_on else R.string.diagnostics_off)
    val tools = libraryTools
    val startup = performance.startup
    val startupItems = buildList {
        if (startup.skipSelfSplash) add(strings.getString(R.string.performance_self))
        if (startup.skipThirdPartySplash) add(strings.getString(R.string.performance_third))
        if (startup.disableStartPagePrefetch) add(strings.getString(R.string.performance_prefetch_ad))
        if (startup.skipAdvertisementActivity) add(strings.getString(R.string.performance_fallback))
        if (startup.disableNativeNetworkLog) add(strings.getString(R.string.performance_log))
        if (startup.delayAuxiliaryStartupTasks) add(strings.getString(R.string.performance_delay))
    }
    val card = when (popups.continueCard) {
        ContinueCard.FOLLOW_HOST -> R.string.popup_card_default
        ContinueCard.PROMOTIONS_ONLY -> R.string.popup_card_promotions
        ContinueCard.HIDE_ALL -> R.string.popup_card_all
    }
    val target = StartupTabConfigStore.effectiveTabKey(startupTab, bottomTab)?.let { BottomTabConfigStore.tabByKey(it)?.label }
    val rules = performance.rules.joinToString("、") { strings.getString(it.titleRes) }
    return mapOf(
        "statusbar" to flag(statusBar.enabled),
        "theme" to flag(tools.keepNightFollow),
        "bottomtab" to "布局${flag(bottomTab.enabled)}，重选回顶${flag(bottomTab.scrollToTop)}",
        "popups" to "${flag(popups.enabled)}，隐藏 ${popups.hidden.size} 项，续读卡片${strings.getString(card)}",
        "startup" to "${flag(startup.enabled)}，${startupItems.joinToString("、").ifEmpty { "未选启动项" }}",
        "performance" to "${flag(performance.enabled)}，${rules.ifEmpty { "未选运行期规则" }}",
        "startuptab" to (target?.let { "开启，目标 $it" } ?: "关闭"),
        "readerfont" to flag(readerFont.enabled),
        "autosignin" to flag(autoSignIn.enabled),
        "reward" to "每周宝箱免广告${flag(rewardAdSkip.enabled)}",
        "chapterbackup" to if (chapterBackup.unlocked) {
            "${flag(chapterBackup.enabled)}，EPUB 正文插图${flag(chapterBackup.includeIllustrations)}"
        } else strings.getString(R.string.settings_hidden_locked),
        "settings" to "常驻，详细日志${flag(debug.detailedFileLogEnabled)}",
        "glassbar" to "${flag(glassBars.enabled)}，主页${flag(glassBars.mainEnabled)}，详情${flag(glassBars.detailEnabled)}，目录${flag(glassBars.catalogEnabled)}",
        "shelfsearch" to flag(tools.shelfSearch),
        "library" to "标签搜索${flag(tools.tagSearch)}，保存插图${flag(tools.saveReaderImage)}",
        "fulltextsearch" to "${flag(tools.fullTextSearch)}，自动下载${flag(tools.searchAutoDownload)}",
        "textinteraction" to "总开关${flag(tools.textInteraction)}，正文${flag(tools.readerCopy)}，" +
            "间帖${flag(tools.paragraphCopy)}，书评${flag(tools.reviewCopy)}，简介${flag(tools.introCopy)}，" +
            "正文选词${flag(tools.canSelectBody)}",
        "readtime" to if (chapterBackup.unlocked) {
            "总开关${flag(tools.readTime)}，主动上报${flag(tools.activeReadTime)}"
        } else strings.getString(R.string.settings_hidden_locked),
        "advancedsearch" to flag(tools.advancedSearch),
        "listening" to flag(tools.listening),
        "bookdetail" to "模糊${flag(tools.bookDetailBlur)}，旧版标签${flag(tools.classicBookDetailTags)}，封面原图${flag(tools.originalCover)}",
        "bookshield" to "${flag(shield.enabled)}，规则 ${shield.count} 条，范围 ${shield.areas.size} 项，快捷屏蔽${flag(shield.quick)}",
        "readerbg" to "${flag(readerBackground.enabled)}，夜间${readerBackground.nightPolicy.label}",
    )
}

internal fun Snapshot.environment(context: Context, strings: Resources, options: Map<String, String>): DiagnosticEnvironment {
    val framework = FrameworkInfo.read(context)
    val label = buildList {
        add(framework.identity.ifBlank { strings.getString(R.string.diagnostics_unknown) })
        when (framework.mode) {
            FrameworkInfo.Mode.ROOT -> add("Root")
            FrameworkInfo.Mode.ROOTLESS -> add(strings.getString(R.string.diagnostics_rootless))
            FrameworkInfo.Mode.UNKNOWN -> Unit
        }
        framework.api?.let { add("API $it") }
    }.joinToString(" · ")
    val model = listOf(Build.MANUFACTURER, Build.BRAND, Build.MODEL).distinctBy { it.lowercase() }.joinToString(" ")
    val abi = Build.SUPPORTED_ABIS.firstOrNull { it.contains("64") == Process.is64Bit() }
    val seconds = (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 1000
    val duration = String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    return DiagnosticEnvironment(
        framework = label,
        system = SystemVersion.read(),
        device = listOfNotNull(model, abi).joinToString(" · "),
        collected = "${timestamp(System.currentTimeMillis())} · 进程已运行 $duration",
        process = "$process (${Process.myPid()})",
        options = options,
    )
}

internal fun Snapshot.report(strings: Resources, device: DiagnosticEnvironment): String = buildString {
    appendLine("CWMHook 功能诊断报告")
    appendLine(device.collected)
    appendLine()
    appendLine("一、运行环境")
    appendLine(strings.getString(R.string.diagnostics_host, hostVersion))
    appendLine("模块 $MODULE · ${BuildConfig.BUILD_TYPE}")
    appendLine("框架 ${device.framework}")
    appendLine("系统 ${device.system}")
    appendLine("设备 ${device.device}")
    appendLine(strings.getString(R.string.diagnostics_environment, device.process, application))
    appendLine("解析 $dexStatus")
    if (reload.isNotBlank()) appendLine(reload)
    appendLine()
    appendLine("二、诊断摘要")
    appendLine(strings.getString(R.string.diagnostics_total, features.size))
    appendLine(Group.entries.joinToString(" · ") { group ->
        "${strings.getString(group.title)} ${features.count { it.group == group }}"
    })
    appendLine("已回调表示至少一个入口被触发。最近结果仅记录本次模块加载以来已结束的操作。")
    appendLine()
    appendLine("三、异常与缺失项目")
    if (features.none { it.missing.isNotEmpty() }) appendLine("无")
    for (feature in features) {
        for ((target, reason) in feature.missing) appendLine("${feature.label} · $target · $reason")
    }
    appendLine()
    appendLine("四、功能配置与执行状态")
    if (device.options.isEmpty()) appendLine("无法读取已保存的设置。")
    else appendLine("配置取自已保存的设置，需重启的选项可能尚未生效。")
    for (feature in features) {
        val called = feature.entries.count { it.receivedCallback }
        appendLine("${feature.label} · ${strings.getString(feature.group.title)} · 回调 $called/${feature.installed}")
        device.options[feature.id]?.let { appendLine("  配置 $it") }
        feature.lastOperation()?.let { appendLine("  最近 $it") }
    }
    appendLine()
    appendLine("五、宿主适配详情")
    if (features.all { it.resolutions.isEmpty() }) appendLine("暂无解析记录")
    for (feature in features) {
        for ((target, source) in feature.resolutions) appendLine("${feature.label} · $target · $source")
    }
    appendLine()
    appendLine("六、完整 Hook 入口清单")
    val called = strings.getString(R.string.diagnostics_called)
    val pending = strings.getString(R.string.diagnostics_pending)
    for (feature in features) {
        if (feature.entries.isEmpty()) continue
        appendLine(feature.label)
        for (entry in feature.entries) {
            appendLine("  ${if (entry.receivedCallback) called else pending} · ${entry.id}")
        }
    }
}.lineSequence().joinToString("\n", transform = LogPrivacy::redact)
