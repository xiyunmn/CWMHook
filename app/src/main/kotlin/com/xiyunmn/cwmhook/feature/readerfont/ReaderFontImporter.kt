package com.xiyunmn.cwmhook.feature.readerfont

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.xiyunmn.cwmhook.config.readerfont.ReaderFontConfigStore
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import java.io.File
import java.util.Locale

internal class ReaderFontImporter(
    private val typefaceProvider: ReaderFontTypefaceProvider,
    private val logTag: String,
) {
    fun importFonts(
        context: Context,
        data: Intent?,
        onImported: (Activity, String) -> Unit,
    ): ModuleFilePicker.Result {
        if (!typefaceProvider.isEnabled(context)) return ModuleFilePicker.Result("阅读字体未启用")
        val uris = selectedFontUris(data)
        if (uris.isEmpty()) return ModuleFilePicker.Result("未读取到字体文件")

        val imported = mutableListOf<String>()
        var saved = false
        try {
            for (uri in uris) {
                runCatching { copyAndValidate(context, uri) }
                    .onSuccess { imported += it.absolutePath }
                    .onFailure { ModuleFileLogger.e(logTag, "Cannot import reader font", it) }
            }
            if (imported.isEmpty()) {
                HookDiagnostics.recordResult("readerfont", "字体导入失败 · 无法加载")
                return ModuleFilePicker.Result("字体文件无法加载")
            }
            if (!typefaceProvider.isEnabled(context)) return ModuleFilePicker.Result("阅读字体未启用")

            val previous = ReaderFontConfigStore.readFonts(context)
            val updated = previous.filterNot { it in imported } + imported
            saved = ReaderFontConfigStore.writeFonts(context, updated)
            if (!saved) {
                // commit 失败时 SharedPreferences 仍可能已经更新进程内的值。
                if (ReaderFontConfigStore.readFonts(context) == updated) {
                    ReaderFontConfigStore.writeFonts(context, previous)
                }
                ModuleFileLogger.w(logTag, "Failed to save imported fonts")
                HookDiagnostics.recordResult("readerfont", "字体导入失败 · 列表保存失败")
                return ModuleFilePicker.Result("字体列表保存失败")
            }
            val failed = uris.size - imported.size
            val message = "已导入 ${imported.size} 个字体" + if (failed > 0) "，$failed 个失败" else ""
            HookDiagnostics.recordResult("readerfont", message)
            val first = imported.first()
            return ModuleFilePicker.Result(message) { activity -> onImported(activity, first) }
        } finally {
            if (!saved) imported.forEach { discard(File(it)) }
        }
    }

    private fun copyAndValidate(context: Context, uri: Uri): File {
        val name = ensureFontExtension(
            sanitizeFileName(queryDisplayName(context, uri) ?: "font_${System.currentTimeMillis()}.ttf"),
            context.contentResolver.getType(uri),
        )
        val dir = File(context.filesDir, "cwmhook/fonts")
        check(dir.isDirectory || dir.mkdirs()) { "Cannot create font directory" }
        val target = uniqueFile(dir, name)
        try {
            val input = checkNotNull(context.contentResolver.openInputStream(uri)) { "Cannot open font" }
            input.use { source -> target.outputStream().use { output -> source.copyTo(output) } }
            check(typefaceProvider.validate(target)) { "Cannot load font" }
            return target
        } catch (error: Throwable) {
            discard(target)
            throw error
        }
    }

    private fun discard(file: File) {
        typefaceProvider.forget(file.absolutePath)
        if (!file.delete()) ModuleFileLogger.w(logTag, "Failed to remove incomplete font")
    }

    private fun selectedFontUris(data: Intent?): List<Uri> {
        return buildList {
            data?.data?.let { add(it) }
            val clipData = data?.clipData
            if (clipData != null) {
                for (index in 0 until clipData.itemCount) {
                    clipData.getItemAt(index)?.uri?.let { add(it) }
                }
            }
        }.distinctBy { it.toString() }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    return@use null
                }
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            }
    }

    private fun sanitizeFileName(name: String): String {
        val cleaned = name
            .replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_")
            .trim()
            .trim('.', ' ')
        return cleaned.ifBlank { "font_${System.currentTimeMillis()}.ttf" }
    }

    private fun ensureFontExtension(name: String, mimeType: String?): String {
        if (typefaceProvider.isFontFile(name)) {
            return name
        }
        val extension = when (mimeType?.lowercase(Locale.US)) {
            "font/otf", "application/x-font-otf", "application/vnd.ms-opentype" -> ".otf"
            "font/collection" -> ".ttc"
            else -> ".ttf"
        }
        return name.substringBeforeLast('.', name) + extension
    }

    private fun uniqueFile(dir: File, name: String): File {
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var candidate = File(dir, name)
        var index = 1
        while (!candidate.createNewFile()) {
            val suffix = if (ext.isBlank()) "_$index" else "_$index.$ext"
            candidate = File(dir, base + suffix)
            index++
        }
        return candidate
    }
}
