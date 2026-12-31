package com.xiyunmn.cwmhook.runtime

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.xiyunmn.cwmhook.app.ModuleSettingsFeature
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.compose.ModuleComposeEnvironment
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.core.runtime.ModuleOwnedUiCleaner
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.feature.advancedsearch.AdvancedSearchFeature
import com.xiyunmn.cwmhook.feature.autosignin.AutoSignInFeature
import com.xiyunmn.cwmhook.feature.bookdetail.BookDetailEnhanceFeature
import com.xiyunmn.cwmhook.feature.bookshield.BookShieldFeature
import com.xiyunmn.cwmhook.feature.bottomtab.BottomTabFeature
import com.xiyunmn.cwmhook.feature.chapterbackup.ChapterBackupFeature
import com.xiyunmn.cwmhook.feature.fulltextsearch.FullTextSearchFeature
import com.xiyunmn.cwmhook.feature.glassbar.GlassBarsFeature
import com.xiyunmn.cwmhook.feature.library.LibraryActionsFeature
import com.xiyunmn.cwmhook.feature.listening.ListeningFeature
import com.xiyunmn.cwmhook.feature.performance.PerformanceFeature
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundFeature
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeFeature
import com.xiyunmn.cwmhook.feature.rewardad.RewardAdSkipFeature
import com.xiyunmn.cwmhook.feature.shelfsearch.ShelfSearchFeature
import com.xiyunmn.cwmhook.feature.textinteraction.TextInteractionFeature
import com.xiyunmn.cwmhook.feature.settings.ThemeColorFeature
import com.xiyunmn.cwmhook.feature.startupprobe.StartupNetworkTaskProbe
import com.xiyunmn.cwmhook.feature.statusbar.ImmersiveStatusBarFeature
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object HotReloadCoordinator {
    private const val TAG = "CWMHook.HotReload"
    private const val MAIN_CLEANUP_TIMEOUT_MS = 2_500L
    private const val MAIN_CLEANUP_RUNNING_TIMEOUT_MS = 30_000L

    fun prepare(processName: String): Bundle? {
        if (!AutoSignInFeature.canHotReload()) {
            ModuleFileLogger.w(TAG, "Hot reload rejected: auto sign-in request is active")
            return null
        }
        if (!ChapterBackupFeature.canHotReload()) {
            ModuleFileLogger.w(TAG, "Hot reload rejected: chapter export/download is active")
            return null
        }

        if (!ModuleLifetime.canHotReload()) {
            ModuleFileLogger.w(TAG, "Hot reload rejected: module tasks or another reload are active")
            return null
        }
        if (!cleanupOnMain()) {
            if (XposedCompat.isRetiring()) {
                reportIncompleteCleanup()
            } else {
                ModuleFileLogger.w(TAG, "Hot reload rejected before cleanup; old generation remains active")
            }
            return null
        }

        return runCatching {
            val state = Bundle().apply {
                putString("processName", processName)
                putString("packageName", HostProcessInspector.currentApplication()?.packageName)
                putLong("retiredAt", System.currentTimeMillis())
            }
            ModuleFileLogger.i(TAG, "Old module generation retired: process=$processName")
            ModuleFileLogger.shutdownForHotReload()
            state
        }.onFailure { reportIncompleteCleanup(it) }.getOrNull()
    }

    private fun reportIncompleteCleanup(failure: Throwable? = null) {
        val message = "Hot reload cleanup incomplete; old hooks are passing through. Restart the host manually."
        ModuleFileLogger.e(TAG, message, failure)
        // 文件日志可能未启用或已关闭。
        runCatching {
            val detail = failure?.let { " · ${it.javaClass.name}" }.orEmpty()
            XposedCompat.module?.log(Log.ERROR, TAG, message + detail)
        }
    }

    private fun cleanupFeatures(): Boolean {
        var success = true
        fun cleanup(name: String, action: () -> Unit) {
            runCatching(action).onFailure {
                success = false
                ModuleFileLogger.e(TAG, "Hot reload cleanup failed: $name", it)
            }
        }

        var signInBusy = false
        cleanup("auto sign-in") { signInBusy = !AutoSignInFeature.prepareForHotReload() }
        if (signInBusy) {
            XposedCompat.cancelBeforeCleanup()
            return false
        }
        // 此后旧代资源可能已释放。即使某一步失败，也要继续解除其他独立的监听和窗口。
        cleanup("chapter backup") { check(ChapterBackupFeature.prepareForHotReload()) }
        cleanup("performance") { PerformanceFeature.prepareForHotReload() }
        cleanup("shelf search") { ShelfSearchFeature.prepareForHotReload() }
        cleanup("advanced search") { AdvancedSearchFeature.prepareForHotReload() }
        cleanup("reading time") { ReadTimeFeature.close() }
        cleanup("text interaction") { TextInteractionFeature.close() }
        cleanup("full text search") { FullTextSearchFeature.close() }
        cleanup("listening") { ListeningFeature.prepareForHotReload() }
        cleanup("library") { LibraryActionsFeature.prepareForHotReload() }
        cleanup("book detail") { BookDetailEnhanceFeature.prepareForHotReload() }
        cleanup("book shield") { BookShieldFeature.prepareForHotReload() }
        cleanup("reader background") { ReaderBackgroundFeature.prepareForHotReload() }
        cleanup("reward ad") { RewardAdSkipFeature.prepareForHotReload() }
        cleanup("glass bars") { GlassBarsFeature.prepareForHotReload() }
        cleanup("view tasks") { ModuleViewTaskRegistry.cancelAll() }
        cleanup("settings") { ModuleSettingsFeature.prepareForHotReload() }
        cleanup("compose windows") { ModuleComposeEnvironment.releaseAll() }
        val activities = HostProcessInspector.activities()
        cleanup("status bar") { ImmersiveStatusBarFeature.prepareForHotReload(activities) }
        activities.forEach { activity ->
            cleanup(activity.javaClass.name) { ModuleOwnedUiCleaner.clean(activity.window.decorView) }
        }
        cleanup("startup probe") { StartupNetworkTaskProbe.prepareForHotReload() }
        return success
    }

    fun resolveHostClassLoader(): ClassLoader? {
        val app = HostProcessInspector.currentApplication() ?: return null
        if (app.javaClass.name != CiweiMaoClasses.APP) return null
        return app.javaClass.classLoader ?: app.classLoader
    }

    fun restoreAfterReload() {
        Handler(Looper.getMainLooper()).post {
            if (XposedCompat.isRetiring()) return@post
            val foreground = HostProcessInspector.currentActivity()
            ReadTimeFeature.restore(foreground)
            // Recreating ReaderActivity4 on 371 loses its in-memory catalogue. A paused main
            // activity also keeps its old Fragment view and never repeats onCreateView.
            for (activity in HostProcessInspector.activities()) {
                if (activity.isFinishing || activity.isDestroyed) continue
                runCatching {
                    when (activity.javaClass.name) {
                        CiweiMaoClasses.MAIN_FRAME_ACTIVITY -> {
                            BottomTabFeature.restore(activity)
                            ModuleSettingsFeature.restoreProfileEntry(activity)
                            val shelf = HostProcessInspector.attachedFragment(activity, CiweiMaoClasses.BOOK_SHELF_FRAGMENT)
                            if (shelf != null) {
                                ModuleSettingsFeature.attachBookShelfLongPressEntry(shelf)
                                ShelfSearchFeature.attach(shelf)
                                ThemeColorFeature.attach(shelf)
                            }
                        }
                        CiweiMaoClasses.READER_ACTIVITY, CiweiMaoClasses.READER_LANDSCAPE -> {
                            ModuleSettingsFeature.attachReaderEntry(activity, "hotReload")
                            ListeningFeature.attachReader(activity)
                            ThemeColorFeature.attach(activity)
                            HostProcessInspector.attachedFragment(activity, CiweiMaoClasses.CATALOG_FRAGMENT)
                                ?.let(ChapterBackupFeature::restoreCatalogEntry)
                        }
                        // 371 重建后 ViewPager 复用旧 Fragment，排序按钮却指向尚未创建视图的新 frg1。
                        CiweiMaoClasses.CATALOG_ACTIVITY, CiweiMaoClasses.CATALOG_ACTIVITY_LANDSCAPE -> {
                            HostProcessInspector.attachedFragment(activity, CiweiMaoClasses.CATALOG_FRAGMENT)
                                ?.let(ChapterBackupFeature::restoreCatalogEntry)
                        }
                        else -> if (activity === foreground) activity.recreate()
                    }
                }.onFailure { ModuleFileLogger.w(TAG, "Failed to restore ${activity.javaClass.name}", it) }
            }
            runCatching { ImmersiveStatusBarFeature.restoreLiveWindows() }
                .onFailure { ModuleFileLogger.w(TAG, "Failed to restore status bars", it) }
            runCatching { GlassBarsFeature.applyRuntimeConfig() }
                .onFailure { ModuleFileLogger.w(TAG, "Failed to restore glass bars", it) }
        }
    }

    private fun cleanupOnMain(): Boolean {
        val gate = Any()
        var cancelled = false
        fun attempt(): Boolean = runCatching {
            if (!AutoSignInFeature.canHotReload() || !ChapterBackupFeature.canHotReload()) return@runCatching false
            // 超时取消与切入退役互斥。检查执行器和实际清理均在锁外进行。
            synchronized(gate) {
                if (cancelled || !ModuleLifetime.beginHotReloadIfIdle()) return@runCatching false
            }
            cleanupFeatures()
        }.onFailure { ModuleFileLogger.e(TAG, "Main-thread hot reload cleanup failed", it) }
            .getOrDefault(false)

        if (Looper.myLooper() == Looper.getMainLooper()) {
            return attempt()
        }
        val latch = CountDownLatch(1)
        var success = false
        val handler = Handler(Looper.getMainLooper())
        val cleanup = Runnable {
            try {
                success = attempt()
            } finally {
                latch.countDown()
            }
        }
        if (!handler.post(cleanup)) {
            return false
        }
        try {
            if (latch.await(MAIN_CLEANUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)) return success
            synchronized(gate) { cancelled = !XposedCompat.isRetiring() }
            if (cancelled) {
                handler.removeCallbacks(cleanup)
                ModuleFileLogger.w(TAG, "Hot reload timed out before cleanup started")
                return false
            }
            ModuleFileLogger.w(TAG, "Hot reload cleanup exceeded timeout after starting; waiting for completion")
            if (latch.await(MAIN_CLEANUP_RUNNING_TIMEOUT_MS, TimeUnit.MILLISECONDS)) return success
            ModuleFileLogger.w(TAG, "Hot reload cleanup did not finish within the extended timeout")
        } catch (_: InterruptedException) {
            synchronized(gate) { cancelled = true }
            handler.removeCallbacks(cleanup)
            Thread.currentThread().interrupt()
            ModuleFileLogger.w(TAG, "Interrupted while waiting for main-thread hot reload cleanup")
        }
        return false
    }
}
