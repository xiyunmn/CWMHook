package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.xiyunmn.cwmhook.core.compose.ModuleComposeEnvironment
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker.Request
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker.Result
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object SettingsFiles {
    private const val NO_LOGS = "暂无可导出的日志，请先开启详细日志并复现问题"

    private fun destination(type: String, label: String, extension: String): Intent {
        val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            this.type = type
            putExtra(Intent.EXTRA_TITLE, "CWMHook-$label-$timestamp.$extension")
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    private fun Intent?.document(): Uri? {
        val uri = this?.data ?: this?.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
        return uri?.takeIf { it.scheme == "content" && !it.authority.isNullOrBlank() }
    }

    fun exportConfig(activity: Activity, saved: ModuleSettingsDraft) {
        val picker = destination("application/json", "settings", "json")
        ModuleFilePicker.launch(activity, Request.EXPORT_SETTINGS, picker) { context, data ->
            val uri = data.document() ?: return@launch Result("请选择可写入的文件")
            val bytes = SettingsBackup.export(saved)
            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            HookDiagnostics.recordResult("settings", "配置导出完成")
            Result("配置已导出")
        }
    }

    fun importConfig(activity: Activity, session: ModuleSettingsSession) {
        val target = WeakReference(session)
        val original = session.saved.copy()
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/json", "text/plain", "application/octet-stream"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ModuleFilePicker.launch(activity, Request.IMPORT_SETTINGS, picker) { context, data ->
            val uri = data.document() ?: return@launch Result("请选择配置文件")
            val preview = try {
                val input = context.contentResolver.openInputStream(uri) ?: return@launch Result("无法读取配置文件")
                input.use { SettingsBackup.read(it, original) }
            } catch (failure: IOException) {
                ModuleFileLogger.w("CWMHook.Settings", "Cannot read settings backup", failure)
                HookDiagnostics.recordResult("settings", "配置导入失败 · 无法读取文件")
                return@launch Result("无法读取配置文件")
            } catch (failure: Exception) {
                ModuleFileLogger.w("CWMHook.Settings", "Invalid settings backup", failure)
                HookDiagnostics.recordResult("settings", "配置导入失败 · 文件校验未通过")
                return@launch Result("请选择有效的 CWMHook 配置文件（JSON，最大 1 MiB）")
            }
            Result { owner ->
                val page = target.get()?.page
                if (page == null || !page.previewImport(original, preview)) {
                    Toast.makeText(owner, "设置已变化，请重新导入", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun exportDiagnostics(activity: Activity, snapshot: HookDiagnostics.Snapshot, device: DiagnosticEnvironment) {
        val picker = destination("text/plain", "diagnostics", "txt")
        ModuleFilePicker.launch(activity, Request.EXPORT_DIAGNOSTICS, picker) { context, data ->
            val uri = data.document() ?: return@launch Result("请选择可写入的文件")
            // 在选择器的工作线程生成报告，沿用点按时的页面快照。
            val report = snapshot.report(ModuleComposeEnvironment.resources(context), device)
            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                it.write(report.toByteArray(Charsets.UTF_8))
            }
            Result("诊断报告已导出")
        }
    }

    suspend fun clearLogs(): Boolean {
        if (!ModuleLifetime.beginTask()) return false
        return try {
            withContext(Dispatchers.IO) { runCatching { ModuleFileLogger.clear() }.getOrDefault(false) }
        } finally {
            ModuleLifetime.finishTask()
        }
    }

    suspend fun exportLogs(activity: Activity) {
        if (!ModuleLifetime.beginTask()) return
        try {
            // 先检查是否有内容，避免系统在选择位置时就创建一个空 ZIP。
            val available = withContext(Dispatchers.IO) { runCatching { ModuleFileLogger.hasLogs() } }
                .getOrElse {
                    Toast.makeText(activity, "无法读取日志文件", Toast.LENGTH_SHORT).show()
                    return
                }
            if (!available) {
                Toast.makeText(activity, NO_LOGS, Toast.LENGTH_LONG).show()
                return
            }
            val picker = destination("application/zip", "logs", "zip")
            ModuleFilePicker.launch(activity, Request.EXPORT_LOGS, picker) { context, data ->
                val uri = data.document() ?: return@launch Result("请选择可写入的文件")
                val strings = ModuleComposeEnvironment.resources(context)
                val snapshot = HookDiagnostics.snapshot()
                val options = runCatching { ModuleSettingsDraft.readLocal(context).diagnosticOptions(strings) }
                    .onFailure { ModuleFileLogger.w("CWMHook.Settings", "Cannot read diagnostic settings", it) }
                    .getOrDefault(emptyMap())
                val device = snapshot.environment(context, strings, options)
                val count = ModuleFileLogger.export(snapshot.report(strings, device)) {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                }
                Result(if (count == 0) NO_LOGS else "已导出诊断报告和 $count 个日志文件")
            }
        } finally {
            ModuleLifetime.finishTask()
        }
    }
}
