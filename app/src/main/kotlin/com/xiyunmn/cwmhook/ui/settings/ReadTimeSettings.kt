package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfig
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleHeader
import com.xiyunmn.cwmhook.core.compose.PageBackPreview
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.moduleSafeDrawing
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeFeature
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeOptions
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeSnapshot
import com.xiyunmn.cwmhook.feature.readtime.ReportLibrary
import com.xiyunmn.cwmhook.host.bookshelf.ShelfCoverLoader
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.flow.first

internal enum class ReadTimePanel(val title: Int) {
    TODAY(R.string.read_time_today),
    TODAY_REPORTED(R.string.read_time_today_reported),
    WEEK(R.string.read_time_week),
    WEEK_REPORTED(R.string.read_time_week_reported),
    INTERVALS(R.string.read_time_intervals),
    REPORTS(R.string.read_time_reports),
    CLEAR(R.string.read_time_clear),
}

/** 只随本次设置会话保留输入。切换账号时连同子页和待确认操作一起丢弃。 */
internal class ReadTimeEditor(data: ReadTimeSnapshot) {
    val account = data.account
    val loggedIn = data.loggedIn
    var minutes by mutableStateOf("")
    var end by mutableStateOf<Long?>(null)
    var picking by mutableStateOf(false)
    var targetMinutes by mutableIntStateOf(data.options.targetMinutes)
    val autoScroll = ScrollState(0)
    private val stack = mutableStateListOf<Page>()
    val pages: List<Page> get() = stack
    val nested get() = stack.isNotEmpty()
    var saving by mutableStateOf(false)
        private set
    var library by mutableStateOf(data.library)
        private set
    private var persisted = data.library
    var writingBooks by mutableStateOf(false)
        private set

    inner class Page(val isLibrary: Boolean, val returnToPicker: Boolean = false) {
        val visible = MutableTransitionState(false).apply { targetState = true }
        val preview = PageBackPreview {
            stack.lastOrNull() === this && visible.targetState && visible.isIdle && !saving
        }
        val coversParent get() = visible.targetState && visible.isIdle && !preview.moving
    }

    fun openAutomatic(minutes: Int) {
        if (saving || nested) return
        targetMinutes = minutes
        stack.add(Page(isLibrary = false))
    }

    fun openLibrary(returnToPicker: Boolean = false) {
        val top = stack.lastOrNull()
        if (saving || top?.isLibrary == true || top?.visible?.targetState == false) return
        stack.add(Page(isLibrary = true, returnToPicker = returnToPicker))
    }

    fun back(): Boolean {
        if (saving) return true
        val page = stack.lastOrNull() ?: return false
        page.visible.targetState = false
        return true
    }

    fun finishExit(page: Page) {
        if (stack.remove(page) && page.returnToPicker && library.books.isNotEmpty()) picking = true
    }

    fun update(next: ReportLibrary) {
        if (next == library) return
        library = next
        if (!writingBooks) persistBooks(next)
    }

    // 连续增删时先更新当前行，串行保存最新书库。失败只回退到最后一次落盘成功的快照。
    private fun persistBooks(next: ReportLibrary) {
        writingBooks = true
        ReadTimeFeature.saveLibrary(account, next) { success ->
            if (success) persisted = next
            if (library != next && library != persisted) {
                persistBooks(library)
            } else {
                library = persisted
                writingBooks = false
            }
        }
    }

    fun saveAutomatic(options: ReadTimeOptions) {
        if (saving) return
        val page = stack.lastOrNull()
        saving = true
        ReadTimeFeature.saveOptions(account, options.automatic, options.targetMinutes) { success ->
            saving = false
            if (success && page != null) page.visible.targetState = false
        }
    }
}

@Composable
internal fun ReadTimeSettings(
    activity: Activity,
    session: ModuleSettingsSession,
    scrollState: ScrollState,
    config: LibraryToolsConfig,
    onChange: (LibraryToolsConfig) -> Unit,
    onBack: () -> Unit,
    saveActions: @Composable () -> Unit,
) {
    var snapshot by remember(activity) { mutableStateOf<ReadTimeSnapshot?>(null) }
    DisposableEffect(activity) {
        val subscription = ReadTimeFeature.observe(activity) { data ->
            val editor = session.readTimePage
            if (editor == null || editor.account != data.account || editor.loggedIn != data.loggedIn) {
                session.readTimePage = ReadTimeEditor(data)
            }
            snapshot = data
        }
        onDispose { subscription.close() }
    }
    val editor = session.readTimePage
    val data = snapshot
    val focus = LocalFocusManager.current
    val back = {
        focus.clearFocus(force = true)
        onBack()
    }
    if (data == null || editor == null) {
        Column(Modifier.fillMaxSize().moduleSafeDrawing(includeIme = false)) {
            ModuleHeader(stringResource(R.string.settings_read_time), back, Modifier.cancelMovedTaps())
            ReadTimeCaption(stringResource(R.string.read_time_loading))
        }
        return
    }
    key(editor) {
        val covers = remember(activity) { ShelfCoverLoader(activity.classLoader) }
        val pages = editor.pages
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().underPage(pages.firstOrNull()).moduleSafeDrawing(includeIme = pages.isEmpty())) {
                ModuleHeader(stringResource(R.string.settings_read_time), back, Modifier.cancelMovedTaps())
                ReadTimeHome(activity, covers, editor, data, config, onChange,
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(scrollState).padding(top = 8.dp))
                saveActions()
            }
            pages.forEachIndexed { index, page ->
                key(page) {
                    Subpage(page, pages.getOrNull(index + 1), editor, back) {
                        if (page.isLibrary) {
                            ReportLibraryPage(activity, covers, editor, data, Modifier.weight(1f))
                            ReadTimeFooter(R.string.read_time_done, true, back)
                        } else {
                            AutomaticPage(activity, covers, editor, data, Modifier.weight(1f))
                            ReadTimeFooter(R.string.read_time_save, !editor.saving) {
                                editor.saveAutomatic(data.options.copy(targetMinutes = editor.targetMinutes))
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.underPage(next: ReadTimeEditor.Page?): Modifier {
    if (next == null) return this
    return coveredSettingsPage().then(next.preview.behind()).drawWithContent {
        if (!next.coversParent) drawContent()
    }
}

@Composable
private fun Subpage(
    page: ReadTimeEditor.Page,
    next: ReadTimeEditor.Page?,
    editor: ReadTimeEditor,
    back: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    LaunchedEffect(page) {
        snapshotFlow { page.visible.isIdle && !page.visible.targetState }.first { it }
        editor.finishExit(page)
    }
    AnimatedVisibility(
        visibleState = page.visible,
        enter = slideInHorizontally(tween(180)) { it / 6 } + fadeIn(tween(115)),
        exit = page.preview.exit,
    ) {
        val foreground = next == null && page.visible.targetState
        val input = if (page.visible.targetState) Modifier else Modifier.coveredSettingsPage()
        Column(
            input.fillMaxSize().underPage(next)
                .then(page.preview.layer(foreground && page.visible.isIdle))
                .background(COUITheme.colorScheme.backgroundWithCard)
                .moduleSafeDrawing(includeIme = foreground && page.isLibrary),
        ) {
            val title = if (page.isLibrary) R.string.read_time_library else R.string.read_time_auto
            ModuleHeader(stringResource(title), back, Modifier.cancelMovedTaps())
            content()
        }
    }
}

@Composable
private fun ReadTimeFooter(label: Int, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        stringResource(label), onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).cancelMovedTaps(),
        enabled = enabled, minHeight = 44.dp, pressScaleEnabled = false,
        textStyle = COUITheme.textStyles.buttonL,
        colors = ButtonDefaults.textButtonColors(
            color = COUITheme.colorScheme.primary, textColor = COUITheme.colorScheme.onPrimary,
        ),
    )
}

@Composable
private fun ReadTimeHome(
    activity: Activity,
    covers: ShelfCoverLoader,
    editor: ReadTimeEditor,
    data: ReadTimeSnapshot,
    config: LibraryToolsConfig,
    onChange: (LibraryToolsConfig) -> Unit,
    modifier: Modifier,
) {
    var panel by remember { mutableStateOf<ReadTimePanel?>(null) }
    val enabled = config.readTime && config.activeReadTime
    val showReporting = enabled && data.loggedIn
    val books = editor.library.books
    val focus = LocalFocusManager.current
    Column(modifier) {
        ReadTimeOverview(data) { panel = it }
        ModuleGroup(stringResource(R.string.read_time_report_settings)) {
            CardListGroup {
                item {
                    val hint = when {
                        !config.readTime -> R.string.read_time_off
                        !data.loggedIn -> R.string.read_time_guest
                        !data.available -> R.string.read_time_unavailable
                        enabled && !data.active -> R.string.read_time_apply
                        else -> null
                    }
                    SettingsSwitchRow(
                        config.activeReadTime, { onChange(config.copy(activeReadTime = it)) },
                        stringResource(R.string.read_time_active), enabled = config.readTime,
                        summary = hint?.let { stringResource(it) },
                    )
                }
                if (showReporting) {
                    item {
                        ReportLink(
                            stringResource(R.string.read_time_library),
                            stringResource(R.string.read_time_books, books.size),
                        ) {
                            focus.clearFocus()
                            editor.openLibrary()
                        }
                    }
                    item {
                        SettingsSwitchRow(
                            checked = data.options.automatic,
                            onCheckedChange = { editor.saveAutomatic(data.options.copy(automatic = it)) },
                            title = stringResource(R.string.read_time_auto),
                            summary = automaticSummary(data, books.isEmpty()),
                            onOpen = {
                                focus.clearFocus()
                                editor.openAutomatic(data.options.targetMinutes)
                            },
                        )
                    }
                }
            }
        }
        if (showReporting) {
            ManualReportForm(activity, covers, editor, data)
        } else if (data.status.isNotBlank()) ReadTimeCaption(data.status)
        ModuleGroup(stringResource(R.string.read_time_history)) {
            CardListGroup {
                item { ReportLink(stringResource(R.string.read_time_intervals)) { panel = ReadTimePanel.INTERVALS } }
                item { ReportLink(stringResource(R.string.read_time_reports)) { panel = ReadTimePanel.REPORTS } }
                item {
                    BasicComponent(
                        title = stringResource(R.string.read_time_clear),
                        modifier = Modifier.cancelMovedTaps(), insideMargin = settingsRowInsets,
                        enabled = !data.busy && (data.since > 0 || data.reports.isNotEmpty() || data.intervals.isNotEmpty()),
                        onClick = { panel = ReadTimePanel.CLEAR },
                    )
                }
            }
        }
        if (data.since > 0) {
            Text(
                stringResource(R.string.read_time_since, readingDate(data.since)),
                modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 12.dp),
                style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary,
            )
        }
    }
    when (val open = panel) {
        null -> Unit
        ReadTimePanel.CLEAR -> {
            var show by remember { mutableStateOf(true) }
            val title = stringResource(R.string.read_time_clear_confirm)
            val message = stringResource(R.string.read_time_clear_message)
            val confirm = stringResource(R.string.settings_clear)
            val prompt = remember(title, message, confirm, editor) {
                SettingsConfirmation(title, message, confirm, recommended = false) {
                    ReadTimeFeature.clearHistory(editor.account)
                }
            }
            SettingsConfirmDialog(prompt, show, onDismiss = { show = false }, onDismissFinished = { panel = null }, centered = true)
        }
        else -> ReadTimeHistoryDialog(open, data) { panel = null }
    }
}

@Composable
internal fun ReportLink(title: String, value: String? = null, onClick: () -> Unit) {
    ArrowPreference(
        title, modifier = Modifier.cancelMovedTaps(), insideMargin = settingsRowInsets, onClick = onClick,
        endActions = {
            if (value != null) Text(value, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        },
    )
}

@Composable
private fun ReadTimeOverview(data: ReadTimeSnapshot, open: (ReadTimePanel) -> Unit) {
    ModuleGroup {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(vertical = 10.dp)) {
            TotalsColumn(data.today.readMs / 1000, data.week.readMs / 1000, false, open)
            VerticalDivider(Modifier.fillMaxHeight().padding(vertical = 8.dp))
            TotalsColumn(data.today.reportedSeconds, data.week.reportedSeconds, true, open)
        }
    }
}

@Composable
private fun RowScope.TotalsColumn(today: Long, week: Long, reported: Boolean, open: (ReadTimePanel) -> Unit) {
    val colors = COUITheme.colorScheme
    val styles = COUITheme.textStyles
    val day = if (reported) ReadTimePanel.TODAY_REPORTED else ReadTimePanel.TODAY
    Column(Modifier.weight(1f)) {
        Column(Modifier.fillMaxWidth().clickable { open(day) }.padding(horizontal = 16.dp, vertical = 3.dp)) {
            Text(stringResource(day.title), style = styles.bodyS, color = colors.labelSecondary)
            Text(compactDuration(today), style = styles.headlineM,
                color = if (reported) colors.primaryText else colors.labelPrimary)
        }
        Text(
            stringResource(R.string.read_time_week_total, compactDuration(week)),
            modifier = Modifier.fillMaxWidth().clickable {
                open(if (reported) ReadTimePanel.WEEK_REPORTED else ReadTimePanel.WEEK)
            }.padding(horizontal = 16.dp, vertical = 4.dp),
            style = styles.bodyS, color = colors.labelSecondary,
        )
    }
}

@Composable
internal fun compactDuration(seconds: Long): String = when {
    seconds >= 3600 -> stringResource(R.string.read_time_compact_hours, seconds / 3600, seconds / 60 % 60)
    seconds >= 60 -> stringResource(R.string.read_time_compact_minutes, seconds / 60)
    else -> stringResource(R.string.read_time_seconds, seconds)
}
