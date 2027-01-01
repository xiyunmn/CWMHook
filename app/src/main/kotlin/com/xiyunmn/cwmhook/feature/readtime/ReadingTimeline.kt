package com.xiyunmn.cwmhook.feature.readtime

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs

/** 统计按阅读发生日切片，原始记录只保留一份。 */
internal class ReadingPeriod(private val now: Long, private val zone: ZoneId = ZoneId.systemDefault()) {
    private val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    private fun LocalDate.start() = atStartOfDay(zone).toInstant().toEpochMilli()

    val today = date.start()
    val tomorrow = date.plusDays(1).start()
    val week = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).start()
    val oldest = date.minusDays(34).start()

    /** 展示时合并同一本书相邻的朗读片段，累计值只包含实际播放部分。 */
    fun entries(intervals: List<ReadingInterval>): List<ReadingEntry> {
        val rows = mutableListOf<ReadingEntry>()
        for ((kind, parts) in intervals.groupBy { it.kind }) {
            val gap = if (kind == ReadKind.LISTEN || kind == ReadKind.NATIVE_AUDIO) 1500L else 0L
            var boundary = oldest
            var previous: ReadingEntry? = null
            for (part in parts.sortedBy { it.start }) {
                var start = maxOf(oldest, part.start)
                val end = minOf(tomorrow, part.end)
                while (start < end) {
                    if (start >= boundary) {
                        previous = null
                        boundary = Instant.ofEpochMilli(start).atZone(zone).toLocalDate().plusDays(1).start()
                    }
                    val stop = minOf(boundary, end)
                    val prior = previous
                    if (prior != null && prior.book == part.book && start - prior.end <= gap) {
                        val added = (stop - maxOf(prior.end, start)).coerceAtLeast(0L)
                        previous = prior.copy(end = maxOf(prior.end, stop), durationMs = prior.durationMs + added)
                        rows[rows.lastIndex] = previous
                    } else {
                        previous = ReadingEntry(part.book, kind, start, stop, stop - start)
                        rows.add(previous)
                    }
                    start = stop
                }
            }
        }
        return rows.sortedByDescending { it.start }
    }

    fun totals(from: Long, intervals: List<ReadingInterval>, reports: List<ReadingReport>): ReadingTotals {
        // 跟读时可能同时看书和听书。各来源保留独立明细，概览按区间并集计算。
        var readMs = 0L
        var cursor = from
        for (part in intervals.sortedBy { it.start }) {
            if (part.start >= tomorrow) break
            val end = minOf(part.end, tomorrow)
            if (end > cursor) {
                readMs += end - maxOf(part.start, cursor)
                cursor = end
            }
        }
        val reported = reports.sumOf {
            if (it.kind == ReadKind.NOVEL && it.state == ReportState.SUCCESS) {
                val start = maxOf(it.start, from)
                val end = minOf(it.end, tomorrow)
                (end / 1000 - start / 1000).coerceIn(0, it.seconds.toLong())
            } else 0L
        }
        return ReadingTotals(readMs, reported)
    }

    fun waiting(records: List<ReadingReport>) = records.any {
        it.kind == ReadKind.NOVEL && it.end > today && it.start < tomorrow &&
            (it.state == ReportState.SENDING || it.state == ReportState.UNKNOWN)
    }

    /** 优先用今天最近的完整空档。两个已上报区间之间的差额可分轮提交。 */
    fun automatic(account: String, options: ReadTimeOptions, records: List<ReadingReport>): ReportRequest? {
        if (!options.automatic || options.targetMinutes !in 1..1440 || options.pausedUntil > now) return null
        val novel = options.library.books.firstOrNull { it.id.isNotBlank() && it.id != "0" } ?: return null
        val current = records.filter {
            it.book.account == account && it.kind == ReadKind.NOVEL && it.end > today && it.start < tomorrow
        }
        if (waiting(current)) return null
        val remaining = options.targetMinutes * 60L - totals(today, emptyList(), current).reportedSeconds
        if (remaining <= 0) return null
        val desired = minOf(remaining, 3600L)
        val book = ReadingBook(account, novel.id, novel.title)
        var end = now / 1000 * 1000
        var available = 0L
        var best: ReportRequest? = null

        fun consider(start: Long) {
            val seconds = minOf(desired, (end - start) / 1000)
            if (seconds <= 0) return
            available += seconds
            if (seconds > (best?.seconds ?: 0)) best = ReportRequest(book, seconds.toInt(), end)
        }

        for (row in current.sortedByDescending { it.end }) {
            if (row.state == ReportState.FAILED) continue
            consider(row.end)
            if (best?.seconds?.toLong() == desired) return best
            end = minOf(end, row.start / 1000 * 1000)
        }
        consider(today)
        // 午夜后若时间不足，等到有足够区间再提交，避免每次唤醒都产生零碎记录。
        return best.takeIf { available >= desired }
    }
}

internal class ReadingTimeline {
    private data class Start(val book: ReadingBook, val wall: Long, val elapsed: Long)
    private val starts = mutableMapOf<ReadKind, Start>()
    val running get() = starts.isNotEmpty()
    fun book(kind: ReadKind) = starts[kind]?.book

    fun change(kind: ReadKind, next: ReadingBook?, now: Long, elapsed: Long): ReadingInterval? {
        val old = starts[kind]
        if (old?.book == next) return null
        if (next == null) starts.remove(kind) else starts[kind] = Start(next, now, elapsed)
        return old?.interval(kind, elapsed)
    }

    fun checkpoint(now: Long, elapsed: Long, account: String?): List<ReadingInterval> {
        return starts.keys.toList().mapNotNull { kind ->
            val previous = starts.getValue(kind)
            val part = previous.interval(kind, elapsed)
            if (previous.book.account == account) {
                // 墙钟微小偏差沿用上一段终点，用户校时后从当前时间重新定位。
                val anchor = part?.end?.takeIf { abs(it - now) < 2000L } ?: now
                starts[kind] = Start(previous.book, anchor, elapsed)
            } else starts.remove(kind)
            part
        }
    }

    fun current(elapsed: Long) = starts.mapNotNull { (kind, start) -> start.interval(kind, elapsed) }

    private fun Start.interval(kind: ReadKind, until: Long): ReadingInterval? {
        if (until <= elapsed) return null
        return ReadingInterval(book, kind, wall, wall + (until - elapsed))
    }
}
