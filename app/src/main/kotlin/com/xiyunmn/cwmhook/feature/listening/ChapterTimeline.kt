package com.xiyunmn.cwmhook.feature.listening

import kotlin.math.roundToLong

/** 每章使用一条 1× 媒体时间轴。已播片段的边界固定，实际合成时长用于修正剩余估计。 */
internal class ChapterTimeline(private val text: String, private val parts: List<ReadingTrack.Part>) {
    private val weights = LongArray(text.length + 1)
    private val boundaries = LongArray(parts.size + 1)
    private val lengths = LongArray(parts.size)
    private val measured = LongArray(parts.size)
    private var index = 0
    private var offset = 0
    private var anchor = 0L
    private var clipStart = 0L
    private var since: Long? = null
    private var knownLength = false
    private var scale = 1.0
    var rate = 1f
        private set
    val duration: Long get() = boundaries.last()
    val running get() = since != null

    fun segmentDuration(index: Int): Long = boundaries[index + 1] - boundaries[index]

    /** 朗读从段中开始时，字幕和播放器定位都按同一份正文权重换算。 */
    fun clipTimeAt(chars: Int): Long {
        val end = parts[index].end
        val span = (weights[end] - weights[offset]).coerceAtLeast(1L)
        val before = weights[(offset + chars).coerceIn(offset, end)] - weights[offset]
        return clipStart + (boundaries[index + 1] - clipStart) * before / span
    }

    fun segmentFraction(): Double {
        val before = weights[offset] - weights[parts[index].start]
        return before.toDouble() / lengths[index]
    }

    init {
        for ((i, ch) in text.withIndex()) {
            val ms = when {
                ch.isLowSurrogate() -> 0L
                ch.isWhitespace() -> 55L
                ch in "。！？!?；;…" -> 380L
                ch in "，、,：:" -> 185L
                ch.code < 128 -> 85L
                else -> 230L
            }
            weights[i + 1] = weights[i] + ms
        }
        for ((i, part) in parts.withIndex()) {
            lengths[i] = (weights[part.end] - weights[part.start]).coerceAtLeast(1L)
            boundaries[i + 1] = boundaries[i] + lengths[i]
        }
    }

    fun locate(partIndex: Int, from: Int) {
        val part = parts[partIndex]
        index = partIndex
        offset = from.coerceIn(part.start, part.end - 1)
        val before = weights[offset] - weights[part.start]
        val length = segmentDuration(index)
        anchor = boundaries[index] + before * length / lengths[index]
        clipStart = anchor
        since = null
    }

    /** 定位到可读字符，跳过缩进和空行，避免将表情符号从中间截断。 */
    fun offsetAt(timeMs: Long): Int {
        if (parts.isEmpty()) return 0
        val time = timeMs.coerceIn(0, duration - 1)
        val result = boundaries.binarySearch(time)
        val i = if (result >= 0) result else -result - 2
        val part = parts[i]
        val length = segmentDuration(i)
        val target = weights[part.start] + (time - boundaries[i]) * lengths[i] / length
        val hit = weights.binarySearch(target, part.start, part.end)
        val pos = if (hit >= 0) hit else -hit - 2
        if (pos > part.start && text[pos].isLowSurrogate()) {
            return if (pos + 1 < part.end) pos + 1 else pos - 1
        }
        return pos
    }

    fun position(now: Long): Long {
        val start = since ?: return anchor
        val played = ((now - start).coerceAtLeast(0L) * rate).toLong()
        return (anchor + played).coerceAtMost(boundaries[index + 1])
    }

    fun begin(now: Long, speed: Float, durationAtNormalSpeed: Long) {
        rate = speed
        knownLength = durationAtNormalSpeed > 0L
        if (knownLength) calibrate(durationAtNormalSpeed)
        since = now
    }

    fun pause(now: Long) {
        anchor = position(now)
        since = null
    }

    fun changeSpeed(now: Long, speed: Float) {
        if (running) {
            anchor = position(now)
            since = now
        }
        rate = speed
    }

    fun resume(now: Long) {
        since = now
    }

    fun finish(now: Long) {
        val started = since ?: return
        if (!knownLength) {
            val played = anchor - clipStart + ((now - started).coerceAtLeast(0L) * rate).toLong()
            if (played > 0) calibrate(played)
        }
        anchor = boundaries[index + 1]
        since = null
    }

    private fun calibrate(remaining: Long) {
        val expected = weights[parts[index].end] - weights[offset]
        // 极短的语气词和标点停顿占比很高，只校正这一段。
        if (expected >= 1_000L) {
            val ratio = (remaining.toDouble() / expected).coerceIn(.45, 2.5)
            scale = scale * .8 + ratio * .2
        }
        boundaries[index + 1] = clipStart + remaining
        measured[index] = boundaries[index + 1] - boundaries[index]
        var previousEnd = boundaries[index + 1]
        for (i in index + 1 until parts.size) {
            val length = if (measured[i] > 0L) measured[i] else (lengths[i] * scale).roundToLong().coerceAtLeast(1L)
            previousEnd += length
            boundaries[i + 1] = previousEnd
        }
    }
}
