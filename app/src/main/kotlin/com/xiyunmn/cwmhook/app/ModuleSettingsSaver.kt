package com.xiyunmn.cwmhook.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.config.autosignin.AutoSignInConfigStore
import com.xiyunmn.cwmhook.config.bookshield.BookShieldStore
import com.xiyunmn.cwmhook.feature.bookshield.BookShieldFeature
import com.xiyunmn.cwmhook.ui.settings.SettingsBackup
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfigStore
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.config.debug.DebugConfigStore
import com.xiyunmn.cwmhook.config.glassbar.GlassBarsConfigStore
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.config.performance.PerformanceConfigStore
import com.xiyunmn.cwmhook.config.popup.PopupConfigStore
import com.xiyunmn.cwmhook.config.readerfont.ReaderFontConfigStore
import com.xiyunmn.cwmhook.config.rewardad.RewardAdSkipConfigStore
import com.xiyunmn.cwmhook.config.startuptab.StartupTabConfigStore
import com.xiyunmn.cwmhook.config.statusbar.StatusBarConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundImporter
import com.xiyunmn.cwmhook.host.popup.BroadcastPopupHost
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsDraft
import com.xiyunmn.cwmhook.ui.settings.SettingsAction
import com.xiyunmn.cwmhook.ui.settings.SettingsSaveResult
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal object ModuleSettingsSaver {
    private const val TAG = "CWMHook.ModuleSettings"
    private val busy = AtomicBoolean()
    private val main = Handler(Looper.getMainLooper())

    fun save(
        context: Context,
        action: SettingsAction,
        original: ModuleSettingsDraft,
        draft: ModuleSettingsDraft,
        complete: (SettingsSaveResult) -> Unit,
    ) {
        if (!busy.compareAndSet(false, true)) {
            complete(SettingsSaveResult(original, listOf("其他设置正在保存")))
            return
        }
        if (!ModuleLifetime.beginTask()) {
            busy.set(false)
            complete(SettingsSaveResult(original, listOf("模块正在重载")))
            return
        }
        val startedAt = android.os.SystemClock.elapsedRealtime()
        fun finish() {
            busy.set(false)
            ModuleLifetime.finishTask()
        }
        fun deliver(result: SettingsSaveResult) {
            try {
                val operation = when (action) {
                    is SettingsAction.ImportConfig -> "导入配置"
                    SettingsAction.UnlockHiddenFeatures -> "解锁隐藏功能"
                    SettingsAction.ClearDirectory -> "清除导出路径"
                    SettingsAction.ImportFonts -> "保存字体设置"
                    is SettingsAction.ReorderFonts -> "调整字体顺序"
                    is SettingsAction.DeleteFont -> "删除字体"
                    is SettingsAction.SaveBackground -> "保存背景"
                    else -> "保存设置"
                }
                val outcome = if (result.failures.isEmpty()) "完成" else "失败项 · ${result.failures.joinToString("、")}"
                val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                HookDiagnostics.recordResult("settings", "$operation · $outcome · $elapsed ms")
                if (original.shield != result.saved.shield) BookShieldFeature.apply(result.saved.shield)
                if (!XposedCompat.isRetiring()) complete(result)
            } finally {
                finish()
            }
        }
        try {
            Thread({
                var posted = false
                try {
                    val result = runCatching { commitChanges(context, action, original, draft) }
                        .getOrElse {
                            ModuleFileLogger.e(TAG, "Settings save failed", it)
                            SettingsSaveResult(original, listOf("模块设置"))
                        }
                    posted = main.post { deliver(result) }
                } catch (failure: Throwable) {
                    ModuleFileLogger.e(TAG, "Cannot deliver settings save", failure)
                } finally {
                    if (!posted) finish()
                }
            }, "CWMHook-Settings").start()
        } catch (failure: Throwable) {
            ModuleFileLogger.e(TAG, "Cannot start settings save", failure)
            deliver(SettingsSaveResult(original, listOf("无法启动保存任务")))
        }
    }

    private fun commitChanges(
        context: Context,
        action: SettingsAction,
        old: ModuleSettingsDraft,
        edits: ModuleSettingsDraft,
    ): SettingsSaveResult {
        val failures = mutableListOf<String>()
        fun commit(label: String, write: () -> Boolean): Boolean {
            val saved = runCatching(write).getOrElse {
                ModuleFileLogger.w(TAG, "Cannot save $label", it)
                false
            }
            if (!saved) failures += label
            return saved
        }

        // 即时操作只提交自身依赖的项，其他编辑仍是草稿。
        val draft = when (action) {
            SettingsAction.Apply, SettingsAction.Restart, is SettingsAction.ImportConfig -> edits
            is SettingsAction.SaveBackground -> old.copy(readerBackground = action.config)
            SettingsAction.ImportFonts -> old.copy(readerFont = edits.readerFont)
            SettingsAction.UnlockHiddenFeatures -> {
                val unlocked = commit("解锁隐藏功能") {
                    LibraryToolsConfigStore.prepareUnlock(context) && ChapterBackupConfigStore.unlock(context)
                }
                val saved = if (unlocked) old.copy(chapterBackup = ChapterBackupConfigStore.readLocal(context)) else old
                return SettingsSaveResult(saved, failures)
            }
            SettingsAction.ClearDirectory -> old.copy(
                chapterBackup = old.chapterBackup.copy(exportTreeUri = null),
            )
            is SettingsAction.ReorderFonts -> {
                commit("字体顺序") { ReaderFontConfigStore.writeFonts(context, action.paths) }
                return SettingsSaveResult(old, failures)
            }
            is SettingsAction.DeleteFont -> {
                val target = File(action.path).absolutePath
                val remaining = ReaderFontConfigStore.readFonts(context).filterNot { File(it).absolutePath == target }
                if (commit("字体列表") { ReaderFontConfigStore.writeFonts(context, remaining) }) {
                    runCatching {
                        val fontsDir = File(context.filesDir, "cwmhook/fonts").canonicalFile
                        val file = File(target).canonicalFile
                        if (file.path.startsWith(fontsDir.path + File.separator) && file.isFile) file.delete()
                    }.onFailure { ModuleFileLogger.w(TAG, "Cannot remove font copy", it) }
                }
                return SettingsSaveResult(old, failures)
            }
        }

        // 版本只在内容变化时递增。切换后再切回、恢复默认值均按实际值比较。
        fun <T> changed(
            label: String,
            previous: T,
            version: Int,
            read: (Context) -> T,
            write: (Context, T) -> Boolean,
            withVersion: (Int) -> T,
        ): T {
            if (previous == withVersion(version)) return previous
            val next = withVersion(if (version == Int.MAX_VALUE) 1 else version + 1)
            if (commit(label) { write(context, next) }) return next
            // A failed commit can still expose the edited values to the next host callback.
            // Only restore this group, and never overwrite a newer value from another writer.
            runCatching {
                if (read(context) == next && !write(context, previous)) {
                    ModuleFileLogger.w(TAG, "Cannot restore $label after a failed commit")
                }
            }.onFailure { ModuleFileLogger.w(TAG, "Cannot restore $label", it) }
            return previous
        }

        val saved = old.copy()
        if (draft.shield != old.shield) {
            commit("书籍屏蔽") {
                saved.shield = BookShieldStore.save(context, old.shield, draft.shield) {
                    SettingsBackup.checkShieldSize(draft, it)
                }
                true
            }
        }
        saved.debug = changed(
            "详细日志", old.debug, old.debug.version, DebugConfigStore::readLocal, DebugConfigStore::writeLocal,
        ) { draft.debug.copy(version = it) }
        saved.statusBar = changed(
            "状态栏", old.statusBar, old.statusBar.version, StatusBarConfigStore::readLocal, StatusBarConfigStore::writeLocal,
        ) { draft.statusBar.copy(version = it) }
        saved.popups = changed(
            "弹窗与引导", old.popups, old.popups.version, PopupConfigStore::readLocal, PopupConfigStore::writeLocal,
        ) { draft.popups.copy(version = it) }
        val broadcast = draft.broadcastEnabled
        if (broadcast != null && old.broadcastEnabled != null && broadcast != old.broadcastEnabled &&
            commit("宝箱广播") { BroadcastPopupHost.writeEnabled(context, broadcast) }
        ) {
            saved.broadcastEnabled = broadcast
        }
        saved.bottomTab = changed(
            "底栏", old.bottomTab, old.bottomTab.version, BottomTabConfigStore::readLocal, BottomTabConfigStore::writeLocal,
        ) { draft.bottomTab.copy(version = it) }
        saved.glassBars = changed(
            "玻璃底栏", old.glassBars, old.glassBars.version, GlassBarsConfigStore::readLocal, GlassBarsConfigStore::writeLocal,
        ) { draft.glassBars.copy(version = it) }
        saved.readerFont = changed(
            "阅读字体", old.readerFont, old.readerFont.version, ReaderFontConfigStore::readLocal, ReaderFontConfigStore::writeLocal,
        ) { draft.readerFont.copy(version = it) }
        saved.autoSignIn = changed(
            "自动签到", old.autoSignIn, old.autoSignIn.version, AutoSignInConfigStore::readLocal, AutoSignInConfigStore::writeLocal,
        ) { draft.autoSignIn.copy(version = it) }
        saved.performance = changed(
            "性能优化", old.performance, old.performance.version,
            PerformanceConfigStore::readLocal, PerformanceConfigStore::writeLocal,
        ) { draft.performance.copy(startup = draft.performance.startup.copy(version = it)) }
        saved.startupTab = changed(
            "启动默认页", old.startupTab, old.startupTab.version, StartupTabConfigStore::readLocal, StartupTabConfigStore::writeLocal,
        ) { draft.startupTab.copy(version = it) }
        saved.rewardAdSkip = changed(
            "奖励设置", old.rewardAdSkip, old.rewardAdSkip.version, RewardAdSkipConfigStore::readLocal, RewardAdSkipConfigStore::writeLocal,
        ) { draft.rewardAdSkip.copy(version = it) }
        saved.chapterBackup = changed(
            "章节导出", old.chapterBackup, old.chapterBackup.version, ChapterBackupConfigStore::readLocal, ChapterBackupConfigStore::writeLocal,
        ) { draft.chapterBackup.copy(version = it) }
        if (draft.libraryTools != old.libraryTools &&
            commit("书库与阅读工具") { LibraryToolsConfigStore.writeLocal(context, draft.libraryTools) }
        ) {
            saved.libraryTools = draft.libraryTools
        }
        if (draft.readerBackground.copy(version = old.readerBackground.version) != old.readerBackground) {
            commit("阅读背景") {
                val applied = ReaderBackgroundImporter.saveDraft(context, old.readerBackground, draft.readerBackground)
                if (applied != null) saved.readerBackground = applied
                applied != null
            }
        }
        return SettingsSaveResult(saved, failures)
    }
}
