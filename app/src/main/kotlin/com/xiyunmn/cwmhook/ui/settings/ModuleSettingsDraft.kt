package com.xiyunmn.cwmhook.ui.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xiyunmn.cwmhook.config.bookshield.BookShieldConfig
import com.xiyunmn.cwmhook.config.bookshield.BookShieldStore
import com.xiyunmn.cwmhook.config.autosignin.AutoSignInConfig
import com.xiyunmn.cwmhook.config.autosignin.AutoSignInConfigStore
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfig
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfigStore
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfig
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.config.debug.DebugConfig
import com.xiyunmn.cwmhook.config.debug.DebugConfigStore
import com.xiyunmn.cwmhook.config.glassbar.GlassBarsConfig
import com.xiyunmn.cwmhook.config.glassbar.GlassBarsConfigStore
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfig
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.config.performance.PerformanceConfig
import com.xiyunmn.cwmhook.config.performance.PerformanceConfigStore
import com.xiyunmn.cwmhook.config.popup.PopupConfig
import com.xiyunmn.cwmhook.config.popup.PopupConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerfont.ReaderFontConfig
import com.xiyunmn.cwmhook.config.readerfont.ReaderFontConfigStore
import com.xiyunmn.cwmhook.config.rewardad.RewardAdSkipConfig
import com.xiyunmn.cwmhook.config.rewardad.RewardAdSkipConfigStore
import com.xiyunmn.cwmhook.config.startuptab.StartupTabConfig
import com.xiyunmn.cwmhook.config.startuptab.StartupTabConfigStore
import com.xiyunmn.cwmhook.config.statusbar.StatusBarConfig
import com.xiyunmn.cwmhook.config.statusbar.StatusBarConfigStore
import com.xiyunmn.cwmhook.ui.readerbg.BackgroundEditorState

internal data class ModuleSettingsDraft(
    var statusBar: StatusBarConfig = StatusBarConfigStore.defaultConfig(),
    var performance: PerformanceConfig = PerformanceConfig(),
    var popups: PopupConfig = PopupConfig(),
    var shield: BookShieldConfig = BookShieldConfig(),
    // 宿主偏好只在打开弹窗设置时读取，空值表示尚未取得有效的原值。
    var broadcastEnabled: Boolean? = null,
    var bottomTab: BottomTabConfig = BottomTabConfigStore.defaultConfig(),
    var glassBars: GlassBarsConfig = GlassBarsConfigStore.defaultConfig(),
    var readerFont: ReaderFontConfig = ReaderFontConfigStore.defaultConfig(),
    var autoSignIn: AutoSignInConfig = AutoSignInConfigStore.defaultConfig(),
    var startupTab: StartupTabConfig = StartupTabConfigStore.defaultConfig(),
    var rewardAdSkip: RewardAdSkipConfig = RewardAdSkipConfigStore.defaultConfig(),
    var chapterBackup: ChapterBackupConfig = ChapterBackupConfigStore.defaultConfig(),
    var debug: DebugConfig = DebugConfigStore.defaultConfig(),
    var libraryTools: LibraryToolsConfig = LibraryToolsConfig(),
    var readerBackground: ReaderBackgroundConfig = ReaderBackgroundConfigStore.defaultConfig(),
) {
    fun requiresRestartFrom(old: ModuleSettingsDraft): Boolean {
        fun PerformanceConfig.startupOptions() = startup.takeIf { enabled && it.enabledCount > 0 }?.copy(version = 0)
        return performance.startupOptions() != old.performance.startupOptions() ||
            startupTab != old.startupTab || rewardAdSkip != old.rewardAdSkip
    }

    companion object {
        fun readLocal(context: Context) = ModuleSettingsDraft(
            statusBar = StatusBarConfigStore.readLocal(context),
            performance = PerformanceConfigStore.readLocal(context),
            popups = PopupConfigStore.readLocal(context),
            shield = runCatching { BookShieldStore.read(context) }.getOrDefault(BookShieldConfig()),
            bottomTab = BottomTabConfigStore.readLocal(context),
            glassBars = GlassBarsConfigStore.readLocal(context),
            readerFont = ReaderFontConfigStore.readLocal(context),
            autoSignIn = AutoSignInConfigStore.readLocal(context),
            startupTab = StartupTabConfigStore.readLocal(context),
            rewardAdSkip = RewardAdSkipConfigStore.readLocal(context),
            chapterBackup = ChapterBackupConfigStore.readLocal(context),
            debug = DebugConfigStore.readLocal(context),
            libraryTools = LibraryToolsConfigStore.readLocal(context),
            readerBackground = ReaderBackgroundConfigStore.readLocal(context),
        )
    }
}

internal sealed interface SettingsAction {
    object Apply : SettingsAction
    object Restart : SettingsAction
    data class ImportConfig(val restart: Boolean) : SettingsAction
    object ImportFonts : SettingsAction
    object UnlockHiddenFeatures : SettingsAction
    object ClearDirectory : SettingsAction
    data class SaveBackground(val config: ReaderBackgroundConfig) : SettingsAction
    data class ReorderFonts(val paths: List<String>) : SettingsAction
    data class DeleteFont(val path: String) : SettingsAction
}

internal data class SettingsSaveResult(
    val saved: ModuleSettingsDraft,
    val failures: List<String>,
)

// 同一份编辑状态随设置窗口恢复。保存期间换肤、重建时，结果只交给当前挂载的页面。
internal class ModuleSettingsSession(
    var saved: ModuleSettingsDraft,
    var backgroundNightSlot: Boolean = false,
) {
    var draft = saved.copy()
    val popupPage by lazy { PopupPageState() }
    val performancePage by lazy { PerformancePageState() }
    var readTimePage by mutableStateOf<ReadTimeEditor?>(null)
    var glassScene = ModuleSettingsGlassBarRows.Scene.MAIN
    var saving = false
    var backgroundEdit: BackgroundEditorState? = null
    var backgroundListIndex = 0
    var backgroundScrollY = 0
    var page: ModuleSettingsPage? = null
    var pending: Pair<SettingsAction, SettingsSaveResult>? = null

    fun complete(action: SettingsAction, result: SettingsSaveResult) {
        pending = action to result
        page?.deliverSaveResult()
    }
}
