package com.xiyunmn.cwmhook.feature.chapterbackup

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Window
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleInput
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.ModuleComposeEnvironment
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.ModuleHeader
import com.xiyunmn.cwmhook.core.compose.bindModuleWindow
import com.xiyunmn.cwmhook.core.compose.moduleComposeView
import com.xiyunmn.cwmhook.core.compose.useModulePageAnimation
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.Checkbox
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.ExpandableGroupArrow
import io.github.suqi8.coui.kmp.basic.IconButtonDefaults
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.basic.cardListPositionOf
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.ToolbarTextButton
import io.github.suqi8.coui.kmp.squircle.squircleClip
import io.github.suqi8.coui.kmp.squircle.squircleSurface
import io.github.suqi8.coui.kmp.theme.COUITheme

internal class ChapterExportSelectionWindow(
    private val activity: Activity,
    private val exporter: ChapterBackupExporter,
    private val bookInfo: Any?,
    private val downloadType: String? = null,
    private val restoreState: RestoreState? = null,
) {
    private var dialog: Dialog? = null
    private var rootView: ModuleSystemBarFrame? = null
    private var closing = false
    private var themeRefreshGeneration = 0
    private val activeDownloadType: String?
        get() = downloadType ?: restoreState?.downloadType

    private var book: ChapterBackupBook? = null
    private var candidates by mutableStateOf(emptyList<ChapterBackupCandidate>())
    private var availableIds by mutableStateOf(emptySet<String>())
    private var divisions = emptyList<Division>()
    private var selectedIds by mutableStateOf(emptySet<String>())
    private var expandedDivisions by mutableStateOf(emptySet<String>())
    private var onlyExportable by mutableStateOf(false)
    private var rows by mutableStateOf(emptyList<CatalogRow>())
    private val listState = LazyListState(
        firstVisibleItemIndex = restoreState?.firstVisiblePosition ?: 0,
        firstVisibleItemScrollOffset = restoreState?.firstVisibleOffset ?: 0,
    )

    private var fileName by mutableStateOf(TextFieldValue())
    private var exportFormat by mutableStateOf(restoreState?.exportFormat ?: ChapterBackupFormat.EPUB)
    private var directoryLabel by mutableStateOf("")
    private var exporting by mutableStateOf(false)
    private var status by mutableStateOf<Status?>(null)
    private var imeVisible by mutableStateOf(false)
    private var editingFileName = false
    private var finishEditing: (() -> Unit)? = null

    fun show() {
        runCatching {
            book = restoreState?.book ?: bookInfo?.toChapterBackupBook()
            fileName = restoreState?.fileName ?: defaultFileName()
            refreshDirectoryLabel()
            if (restoreState?.hasCandidates == true) {
                setCandidates(restoreState.candidates, restoreState)
            }
            val root = createRoot()
            rootView = root
            val windowDialog = createDialog(root)
            dialog = windowDialog
            windowDialog.show()
            registerWindow(this)
            ModuleFileLogger.i(TAG, "Chapter export selector shown: activity=${activity.javaClass.name}")
            if (restoreState?.hasCandidates != true) loadCandidates()
        }.onFailure { throwable ->
            ModuleFileLogger.e(TAG, "Failed to show chapter export selector", throwable)
            Toast.makeText(activity, "导出页面打开失败，请查看日志", Toast.LENGTH_LONG).show()
            dismiss()
        }
    }

    private fun defaultFileName(): TextFieldValue {
        val name = book?.defaultExportBaseName().orEmpty()
        return limitFileName(TextFieldValue(name, selection = TextRange(name.length)))
    }

    private fun limitFileName(value: TextFieldValue): TextFieldValue {
        if (value.text.length <= MAX_NAME_LENGTH) return value
        // 与原文件名输入框一致，粘贴超长内容时保留有效前缀，避免截断代理对。
        val length = if (value.text[MAX_NAME_LENGTH - 1].isHighSurrogate()) MAX_NAME_LENGTH - 1 else MAX_NAME_LENGTH
        return TextFieldValue(
            text = value.text.take(length),
            selection = TextRange(value.selection.start.coerceAtMost(length), value.selection.end.coerceAtMost(length)),
        )
    }

    private fun createRoot(): ModuleSystemBarFrame {
        val root = ModuleSystemBarFrame(activity).apply {
            isClickable = true
            isFocusableInTouchMode = true
        }
        root.setOnApplyWindowInsetsListener { _, insets ->
            val visible = if (Build.VERSION.SDK_INT >= 30) {
                insets.isVisible(WindowInsets.Type.ime())
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetBottom > insets.stableInsetBottom
            }
            if (imeVisible && !visible && editingFileName) finishEditing?.invoke()
            imeVisible = visible
            // 可见性用于结束文件名编辑，实际避让由 Compose 跟随键盘动画处理。
            root.onApplyWindowInsets(insets)
        }
        root.addView(
            moduleComposeView(activity) { Page() },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        return root
    }

    private fun createDialog(root: ModuleSystemBarFrame): Dialog {
        return Dialog(activity, android.R.style.Theme_Material_Light_NoActionBar).apply {
            ModuleSystemBarWindows.mark(window)
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(root)
            setCancelable(true)
            setCanceledOnTouchOutside(false)
            bindModuleWindow(activity, previewBack = { !editingFileName && !closing }) { handleBack() }
            setOnDismissListener { handleDialogDismissed() }
            window?.let { configureWindow(it, root) }
        }
    }

    private fun handleBack() {
        if (editingFileName) finishEditing?.invoke() else dismiss()
    }

    private fun configureWindow(window: Window, root: ModuleSystemBarFrame) {
        val skin = HostSkinPalette.from(activity)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.useModulePageAnimation()
        window.decorView.setBackgroundColor(Color.TRANSPARENT)
        window.decorView.isClickable = true
        root.configure(window, titleColor = skin.mainBackground, footerColor = skin.rowBackground)
    }

    private fun handleDialogDismissed() {
        if (!closing) capturePendingRestore("dialog dismissed")
        unregisterWindow(this)
        clearWindow()
    }

    private fun clearWindow() {
        themeRefreshGeneration++
        rootView?.setOnApplyWindowInsetsListener(null)
        rootView = null
        dialog = null
        finishEditing = null
        editingFileName = false
        imeVisible = false
    }

    private fun dismiss() {
        val current = dialog ?: return
        if (closing) return
        closing = true
        if (current.isShowing) current.dismiss() else handleDialogDismissed()
    }

    private fun detachFromDestroyedHost() {
        val current = dialog
        current?.setOnDismissListener(null)
        clearWindow()
        runCatching {
            if (current?.isShowing == true) current.dismiss()
        }.onFailure { error ->
            ModuleFileLogger.w(TAG, "Failed to dismiss destroyed chapter export selector", error)
        }
    }

    private fun isShowing(): Boolean {
        return !closing && !activity.isFinishing && !activity.isDestroyed && dialog?.isShowing == true && rootView != null
    }

    private fun scheduleThemeRefresh(reason: String) {
        val root = rootView ?: return
        val generation = ++themeRefreshGeneration
        ModuleViewTaskRegistry.post(root, 220L) {
            if (themeRefreshGeneration != generation || !isShowing()) return@post
            val current = dialog ?: return@post
            ModuleComposeEnvironment.refreshSkins()
            current.window?.let { configureWindow(it, root) }
            refreshDirectoryLabel()
            ModuleFileLogger.i(TAG, "Chapter export selector theme refreshed: reason=$reason")
        }
    }

    private fun refreshDirectoryLabel() {
        val uri = ChapterBackupConfigStore.readLocal(activity).exportTreeUri
        directoryLabel = ChapterBackupDestination(activity, uri, TAG).exportDirectoryLabel()
    }

    private fun loadCandidates() {
        val currentBook = book
        if (currentBook == null && bookInfo == null) {
            Toast.makeText(activity, "未识别当前作品", Toast.LENGTH_LONG).show()
            dismiss()
            return
        }
        val callback = object : ChapterBackupExporter.CandidateCallback {
            override fun onStarted() {
                if (isShowing()) status = Status("正在读取章节目录…")
            }

            override fun onSuccess(book: ChapterBackupBook, candidates: List<ChapterBackupCandidate>) {
                if (!isShowing()) return
                this@ChapterExportSelectionWindow.book = book
                if (fileName.text.isBlank() && !editingFileName) fileName = defaultFileName()
                status = null
                setCandidates(candidates, null)
                ModuleFileLogger.i(
                    TAG,
                    "Chapter export candidates loaded: book=${book.bookId}, total=${candidates.size}, available=${availableIds.size}",
                )
            }

            override fun onFailure(message: String) {
                if (!isShowing()) return
                ModuleFileLogger.w(TAG, "Chapter export candidates load failed: $message")
                Toast.makeText(activity, message.ifBlank { "读取目录失败" }, Toast.LENGTH_LONG).show()
                dismiss()
            }
        }
        if (currentBook != null) {
            exporter.loadBookCandidates(activity, currentBook, callback)
        } else {
            exporter.loadBookCandidates(activity, bookInfo, callback)
        }
    }

    private fun setCandidates(data: List<ChapterBackupCandidate>, restored: RestoreState?) {
        candidates = data
        availableIds = data.filter { it.isExportable() }.mapTo(LinkedHashSet()) { it.chapterId }
        divisions = data.groupBy { it.divisionTitle.ifBlank { "作品相关" } }.map { (title, chapters) ->
            Division(title, chapters, chapters.filter { it.isExportable() }.map { it.chapterId })
        }
        selectedIds = restored?.selectedIds?.intersect(availableIds) ?: availableIds
        expandedDivisions = restored?.expandedDivisions ?: divisions.singleOrNull()?.let { setOf(it.title) }.orEmpty()
        onlyExportable = restored?.onlyExportable == true
        rebuildRows()
    }

    private fun rebuildRows() {
        rows = buildList {
            divisions.forEachIndexed { index, division ->
                if (onlyExportable && division.availableIds.isEmpty()) return@forEachIndexed
                val count = when {
                    division.title !in expandedDivisions -> 1
                    onlyExportable -> division.availableIds.size + 1
                    else -> division.chapters.size + 1
                }
                add(CatalogRow.Header(division, count))
                if (count == 1) return@forEachIndexed
                var position = 1
                division.chapters.forEachIndexed { chapterIndex, chapter ->
                    if (!onlyExportable || chapter.isExportable()) {
                        // 宿主目录可能重复给出同一个章节 ID，选中状态共用，列表键仍按原始位置区分。
                        add(CatalogRow.Chapter("chapter:$index:$chapterIndex", chapter, position++, count))
                    }
                }
            }
        }
    }

    private fun toggleDivision(division: Division) {
        if (editingFileName) finishEditing?.invoke()
        val ids = division.availableIds
        if (ids.isEmpty()) return
        selectedIds = if (ids.all { it in selectedIds }) selectedIds - ids.toSet() else selectedIds + ids
    }

    private fun toggleChapter(chapter: ChapterBackupCandidate) {
        if (editingFileName) finishEditing?.invoke()
        if (!chapter.isExportable()) {
            Toast.makeText(activity, "该章节未授权且无本地缓存", Toast.LENGTH_SHORT).show()
            return
        }
        val id = chapter.chapterId
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    private fun ChapterBackupCandidate.isExportable(): Boolean = cached || authorized

    private data class Division(
        val title: String,
        val chapters: List<ChapterBackupCandidate>,
        val availableIds: List<String>,
    )

    private sealed class CatalogRow(val key: String, val index: Int, val count: Int) {
        class Header(val division: Division, count: Int) : CatalogRow("division:${division.title}", 0, count)
        class Chapter(key: String, val chapter: ChapterBackupCandidate, index: Int, count: Int) :
            CatalogRow(key, index, count)
    }

    private data class Status(val message: String, val error: Boolean = false, val progress: Float? = null)

    @Composable
    private fun Page() {
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        DisposableEffect(focusManager, keyboard) {
            finishEditing = {
                keyboard?.hide()
                focusManager.clearFocus(force = true)
                rootView?.requestFocus()
            }
            onDispose {
                finishEditing = null
                editingFileName = false
            }
        }
        // 目录授权异步落盘，恢复窗口焦点和实际配置变更都能触发刷新。
        DisposableEffect(activity) {
            val prefs = activity.applicationContext.getSharedPreferences("cwmhook_chapter_export", Context.MODE_PRIVATE)
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                if (isShowing()) refreshDirectoryLabel()
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(windowFocused) {
            if (windowFocused && isShowing()) refreshDirectoryLabel()
        }
        Column(
            modifier = Modifier.fillMaxSize().background(COUITheme.colorScheme.backgroundWithCard),
        ) {
            val allSelected = availableIds.isNotEmpty() && selectedIds.size == availableIds.size
            ModuleHeader(
                title = stringResource(R.string.chapter_export_title),
                onBack = ::handleBack,
                actions = {
                    ToolbarTextButton(
                        text = stringResource(
                            if (allSelected) R.string.chapter_export_unselect_all else R.string.chapter_export_select_all,
                        ),
                        onClick = {
                            if (editingFileName) finishEditing?.invoke()
                            selectedIds = if (allSelected) emptySet() else availableIds
                        },
                        enabled = availableIds.isNotEmpty(),
                        colors = IconButtonDefaults.toolbarTextButtonColors(
                            contentColor = COUITheme.colorScheme.primaryText,
                        ),
                    )
                },
            )
            BoxWithConstraints(Modifier.weight(1f)) {
                // 输入时只保留文件名和导出操作。收起键盘后，紧凑窗口的选项仍随目录滚动。
                val stacked = maxWidth < 332.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                val compact = maxHeight < if (stacked) 244.dp else 190.dp
                Column(Modifier.fillMaxSize()) {
                    Catalog(Modifier.weight(1f), showOptions = compact && !imeVisible, stacked = stacked)
                    if (!compact && !imeVisible) ExportOptions(stacked)
                    FileActions(stacked)
                }
            }
        }
    }

    @Composable
    private fun Catalog(modifier: Modifier, showOptions: Boolean, stacked: Boolean) {
        LazyColumn(
            modifier = modifier.fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(top = 4.dp, bottom = 4.dp),
        ) {
            if (showOptions) item(key = "options") { ExportOptions(stacked) }
            if (candidates.isEmpty()) {
                if (status == null) {
                    item(key = "empty") {
                        EmptyState(
                            title = stringResource(R.string.chapter_export_empty),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        )
                    }
                }
                return@LazyColumn
            }
            item(key = "summary") { Summary() }
            items(
                items = rows,
                key = { it.key },
                contentType = { it is CatalogRow.Header },
            ) { row ->
                val top = if (row.index == 0) CardDefaults.CornerRadius else 0.dp
                val last = row.index == row.count - 1
                val bottom = if (last) CardDefaults.CornerRadius else 0.dp
                val bounds = Modifier.padding(start = 16.dp, end = 16.dp, bottom = if (last) 8.dp else 0.dp)
                val color = COUITheme.colorScheme.cardBackground
                val rowModifier = if (row.index == 0 || last) {
                    bounds.squircleSurface(color, top, top, bottom, bottom)
                } else bounds.background(color)
                when (row) {
                    is CatalogRow.Header -> DivisionRow(row, rowModifier)
                    is CatalogRow.Chapter -> ChapterRow(row, rowModifier)
                }
            }
        }
    }

    @Composable
    private fun Summary() {
        val cached = remember(candidates) { candidates.count { it.cached } }
        val locked = remember(candidates) { candidates.count { !it.isExportable() } }
        val breakdown = stringResource(R.string.chapter_export_breakdown, cached, candidates.size - cached - locked)
        val summary = if (locked > 0) {
            "$breakdown · ${stringResource(R.string.chapter_export_locked, locked)}"
        } else {
            breakdown
        }
        val colors = COUITheme.colorScheme
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
            FlowRow(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    Modifier.heightIn(min = 44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(stringResource(R.string.chapter_export_selected), style = COUITheme.textStyles.bodyM)
                    Text(selectedIds.size.toString(), style = COUITheme.textStyles.headlineS, color = colors.primaryText)
                    Text(
                        stringResource(R.string.chapter_export_available_total, availableIds.size),
                        style = COUITheme.textStyles.bodyM,
                        color = colors.labelSecondary,
                    )
                }
                if (locked > 0) {
                    Row(
                        Modifier.heightIn(min = 44.dp).squircleClip(16.dp).cancelMovedTaps()
                            .toggleable(onlyExportable, role = Role.Switch) {
                                onlyExportable = it
                                rebuildRows()
                            }.padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.chapter_export_available_only), style = COUITheme.textStyles.bodyM)
                        Switch(checked = onlyExportable, onCheckedChange = null)
                    }
                }
            }
            Text(
                text = summary,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                style = COUITheme.textStyles.bodyS,
                color = colors.labelSecondary,
            )
        }
    }

    @Composable
    private fun DivisionRow(row: CatalogRow.Header, modifier: Modifier) {
        val division = row.division
        val expanded = division.title in expandedDivisions
        val total = division.availableIds.size
        val selected = division.availableIds.count { it in selectedIds }
        val state = when {
            selected == 0 -> ToggleableState.Off
            selected == total -> ToggleableState.On
            else -> ToggleableState.Indeterminate
        }
        val colors = COUITheme.colorScheme
        val selectionLabel = stringResource(R.string.chapter_export_select_division, division.title)
        BasicComponent(
            modifier = modifier.cancelMovedTaps(),
            insideMargin = PaddingValues(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            cardListPosition = cardListPositionOf(row.index, row.count),
            startAction = { ExpandableGroupArrow(expanded = expanded, size = 18.dp) },
            onClickLabel = stringResource(
                if (expanded) R.string.chapter_export_collapse else R.string.chapter_export_expand,
            ),
            onClick = {
                if (editingFileName) finishEditing?.invoke()
                expandedDivisions = if (expanded) expandedDivisions - division.title else expandedDivisions + division.title
                rebuildRows()
            },
            endActions = {
                Box(
                    modifier = Modifier.size(48.dp).clip(CircleShape)
                        .semantics { contentDescription = selectionLabel }
                        .triStateToggleable(
                            state = state,
                            enabled = total > 0,
                            role = Role.Checkbox,
                            onClick = { toggleDivision(division) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Checkbox(state = state, onClick = null, enabled = total > 0)
                }
            },
        ) {
            Text(
                text = division.title,
                style = COUITheme.textStyles.bodyL,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (total == 0) {
                    stringResource(R.string.chapter_export_division_locked, division.chapters.size)
                } else {
                    stringResource(R.string.chapter_export_division, division.chapters.size, selected, total)
                },
                style = COUITheme.textStyles.bodyS,
                color = colors.labelSecondary,
            )
        }
    }

    @Composable
    private fun ChapterRow(row: CatalogRow.Chapter, modifier: Modifier) {
        val chapter = row.chapter
        val available = chapter.isExportable()
        val checked = chapter.chapterId in selectedIds
        val state = if (checked) ToggleableState.On else ToggleableState.Off
        val colors = COUITheme.colorScheme
        BasicComponent(
            modifier = modifier.cancelMovedTaps().semantics { if (available) toggleableState = state },
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            cardListPosition = cardListPositionOf(row.index, row.count),
            role = if (available) Role.Checkbox else Role.Button,
            onClick = { toggleChapter(chapter) },
            startAction = { Checkbox(state = state, onClick = null, enabled = available) },
            endActions = {
                Text(
                    text = stringResource(
                        when {
                            chapter.cached -> R.string.chapter_export_cached
                            available -> R.string.chapter_export_pending
                            else -> R.string.chapter_export_blocked
                        },
                    ),
                    style = COUITheme.textStyles.bodyS,
                    color = if (available) colors.labelSecondary else colors.labelTertiary,
                )
            },
        ) {
            Text(
                text = chapter.title,
                style = COUITheme.textStyles.bodyL,
                color = if (available) colors.labelPrimary else colors.labelTertiary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    private fun ExportOptions(stacked: Boolean) {
        val colors = COUITheme.colorScheme
        Column(
            modifier = Modifier.fillMaxWidth().background(colors.cardBackground).padding(horizontal = 16.dp),
        ) {
            status?.let { current ->
                Text(
                    text = current.message,
                    modifier = Modifier.padding(top = 8.dp),
                    style = COUITheme.textStyles.bodyS,
                    color = if (current.error) colors.error else colors.labelSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (exporting || candidates.isEmpty()) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), progress = current.progress)
                }
            }
            if (stacked) {
                FormatPicker(Modifier.fillMaxWidth().padding(top = 8.dp))
                DirectoryPicker(Modifier.fillMaxWidth())
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FormatPicker()
                    DirectoryPicker(Modifier.weight(1f))
                }
            }
        }
    }

    @Composable
    private fun FormatPicker(modifier: Modifier = Modifier) {
        val style = COUITheme.textStyles.buttonM
        SegmentButton(
            items = formats.map { it.displayName },
            selectedIndex = formats.indexOf(exportFormat),
            onSelectedIndexChange = { exportFormat = formats[it] },
            modifier = modifier,
            dragAnimationEnabled = false,
            responsiveWidthEnabled = false,
            height = maxOf(40.dp, with(LocalDensity.current) { style.fontSize.toDp() + 16.dp }),
            textStyle = style,
        )
    }

    @Composable
    private fun DirectoryPicker(modifier: Modifier) {
        val colors = COUITheme.colorScheme
        val changeDirectory = stringResource(R.string.chapter_export_change)
        Row(
            modifier = modifier.heightIn(min = 48.dp).squircleClip(14.dp).cancelMovedTaps()
                .clickable(role = Role.Button, onClickLabel = changeDirectory) {
                    if (isShowing()) {
                        if (editingFileName) finishEditing?.invoke()
                        ChapterBackupFeature.launchDirectoryPicker(activity)
                    }
                }.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ModuleIcon(Lucide.drawable.lucide_ic_folder_open, Modifier.size(20.dp), tint = colors.primaryText)
            Text(
                text = directoryLabel,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                style = COUITheme.textStyles.bodyS,
                color = colors.labelSecondary,
            )
            Text(
                text = stringResource(R.string.chapter_export_change_short),
                style = COUITheme.textStyles.bodyL,
                color = colors.primaryText,
            )
        }
    }

    @Composable
    private fun FileActions(stacked: Boolean) {
        val colors = COUITheme.colorScheme
        Row(
            modifier = Modifier.fillMaxWidth().background(colors.cardBackground).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextField(
                value = fileName,
                onValueChange = { value ->
                    val singleLine = value.text.replace('\r', ' ').replace('\n', ' ')
                    fileName = limitFileName(value.copy(text = singleLine))
                    if (value.text != singleLine) finishEditing?.invoke()
                },
                modifier = Modifier.weight(1f)
                    .onFocusChanged { editingFileName = it.isFocused }
                    .onPreviewKeyEvent { event ->
                        if (event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyUp) finishEditing?.invoke()
                        true
                    },
                label = stringResource(R.string.chapter_export_file_name),
                backgroundMode = TextFieldMode.Rectangle,
                minHeight = ModuleInput.minHeight,
                insideMargin = ModuleInput.boxPadding,
                useLabelAsPlaceholder = true,
                textStyle = ModuleInput.textStyle,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Done,
                    autoCorrectEnabled = false,
                ),
                keyboardActions = KeyboardActions(onDone = { finishEditing?.invoke() }),
            )
            Text(
                text = ".${exportFormat.extension}",
                style = COUITheme.textStyles.bodyS,
                color = colors.labelSecondary,
                maxLines = 1,
            )
            TextButton(
                text = if (stacked || selectedIds.isEmpty()) {
                    stringResource(R.string.chapter_export_action)
                } else {
                    stringResource(R.string.chapter_export_action_count, selectedIds.size)
                },
                onClick = {
                    if (editingFileName) finishEditing?.invoke()
                    exportSelected()
                },
                enabled = selectedIds.isNotEmpty() && !exporting,
                colors = ButtonDefaults.textButtonColorsPrimary(),
                textStyle = COUITheme.textStyles.bodyL,
                pressScaleEnabled = false,
                minWidth = 80.dp,
            )
        }
    }

    private fun exportSelected() {
        if (exporting || selectedIds.isEmpty() || !isShowing()) return
        val currentBook = book ?: return
        val selected = candidates
            .filter { it.chapterId in selectedIds }
            .sortedWith(compareBy<ChapterBackupCandidate> { it.index < 0 }.thenBy { it.index })
        exporter.exportSelectedChaptersWithHostDownload(
            activity,
            currentBook,
            selected,
            activeDownloadType,
            currentNaming(currentBook),
            exportFormat,
            object : ChapterBackupExporter.DownloadCallback {
                override fun onStarted() {
                    if (!isShowing()) return
                    exporting = true
                    ModuleFileLogger.i(TAG, "Selected chapter export started: format=${exportFormat.displayName}, selected=${selected.size}")
                    status = Status("正在准备导出 ${selected.size} 章…")
                }

                override fun onDownloadStarted(chapterCount: Int) {
                    if (!isShowing()) return
                    status = Status("正在下载 $chapterCount 章，完成后自动导出…")
                }

                override fun onDownloadProgress(progress: Int) {
                    if (isShowing() && progress >= 0) {
                        status = Status("正在下载章节：$progress%", progress = progress.coerceAtMost(100) / 100f)
                    }
                }

                override fun onSuccess(result: ChapterBackupResult) {
                    exporting = false
                    if (!isShowing()) return
                    ModuleFileLogger.i(TAG, "Selected chapter export success: chapters=${result.chapterCount}, output=${result.outputLabel}")
                    val strings = ModuleComposeEnvironment.resources(activity)
                    val message = if (result.missingIllustrations > 0) {
                        strings.getString(R.string.chapter_export_missing_images, result.chapterCount, result.missingIllustrations)
                    } else {
                        strings.getString(R.string.chapter_export_success, result.chapterCount)
                    }
                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                    status = Status("$message · ${result.outputLabel}")
                }

                override fun onFailure(message: String) {
                    exporting = false
                    if (!isShowing()) return
                    ModuleFileLogger.w(TAG, "Selected chapter export failed: $message")
                    val text = message.ifBlank { "导出失败" }
                    Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
                    status = Status(text, error = true)
                }
            },
        )
    }

    private fun currentNaming(book: ChapterBackupBook): ChapterBackupNaming {
        val directoryName = book.defaultExportBaseName()
        val fileName = this.fileName.text.trim().ifBlank { directoryName }
        return ChapterBackupNaming(directoryName = directoryName, fileName = fileName)
    }

    private fun capturePendingRestore(reason: String) {
        val state = RestoreState.capture(this) ?: return
        synchronized(activeWindows) {
            pendingRestore = state
        }
        ModuleFileLogger.i(
            TAG,
            "Chapter export selector pending restore captured: reason=$reason activity=${state.activityClassName} book=${state.book.bookId}, loaded=${state.hasCandidates}",
        )
    }

    data class RestoreState(
        val activityClassName: String,
        val book: ChapterBackupBook,
        val fileName: TextFieldValue,
        val downloadType: String?,
        val exportFormat: ChapterBackupFormat,
        val candidates: List<ChapterBackupCandidate>,
        val selectedIds: Set<String>,
        val expandedDivisions: Set<String>,
        val onlyExportable: Boolean,
        val firstVisiblePosition: Int,
        val firstVisibleOffset: Int,
        val createdAtMillis: Long,
    ) {
        val hasCandidates: Boolean
            get() = candidates.isNotEmpty()

        fun isFresh(): Boolean {
            return System.currentTimeMillis() - createdAtMillis <= RESTORE_TTL_MS
        }

        companion object {
            fun capture(window: ChapterExportSelectionWindow): RestoreState? {
                val currentBook = window.book ?: return null
                return RestoreState(
                    activityClassName = window.activity.javaClass.name,
                    book = currentBook,
                    fileName = window.fileName.copy(composition = null),
                    downloadType = window.activeDownloadType,
                    exportFormat = window.exportFormat,
                    candidates = window.candidates,
                    selectedIds = window.selectedIds,
                    expandedDivisions = window.expandedDivisions,
                    onlyExportable = window.onlyExportable,
                    firstVisiblePosition = window.listState.firstVisibleItemIndex,
                    firstVisibleOffset = window.listState.firstVisibleItemScrollOffset,
                    createdAtMillis = System.currentTimeMillis(),
                )
            }
        }
    }

    companion object {
        private const val MAX_NAME_LENGTH = 96
        private const val TAG = "CWMHook.ChapterExport"
        private const val RESTORE_TTL_MS = 60_000L
        private val formats = listOf(ChapterBackupFormat.EPUB, ChapterBackupFormat.TXT)
        private val activeWindows = LinkedHashSet<ChapterExportSelectionWindow>()
        private var pendingRestore: RestoreState? = null

        private fun registerWindow(window: ChapterExportSelectionWindow) {
            synchronized(activeWindows) {
                activeWindows += window
            }
        }

        private fun unregisterWindow(window: ChapterExportSelectionWindow) {
            synchronized(activeWindows) {
                activeWindows -= window
            }
        }

        fun captureActiveForHostChange(reason: String) {
            val windows = synchronized(activeWindows) { activeWindows.toList() }
            windows.forEach { window ->
                if (!window.closing) {
                    window.capturePendingRestore(reason)
                }
            }
        }

        fun scheduleHostSkinRefresh(reason: String) {
            val windows = synchronized(activeWindows) { activeWindows.toList() }
            if (windows.isEmpty()) {
                return
            }
            windows.forEach { it.scheduleThemeRefresh(reason) }
        }

        fun handleHostActivityDestroy(activity: Activity, reason: String) {
            val windows = synchronized(activeWindows) {
                activeWindows.filter { it.activity === activity }
            }
            windows.forEach { window ->
                if (!window.closing) {
                    window.capturePendingRestore(reason)
                }
                unregisterWindow(window)
                window.detachFromDestroyedHost()
            }
        }

        fun detachAllForHotReload() {
            val windows = synchronized(activeWindows) {
                val snapshot = activeWindows.toList()
                activeWindows.clear()
                pendingRestore = null
                snapshot
            }
            windows.forEach { it.detachFromDestroyedHost() }
        }

        fun restoreIfNeeded(
            activity: Activity,
            exporter: ChapterBackupExporter,
            bookInfo: Any?,
            downloadType: String?,
            reason: String = "catalog entry",
        ): Boolean {
            val currentBook = bookInfo?.toChapterBackupBook()
            val state = synchronized(activeWindows) {
                pruneInactiveWindowsLocked()
                if (activeWindows.isNotEmpty()) {
                    return false
                }
                val pending = pendingRestore ?: return false
                if (!pending.isFresh()) {
                    pendingRestore = null
                    return false
                }
                if (currentBook != null && currentBook.bookId != pending.book.bookId) {
                    return false
                }
                if (!isCompatibleActivity(activity, pending)) {
                    return false
                }
                pendingRestore = null
                pending
            }
            ModuleViewTaskRegistry.post(activity.window.decorView, 80L) {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        ChapterExportSelectionWindow(activity, exporter, bookInfo, downloadType ?: state.downloadType, state).show()
                        ModuleFileLogger.i(
                            TAG,
                            "Chapter export selector restored after host recreate: reason=$reason activity=${activity.javaClass.name} book=${state.book.bookId}, loaded=${state.hasCandidates}",
                        )
                    }
                }
            return true
        }

        private fun pruneInactiveWindowsLocked() {
            val iterator = activeWindows.iterator()
            while (iterator.hasNext()) {
                val window = iterator.next()
                if (!window.isShowing() || window.activity.isFinishing || window.activity.isDestroyed) {
                    window.themeRefreshGeneration++
                    iterator.remove()
                }
            }
        }

        private fun isCompatibleActivity(activity: Activity, state: RestoreState): Boolean {
            val current = activity.javaClass.name
            return current == state.activityClassName ||
                current.isCatalogActivityName() && state.activityClassName.isCatalogActivityName()
        }

        private fun String.isCatalogActivityName(): Boolean {
            return this == CiweiMaoClasses.CATALOG_ACTIVITY || this == CiweiMaoClasses.CATALOG_ACTIVITY_LANDSCAPE
        }
    }
}
