package com.xiyunmn.cwmhook.feature.fulltextsearch

import com.xiyunmn.cwmhook.host.listening.ReaderCatalogHost.Chapter

/** before 是本章之前的命中总数，未命中或不可读的章节也保留目录位置。 */
internal class ChapterHits(val chapter: Chapter, val before: Int, val count: Int) {
    fun contains(ordinal: Int) = ordinal > before && ordinal <= before + count

    fun match(text: String, word: String, ordinal: Int): CatalogSearchPosition? {
        if (!contains(ordinal)) return null
        var index = ordinal - before - 1
        for (row in SearchText.passages(chapter.id, chapter.title, text, word)) {
            if (index < row.matches.size) return CatalogSearchPosition(chapter.title, ordinal, row, index)
            index -= row.matches.size
        }
        return null
    }

    /** 侧栏选章和书签只更换搜索游标。以宿主实际打开的页为准，不主动翻到下一个命中。 */
    fun atPage(text: String, word: String, start: Int, end: Int): CatalogSearchPosition {
        if (count == 0) return CatalogSearchPosition(chapter.title, before)
        var passed = 0
        for (row in SearchText.passages(chapter.id, chapter.title, text, word)) {
            for ((match, offset) in row.matches.withIndex()) {
                val at = row.offset + offset
                if (at >= end || passed >= count) return CatalogSearchPosition(chapter.title, before + passed)
                passed++
                if (at >= start) return CatalogSearchPosition(chapter.title, before + passed, row, match)
            }
        }
        return CatalogSearchPosition(chapter.title, before + passed)
    }
}

/** 有命中时 ordinal 从 1 开始。两处之间用已经读过的命中数量定位。 */
internal class CatalogSearchPosition(
    val title: String,
    val ordinal: Int,
    val row: Passage? = null,
    val match: Int = 0,
) {
    fun adjacent(step: Int) = if (row == null && step < 0) ordinal else ordinal + step
}
