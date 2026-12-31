package com.xiyunmn.cwmhook.core.logging

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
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
    private var pruned = false

    @Synchronized
    fun write(lines: List<String>) {
        if (!dir.isDirectory && !dir.mkdirs()) return
        if (!pruned) {
            pruneBackups()
            pruned = true
        }
        val file = File(dir, logFileName)
        val pending = ByteArrayOutputStream()
        fun flush() {
            if (pending.size() == 0) return
            rotateIfNeeded(file, pending.size().toLong())
            FileOutputStream(file, true).use { pending.writeTo(it) }
            pending.reset()
        }
        for (record in lines) {
            val privacy = LogPrivacy.Records()
            val safe = record.lineSequence().mapNotNull(privacy::filter).joinToString("\n", postfix = "\n")
            val bytes = safe.toByteArray(Charsets.UTF_8)
            if (pending.size() + bytes.size > maxLogBytes) flush()
            pending.write(bytes)
        }
        flush()
    }

    @Synchronized
    fun clear(): Boolean {
        if (!dir.exists()) {
            return true
        }
        val files = dir.listFiles() ?: return false
        var success = true
        files.forEach { file ->
            if (isLogFile(file) && file.isFile && !file.delete() && file.exists()) {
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

    // 在同一个轮转锁内读取所有文件，云端目标再慢也不会阻塞后续日志。
    @Synchronized
    fun snapshot() = Snapshot(logs().map { it.name to it.readBytes() })

    class Snapshot(private val files: List<Pair<String, ByteArray>>) {
        fun export(diagnostics: String, openOutput: () -> OutputStream): Int {
            if (files.isEmpty()) return 0
            ZipOutputStream(openOutput().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("diagnostics.txt"))
                zip.write(diagnostics.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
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
            val privacy = LogPrivacy.Records()
            content.inputStream().bufferedReader().forEachLine { line ->
                privacy.filter(line)?.let { output.appendLine(it) }
            }
            output.flush()
        }
    }

    private fun isLogFile(file: File) = file.name == logFileName ||
        (file.name.startsWith("$logFileName.") && file.name.removePrefix("$logFileName.").toIntOrNull() != null)

    private fun pruneBackups() {
        val files = dir.listFiles() ?: return
        files.forEach { file ->
            if (!isLogFile(file) || !file.isFile) return@forEach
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
