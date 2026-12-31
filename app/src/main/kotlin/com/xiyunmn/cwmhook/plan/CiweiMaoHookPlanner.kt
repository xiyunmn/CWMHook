package com.xiyunmn.cwmhook.plan

import com.xiyunmn.cwmhook.app.ModuleSettingsFeature
import com.xiyunmn.cwmhook.feature.advancedsearch.AdvancedSearchFeature
import com.xiyunmn.cwmhook.feature.autosignin.AutoSignInFeature
import com.xiyunmn.cwmhook.feature.bottomtab.BottomTabFeature
import com.xiyunmn.cwmhook.feature.bookdetail.BookDetailEnhanceFeature
import com.xiyunmn.cwmhook.feature.bookshield.BookShieldFeature
import com.xiyunmn.cwmhook.feature.chapterbackup.ChapterBackupFeature
import com.xiyunmn.cwmhook.feature.fulltextsearch.FullTextSearchFeature
import com.xiyunmn.cwmhook.feature.glassbar.GlassBarsFeature
import com.xiyunmn.cwmhook.feature.library.LibraryActionsFeature
import com.xiyunmn.cwmhook.feature.listening.ListeningFeature
import com.xiyunmn.cwmhook.feature.performance.PerformanceFeature
import com.xiyunmn.cwmhook.feature.popup.PopupFeature
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundFeature
import com.xiyunmn.cwmhook.feature.readerfont.ReaderFontFeature
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeFeature
import com.xiyunmn.cwmhook.feature.rewardad.RewardAdSkipFeature
import com.xiyunmn.cwmhook.feature.settings.ThemeColorFeature
import com.xiyunmn.cwmhook.feature.shelfsearch.ShelfSearchFeature
import com.xiyunmn.cwmhook.feature.textinteraction.TextInteractionFeature
import com.xiyunmn.cwmhook.feature.startupopt.StartupOptimizeFeature
import com.xiyunmn.cwmhook.feature.startuptab.StartupTabFeature
import com.xiyunmn.cwmhook.feature.statusbar.ImmersiveStatusBarFeature
import com.xiyunmn.cwmhook.host.CiweiMaoPackages

internal object CiweiMaoHookPlanner {
    // 2.9.371 runs the reader, bookshelf and account session in the main process.
    fun supports(processName: String): Boolean = processName == CiweiMaoPackages.NOVEL

    val applicationReady by lazy {
        listOf(
            HookInstallEntry("statusbar", "状态栏", ImmersiveStatusBarFeature::install, ImmersiveStatusBarFeature::retryDeferredHooks),
            HookInstallEntry("theme", "主题色切换解耦", ThemeColorFeature::install, { module, loader, _ ->
                ThemeColorFeature.install(module, loader)
            }),
            HookInstallEntry("bottomtab", "底栏", BottomTabFeature::install, BottomTabFeature::retryDeferredHooks),
            HookInstallEntry(PopupFeature.ID, PopupFeature.LABEL, PopupFeature::install, PopupFeature::retryDeferredHooks),
            HookInstallEntry("startup", "启动加速", StartupOptimizeFeature::install, StartupOptimizeFeature::retryDeferredHooks, early = true),
            HookInstallEntry(PerformanceFeature.ID, PerformanceFeature.LABEL, PerformanceFeature::install, PerformanceFeature::retryDeferredHooks),
            HookInstallEntry("startuptab", "启动页", StartupTabFeature::install, StartupTabFeature::retryDeferredHooks),
            HookInstallEntry("readerfont", "阅读字体", ReaderFontFeature::install, ReaderFontFeature::retryDeferredHooks),
            HookInstallEntry("autosignin", "自动签到", AutoSignInFeature::install, AutoSignInFeature::retryDeferredHooks),
            HookInstallEntry("reward", "任务页", RewardAdSkipFeature::install, RewardAdSkipFeature::retryDeferredHooks),
            HookInstallEntry("chapterbackup", "章节导出", ChapterBackupFeature::install, ChapterBackupFeature::retryDeferredHooks),
            HookInstallEntry("settings", "模块设置", ModuleSettingsFeature::install, ModuleSettingsFeature::retryDeferredHooks),
            HookInstallEntry("glassbar", "悬浮底栏", GlassBarsFeature::install, GlassBarsFeature::retryDeferredHooks),
            HookInstallEntry("shelfsearch", "书架搜索", ShelfSearchFeature::install, ShelfSearchFeature::retryDeferredHooks),
            HookInstallEntry("library", "标签搜索与存图", LibraryActionsFeature::install, LibraryActionsFeature::retryDeferredHooks),
            HookInstallEntry("advancedsearch", "高级搜索", AdvancedSearchFeature::install, AdvancedSearchFeature::retryDeferredHooks),
            HookInstallEntry("fulltextsearch", "全文搜索", FullTextSearchFeature::install, FullTextSearchFeature::retryDeferredHooks),
            HookInstallEntry("textinteraction", "文本交互增强", TextInteractionFeature::install, TextInteractionFeature::retryDeferredHooks),
            HookInstallEntry(ReadTimeFeature.ID, "阅读时长", ReadTimeFeature::install, ReadTimeFeature::retryDeferredHooks),
            HookInstallEntry("listening", "第三方听书", ListeningFeature::install, ListeningFeature::retryDeferredHooks),
            HookInstallEntry("bookdetail", "书籍详情增强", BookDetailEnhanceFeature::install, BookDetailEnhanceFeature::retryDeferredHooks),
            HookInstallEntry(BookShieldFeature.ID, BookShieldFeature.LABEL, BookShieldFeature::install, BookShieldFeature::retry),
            HookInstallEntry("readerbg", "阅读背景", ReaderBackgroundFeature::install, ReaderBackgroundFeature::retryDeferredHooks),
        )
    }

    val packageReady by lazy { applicationReady.filter { it.early } }
}
