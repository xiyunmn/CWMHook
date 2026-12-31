package com.xiyunmn.cwmhook.feature.fulltextsearch

import android.app.Activity
import android.app.Dialog
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.LocalHostSkin
import com.xiyunmn.cwmhook.core.compose.ModuleBackButton
import com.xiyunmn.cwmhook.core.compose.ModuleInput
import com.xiyunmn.cwmhook.core.compose.moduleInput
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.core.compose.bindModuleWindow
import com.xiyunmn.cwmhook.core.compose.moduleComposeView
import com.xiyunmn.cwmhook.core.compose.useModulePageAnimation
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.SearchHistory
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.theme.COUITheme

internal fun searchDialog(activity: Activity, session: SearchSession): Dialog {
    var skin = HostSkinPalette.from(activity)
    val root = ModuleSystemBarFrame(activity).apply {
        isFocusableInTouchMode = true
        isClickable = true
    }
    val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
    val window = checkNotNull(dialog.window)
    ModuleSystemBarWindows.mark(window)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setCanceledOnTouchOutside(false)
    dialog.setContentView(root)
    dialog.bindModuleWindow(activity, initialSkin = skin, previewBack = { !session.jumping }) { session.dismissList() }
    dialog.setOnDismissListener { session.dismissed(dialog) }
    window.setBackgroundDrawableResource(android.R.color.transparent)
    window.useModulePageAnimation()
    root.addView(moduleComposeView(activity) {
        val current = LocalHostSkin.current
        LaunchedEffect(current) {
            if (skin != current) {
                skin = current
                root.configure(window, current.rowBackground, current.mainBackground)
            }
        }
        SearchPage(session)
    }, MATCH_PARENT, MATCH_PARENT)
    root.configure(window, skin.rowBackground, skin.mainBackground)
    return dialog
}

@Composable
private fun SearchPage(session: SearchSession) {
    val colors = COUITheme.colorScheme
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    var field by remember { mutableStateOf(TextFieldValue(session.input, TextRange(session.input.length))) }
    var confirm by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    val list = session.list
    val rows = session.rows.toList()
    val word = session.word
    val submit = {
        focus.clearFocus()
        session.submit()
    }
    LaunchedEffect(Unit) {
        if (session.word.isEmpty() && session.input.isEmpty()) requester.requestFocus()
    }
    LaunchedEffect(list, session.selected) {
        if (session.movedInReader && list.layoutInfo.visibleItemsInfo.none { it.index == session.selected }) {
            list.scrollToItem(session.selected)
        }
    }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress }.collect { if (it) focus.clearFocus() }
    }
    Column(Modifier.fillMaxSize().background(colors.backgroundWithCard)) {
        Row(
            Modifier.fillMaxWidth().background(colors.cardBackground).padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModuleBackButton(session::dismissList)
            TextField(
                value = field,
                onValueChange = {
                    if (session.jumping) return@TextField
                    field = it
                    session.input = it.text
                    if (it.text.isEmpty()) session.clearQuery()
                },
                modifier = Modifier.weight(1f).focusRequester(requester).moduleInput().background(colors.container8, CircleShape),
                label = "搜索本书正文",
                singleLine = true,
                backgroundMode = TextFieldMode.None,
                minHeight = ModuleInput.minHeight,
                insideMargin = ModuleInput.boxPadding,
                textStyle = ModuleInput.textStyle,
                useLabelAsPlaceholder = true,
                showClearButton = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
            )
            Action("搜索", submit, !session.jumping && session.input.isNotBlank())
        }
        Row(
            Modifier.fillMaxWidth().background(colors.cardBackground).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val progress = session.progress
            val summary = when {
                session.scanning && progress.total == 0 -> "正在读取目录…"
                session.word.isEmpty() -> if (session.autoDownload) "搜索时自动下载可读章节" else "仅搜索本机可读正文"
                session.scanning -> "已搜 ${progress.searched}/${progress.total} 章 · 已找到 ${session.hits} 处"
                else -> "已搜 ${progress.searched}/${progress.total} 章 · ${session.hits} 处"
            }
            Column(Modifier.weight(1f).clickable(enabled = progress.total > 0) { details = !details }
                .heightIn(min = 44.dp).padding(vertical = 6.dp), verticalArrangement = Arrangement.Center) {
                Hint(summary)
                if (details) Hint("已检查 ${progress.checked} 章 · 未缓存 ${progress.missing} · 不可读 ${progress.locked} · 失败 ${progress.failed}")
                session.downloadStatus?.let { Hint(it) }
            }
            if (session.downloading) Action("停止下载", session::stopDownload)
            else Action("整本下载", {
                focus.clearFocus()
                confirm = true
            }, !session.jumping)
        }
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (word.isEmpty() && session.history.isNotEmpty() && !session.scanning) {
                item(key = "history") {
                    SearchHistory(
                        title = stringResource(R.string.full_text_search_history),
                        items = session.history,
                        onItemClick = { term ->
                            field = TextFieldValue(term, TextRange(term.length))
                            session.input = term
                            submit()
                        },
                        onClear = session::clearHistory,
                        clearContentDescription = stringResource(R.string.full_text_search_history_clear),
                        maxLinesExpanded = 10,
                    )
                }
            }
            itemsIndexed(rows) { index, row ->
                if (index == 0 || rows[index - 1].chapterId != row.chapterId) {
                    Text(row.title, color = colors.labelSecondary, fontSize = 14.sp,
                        modifier = Modifier.padding(start = 6.dp, top = 12.dp, bottom = 6.dp))
                }
                PassageRow(row, word, index == session.selected) {
                    focus.clearFocus()
                    if (session.rows.getOrNull(index) === row) session.select(index, it)
                }
                if (index == (rows.size - 5).coerceAtLeast(0) || index == rows.lastIndex) {
                    LaunchedEffect(rows.size) { session.more() }
                }
            }
            item {
                val message = when {
                    session.jumping -> "正在定位原文…"
                    session.error != null -> session.error
                    session.word.isEmpty() -> null
                    session.scanning -> "正在搜索…"
                    session.progress.total == 0 -> "尚未取得本书目录，请在阅读器中刷新后重试"
                    session.hits == 0 -> "在已搜索的 ${session.progress.searched} 章中未找到匹配内容"
                    else -> null
                }
                if (message != null) Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    Hint(message)
                }
            }
        }
    }
    DownloadConfirmation(confirm, { confirm = false }) { session.downloadBook() }
}

@Composable
private fun Action(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    TextButton(
        text = label, onClick = onClick, enabled = enabled,
        minWidth = 0.dp, minHeight = 44.dp, insideMargin = PaddingValues(horizontal = 12.dp),
        colors = ButtonDefaults.textButtonColorsBorderless(textColor = COUITheme.colorScheme.primaryText),
    )
}

@Composable
private fun Hint(text: String) {
    Text(text, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
}

@Composable
private fun PassageRow(row: Passage, word: String, selected: Boolean, onClick: (Int) -> Unit) {
    val colors = COUITheme.colorScheme
    val content = buildAnnotatedString {
        if (row.clippedStart) append("…")
        var cursor = 0
        row.matches.forEachIndexed { index, offset ->
            append(row.text.substring(cursor, offset))
            withLink(LinkAnnotation.Clickable(index.toString()) { onClick(index) }) {
                append(word)
            }
            addStyle(SpanStyle(color = colors.primaryText, background = colors.textColorHighlight,
                fontWeight = FontWeight.Medium), length - word.length, length)
            cursor = offset + word.length
        }
        append(row.text.substring(cursor))
        if (row.clippedEnd) append("…")
    }
    BasicText(
        content,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp))
            .background(if (selected) colors.secondary else colors.cardBackground)
            .clickable { onClick(0) }.padding(horizontal = 16.dp, vertical = 13.dp),
        style = COUITheme.textStyles.bodyM.copy(color = colors.labelPrimary, fontSize = 16.sp, lineHeight = 24.sp),
    )
}

@Composable
private fun DownloadConfirmation(show: Boolean, dismiss: () -> Unit, start: () -> Unit) {
    var accepted by remember { mutableStateOf(false) }
    ModuleOverlayDialog(
        show = show, title = "整本下载",
        summary = "本次将下载尚未缓存的可读章节，可能消耗较多流量。跳过未订阅章节，不会自动购买。",
        onDismissRequest = dismiss,
        onDismissFinished = {
            if (accepted) start()
            accepted = false
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction("取消", enabled = show, onClick = dismiss),
            positive = DialogButtonBarAction("下载", enabled = show) {
                accepted = true
                dismiss()
            },
        )
    }
}
