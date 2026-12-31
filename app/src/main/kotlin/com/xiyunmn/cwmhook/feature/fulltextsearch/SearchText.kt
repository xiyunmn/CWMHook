package com.xiyunmn.cwmhook.feature.fulltextsearch

/** 位置一律用章内 UTF-16 下标。摘要保留原文，省略号仅在展示时添加。 */
internal class Passage(
    val chapterId: String,
    val title: String,
    val offset: Int,
    val text: String,
    val matches: IntArray,
    val clippedStart: Boolean,
    val clippedEnd: Boolean,
) {
    fun locate(body: String, keyword: String, match: Int): Int? {
        val local = matches[match]
        val expected = offset + local
        if (body.regionMatches(offset, text, 0, text.length)) return expected
        // 图注、书卡和排版可能改变前文长度。只接受上下文唯一的候选，避免误跳到同名片段。
        val start = (local - 12).coerceAtLeast(0)
        val context = text.substring(start, minOf(text.length, local + keyword.length + 12))
        val at = body.indexOf(context)
        if (at < 0 || body.indexOf(context, at + 1) >= 0) return null
        return at + local - start
    }
}

internal object SearchText {
    private val embedded = Regex("""(?i)<(?:img(?=\s|>)|book(?=\s|\{|>))(?:[^>"']++|"[^"]*+"|'[^']*+')*+>""")
    private val breaks = Regex("""[\r\n]+""")

    fun body(raw: String): String {
        val plain = if ('<' in raw) raw.replace(embedded, "\n") else raw
        val single = if ('\r' in plain || "\n\n" in plain) plain.replace(breaks, "\n") else plain
        return single.trim('\n')
    }

    fun count(text: String, word: String, from: Int): Int {
        if (word.isBlank() || '\n' in word || '\r' in word) return 0
        var at = text.indexOf(word, from)
        var matches = 0
        while (at >= 0) {
            matches++
            at = text.indexOf(word, at + word.length)
        }
        return matches
    }

    fun passages(chapterId: String, title: String, text: String, word: String, from: Int = 0): Sequence<Passage> = sequence {
        if (word.isBlank() || '\n' in word || '\r' in word) return@sequence
        var at = text.indexOf(word, from)
        while (at >= 0) {
            var start = at
            var end = at + word.length
            while (start > 0 && at - start < 20 && text[start - 1] != '\n') start--
            while (end < text.length && end - at < word.length + 24 && text[end] != '\n') end++
            if (text[start].isLowSurrogate() && start > 0) start--
            if (end < text.length && text[end].isLowSurrogate()) end++
            val offsets = ArrayList<Int>()
            do {
                offsets.add(at - start)
                at = text.indexOf(word, at + word.length)
            } while (at >= 0 && at + word.length <= end)
            yield(Passage(
                chapterId, title, start, text.substring(start, end), offsets.toIntArray(),
                start > 0 && text[start - 1] != '\n', end < text.length && text[end] != '\n',
            ))
        }
    }
}
