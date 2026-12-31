package com.xiyunmn.cwmhook.feature.readtime

internal enum class ReadKind { NOVEL, COMIC, LISTEN, NATIVE_AUDIO }

internal data class ReadingBook(val account: String, val id: String, val title: String)

internal enum class ReportSource { HOST, RETRY, MANUAL, AUTO }

internal enum class ReportState { READY, SENDING, SUCCESS, FAILED, UNKNOWN, QUEUED }

internal data class ReadingInterval(
    val book: ReadingBook,
    val kind: ReadKind,
    val start: Long,
    val end: Long,
)

internal data class ReadingEntry(
    val book: ReadingBook,
    val kind: ReadKind,
    val start: Long,
    val end: Long,
    val durationMs: Long,
)

internal data class ReadingReport(
    val id: Long,
    val book: ReadingBook,
    val start: Long,
    val end: Long,
    val seconds: Int,
    val source: ReportSource,
    val state: ReportState,
    val sentAt: Long = 0,
    val code: Int? = null,
    val tip: String = "",
    val kind: ReadKind = ReadKind.NOVEL,
    val hidden: Boolean = false,
)

internal data class ReadingTotals(val readMs: Long = 0, val reportedSeconds: Long = 0)

internal data class ReadTimeOptions(
    val automatic: Boolean = false,
    val targetMinutes: Int = 60,
    val library: ReportLibrary = ReportLibrary(),
)

/** 预览时固定时间，确认前后共用同一个区间。手动填写的记录只进上报账本。 */
internal data class ManualReport(val book: ReadingBook, val minutes: Int, val end: Long) {
    val start get() = end - minutes * 60_000L

    fun validAt(now: Long) = minutes in 1..1440 && book.id.isNotBlank() &&
        end % 1000L == 0L && end in (now - 86_400_000L)..now

    fun conflictsWith(row: ReadingReport) = book.account == row.book.account && row.kind == ReadKind.NOVEL &&
        row.state != ReportState.READY && row.state != ReportState.FAILED && start < row.end && end > row.start
}

internal data class ReadTimeSnapshot(
    val account: String,
    val loggedIn: Boolean,
    val since: Long,
    val today: ReadingTotals,
    val week: ReadingTotals,
    val books: List<ReadingBook>,
    val intervals: List<ReadingEntry>,
    val reports: List<ReadingReport>,
    val options: ReadTimeOptions,
    val status: String,
    val busy: Boolean,
    val available: Boolean,
    val active: Boolean = false,
    val targetSeconds: Long = today.reportedSeconds,
    val targetPending: Boolean = false,
) {
    val library get() = options.library
}
