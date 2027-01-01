package com.xiyunmn.cwmhook.feature.readtime

import com.xiyunmn.cwmhook.host.readtime.ReportReceipt
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadingTimelineTest {
    private val monday = Instant.parse("2026-12-28T00:00:00Z").toEpochMilli()
    private val book = ReadingBook("a", "b", "标题")
    private val library = ReportLibrary(listOf(ManualNovel(book.id, book.title)), book.id)
    private val now = monday + 12 * 3600_000L
    private val period = ReadingPeriod(now, ZoneOffset.UTC)

    private fun report(start: Int, seconds: Int, state: ReportState) = ReadingReport(
        start.toLong(), book, monday + start * 1000L, monday + (start + seconds) * 1000L,
        seconds, ReportSource.HOST, state,
    )

    @Test fun midnightAndFollowReadingCountEachMillisecondOnce() {
        val interval = ReadingInterval(book, ReadKind.NOVEL, monday - 120_000, monday + 180_000)
        val listening = interval.copy(kind = ReadKind.LISTEN, start = monday + 60_000, end = monday + 240_000)
        val success = report(-120, 300, ReportState.SUCCESS)
        val reports = listOf(success, success.copy(kind = ReadKind.COMIC), report(200, 40, ReportState.QUEUED))
        assertEquals(ReadingTotals(240_000, 180), period.totals(period.week, listOf(listening, interval), reports))
        val sunday = ReadingPeriod(monday - 1, ZoneOffset.UTC)
        assertEquals(ReadingTotals(120_000, 120), sunday.totals(sunday.today, listOf(interval), reports))
    }

    @Test fun automaticUsesTheExactRemainderIncludingManualAndHostSuccess() {
        val options = ReadTimeOptions(true, 60, library)
        val records = listOf(
            report(0, 1800, ReportState.SUCCESS).copy(source = ReportSource.MANUAL),
            report(2700, 445, ReportState.SUCCESS).copy(book = book.copy(id = "other")),
            report(6000, 60, ReportState.SUCCESS).copy(kind = ReadKind.COMIC),
            report(7000, 300, ReportState.SUCCESS).copy(book = book.copy(account = "another")),
            report(8000, 90, ReportState.FAILED),
        )
        val next = period.automatic(book.account, options, records)
        assertEquals(ReportRequest(book, 1355, now), next)
        val success = report(41845, 1355, ReportState.SUCCESS).copy(source = ReportSource.AUTO)
        assertNull(period.automatic(book.account, options, records + success))
        val short = report(0, 3599, ReportState.SUCCESS)
        assertEquals(1, period.automatic(book.account, options, listOf(short))?.seconds)
    }

    @Test fun unresolvedIntervalsPauseTodayAndFailedAutomaticWorkCanResumeTomorrow() {
        val options = ReadTimeOptions(true, 60, library)
        for (state in listOf(ReportState.SENDING, ReportState.UNKNOWN)) {
            assertNull(period.automatic(book.account, options, listOf(report(0, 60, state))))
            assertEquals(3600, period.automatic(book.account, options, listOf(report(-60, 60, state)))?.seconds)
        }
        val paused = options.copy(pausedUntil = period.tomorrow)
        assertNull(period.automatic(book.account, paused, emptyList()))
        val tomorrow = ReadingPeriod(now + 86_400_000L, ZoneOffset.UTC)
        assertEquals(3600, tomorrow.automatic(book.account, paused, emptyList())?.seconds)
    }

    @Test fun wallClockChangeAndAccountSwitchDoNotExtendIntervals() {
        val clock = ReadingTimeline()
        clock.change(ReadKind.NOVEL, book, monday, 300)
        clock.change(ReadKind.NOVEL, book, monday + 1, 400)
        val first = clock.checkpoint(monday + 90_000, 1300, book.account).single()
        assertEquals(monday + 1000, first.end)
        val last = clock.checkpoint(monday + 95_000, 6300, "other").single()
        assertEquals(5000L, last.end - last.start)
        assertNull(clock.change(ReadKind.NOVEL, null, monday + 99_000, 10_300))
    }

    @Test fun audioRowsMergeShortPausesWithoutCountingThemOrCrossingMidnight() {
        val first = ReadingInterval(book, ReadKind.LISTEN, monday - 1500, monday + 1200)
        val second = first.copy(start = monday + 1500, end = monday + 3300)
        val third = first.copy(start = monday + 10_000, end = monday + 12_000)
        val entries = period.entries(listOf(third, first, second))
        assertEquals(listOf(2000L, 3000L, 1500L), entries.map { it.durationMs })
        assertEquals(monday, entries[1].start)
    }

    @Test fun clearingVisibleHistoryDoesNotResetTodaysAutomaticBudget() {
        val options = ReadTimeOptions(true, 10, library)
        val cleared = report(0, 450, ReportState.SUCCESS).copy(hidden = true)
        assertEquals(150, period.automatic(book.account, options, listOf(cleared))?.seconds)
        assertNull(period.automatic(book.account, options, listOf(cleared.copy(state = ReportState.UNKNOWN))))
    }

    @Test fun mergingBookListsKeepsOrderAndRemovingSelectionRequiresChoosingAgain() {
        val migrated = library.copy(lastId = "previous").mergeLegacy(listOf("first", book.id)) { it }
        assertEquals(listOf("first", book.id, "previous"), migrated.books.map { it.id })
        assertEquals(book.title, migrated.books[1].title)
        assertEquals("previous", migrated.selected?.id)
        val removed = migrated.move(1, 0).remove("previous")
        assertNull(removed.selected)
        assertEquals(listOf(book.id, "first"), removed.books.map { it.id })
        assertEquals(removed, removed.add(removed.books.first(), ""))
        val full = library.mergeLegacy(List(ReportLibrary.LIMIT) { it.toString() }) { it }
        assertEquals(ReportLibrary.LIMIT + 1, full.books.size)
        assertEquals(full, full.add(ManualNovel("new", "新增"), ""))
    }

    @Test fun automaticNeedsNoPriorReadingOrManualSelectionAndRespectsLibraryOrder() {
        val ordered = library.mergeLegacy(listOf("other")) { it }.copy(lastId = "")
        val options = ReadTimeOptions(true, 90, ordered)
        val first = period.automatic(book.account, options, emptyList())
        assertEquals(ReportRequest(ReadingBook("a", "other", "other"), 3600, now), first)
        val reordered = options.copy(library = ordered.move(0, 1))
        assertEquals(book, period.automatic(book.account, reordered, emptyList())?.book)
        assertNull(period.automatic(book.account, options.copy(automatic = false), emptyList()))
        assertNull(period.automatic(book.account, ReadTimeOptions(true, 1), emptyList()))
    }

    @Test fun automaticAvoidsConfirmedAndQueuedTimesAndNeverBorrowsFromYesterday() {
        val options = ReadTimeOptions(true, 30, library)
        val records = listOf(report(42_000, 600, ReportState.SUCCESS), report(42_600, 600, ReportState.QUEUED))
        val next = requireNotNull(period.automatic(book.account, options, records))
        assertEquals(1200, next.seconds)
        assertEquals(monday + 42_000_000, next.end)
        assertEquals(false, records.any(next::conflictsWith))
        val early = ReadingPeriod(monday + 599_999, ZoneOffset.UTC)
        assertNull(early.automatic(book.account, options, emptyList()))
        val midnight = report(-300, 600, ReportState.SUCCESS)
        assertEquals(1500, period.automatic(book.account, options, listOf(midnight))?.seconds)
    }

    @Test fun fragmentedGapsAreRecalculatedAfterEachReceipt() {
        val options = ReadTimeOptions(true, 10, library)
        val morning = ReadingPeriod(monday + 600_000, ZoneOffset.UTC)
        val first = report(200, 100, ReportState.SUCCESS)
        val next = requireNotNull(morning.automatic(book.account, options, listOf(first)))
        assertEquals(300, next.seconds)
        val second = report(300, next.seconds, ReportState.SUCCESS).copy(source = ReportSource.AUTO)
        val last = morning.automatic(book.account, options, listOf(first, second))
        assertEquals(ReportRequest(book, 200, monday + 200_000), last)
    }

    @Test fun manualRangeIsFixedAcrossMidnightAndProtectedAgainstDuplicateSubmissions() {
        val input = ReportRequest(book, 660, monday + 300_000)
        assertEquals(monday - 360_000, input.start)
        assertEquals(true, input.validAt(monday + 302_000))
        assertEquals(false, input.validAt(monday))
        assertEquals(false, input.copy(seconds = 0).validAt(input.end))
        assertEquals(false, input.copy(seconds = 86_401).validAt(input.end))
        val overlap = report(299, 65, ReportState.SUCCESS)
        assertEquals(true, input.conflictsWith(overlap.copy(hidden = true)))
        assertEquals(true, input.conflictsWith(overlap.copy(state = ReportState.QUEUED)))
        assertEquals(false, input.conflictsWith(overlap.copy(book = book.copy(account = "another"))))
        assertEquals(false, input.conflictsWith(report(300, 1, ReportState.SUCCESS)))
        assertEquals(false, input.conflictsWith(overlap.copy(state = ReportState.FAILED)))
    }

    class Result(val message: String)

    @Test fun businessCodeMustBelongToACompleteReceipt() {
        assertEquals(100000, ReportReceipt.parse(Result("""{"code":"100000","tip":"记录成功"}""")).code)
        assertEquals(100000, ReportReceipt.parse(Result("""{"code":100000}""")).code)
        assertEquals(400, ReportReceipt.parse(Result("""{"code":400,"tip":"记录成功"}""")).code)
        for (raw in listOf("{}", "null", """{"code":100000.1}""", """{"code":100000} trailing""")) {
            assertNull(ReportReceipt.parse(Result(raw)).code)
        }
    }
}
