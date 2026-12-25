package com.xiyunmn.cwmhook.core.logging

import java.io.File
import java.io.FileWriter
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class ModuleLogFileWriter(
    private val dir: File,
    private val logFileName: String,
    private val maxLogBytes: Long,
    private val maxBackupCount: Int,
) {
    @Synchronized
    fun write(lines: List<String>) {
        if (!dir.exists() && !dir.mkdirs()) {
            return
        }
        val file = File(dir, logFileName)
        pruneBackups()
        rotateIfNeeded(file, incomingBytes = estimateBytes(lines))
        FileWriter(file, true).use { writer ->
            lines.forEach { line ->
                writer.append(line).append('\n')
            }
        }
    }

    @Synchronized
    fun clear(): Boolean {
        if (!dir.exists()) {
            return true
        }
        val files = dir.listFiles() ?: return true
        var success = true
        files.forEach { file ->
            if (file.isFile && !file.delete() && file.exists()) {
                success = false
            }
        }
        return success
    }

    private fun logs() = (0..maxBackupCount).map { index ->
        File(dir, if (index == 0) logFileName else "$logFileName.$index")
    }.filter { Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) && it.length() > 0 }

    @Synchronized
    fun hasLogs(): Boolean = logs().isNotEmpty()

    fun export(openOutput: () -> OutputStream): Int {
        // 与写入、轮转和清理共用锁。只在内存快照完成前持锁，外部文档可能位于云端。
        val files = synchronized(this) { logs().map { it.name to it.readBytes() } }
        if (files.isEmpty()) return 0
        ZipOutputStream(openOutput().buffered()).use { zip ->
            for ((name, content) in files) {
                zip.putNextEntry(ZipEntry(name))
                writeForExport(zip, content)
                zip.closeEntry()
            }
        }
        return files.size
    }

    private fun writeForExport(zip: ZipOutputStream, content: ByteArray) {
        val output = zip.bufferedWriter()
        var hideContinuation = false
        content.inputStream().bufferedReader().forEachLine { line ->
            val header = LOG_HEADER.find(line)
            if (header != null) {
                val tag = header.groupValues[1]
                hideContinuation = tag == "CWMHook.RewardNetCap" || tag == "CWMHook.RewardAdProbe" ||
                    (tag == "CWMHook.LibraryActions" && line.contains("Enforced tag_and=1 for key="))
                if (hideContinuation) output.appendLine(header.value + "[已隐藏请求内容]")
            }
            if (!hideContinuation) {
                val secret = SECRET_FIELD.find(line)
                output.appendLine(if (secret == null) line else line.take(secret.range.last + 1) + "[已隐藏]")
            }
        }
        output.flush()
    }

    private companion object {
        val LOG_HEADER = Regex("""^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} \d+/\d+ \w/([^:]+): """)
        val SECRET_FIELD = Regex(
            """(?i)\b(?:authorization|cookie|access[_-]?token|refresh[_-]?token|token|api[_-]?key|password|secret)\b["']?\s*[:=]\s*""",
        )
    }

    private fun estimateBytes(lines: List<String>): Long {
        return lines.sumOf { it.toByteArray(Charsets.UTF_8).size.toLong() + 1L }
    }

    private fun pruneBackups() {
        val files = dir.listFiles() ?: return
        files.forEach { file ->
            val suffix = file.name.removePrefix("$logFileName.")
            val index = suffix.toIntOrNull()
            if (index != null && index > maxBackupCount) {
                file.delete()
            }
        }
    }

    private fun rotateIfNeeded(file: File, incomingBytes: Long) {
        if (!file.exists() || file.length() + incomingBytes <= maxLogBytes) {
            return
        }
        File(dir, "$logFileName.$maxBackupCount").delete()
        for (index in maxBackupCount - 1 downTo 1) {
            val source = File(dir, "$logFileName.$index")
            if (source.exists()) {
                source.renameTo(File(dir, "$logFileName.${index + 1}"))
            }
        }
        file.renameTo(File(dir, "$logFileName.1"))
    }
}
