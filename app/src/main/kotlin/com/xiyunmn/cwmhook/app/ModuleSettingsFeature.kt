package com.xiyunmn.cwmhook.app

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.disclaimer.ModuleDisclaimerStore
import com.xiyunmn.cwmhook.core.compose.ModuleComposeEnvironment
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.feature.advancedsearch.AdvancedSearchFeature
import com.xiyunmn.cwmhook.feature.autosignin.AutoSignInFeature
import com.xiyunmn.cwmhook.feature.bookdetail.BookDetailEnhanceFeature
import com.xiyunmn.cwmhook.feature.bottomtab.BottomTabFeature
import com.xiyunmn.cwmhook.feature.chapterbackup.ChapterBackupFeature
import com.xiyunmn.cwmhook.feature.fulltextsearch.FullTextSearchFeature
import com.xiyunmn.cwmhook.feature.glassbar.GlassBarsFeature
import com.xiyunmn.cwmhook.feature.library.LibraryActionsFeature
import com.xiyunmn.cwmhook.feature.listening.ListeningFeature
import com.xiyunmn.cwmhook.feature.performance.PerformanceFeature
import com.xiyunmn.cwmhook.feature.popup.PopupFeature
import com.xiyunmn.cwmhook.feature.settings.ThemeColorFeature
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundFeature
import com.xiyunmn.cwmhook.feature.readerfont.ReaderFontFeature
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeFeature
import com.xiyunmn.cwmhook.feature.settings.ModuleSettingsEntryResolver
import com.xiyunmn.cwmhook.feature.settings.ModuleSettingsHookInstaller
import com.xiyunmn.cwmhook.feature.settings.ProfileSettingsRow
import com.xiyunmn.cwmhook.feature.shelfsearch.ShelfSearchFeature
import com.xiyunmn.cwmhook.feature.textinteraction.TextInteractionFeature
import com.xiyunmn.cwmhook.feature.startupprobe.StartupNetworkTaskProbe
import com.xiyunmn.cwmhook.feature.statusbar.ImmersiveStatusBarFeature
import com.xiyunmn.cwmhook.host.popup.BroadcastPopupHost
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.restart.SettingsHostRestarter
import com.xiyunmn.cwmhook.ui.settings.ModuleRiskDisclaimerDialog
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsDraft
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsPage
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsPageWindow
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsSession
import io.github.libxposed.api.XposedModule
import java.util.WeakHashMap

object ModuleSettingsFeature {
    private const val TAG = "CWMHook.ModuleSettings"

    private val entryResolver = ModuleSettingsEntryResolver()
    private val hookInstaller = ModuleSettingsHookInstaller(
        logTag = TAG,
        onBookShelfEntryReady = ::attachBookShelfLongPressEntry,
        onProfileEntryReady = { title ->
            ProfileSettingsRow.attach(title) { view ->
                val activity = entryResolver.findActivity(view.context)
                if (activity != null && !activity.isFinishing && !activity.isDestroyed) showSettings(activity)
            }?.let { profileEntries[it] = Unit }
        },
        onMainFrameActivityReady = ::onMainFrameActivityReady,
        onReaderActivityReady = ::onReaderActivityReady,
        onMainFrameActivitySaveState = ::onMainFrameActivitySaveState,
        onMainFrameActivityDestroy = ::onMainFrameActivityDestroy,
        onHostThemeChangeStarted = ModuleSettingsPageWindow::captureActiveForHostChange,
        onHostThemeChanged = ::onHostThemeChanged,
        isBackKey = ModuleSettingsPageWindow::isBackKey,
        hasPanel = ModuleSettingsPageWindow::hasPanel,
        closePanel = { activity, reason -> closeExistingSettings(activity, reason) },
    )
    private val attachedEntries = WeakHashMap<View, String>()
    private val profileEntries = WeakHashMap<ProfileSettingsRow, Unit>()
    private var prepared = false

    private fun prepareSettings(activity: Activity) {
        if (prepared || !ModuleLifetime.beginTask()) return
        prepared = true
        val app = activity.applicationContext
        try {
            Thread({
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                    // 预热资源、偏好和文字排版。真正打开时仍按最新配置创建草稿。
                    val resources = ModuleComposeEnvironment.resources(app)
                    if (ModuleDisclaimerStore.isAccepted(app)) {
                        ModuleSettingsDraft.readLocal(app)
                        ModuleSettingsPage.prepareText(app, resources.getString(R.string.settings_title))
                    }
                } catch (error: Throwable) {
                    ModuleFileLogger.w(TAG, "Cannot prepare settings resources", error)
                } finally {
                    ModuleLifetime.finishTask()
                }
            }, "CWMHook-SettingsInit").start()
        } catch (error: Throwable) {
            prepared = false
            ModuleLifetime.finishTask()
            ModuleFileLogger.w(TAG, "Cannot schedule settings initialization", error)
        }
    }

    fun install(module: XposedModule, classLoader: ClassLoader) {
        hookInstaller.install(module, classLoader)
        ReaderBackgroundFeature.onOpenFullManager = { act, night ->
            showSettings(act, ModuleSettingsPage.Page.ReaderBackground, night)
        }
        ModuleFileLogger.i(TAG, "Module settings feature install requested")
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        hookInstaller.retryDeferredHooks(module, classLoader, reason)
    }

    fun prepareForHotReload() {
        ModuleSettingsPageWindow.detachAll("hot reload")
        attachedEntries.keys.toList().forEach { anchor ->
            anchor.setOnLongClickListener(null)
            anchor.isLongClickable = false
        }
        attachedEntries.clear()
        profileEntries.keys.toList().forEach(ProfileSettingsRow::remove)
        profileEntries.clear()
    }

    internal fun restoreProfileEntry(activity: Activity) = hookInstaller.attachProfile(activity.window.decorView)

    internal fun attachBookShelfLongPressEntry(fragment: Any) {
        val anchor = entryResolver.bookShelfAnchor(fragment) ?: return
        attachLongPressEntry(anchor, "bookshelf:onCreateView") {
            entryResolver.findActivity(anchor.context) ?: entryResolver.fragmentActivity(fragment)
        }
    }

    private fun onMainFrameActivityReady(activity: Activity, reason: String) {
        restoreSettingsIfNeeded(activity, reason)
    }

    private fun onReaderActivityReady(activity: Activity, reason: String) {
        restoreSettingsIfNeeded(activity, reason)
        attachReaderEntry(activity, reason)
    }

    internal fun attachReaderEntry(activity: Activity, reason: String) {
        val anchor = entryResolver.readerMoreAnchor(activity) ?: return
        attachLongPressEntry(anchor, "reader:$reason") { activity }
    }

    private fun onMainFrameActivitySaveState(activity: Activity, reason: String) {
        ModuleSettingsPageWindow.captureActiveForHostChange(reason)
    }

    private fun onMainFrameActivityDestroy(activity: Activity, reason: String) {
        ModuleSettingsPageWindow.handleHostActivityDestroy(activity, reason)
    }

    private fun onHostThemeChanged(reason: String) {
        ModuleComposeEnvironment.refreshSkins()
        profileEntries.keys.toList().forEach { row ->
            ModuleViewTaskRegistry.post(row) { if (row.isAttachedToWindow) row.refresh() }
        }
        ListeningFeature.refreshTheme()
        ModuleSettingsPageWindow.refreshActiveThemes(reason)
    }

    private fun restoreSettingsIfNeeded(activity: Activity, reason: String) {
        if (!prepared) ModuleViewTaskRegistry.postOnAnimation(activity.window.decorView) {
            if (!activity.isFinishing && !activity.isDestroyed) prepareSettings(activity)
        }
        ModuleSettingsPageWindow.restoreIfNeeded(
            activity = activity,
            createPage = ::createPage,
            reason = reason,
            onShown = {
                ModuleFileLogger.i(TAG, "Module settings page restored/shown: ${it.javaClass.name}")
            },
            onReused = {
                ModuleFileLogger.i(TAG, "Module settings page restore reused: ${it.javaClass.name}")
            },
            onClosed = { closeReason -> onSettingsClosed(activity, closeReason) },
        )
    }

    private fun attachLongPressEntry(anchor: View, reason: String, activityProvider: () -> Activity?) {
        if (attachedEntries[anchor] == reason) {
            return
        }
        anchor.setOnLongClickListener { view ->
            val activity = entryResolver.findActivity(view.context) ?: activityProvider()
            if (activity == null || activity.isFinishing) {
                ModuleFileLogger.w(TAG, "Module settings requested without live Activity")
                return@setOnLongClickListener true
            }
            showSettings(activity)
            true
        }
        anchor.isLongClickable = true
        attachedEntries[anchor] = reason
        ModuleFileLogger.i(TAG, "Module settings long press entry attached: $reason")
    }

    private fun showSettings(
        activity: Activity,
        entryPage: ModuleSettingsPage.Page = ModuleSettingsPage.Page.Overview,
        backgroundNightSlot: Boolean = false,
    ) {
        prepareSettings(activity)
        if (!ModuleDisclaimerStore.isAccepted(activity)) {
            ModuleRiskDisclaimerDialog(activity).show {
                if (ModuleDisclaimerStore.setAccepted(activity)) {
                    showSettings(activity, entryPage, backgroundNightSlot)
                } else {
                    Toast.makeText(activity, "确认状态保存失败，请稍后重试", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        ModuleSettingsPageWindow.show(
            activity = activity,
            animateFromReader = entryPage == ModuleSettingsPage.Page.ReaderBackground,
            createPage = { owner, overlay, theme, state ->
                val initial = state ?: ModuleSettingsPage.RestoreState(
                    session = ModuleSettingsSession(ModuleSettingsDraft.readLocal(owner), backgroundNightSlot),
                    entryPage = entryPage,
                )
                createPage(owner, overlay, theme, initial)
            },
            onShown = {
                ModuleFileLogger.i(TAG, "Module settings page shown: ${it.javaClass.name}")
            },
            onReused = {
                ModuleFileLogger.i(TAG, "Module settings page reused: ${it.javaClass.name}")
            },
            onClosed = { reason -> onSettingsClosed(activity, reason) },
        )
    }

    private fun createPage(activity: Activity, overlay: FrameLayout, theme: PanelTheme, restoreState: Any?): View {
        val restored = restoreState as? ModuleSettingsPage.RestoreState
        val session = restored?.session ?: ModuleSettingsSession(ModuleSettingsDraft.readLocal(activity))
        return ModuleSettingsPage(
            activity = activity,
            overlay = overlay,
            theme = theme,
            session = session,
            restoreState = restored,
            manualSignInRunning = AutoSignInFeature.manualInProgress,
            readBroadcastEnabled = { BroadcastPopupHost.readEnabled(activity.applicationContext) },
            canChangeBroadcast = { BroadcastPopupHost.canChange(activity.applicationContext) },
            onManualAutoSignIn = {
                AutoSignInFeature.triggerManual(activity)
            },
            onImportReaderFonts = {
                ReaderFontFeature.startFontImport(activity) { session.page?.onFontsImported() }
            },
            onChooseChapterBackupDirectory = {
                ChapterBackupFeature.launchDirectoryPicker(activity)
            },
            onSave = { action, original, draft, complete ->
                ModuleSettingsSaver.save(activity.applicationContext, action, original, draft, complete)
            },
            onApply = { original, saved -> applyChanges(activity, original, saved) },
            onRestartHost = {
                restartHost(activity)
            },
            onClose = { reason ->
                ModuleSettingsPageWindow.close(overlay, reason) { closeReason -> onSettingsClosed(activity, closeReason) }
            },
        )
    }

    private fun applyChanges(activity: Activity, old: ModuleSettingsDraft, saved: ModuleSettingsDraft) {
        fun applySetting(label: String, action: () -> Unit) {
            runCatching(action).onFailure { ModuleFileLogger.w(TAG, "Cannot apply $label", it) }
        }
        if (saved.debug != old.debug) applySetting("debug") {
            ModuleFileLogger.setDetailedFileLoggingEnabled(saved.debug.detailedFileLogEnabled)
            StartupNetworkTaskProbe.setDiagnostics(saved.debug.detailedFileLogEnabled)
        }
        if (saved.statusBar != old.statusBar) applySetting("status bar") {
            ImmersiveStatusBarFeature.applyRuntimeConfig(activity)
        }
        if (saved.performance != old.performance) applySetting("performance") {
            PerformanceFeature.applyRuntimeConfig(saved.performance)
        }
        if (saved.popups != old.popups) applySetting("popup rules") {
            PopupFeature.applyRuntimeConfig(saved.popups)
        }
        if (saved.bottomTab != old.bottomTab) applySetting("bottom tab") {
            BottomTabFeature.applyRuntimeConfig(activity, saved.bottomTab, "module settings")
        }
        if (saved.glassBars != old.glassBars) applySetting("glass bars") {
            GlassBarsFeature.applyRuntimeConfig()
        }
        val before = old.libraryTools
        val after = saved.libraryTools
        if (before.canCopyBody != after.canCopyBody || before.canCopyParagraph != after.canCopyParagraph ||
            before.canCopyReview != after.canCopyReview || before.canCopyIntro != after.canCopyIntro ||
            before.fullTextSearch != after.fullTextSearch
        ) applySetting("text interaction") { TextInteractionFeature.close() }
        if (before.keepNightFollow != after.keepNightFollow) ThemeColorFeature.enabled = after.keepNightFollow
        if (before.advancedSearch != after.advancedSearch) applySetting("advanced search") {
            AdvancedSearchFeature.applyRuntimeConfig()
        }
        if (before.fullTextSearch != after.fullTextSearch || before.searchAutoDownload != after.searchAutoDownload) {
            applySetting("full text search") { FullTextSearchFeature.close() }
        }
        if (before.readTime != after.readTime || before.activeReadTime != after.activeReadTime) {
            applySetting("read time") { ReadTimeFeature.applyRuntimeConfig(activity, after) }
        }
        if (before.listening != after.listening) applySetting("listening") {
            ListeningFeature.applyRuntimeConfig(activity)
        }
        if (before.shelfSearch != after.shelfSearch) applySetting("shelf search") {
            ShelfSearchFeature.applyRuntimeConfig(activity)
        }
        if (before.tagSearch != after.tagSearch || before.saveReaderImage != after.saveReaderImage ||
            before.classicBookDetailTags != after.classicBookDetailTags
        ) {
            applySetting("library actions") { LibraryActionsFeature.applyRuntimeConfig(activity) }
        }
        if (before.bookDetailBlur != after.bookDetailBlur || before.classicBookDetailTags != after.classicBookDetailTags ||
            before.originalCover != after.originalCover
        ) {
            applySetting("book detail enhance") { BookDetailEnhanceFeature.applyRuntimeConfig(activity) }
            if (before.bookDetailBlur != after.bookDetailBlur) {
                applySetting("status bar detail sync") { ImmersiveStatusBarFeature.applyRuntimeConfig(activity) }
            }
        }
        if (saved.readerBackground != old.readerBackground) {
            applySetting("reader background") { ReaderBackgroundFeature.applyRuntimeConfig(activity, saved.readerBackground) }
        }
    }

    private fun restartHost(activity: Activity) {
        SettingsHostRestarter.restartHost(activity) {
            ModuleFileLogger.i(TAG, "Restart host requested from module settings")
        }
    }

    private fun logSettingsClosed(reason: String) {
        ModuleFileLogger.i(TAG, "Module settings closed: $reason")
    }

    private fun closeExistingSettings(activity: Activity, reason: String): Boolean {
        val closed = ModuleSettingsPageWindow.closeExisting(activity, reason) { closeReason ->
            onSettingsClosed(activity, closeReason)
        }
        return closed
    }

    private fun onSettingsClosed(activity: Activity, reason: String) {
        logSettingsClosed(reason)
    }
}
