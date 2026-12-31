package com.xiyunmn.cwmhook.feature.fulltextsearch

import android.system.Os
import com.xiyunmn.cwmhook.feature.chapterbackup.ChapterAccess
import java.io.File

/** 仅在单书搜索会话中复用排版前的正文。每次查询仍使用最新目录和文件状态。 */
internal class ChapterTextCache(private val access: ChapterAccess) {
    private data class Stamp(val inode: Long, val size: Long, val seconds: Long, val nanos: Long)
    private data class Entry(val body: Stamp, val key: Stamp?, val text: String)
    private val entries = HashMap<String, Entry>()
    private val maxChars = minOf(8L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 32)
    private var chars = 0L
    private var released = false

    private fun stamp(file: File): Stamp {
        val info = Os.stat(file.path)
        return Stamp(info.st_ino, info.st_size, info.st_mtim.tv_sec, info.st_mtim.tv_nsec)
    }

    fun read(id: String, source: ChapterAccess.Source): String? {
        val body = stamp(source.text)
        val key = source.key?.let(::stamp)
        synchronized(entries) {
            val existing = entries[id]
            if (existing != null) {
                if (existing.body == body && existing.key == key) return existing.text
                entries.remove(id)
                chars -= existing.text.length
            }
        }
        val text = access.readSource(source)?.let(SearchText::body) ?: return null
        synchronized(entries) {
            // 顺序扫长书时保留已缓存的前缀，避免循环淘汰导致每次查询都全量重读。
            if (!released && chars + text.length <= maxChars && id !in entries) {
                entries[id] = Entry(body, key, text)
                chars += text.length
            }
        }
        return text
    }

    fun clear() = synchronized(entries) {
        released = true
        entries.clear()
        chars = 0L
    }
}
