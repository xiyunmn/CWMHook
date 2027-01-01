package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeSnapshot
import com.xiyunmn.cwmhook.host.bookshelf.ShelfCoverLoader
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.PreferenceCategoryDefaults
import io.github.suqi8.coui.kmp.theme.COUITheme

private fun ReadTimeSnapshot.automaticNotice(remaining: Long, empty: Boolean): Int? = when {
    !options.automatic || remaining <= 0 -> null
    empty -> R.string.read_time_auto_empty
    targetPending -> R.string.read_time_auto_wait
    options.pausedUntil > System.currentTimeMillis() -> R.string.read_time_auto_paused
    else -> null
}

@Composable
private fun progressLabel(remaining: Long): String =
    if (remaining <= 0) stringResource(R.string.read_time_met)
    else stringResource(R.string.read_time_remaining, compactDuration(remaining))

@Composable
internal fun automaticSummary(data: ReadTimeSnapshot, empty: Boolean): String {
    val goal = stringResource(R.string.read_time_goal, data.options.targetMinutes)
    if (!data.options.automatic) return goal
    val remaining = data.options.targetMinutes * 60L - data.targetSeconds
    val notice = data.automaticNotice(remaining, empty)
    return if (notice != null) stringResource(notice)
    else stringResource(R.string.read_time_goal_progress, goal, progressLabel(remaining))
}

@Composable
internal fun AutomaticPage(
    activity: Activity,
    covers: ShelfCoverLoader,
    editor: ReadTimeEditor,
    data: ReadTimeSnapshot,
    modifier: Modifier,
) {
    var choosing by remember { mutableStateOf(false) }
    val books = editor.library.books
    val colors = COUITheme.colorScheme
    val styles = COUITheme.textStyles
    val target = editor.targetMinutes
    val remaining = target * 60L - data.targetSeconds
    Column(modifier.fillMaxWidth().verticalScroll(editor.autoScroll).padding(top = 8.dp)) {
        ModuleGroup {
            ReportLink(stringResource(R.string.read_time_target), stringResource(R.string.read_time_minute_count, target)) {
                if (!editor.saving) choosing = true
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 6.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(R.string.read_time_progress_reported, compactDuration(data.targetSeconds)),
                        modifier = Modifier.padding(end = 8.dp), style = styles.bodyS, color = colors.primaryText,
                    )
                    Text(progressLabel(remaining), style = styles.bodyS, color = colors.labelSecondary)
                }
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    progress = (data.targetSeconds / (target * 60f)).coerceIn(0f, 1f),
                )
                val notice = data.automaticNotice(remaining, books.isEmpty())
                Text(
                    data.status.ifBlank { stringResource(notice ?: R.string.read_time_auto_hint) },
                    style = styles.bodyXS, color = colors.labelSecondary,
                )
            }
        }
        PreferenceCategory(
            title = stringResource(R.string.read_time_order),
            endWidget = {
                if (books.isNotEmpty()) {
                    PreferenceCategoryDefaults.TextButton(
                        stringResource(R.string.read_time_manage), { editor.openLibrary() }, Modifier.cancelMovedTaps(),
                    )
                }
            },
        )
        ModuleGroup {
            if (books.isEmpty()) {
                ReportLink(stringResource(R.string.read_time_add_book)) { editor.openLibrary() }
            } else {
                CardListGroup {
                    books.forEachIndexed { index, book ->
                        item {
                            BasicComponent(
                                insideMargin = settingsRowInsets,
                                startAction = {
                                    Text((index + 1).toString(), style = styles.bodyS, color = colors.labelSecondary)
                                },
                            ) { BookInfo(activity, covers, book) }
                        }
                    }
                }
            }
        }
    }
    if (choosing) {
        var show by remember { mutableStateOf(true) }
        var text by remember { mutableStateOf(target.toString()) }
        val minutes = text.toIntOrNull()?.takeIf { it in 1..1440 }
        ModuleOverlayDialog(
            show, stringResource(R.string.read_time_target), onDismissRequest = { show = false }, centered = true,
            onDismissFinished = { choosing = false },
            customContent = {
                Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    MinuteInput(text, target = true) { text = it }
                }
            },
        ) {
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(R.string.read_time_cancel)) { show = false },
                positive = DialogButtonBarAction(
                    stringResource(R.string.read_time_ok), recommended = true, enabled = show && minutes != null,
                ) {
                    if (minutes != null) editor.targetMinutes = minutes
                    show = false
                },
            )
        }
    }
}
