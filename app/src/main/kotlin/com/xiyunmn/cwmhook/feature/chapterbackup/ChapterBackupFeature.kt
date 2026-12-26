package com.xiyunmn.cwmhook.feature.chapterbackup

import android.app.Activity
import android.widget.Toast
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import io.github.libxposed.api.XposedModule

object ChapterBackupFeature {
    private const val TAG = "CWMHook.ChapterExport"

    private val hookInstaller = ChapterBackupHookInstaller(TAG)

    fun install(module: XposedModule, classLoader: ClassLoader) {
        hookInstaller.install(module, classLoader)
        ModuleFileLogger.i(TAG, "Chapter backup feature install requested")
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        hookInstaller.retryDeferredHooks(module, classLoader, reason)
    }

    fun prepareForHotReload(): Boolean = hookInstaller.prepareForHotReload()

    fun canHotReload(): Boolean = hookInstaller.canHotReload()

    internal fun restoreCatalogEntry(fragment: Any) = hookInstaller.injectCatalogExportEntry(fragment)

    fun launchDirectoryPicker(activity: Activity) {
        ChapterBackupDirectoryPicker.launch(activity, TAG)
    }

    fun clearExportDirectory(activity: Activity): Boolean {
        return ChapterBackupConfigStore.clearExportTreeUri(activity)
    }

    internal fun showCatalogExportSelector(
        activity: Activity,
        exporter: ChapterBackupExporter,
        bookInfo: Any?,
        downloadType: String?,
    ) {
        if (!ChapterBackupConfigStore.readLocal(activity).enabled) {
            Toast.makeText(activity, "章节导出未启用", Toast.LENGTH_SHORT).show()
            return
        }
        ChapterExportSelectionWindow(activity, exporter, bookInfo, downloadType).show()
    }
}
