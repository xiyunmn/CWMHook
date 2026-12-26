package com.xiyunmn.cwmhook.feature.listening.playback

import com.xiyunmn.cwmhook.feature.listening.ChapterTimeline

/** 流体云使用单行歌词。按标点和可见宽度分句，保留原文 UTF-16 偏移。 */
internal class SpokenLyrics(private val text: String) {
    private val starts = buildList {
        var first = 0
        while (first < text.length) {
            add(first)
            var end = first
            var width = 0
            var pause = first
            while (end < text.length && width < 26) {
                val code = text.codePointAt(end)
                width += if (code < 128) 1 else 2
                end += Character.charCount(code)
                if (width >= 12 && text[end - 1] in "，、,：:。！？；!?;… ") pause = end
            }
            first = if (end < text.length && pause > first) pause else end
        }
    }
    private var actual = false
    private var current = -1
    private val lines = StringBuilder()

    private fun phrase(i: Int) = text.substring(starts[i], starts.getOrNull(i + 1) ?: text.length).trim()

    fun prepare(clock: ChapterTimeline) {
        // 同一章节的播放进度是绝对时间。首行也覆盖卡片尚未收到最新进度的短暂窗口。
        for (i in starts.indices) {
            append(if (lines.isEmpty()) 0L else clock.clipTimeAt(starts[i]), phrase(i))
        }
    }

    fun range(offset: Int, position: Long): Boolean {
        val index = starts.indexOfLast { it <= offset }
        if (index < 0 || current == index) return false
        val value = phrase(index)
        if (value.isBlank()) return false
        if (!actual) {
            actual = true
            lines.setLength(0)
        }
        current = index
        append(if (lines.isEmpty()) 0L else position, value)
        return true
    }

    private fun append(ms: Long, value: String) {
        if (value.isEmpty()) return
        if (lines.isNotEmpty()) lines.appendLine()
        // SystemUI 和流体云插件都只取小数前两位，单位为百分之一秒。
        lines.append('[').append((ms / 60_000).toString().padStart(2, '0'))
            .append(':').append((ms / 1000 % 60).toString().padStart(2, '0'))
            .append('.').append((ms / 10 % 100).toString().padStart(2, '0'))
            .append(']').append(value)
    }

    override fun toString(): String = lines.toString()
}
