package com.xiyunmn.cwmhook.feature.chapterbackup

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker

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
            intent,
        ) { context, data ->
            saveDirectory(context, data, logTag)
        }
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
