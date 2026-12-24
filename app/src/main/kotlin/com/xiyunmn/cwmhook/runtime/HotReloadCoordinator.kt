package com.xiyunmn.cwmhook.runtime

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.app.ModuleSettingsFeature
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.core.runtime.ModuleOwnedUiCleaner
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.feature.autosignin.AutoSignInFeature
import com.xiyunmn.cwmhook.feature.bookdetail.BookDetailEnhanceFeature
import com.xiyunmn.cwmhook.feature.chapterbackup.ChapterBackupFeature
import com.xiyunmn.cwmhook.feature.glassbar.GlassBarsFeature
import com.xiyunmn.cwmhook.feature.library.LibraryActionsFeature
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundFeature
import com.xiyunmn.cwmhook.feature.rewardad.RewardAdSkipFeature
import com.xiyunmn.cwmhook.feature.shelfsearch.ShelfSearchFeature
import com.xiyunmn.cwmhook.feature.startupprobe.StartupNetworkTaskProbe
import com.xiyunmn.cwmhook.feature.statusbar.ImmersiveStatusBarFeature
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
        // 等待主线程时仍然允许原有回调执行。真正清理前才原子切换本代状态。
        val retiring = AtomicBoolean(false)
        val cleaned = runOnMainSync {
            if (!AutoSignInFeature.canHotReload() || !ChapterBackupFeature.canHotReload()) return@runOnMainSync
            if (!ModuleLifetime.beginHotReloadIfIdle()) return@runOnMainSync
            retiring.set(true)
            check(AutoSignInFeature.prepareForHotReload())
            check(ChapterBackupFeature.prepareForHotReload())
            ShelfSearchFeature.prepareForHotReload()
            LibraryActionsFeature.prepareForHotReload()
            BookDetailEnhanceFeature.prepareForHotReload()
            ReaderBackgroundFeature.prepareForHotReload()
            RewardAdSkipFeature.prepareForHotReload()
            GlassBarsFeature.prepareForHotReload()
            ModuleViewTaskRegistry.cancelAll()
            ModuleSettingsFeature.prepareForHotReload()
            val activities = HostProcessInspector.activities()
            ImmersiveStatusBarFeature.prepareForHotReload(activities)
            activities.forEach { activity ->
                ModuleOwnedUiCleaner.clean(activity.window.decorView)
            }
        }
        if (!cleaned || !retiring.get()) {
            if (retiring.get()) XposedCompat.cancelHotReload()
            ModuleFileLogger.w(TAG, "Hot reload rejected: old generation could not become idle")
            return null
        }

        StartupNetworkTaskProbe.prepareForHotReload()
        val state = Bundle().apply {
            putString("processName", processName)
            putString("packageName", HostProcessInspector.currentApplication()?.packageName)
            putLong("retiredAt", System.currentTimeMillis())
        }
        ModuleFileLogger.i(TAG, "Old module generation retired: process=$processName")
        ModuleFileLogger.shutdownForHotReload()
        return state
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
            // Recreating ReaderActivity4 on 371 loses its in-memory catalogue. A paused main
            // activity also keeps its old Fragment view and never repeats onCreateView.
            for (activity in HostProcessInspector.activities()) {
                if (activity.isFinishing || activity.isDestroyed) continue
                runCatching {
                    when (activity.javaClass.name) {
                        CiweiMaoClasses.MAIN_FRAME_ACTIVITY -> {
                            val shelf = HostProcessInspector.attachedFragment(activity, CiweiMaoClasses.BOOK_SHELF_FRAGMENT)
                            if (shelf != null) {
                                ModuleSettingsFeature.attachBookShelfLongPressEntry(shelf)
                                ShelfSearchFeature.attach(shelf)
                            }
                        }
                        CiweiMaoClasses.READER_ACTIVITY, CiweiMaoClasses.READER_LANDSCAPE -> {
                            ModuleSettingsFeature.attachReaderEntry(activity, "hotReload")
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

    private fun runOnMainSync(block: () -> Unit): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching(block).isSuccess
        }
        val latch = CountDownLatch(1)
        val success = AtomicBoolean(false)
        val claimed = AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        val cleanup = Runnable {
            if (!claimed.compareAndSet(false, true)) return@Runnable
            success.set(runCatching(block)
                .onFailure { throwable -> ModuleFileLogger.e(TAG, "Main-thread hot reload cleanup failed", throwable) }
                .isSuccess)
            latch.countDown()
        }
        if (!handler.post(cleanup)) {
            return false
        }
        val completed = runCatching { latch.await(MAIN_CLEANUP_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            .getOrDefault(false)
        if (!completed && claimed.compareAndSet(false, true)) {
            handler.removeCallbacks(cleanup)
            ModuleFileLogger.w(TAG, "Hot reload cleanup timed out before main-thread execution")
            return false
        }
        if (!completed) {
            ModuleFileLogger.w(TAG, "Hot reload cleanup exceeded timeout after starting; waiting for completion")
            val finished = runCatching { latch.await(MAIN_CLEANUP_RUNNING_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
                .onFailure { throwable ->
                    Thread.currentThread().interrupt()
                    ModuleFileLogger.w(TAG, "Interrupted while waiting for main-thread hot reload cleanup", throwable)
                }
                .getOrDefault(false)
            if (!finished) {
                ModuleFileLogger.w(TAG, "Hot reload cleanup did not finish within the extended timeout")
                return false
            }
        }
        return latch.count == 0L && success.get()
    }
}
