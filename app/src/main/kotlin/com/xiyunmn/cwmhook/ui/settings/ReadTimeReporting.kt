package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleInput
import com.xiyunmn.cwmhook.core.compose.moduleInput
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.core.compose.ModulePickerScope
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.feature.readtime.ManualNovel
import com.xiyunmn.cwmhook.feature.readtime.ReportRequest
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeFeature
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeSnapshot
import com.xiyunmn.cwmhook.feature.readtime.ReadingBook
import com.xiyunmn.cwmhook.host.bookshelf.ShelfCoverLoader
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.basic.ArrowRight
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private fun localEnd(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDateTime()

@Composable
internal fun ManualReportForm(
    activity: Activity,
    covers: ShelfCoverLoader,
    editor: ReadTimeEditor,
    data: ReadTimeSnapshot,
) {
    val focus = LocalFocusManager.current
    val book = editor.library.selected
    val minutes = editor.minutes.toIntOrNull()?.takeIf { it in 1..1440 }
    var timePicker by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ReportRequest?>(null) }
    val canSubmit = data.active && data.available && !data.busy && !editor.saving && !editor.writingBooks
    fun choose() {
        focus.clearFocus()
        if (editor.library.books.isEmpty()) editor.openLibrary(returnToPicker = true)
        else editor.picking = true
    }

    ModuleGroup(stringResource(R.string.read_time_manual)) {
        CardListGroup {
            item {
                if (book == null) {
                    val label = if (editor.library.books.isEmpty()) R.string.read_time_add_book else R.string.read_time_choose_book
                    ReportLink(stringResource(label), onClick = ::choose)
                } else {
                    BasicComponent(
                        modifier = Modifier.cancelMovedTaps(), insideMargin = settingsRowInsets,
                        onClick = ::choose,
                        endActions = {
                            Text(stringResource(R.string.read_time_change), style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary)
                            Icon(COUIIcons.Basic.ArrowRight, null, tint = COUITheme.colorScheme.labelTertiary)
                        },
                    ) { BookInfo(activity, covers, book) }
                }
            }
            item { MinuteInput(editor.minutes, target = false) { editor.minutes = it } }
            item {
                val end = editor.end
                ReportLink(
                    stringResource(R.string.read_time_end),
                    if (end == null) stringResource(R.string.read_time_now) else clockFormat.format(localEnd(end)),
                ) {
                    focus.clearFocus()
                    timePicker = true
                }
            }
        }
        if (data.status.isNotBlank() || data.busy) {
            ReadTimeCaption(if (data.busy) stringResource(R.string.read_time_busy) else data.status)
        }
        TextButton(
            stringResource(R.string.read_time_review),
            onClick = {
                focus.clearFocus()
                if (minutes != null && book != null && preview == null) {
                    val end = editor.end ?: (System.currentTimeMillis() / 1000 * 1000)
                    preview = ReportRequest(ReadingBook(data.account, book.id, book.title), minutes * 60, end)
                }
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp).cancelMovedTaps(),
            enabled = book != null && minutes != null && !data.busy && !editor.saving,
            pressScaleEnabled = false, minHeight = 44.dp,
            colors = ButtonDefaults.textButtonColors(
                color = COUITheme.colorScheme.secondary, textColor = COUITheme.colorScheme.primaryText,
            ),
        )
    }
    if (editor.picking && editor.library.books.isNotEmpty()) ManualBookPicker(activity, covers, editor)
    if (timePicker) EndTimePicker(editor) { timePicker = false }
    preview?.let { report ->
        if (book != null && book.id == report.book.id) {
            ConfirmReport(activity, covers, book, report, data, canSubmit) { preview = null }
        }
    }
}

@Composable
internal fun MinuteInput(value: String, target: Boolean, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    val colors = COUITheme.colorScheme
    val presets = if (target) listOf(15, 30, 45, 60, 90, 120) else listOf(2, 5, 10, 20, 30, 60)
    val number = value.toIntOrNull()
    val label = stringResource(if (target) R.string.read_time_target else R.string.read_time_duration)
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = if (target) 22.dp else 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = (112.dp * scale).coerceAtMost(maxWidth)
            if (target) {
                MinuteField(value, label, Modifier.align(Alignment.Center).width(width), onChange)
            } else if (maxWidth >= width + 88.dp * scale) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), style = COUITheme.textStyles.headlineXS, color = colors.labelPrimary)
                    MinuteField(value, label, Modifier.width(width), onChange)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(label, style = COUITheme.textStyles.headlineXS, color = colors.labelPrimary)
                    MinuteField(value, label, Modifier.fillMaxWidth(), onChange)
                }
            }
        }
        if (value.isNotEmpty() && number !in 1..1440) {
            Text(stringResource(R.string.read_time_invalid_target), style = COUITheme.textStyles.bodyS, color = colors.error)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val count = when {
                maxWidth >= 270.dp * scale -> 6
                maxWidth >= 145.dp * scale -> 3
                else -> 2
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (group in presets.chunked(count)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (option in group) {
                            val active = option == number
                            TextButton(
                                option.toString(), { focus.clearFocus(); onChange(option.toString()) },
                                modifier = Modifier.weight(1f).cancelMovedTaps().semantics { selected = active },
                                minWidth = 0.dp, minHeight = 40.dp, cornerRadius = 11.dp, pressScaleEnabled = false,
                                insideMargin = PaddingValues(horizontal = 2.dp), textStyle = COUITheme.textStyles.bodyM,
                                colors = ButtonDefaults.textButtonColors(
                                    color = if (active) colors.secondary else colors.container8,
                                    textColor = if (active) colors.primaryText else colors.labelPrimary,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MinuteField(value: String, label: String, modifier: Modifier, onChange: (String) -> Unit) {
    val colors = COUITheme.colorScheme
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    // 单位有独立的测量宽度，四位数字、光标和左右内边距均在同一背景内。
    Row(
        modifier.moduleInput().background(colors.container8, RoundedCornerShape(11.dp)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TextField(
            value = value,
            onValueChange = { next -> if (next.length <= 4 && next.all { it in '0'..'9' }) onChange(next) },
            modifier = Modifier.weight(1f).focusRequester(requester).semantics { contentDescription = label },
            label = stringResource(R.string.read_time_custom), useLabelAsPlaceholder = true,
            singleLine = true, showClearButton = false, backgroundMode = TextFieldMode.None,
            minHeight = ModuleInput.minHeight, insideMargin = ModuleInput.linePadding,
            textStyle = ModuleInput.textStyle.copy(textAlign = TextAlign.End),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        )
        Text(
            stringResource(R.string.read_time_minutes), modifier = Modifier.clickable { requester.requestFocus() },
            style = COUITheme.textStyles.bodyS, color = colors.labelSecondary, maxLines = 1,
        )
    }
}

@Composable
private fun EndTimePicker(editor: ReadTimeEditor, close: () -> Unit) {
    val now = remember { LocalDateTime.now() }
    val initial = editor.end?.let(::localEnd) ?: now
    var value by remember { mutableStateOf(TimeValue(initial.hour, initial.minute)) }
    var show by remember { mutableStateOf(true) }
    val selected = now.toLocalDate().atTime(value.hour, value.minute)
    val valid = !selected.isAfter(now)
    ModuleOverlayDialog(
        show, stringResource(R.string.read_time_end), onDismissRequest = { show = false }, centered = true,
        onDismissFinished = close,
        customContent = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ModulePickerScope {
                    TimePicker(value, { value = it }, is24Hour = true, visibleItemCount = 3)
                }
                if (!valid) ReadTimeCaption(stringResource(R.string.read_time_future))
            }
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.read_time_use_now), enabled = show) {
                editor.end = null
                show = false
            },
            positive = DialogButtonBarAction(stringResource(R.string.read_time_ok), recommended = true, enabled = show && valid) {
                editor.end = selected.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                show = false
            },
        )
    }
}

@Composable
private fun ConfirmReport(
    activity: Activity,
    covers: ShelfCoverLoader,
    book: ManualNovel,
    input: ReportRequest,
    data: ReadTimeSnapshot,
    canSubmit: Boolean,
    close: () -> Unit,
) {
    var show by remember { mutableStateOf(true) }
    val problem = when {
        !input.validAt(System.currentTimeMillis()) -> R.string.read_time_expired
        data.reports.any(input::conflictsWith) -> R.string.read_time_conflict
        !data.active -> R.string.read_time_apply
        !canSubmit -> R.string.read_time_blocked
        else -> null
    }
    ModuleOverlayDialog(
        show, stringResource(R.string.read_time_confirm), centered = true,
        onDismissRequest = { show = false }, onDismissFinished = close,
        customContent = {
            Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                BookInfo(activity, covers, book, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                BasicComponent(
                    title = stringResource(R.string.read_time_range_label),
                    summary = readingRange(input.start, input.end), insideMargin = settingsRowInsets,
                )
                BasicComponent(
                    title = stringResource(R.string.read_time_duration), insideMargin = settingsRowInsets,
                    endActions = {
                        Text(stringResource(R.string.read_time_minute_count, input.seconds / 60),
                            color = COUITheme.colorScheme.labelPrimary, style = COUITheme.textStyles.bodyM)
                    },
                )
                if (problem != null) ReadTimeCaption(stringResource(problem))
            }
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.read_time_modify), enabled = show) { show = false },
            positive = DialogButtonBarAction(
                stringResource(R.string.read_time_confirm), recommended = true, enabled = show && problem == null,
            ) {
                if (show && problem == null) {
                    show = false
                    ReadTimeFeature.submit(activity, input)
                }
            },
        )
    }
}
