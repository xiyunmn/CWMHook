package com.xiyunmn.cwmhook.feature.readtime

internal enum class ReadKind { NOVEL, COMIC, LISTEN, NATIVE_AUDIO }

internal data class ReadingBook(val account: String, val id: String, val title: String)

internal enum class ReportSource { HOST, RETRY, MANUAL, AUTO }

internal enum class ReportState { SENDING, SUCCESS, FAILED, UNKNOWN, QUEUED }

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
    val pausedUntil: Long = 0,
)

/** 手动预览和自动补足都固定到整秒，主动上报只写入上报记录。 */
internal data class ReportRequest(val book: ReadingBook, val seconds: Int, val end: Long) {
    val start get() = end - seconds * 1000L

    fun validAt(now: Long) = seconds in 1..86_400 && book.id.isNotBlank() && book.id != "0" &&
        end % 1000L == 0L && end in (now - 86_400_000L)..now

    fun conflictsWith(row: ReadingReport) = book.account == row.book.account && row.kind == ReadKind.NOVEL &&
        row.state != ReportState.FAILED && start < row.end && end > row.start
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
