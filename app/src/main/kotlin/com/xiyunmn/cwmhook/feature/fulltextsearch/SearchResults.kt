package com.xiyunmn.cwmhook.feature.fulltextsearch

import com.xiyunmn.cwmhook.host.listening.ReaderCatalogHost.Chapter

/** 全书计数与列表分页独立。未展示的章节只保留续查位置，避免高频词产生大量摘要。 */
internal class SearchResults(private val word: String) {
    private class Cursor(val chapter: Chapter, val fingerprint: Int, var from: Int, var remaining: Int)
    private val queue = ArrayDeque<Cursor>()
    private val batch = ArrayList<Passage>()
    val pending get() = queue.isNotEmpty()
    var hits = 0
        private set
    var size = 0
        private set

    fun add(chapter: Chapter, text: String, limit: Int) {
        val from = if (pending || size >= limit) 0 else append(chapter, text, 0, limit, count = true)
        if (from >= text.length) return
        val rest = SearchText.count(text, word, from)
        if (rest > 0) {
            hits += rest
            queue.addLast(Cursor(chapter, text.hashCode(), from, rest))
        }
    }

    suspend fun expand(limit: Int, load: suspend (Chapter) -> String) {
        while (size < limit && pending) {
            val cursor = queue.first()
            val text = load(cursor.chapter)
            check(text.hashCode() == cursor.fingerprint) { "章节内容已变更" }
            val start = batch.size
            cursor.from = append(cursor.chapter, text, cursor.from, limit, count = false)
            for (i in start until batch.size) cursor.remaining -= batch[i].matches.size
            if (cursor.remaining == 0) queue.removeFirst()
            else check(size == limit)
        }
    }

    private fun append(chapter: Chapter, text: String, from: Int, limit: Int, count: Boolean): Int {
        for (row in SearchText.passages(chapter.id, chapter.title, text, word, from)) {
            batch.add(row)
            size++
            if (count) hits += row.matches.size
            if (size >= limit) return row.offset + row.matches.last() + word.length
        }
        return text.length
    }

    fun takeRows(): List<Passage> = batch.toList().also { batch.clear() }
}
