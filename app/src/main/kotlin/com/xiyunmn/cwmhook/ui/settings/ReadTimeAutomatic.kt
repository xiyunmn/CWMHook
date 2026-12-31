package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchAction
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeOptions
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeSnapshot
import com.xiyunmn.cwmhook.host.bookshelf.ShelfCoverLoader
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun automaticProgress(data: ReadTimeSnapshot, minutes: Int, empty: Boolean): String {
    val remaining = minutes * 60L - data.targetSeconds
    return when {
        remaining <= 0 -> stringResource(R.string.read_time_met)
        empty -> stringResource(R.string.read_time_auto_empty)
        data.targetPending -> stringResource(R.string.read_time_auto_wait)
        else -> stringResource(R.string.read_time_remaining, compactDuration(remaining))
    }
}

@Composable
internal fun AutomaticPage(
    activity: Activity,
    covers: ShelfCoverLoader,
    editor: ReadTimeEditor,
    data: ReadTimeSnapshot,
    draft: ReadTimeOptions,
    modifier: Modifier,
) {
    var choosing by remember { mutableStateOf(false) }
    val books = editor.library.books
    val colors = COUITheme.colorScheme
    val target = draft.targetMinutes
    Column(modifier.fillMaxWidth().verticalScroll(editor.autoScroll).padding(top = 8.dp)) {
        ModuleGroup {
            CardListGroup {
                item {
                    SettingsSwitchRow(draft.automatic, { editor.autoDraft = draft.copy(automatic = it) },
                        stringResource(R.string.read_time_auto), enabled = !editor.saving)
                }
                item {
                    ReportLink(stringResource(R.string.read_time_target), stringResource(R.string.read_time_minute_count, target)) {
                        if (!editor.saving) choosing = true
                    }
                }
            }
        }
        if (data.status.isNotBlank()) ReadTimeCaption(data.status)
        ModuleGroup(stringResource(R.string.read_time_progress)) {
            BasicComponent(
                title = stringResource(R.string.read_time_progress_reported), insideMargin = settingsRowInsets,
                endActions = {
                    Text(compactDuration(data.targetSeconds), style = COUITheme.textStyles.bodyM, color = colors.primaryText)
                },
            )
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                progress = (data.targetSeconds / (target * 60f)).coerceIn(0f, 1f),
            )
            ReadTimeCaption(automaticProgress(data, target, books.isEmpty()))
        }
        ReadTimeCaption(stringResource(R.string.read_time_auto_hint))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.read_time_library), modifier = Modifier.weight(1f).padding(start = 14.dp),
                style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
            SearchAction(stringResource(R.string.read_time_manage), { editor.openLibrary() }, enabled = !editor.saving)
        }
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
                                    Text((index + 1).toString(), style = COUITheme.textStyles.bodyM, color = colors.labelSecondary)
                                },
                            ) { BookInfo(activity, covers, book) }
                        }
                    }
                }
            }
        }
        ReadTimeCaption(stringResource(R.string.read_time_library_hint))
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
                    if (minutes != null) editor.autoDraft = draft.copy(targetMinutes = minutes)
                    show = false
                },
            )
        }
    }
}
