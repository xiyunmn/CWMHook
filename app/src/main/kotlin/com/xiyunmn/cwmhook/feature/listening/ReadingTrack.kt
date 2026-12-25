package com.xiyunmn.cwmhook.feature.listening

import android.content.Context
import com.xiyunmn.cwmhook.feature.listening.reader.ReaderAnchor

/** 词级朗读回调用整句更新媒体副标题，保留句末连续标点和引号。 */
internal fun spokenLine(text: String, start: Int, end: Int): String {
    if (start == 0 && end == text.length) return text
    val stops = "。！？；!?;…"
    val closing = "”’」』）】"
    var first = 0
    var last = 0
    while (last < text.length) {
        if (text[last++] !in stops) continue
        while (last < text.length && (text[last] in stops || text[last] in closing)) last++
        if (start < last) break
        first = last
    }
    return text.substring(first, last).trim().ifEmpty { text }
}

/** 位置使用阅读器的 UTF-16 坐标。段首缩进和空行不发给引擎，也不改变后文偏移。 */
internal class ReadingTrack(private val content: String) {
    data class Part(val start: Int, val end: Int, val paragraph: Int)

    val parts: List<Part> = buildList {
        var line = 0
        var paragraph = 0
        while (line < content.length) {
            val newline = content.indexOf('\n', line).takeIf { it >= 0 } ?: content.length
            var start = line
            var end = newline
            while (start < end && content[start].isWhitespace()) start++
            while (end > start && content[end - 1].isWhitespace()) end--
            if (start < end) paragraph++
            while (start < end) {
                var stop = end
                if (end - start > MAX_PART) {
                    val boundary = start + MAX_PART
                    val split = (boundary - 1 downTo start + MAX_PART / 3).firstOrNull { content[it] in PAUSES }
                    stop = if (split != null) split + 1 else boundary
                    if (content[stop].isLowSurrogate()) stop--
                }
                add(Part(start, stop, paragraph))
                start = stop
                while (start < end && content[start].isWhitespace()) start++
            }
            line = newline + 1
        }
    }

    val timeline = ChapterTimeline(content, parts)

    fun indexAt(offset: Int): Int {
        val index = parts.indexOfFirst { it.end > offset }
        return if (index < 0) parts.lastIndex else index
    }

    fun text(part: Part): String = content.substring(part.start, part.end)

    fun position(index: Int, delta: Int): Int {
        val paragraph = parts[index].paragraph + delta
        if (paragraph < 1) return -1
        return parts.indexOfFirst { it.paragraph == paragraph }.takeIf { it >= 0 } ?: parts.size
    }

    companion object {
        private const val MAX_PART = 200
        private const val PAUSES = "。！？；，、…!?;, "
    }
}

internal data class ListeningPosition(val chapter: String, val title: String, val offset: Int)

/** 断点独立于宿主的书架记录，只保存位置。 */
internal class ListeningHistory(context: Context) {
    private val prefs = context.getSharedPreferences("cwmhook_listening", Context.MODE_PRIVATE)

    var speed: Float
        get() = prefs.getFloat("speed", 1f).coerceIn(.5f, 3f)
        set(value) { prefs.edit().putFloat("speed", value).apply() }

    var height: Float
        get() = prefs.getFloat("height", 0f).coerceIn(0f, 1f)
        set(value) { prefs.edit().putFloat("height", value).apply() }

    private fun key(book: ReaderAnchor) = "${book.readerId}.${book.bookId}"

    fun latest(book: ReaderAnchor): ListeningPosition? {
        val key = key(book)
        val chapter = prefs.getString("$key.chapter", null) ?: return null
        return ListeningPosition(chapter, prefs.getString("$key.title", null).orEmpty(), prefs.getInt("$key.char", 0))
    }

    fun save(book: ReaderAnchor, position: ListeningPosition) {
        val key = key(book)
        prefs.edit().putString("$key.chapter", position.chapter)
            .putString("$key.title", position.title)
            .putInt("$key.char", position.offset).apply()
    }
}
