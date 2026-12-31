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
    private val period = ReadingPeriod(monday, ZoneOffset.UTC)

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

    @Test fun confirmedIntervalsReduceBudgetAndAmbiguousResultsPauseAutomaticSubmission() {
        val options = ReadTimeOptions(true, 60, library)
        val ready = report(3000, 480, ReportState.READY)
        val records = listOf(
            report(0, 2700, ReportState.SUCCESS).copy(book = book.copy(id = "other")),
            ready, report(3600, 480, ReportState.READY), report(-100, 20, ReportState.READY),
        )
        assertEquals(listOf(ready), period.automatic(options, records))
        for (unknown in listOf(ReportState.SENDING, ReportState.UNKNOWN)) {
            assertEquals(emptyList<ReadingReport>(), period.automatic(options, records + report(4200, 60, unknown)))
        }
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
        val ready = report(600, 180, ReportState.READY)
        val cleared = report(0, 450, ReportState.SUCCESS).copy(hidden = true)
        assertEquals(emptyList<ReadingReport>(), period.automatic(options, listOf(cleared, ready)))
        assertEquals(emptyList<ReadingReport>(), period.automatic(options, listOf(cleared.copy(state = ReportState.UNKNOWN), ready)))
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

    @Test fun automaticUsesLibraryOrderBeforeChronologyAndPausesOnEmptyLibrary() {
        val early = report(10, 60, ReportState.READY)
        val later = report(200, 60, ReportState.READY).copy(book = book.copy(id = "other"))
        val ordered = library.mergeLegacy(listOf("other")) { it }
        val records = listOf(early, later)
        assertEquals(listOf(later), period.automatic(ReadTimeOptions(true, 1, ordered), records))
        assertEquals(listOf(early), period.automatic(ReadTimeOptions(true, 1, ordered.move(0, 1)), records))
        assertEquals(emptyList<ReadingReport>(), period.automatic(ReadTimeOptions(true, 1), records))
    }

    @Test fun manualRangeIsFixedAcrossMidnightAndProtectedAgainstDuplicateSubmissions() {
        val input = ManualReport(book, 11, monday + 300_000)
        assertEquals(monday - 360_000, input.start)
        assertEquals(true, input.validAt(monday + 302_000))
        assertEquals(false, input.validAt(monday))
        assertEquals(false, input.copy(minutes = 0).validAt(input.end))
        assertEquals(false, input.copy(minutes = 1441).validAt(input.end))
        val overlap = report(299, 65, ReportState.SUCCESS)
        assertEquals(true, input.conflictsWith(overlap.copy(hidden = true)))
        assertEquals(true, input.conflictsWith(overlap.copy(state = ReportState.QUEUED)))
        assertEquals(false, input.conflictsWith(overlap.copy(book = book.copy(account = "another"))))
        assertEquals(false, input.conflictsWith(report(300, 1, ReportState.SUCCESS)))
        assertEquals(false, input.conflictsWith(overlap.copy(state = ReportState.READY)))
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
