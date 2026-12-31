package com.xiyunmn.cwmhook.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.feature.readtime.ReadKind
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeSnapshot
import com.xiyunmn.cwmhook.feature.readtime.ReadingBook
import com.xiyunmn.cwmhook.feature.readtime.ReadingEntry
import com.xiyunmn.cwmhook.feature.readtime.ReadingPeriod
import com.xiyunmn.cwmhook.feature.readtime.ReadingReport
import com.xiyunmn.cwmhook.feature.readtime.ReportSource
import com.xiyunmn.cwmhook.feature.readtime.ReportState
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.TabRow
import io.github.suqi8.coui.kmp.basic.TabRowDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.cardListPositionOf
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)
private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
private val timestampFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

private fun localTime(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())

internal fun readingDate(ms: Long): String = dateFormat.format(localTime(ms))

private fun timestamp(ms: Long): String = timestampFormat.format(localTime(ms))

internal fun readingRange(start: Long, end: Long): String {
    val from = localTime(start)
    val until = localTime(end)
    val endFormat = if (from.toLocalDate() == until.toLocalDate()) timeFormat else timestampFormat
    return timestampFormat.format(from) + " – " + endFormat.format(until)
}

@Composable
internal fun readingDuration(seconds: Long): String = when {
    seconds >= 3600 -> stringResource(R.string.read_time_hms, seconds / 3600, seconds / 60 % 60, seconds % 60)
    seconds >= 60 -> stringResource(R.string.read_time_ms, seconds / 60, seconds % 60)
    else -> stringResource(R.string.read_time_seconds, seconds)
}

@Composable
internal fun ReadingBook.displayName(): String = title.ifBlank { stringResource(R.string.read_time_book_id, id) }

internal fun ReadingBook.matches(query: String) = title.contains(query, ignoreCase = true) || id.contains(query)

@Composable
internal fun ReadTimeCaption(message: String) {
    Text(
        message, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
    )
}

private val ReadKind.label: Int
    get() = when (this) {
        ReadKind.NOVEL -> R.string.read_time_novel
        ReadKind.COMIC -> R.string.read_time_comic
        ReadKind.LISTEN -> R.string.read_time_listen
        ReadKind.NATIVE_AUDIO -> R.string.read_time_native_audio
    }

private val ReportSource.label: Int
    get() = when (this) {
        ReportSource.HOST -> R.string.read_time_host
        ReportSource.RETRY -> R.string.read_time_retry
        ReportSource.MANUAL -> R.string.read_time_manual
        ReportSource.AUTO -> R.string.read_time_auto
    }

private val ReportState.label: Int
    get() = when (this) {
        ReportState.READY -> R.string.read_time_ready
        ReportState.SENDING -> R.string.read_time_sending
        ReportState.SUCCESS -> R.string.read_time_success
        ReportState.FAILED -> R.string.read_time_failed
        ReportState.UNKNOWN -> R.string.read_time_unknown
        ReportState.QUEUED -> R.string.read_time_queued
    }

@Composable
internal fun ReadTimeHistoryDialog(panel: ReadTimePanel, data: ReadTimeSnapshot, close: () -> Unit) {
    var show by remember { mutableStateOf(true) }
    val period = remember(data) { ReadingPeriod(System.currentTimeMillis()) }
    val from = when (panel) {
        ReadTimePanel.TODAY, ReadTimePanel.TODAY_REPORTED -> period.today
        ReadTimePanel.WEEK, ReadTimePanel.WEEK_REPORTED -> period.week
        else -> period.oldest
    }
    ModuleOverlayDialog(
        show = show, title = stringResource(panel.title), centered = true,
        onDismissRequest = { show = false }, onDismissFinished = close,
        customContent = {
            when (panel) {
                ReadTimePanel.REPORTS -> ReportList(data.reports)
                ReadTimePanel.TODAY_REPORTED, ReadTimePanel.WEEK_REPORTED -> {
                    val successful = remember(data.reports, from, period.tomorrow) {
                        data.reports.filter {
                            it.kind == ReadKind.NOVEL && it.state == ReportState.SUCCESS &&
                                it.start < period.tomorrow && it.end > from
                        }
                    }
                    ReportList(successful, period, from)
                }
                else -> IntervalList(data.intervals, period, from)
            }
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.read_time_close), enabled = show) { show = false },
            positive = null,
        )
    }
}

@Composable
private fun IntervalList(parts: List<ReadingEntry>, period: ReadingPeriod, from: Long) {
    var query by remember { mutableStateOf("") }
    val displayed = remember(parts, from, period.tomorrow, query) {
        val term = query.trim()
        parts.filter { it.start in from until period.tomorrow && it.book.matches(term) }
    }
    val totals = remember(displayed, from, period.tomorrow) {
        displayed.groupBy { it.kind }.mapValues { (_, rows) -> rows.sumOf { it.durationMs } }
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
        item {
            ReadTimeCaption(stringResource(R.string.read_time_range, readingDate(from), readingDate(period.today)))
            ShieldSearchField(query, stringResource(R.string.read_time_search)) { query = it }
            if (displayed.isEmpty()) {
                ReadTimeCaption(stringResource(R.string.read_time_empty_intervals))
            } else {
                val breakdown = totals.map { (kind, ms) -> stringResource(kind.label) + " " + readingDuration(ms / 1000) }
                ReadTimeCaption(breakdown.joinToString(" · "))
            }
        }
        itemsIndexed(displayed) { index, interval ->
            BasicComponent(
                title = interval.book.displayName(),
                summary = stringResource(
                    R.string.read_time_interval, stringResource(interval.kind.label),
                    readingDuration(interval.durationMs / 1000), readingRange(interval.start, interval.end),
                ),
                insideMargin = settingsRowInsets,
                cardListPosition = cardListPositionOf(index, displayed.size),
            )
        }
    }
}

@Composable
private fun ReportList(
    reports: List<ReadingReport>,
    period: ReadingPeriod? = null,
    from: Long = 0,
) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<ReportState?>(null) }
    var expanded by remember { mutableStateOf<Long?>(null) }
    val sorted = remember(reports) { reports.sortedByDescending { if (it.sentAt > 0) it.sentAt else it.end } }
    val displayed = remember(sorted, query, filter) {
        val term = query.trim()
        sorted.filter { (filter == null || it.state == filter) && it.book.matches(term) }
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
        item {
            if (period != null) ReadTimeCaption(stringResource(
                R.string.read_time_report_range, readingDate(from), readingDate(period.today),
            ))
            ShieldSearchField(query, stringResource(R.string.read_time_search)) { query = it }
            if (period == null) {
                val ink = COUITheme.colorScheme.primaryText
                TabRow(
                    tabs = listOf(stringResource(R.string.read_time_all)) +
                        ReportState.entries.map { stringResource(it.label) },
                    selectedTabIndex = (filter?.ordinal ?: -1) + 1,
                    onTabSelected = { filter = ReportState.entries.getOrNull(it - 1) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    colors = TabRowDefaults.underlineColors(selectedContentColor = ink, indicatorColor = ink),
                    minWidth = 48.dp, height = 42.dp, horizontalMargin = 0.dp,
                )
            }
            if (displayed.isEmpty()) ReadTimeCaption(stringResource(R.string.read_time_empty_reports))
        }
        itemsIndexed(displayed, key = { _, report -> report.id }) { index, report ->
            val seconds = if (period == null) report.seconds.toLong()
                else period.totals(from, emptyList(), listOf(report)).reportedSeconds
            val sent = if (report.sentAt > 0) stringResource(R.string.read_time_sent, timestamp(report.sentAt))
                else stringResource(R.string.read_time_unsent, timestamp(report.end))
            val detail = expanded == report.id
            Column {
                BasicComponent(
                    title = report.book.displayName(),
                    summary = stringResource(
                        R.string.read_time_record, stringResource(report.state.label),
                        readingDuration(seconds), stringResource(report.source.label), sent,
                    ),
                    modifier = Modifier.cancelMovedTaps(),
                    insideMargin = settingsRowInsets,
                    cardListPosition = cardListPositionOf(index, displayed.size),
                    onClick = { expanded = if (detail) null else report.id },
                    endActions = {
                        ModuleIcon(
                            if (detail) Lucide.drawable.lucide_ic_chevron_up else Lucide.drawable.lucide_ic_chevron_down,
                            modifier = Modifier.size(18.dp), tint = COUITheme.colorScheme.labelSecondary,
                        )
                    },
                )
                if (report.kind == ReadKind.COMIC) ReadTimeCaption(stringResource(R.string.read_time_observe_only))
                if (detail) {
                    ReadTimeCaption(stringResource(
                        R.string.read_time_record_detail,
                        stringResource(report.kind.label), report.book.id, stringResource(report.source.label),
                        sent, readingRange(report.start, report.end), readingDuration(report.seconds.toLong()),
                        report.code?.toString() ?: "—", report.tip.ifBlank { "—" },
                    ))
                }
            }
        }
    }
}
