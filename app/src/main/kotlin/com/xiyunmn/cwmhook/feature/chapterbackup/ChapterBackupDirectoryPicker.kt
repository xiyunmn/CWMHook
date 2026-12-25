package com.xiyunmn.cwmhook.feature.chapterbackup

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import java.util.Locale

internal object ChapterBackupDirectoryPicker {
    fun launch(activity: Activity, logTag: String) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        ModuleFilePicker.launch(
            activity, ModuleFilePicker.Request.EXPORT_DIRECTORY,
            resolve = { ModuleFilePicker.Target(intent, directoryHandlers(it, intent)) },
        ) { context, data ->
            saveDirectory(context, data, logTag)
        }
    }

    private val componentHints = listOf(
        "filemanager", "fileexplorer", "filebrowser", "filepicker", "folderpicker", "myfiles", "hidisk", ".files",
    )
    private val labelHints = listOf("file manager", "files", "文件", "檔案", "ファイル")

    @Suppress("DEPRECATION")
    private fun directoryHandlers(context: Context, intent: Intent): List<ComponentName> {
        val pm = context.packageManager
        val handlers = runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY) }
            .getOrDefault(emptyList())
        val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        val vendorTokens = ModuleFilePicker.deviceVendorTokens()
        return handlers.filter { result ->
            val info = result.activityInfo ?: return@filter false
            val app = info.applicationInfo ?: return@filter false
            if (!info.enabled || !info.exported || !app.enabled || info.packageName == context.packageName ||
                info.packageName == "android" || info.packageName.contains("documentsui", ignoreCase = true)
            ) return@filter false
            if (app.flags and systemFlags != 0 && ModuleFilePicker.isVendorPackage(info.packageName, vendorTokens)) {
                return@filter true
            }
            val identity = "${info.packageName} ${info.name}".lowercase(Locale.ROOT)
            if (componentHints.any(identity::contains)) return@filter true
            val label = runCatching { result.loadLabel(pm).toString().lowercase(Locale.ROOT) }.getOrDefault("")
            labelHints.any(label::contains)
        }.sortedWith(
            compareByDescending<ResolveInfo> { ModuleFilePicker.isVendorPackage(it.activityInfo.packageName, vendorTokens) }
                .thenByDescending { it.activityInfo.applicationInfo.flags and systemFlags != 0 },
        ).map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
            .distinct()
    }

    private fun saveDirectory(context: Context, data: Intent?, logTag: String): ModuleFilePicker.Result {
        val uri = data?.data ?: return ModuleFilePicker.Result("未选择导出路径")
        val required = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if ((data.flags and required) != required) {
            return ModuleFilePicker.Result("未取得目录读写权限，请重新选择")
        }
        try {
            context.contentResolver.takePersistableUriPermission(uri, required)
        } catch (error: SecurityException) {
            ModuleFileLogger.w(logTag, "Cannot persist chapter backup directory permission", error)
            return ModuleFilePicker.Result("无法保留目录访问权限，请重新选择")
        }
        val previous = ChapterBackupConfigStore.readLocal(context)
        val updated = previous.copy(
            exportTreeUri = uri.toString(),
            version = ChapterBackupConfigStore.nextVersion(previous),
        )
        if (!ChapterBackupConfigStore.writeLocal(context, updated)) {
            if (ChapterBackupConfigStore.readLocal(context) == updated) {
                ChapterBackupConfigStore.writeLocal(context, previous)
            }
            ModuleFileLogger.w(logTag, "Failed to save chapter backup directory")
            return ModuleFilePicker.Result("路径保存失败，请查看日志")
        }
        ModuleFileLogger.i(logTag, "Chapter backup export directory saved")
        return ModuleFilePicker.Result("章节导出路径已保存")
    }
}
