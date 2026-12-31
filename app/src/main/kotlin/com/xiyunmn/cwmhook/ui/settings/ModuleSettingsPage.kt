package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.compose.animation.core.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.ModuleToggle
import com.xiyunmn.cwmhook.BuildConfig
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfigStore
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgNightPolicy
import com.xiyunmn.cwmhook.config.readerfont.ReaderFontConfigStore
import com.xiyunmn.cwmhook.config.startuptab.StartupTabConfigStore
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleComposeEnvironment
import com.xiyunmn.cwmhook.core.compose.ModuleActionRow
import com.xiyunmn.cwmhook.core.compose.RowAction
import com.xiyunmn.cwmhook.core.compose.ModuleHeader
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.PageBackPreview
import com.xiyunmn.cwmhook.core.compose.moduleComposeView
import com.xiyunmn.cwmhook.core.compose.moduleSafeDrawing
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.feature.chapterbackup.ChapterBackupDestination
import com.xiyunmn.cwmhook.feature.listening.ListeningFeature
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceHost
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceLibraryState
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundImporter
import com.xiyunmn.cwmhook.ui.bottomtab.BottomTabPanelState
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.readerbg.BackgroundEditorState
import com.xiyunmn.cwmhook.ui.readerbg.ReaderBackgroundEditor
import com.xiyunmn.cwmhook.ui.readerbg.ReaderBackgroundLibrary
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.io.File
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal fun Modifier.coveredSettingsPage(): Modifier = clearAndSetSemantics { }.pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

internal class ModuleSettingsPage(
    private val activity: Activity,
    private val overlay: FrameLayout,
    theme: PanelTheme,
    private val session: ModuleSettingsSession,
    restoreState: RestoreState? = null,
    private val manualSignInRunning: StateFlow<Boolean>,
    private val readBroadcastEnabled: () -> Boolean?,
    private val canChangeBroadcast: () -> Boolean,
    private val onManualAutoSignIn: () -> Unit,
    private val onImportReaderFonts: () -> Unit,
    private val onChooseChapterBackupDirectory: () -> Unit,
    private val onSave: (SettingsAction, ModuleSettingsDraft, ModuleSettingsDraft, (SettingsSaveResult) -> Unit) -> Unit,
    private val onApply: (ModuleSettingsDraft, ModuleSettingsDraft) -> Unit,
    private val onRestartHost: () -> Unit,
    private val onClose: (String) -> Unit,
) : LinearLayout(activity), ModuleSettingsPageWindow.RestorablePage {
    private var theme by mutableStateOf(theme)
    private var libraryToRestore = restoreState?.voices
    private var voiceHost by mutableStateOf<VoiceHost?>(null)
    private val draft get() = session.draft
    private var closing = false
    private var bottomTabState = BottomTabPanelState.from(draft.bottomTab)
    private val entryPage = restoreState?.entryPage ?: Page.Overview
    private var currentPage by mutableStateOf(restoreState?.page ?: entryPage)
    private var childPage = currentPage.takeUnless { it == entryPage }
    private var coveredRevision = 0
    private var pinTabPreview by mutableStateOf(true)
    private val overviewList = LazyListState(restoreState?.overviewIndex ?: 0, restoreState?.overviewOffset ?: 0)
    private val pageScroll = restoreState?.scrollPositions.orEmpty().mapValuesTo(mutableMapOf<Page, ScrollState>()) {
        ScrollState(it.value)
    }
    private val menu = SettingsMenu()
    private var editor: ReaderBackgroundEditor? = null
    private val hostVersion by lazy { hostVersionName() }
    private var versionTapCount = 0
    private var revision by mutableIntStateOf(0)
    private var library: ReaderBackgroundLibrary? = null
    private var diagnosticSnapshot: HookDiagnostics.Snapshot? = null
    private var editing by mutableStateOf(session.backgroundEdit != null)

    init {
        addView(
            moduleComposeView(activity, edgeToEdge = true) { SettingsContent() },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        session.page = this
        libraryToRestore?.let { voices ->
            ModuleViewTaskRegistry.post(this) {
                if (session.page === this && !closing) {
                    libraryToRestore = null
                    openVoiceLibrary(voices)
                }
            }
        }
        if (session.pending != null) {
            ModuleViewTaskRegistry.post(this) { deliverSaveResult() }
        }
    }

    override fun onDetachedFromWindow() {
        voiceHost?.release()
        voiceHost = null
        menu.dismiss()
        if (session.page === this) session.page = null
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        session.saving || closing || super.dispatchTouchEvent(event)

    private fun openVoiceLibrary(restore: VoiceLibraryState? = null) {
        if (closing || session.saving || voiceHost?.showing == true) return
        val surface = voiceHost ?: VoiceHost.inSettings(activity, (overlay as DialogWindowProvider).window)
            .also { voiceHost = it }
        ListeningFeature.manageVoices(activity, restore = restore, settingsHost = surface)
    }

    internal val canPreviewWindowBack get() = currentPage == entryPage && !editing && !closing &&
        !session.saving && voiceHost?.showing != true && !menu.showing && library?.handlingBack != true

    override fun handleBack(): Boolean {
        if (session.saving || closing || voiceHost?.handleBack() == true || menu.dismiss()) return true
        if (currentPage == Page.ReadTime && session.readTimePage?.back() == true) return true
        if (!editing && currentPage == Page.ReaderBackground && library?.handleBack() == true) return true
        if (editing) {
            editor?.handleBack()
            return true
        }
        if (currentPage != entryPage) {
            render(entryPage)
            return true
        }
        closing = true
        discardTemporaryBackgrounds()
        onClose("back")
        return true
    }

    override fun refreshTheme(theme: PanelTheme) {
        this.theme = theme
    }

    override fun captureRestoreState(): Any {
        syncChapterBackupPathFromStore()
        library?.rememberScroll()
        editor?.rememberScroll()
        return RestoreState(
            session, entryPage, currentPage,
            scrollPositions = pageScroll.mapValues { it.value.value },
            overviewIndex = overviewList.firstVisibleItemIndex,
            overviewOffset = overviewList.firstVisibleItemScrollOffset,
            voices = libraryToRestore ?: ListeningFeature.captureVoiceLibrary(activity),
        )
    }

    private fun render(page: Page) {
        if (currentPage == Page.ReaderBackground && page != currentPage) library?.rememberScroll()
        if (page == Page.Diagnostics) {
            // 预组合期间可能新增回调，进入时以此刻的记录为准。
            val latest = HookDiagnostics.snapshot()
            if (diagnosticSnapshot != latest) {
                diagnosticSnapshot = latest
                if (currentPage != page) revision++
            }
        }
        if (page != entryPage) {
            if (currentPage == entryPage) coveredRevision = revision
            childPage = page
        }
        // 子页编辑会自行刷新草稿。悬浮底栏的滑块只更新局部状态，离开时再刷新首页。
        if (page == currentPage || currentPage == Page.GlassBars) revision++
        currentPage = page
    }

    @Composable
    private fun SettingsContent() {
        if (entryPage == Page.Overview) {
            val density = LocalDensity.current
            LaunchedEffect(Unit) {
                withFrameNanos { }
                if (currentPage != Page.ReaderBackground) {
                    ReaderBackgroundLibrary.prepare(draft.readerBackground, session.backgroundNightSlot, width, density)
                }
                if (draft.libraryTools.listening && libraryToRestore == null) {
                    val release = ListeningFeature.prepareVoiceLibrary(activity)
                    try {
                        awaitCancellation()
                    } finally {
                        release()
                    }
                }
            }
        }
        if (editing) {
            BackgroundEditor()
            return
        }
        val voices = voiceHost
        val voiceVisible = voices?.showing == true
        val childVisible = currentPage != entryPage
        val transition = updateTransition(childVisible, label = "设置子页")
        val preview = remember {
            PageBackPreview {
                currentPage != entryPage && !session.saving && !closing && !editing &&
                    (currentPage != Page.ReadTime || session.readTimePage?.let { it.nested || it.saving } != true) &&
                    !menu.showing && library?.handlingBack != true && voiceHost?.showing != true
            }
        }
        val background = COUITheme.colorScheme.backgroundWithCard
        Box(Modifier.fillMaxSize().background(background)) {
            // 保留入口页的布局和滚动位置，完全遮挡后停止绘制。
            val covered = if (voiceVisible || childVisible || transition.currentState) Modifier.coveredSettingsPage() else Modifier
            val underVoices = voices?.behindFirstPage() ?: Modifier
            Box(covered.fillMaxSize().then(underVoices).then(preview.behind()).drawWithContent {
                if (voices?.coversSettings != true && (!childVisible || !transition.currentState || preview.moving)) drawContent()
            }) {
                SettingsScaffold(entryPage, if (childVisible) coveredRevision else revision)
            }
            val showing = childVisible || transition.currentState || transition.isRunning
            val slide by transition.animateFloat(
                transitionSpec = {
                    when {
                        targetState -> tween(180)
                        preview.committed -> snap()
                        else -> tween(145)
                    }
                },
                label = "子页平移",
            ) { if (it) 0f else 1f }
            val opacity by transition.animateFloat(
                transitionSpec = { if (!targetState && preview.committed) snap() else tween(115) },
                label = "子页淡入淡出",
            ) { if (it) 1f else 0f }
            val nested = currentPage == Page.ReadTime && session.readTimePage?.nested == true
            val layer = if (showing) {
                Modifier.graphicsLayer {
                    alpha = opacity
                    translationX = size.width * slide / (if (childVisible) 6f else 5f)
                }.then(underVoices)
                    .then(preview.layer(childVisible && !voiceVisible && !nested && !transition.isRunning))
                    .background(background)
            } else Modifier
            ChildPages(if (showing) childPage else null, voiceVisible, layer)
            if (voiceVisible) voices.Content()
        }
        menu.Overlays()
    }

    @Composable
    private fun ChildPages(page: Page?, voiceVisible: Boolean, layer: Modifier) {
        val slots = remember { SubcomposeLayoutState() }
        val pending = remember {
            linkedMapOf(
                Page.GlassBars to "navigation",
                Page.Shield to "library",
                Page.BottomTab to "navigation",
                Page.ReaderBackground to "reader",
                Page.Performance to "behavior",
                Page.Popups to "behavior",
                Page.Diagnostics to "diagnostics",
            )
        }
        // 同一代草稿沿用同一个内容实例，编辑或换肤后让 Compose 重新读取页面数据。
        val generation = revision
        val pages = remember(generation, theme) { mutableMapOf<Page, @Composable () -> Unit>() }
        fun content(target: Page): @Composable () -> Unit = pages.getOrPut(target) {
            { SettingsScaffold(target, generation) }
        }
        val idle = entryPage == Page.Overview && page == null && !voiceVisible && !session.saving &&
            !menu.showing && !overviewList.isScrollInProgress && LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(idle, page, generation, theme) {
            if (page != null) pending.remove(page)
            if (!idle || pending.isEmpty()) return@LaunchedEffect
            delay(180) // 等待窗口进场，滑动、切页或弹出菜单时取消。
            while (pending.isNotEmpty() && !closing) {
                val visible = overviewList.layoutInfo.visibleItemsInfo
                val target = pending.entries.firstOrNull { (_, group) ->
                    visible.any { it.key == group }
                }?.key ?: break
                if (target == Page.Diagnostics) diagnosticSnapshot = HookDiagnostics.snapshot()
                val slot = slots.createPausedPrecomposition(target, content(target))
                // 只做可暂停的组合。首次进入时由 subcompose 接手，届时再挂载 View 和副作用。
                try {
                    do {
                        withFrameNanos { }
                        val start = System.nanoTime()
                        val done = slot.resume { System.nanoTime() - start >= PREFETCH_SLICE_NS }
                    } while (!done)
                    pending.remove(target)
                } finally {
                    if (target in pending && currentPage != target) slot.cancel()
                }
            }
        }
        SubcomposeLayout(state = slots, modifier = Modifier.fillMaxSize().then(layer)) { constraints ->
            val child = page?.let { subcompose(it, content(it)).single().measure(constraints) }
            layout(constraints.maxWidth, constraints.maxHeight) { child?.place(0, 0) }
        }
    }

    @Composable
    private fun SettingsScaffold(page: Page, generation: Int) {
        val scrollState = remember(page) { pageScroll.getOrPut(page) { ScrollState(0) } }
        val overview = page == Page.Overview
        val diagnostics = if (page == Page.Diagnostics) {
            diagnosticSnapshot ?: remember { HookDiagnostics.snapshot() }
        } else null
        val device = diagnostics?.let { diagnosticEnvironment(activity, generation, it, session.saved) }
        val saving = remember(generation) { session.saving }
        if (page == Page.ReadTime) {
            ReadTimeSettings(
                activity, session, scrollState, remember(generation) { draft.libraryTools },
                onChange = {
                    draft.libraryTools = it
                    refresh()
                },
                onBack = { handleBack() },
                saveActions = { SaveActions(saving) },
            )
            return
        }
        val title = if (saving) "正在保存…" else stringResource(page.titleRes)
        Column(Modifier.fillMaxSize().moduleSafeDrawing(includeIme = false)) {
            ModuleHeader(
                title = title,
                onBack = { handleBack() },
                modifier = Modifier.cancelMovedTaps(),
                actions = {
                    if (diagnostics != null) DiagnosticActions(
                        activity, diagnostics, device, { render(Page.Diagnostics) }, ::toast,
                    )
                    if (overview) menu.MoreAction(
                        onImport = { SettingsFiles.importConfig(activity, session) },
                        onExport = { SettingsFiles.exportConfig(activity, session.saved.copy()) },
                        onReset = ::confirmResetDrafts,
                    )
                },
            )
            Column(Modifier.fillMaxWidth().weight(1f)) {
                if (overview) {
                    Overview(generation, remember(generation) { draft.copy() })
                } else if (diagnostics != null) {
                    DiagnosticResults(diagnostics, device, scrollState)
                } else if (page == Page.ReaderBackground) {
                    ReaderBackground(remember(generation) { session.saved.readerBackground })
                } else if (page == Page.GlassBars) {
                    GlassBarControls(activity, theme, session, scrollState, menu)
                } else if (page == Page.Performance) {
                    PerformanceControls(session.performancePage, remember(generation) { draft.copy() }) { edit ->
                        draft.edit()
                        refresh()
                    }
                } else if (page == Page.Shield) {
                    ShieldControls(activity, remember(generation) { draft.shield }) {
                        draft.shield = it
                        refresh()
                    }
                } else if (page == Page.Popups) {
                    PopupControls(
                        session.popupPage, remember(generation) { draft.copy() },
                        onResume = ::syncBroadcast,
                        onChange = { edit ->
                            draft.popups = draft.popups.edit()
                            refresh()
                        },
                        onBroadcastChanged = {
                            draft.broadcastEnabled = it
                            refresh()
                        },
                    )
                } else {
                    val sortable = page == Page.BottomTab || page == Page.ReaderFont
                    Column(
                        Modifier.weight(1f).fillMaxWidth()
                            .then(if (sortable) Modifier else Modifier.verticalScroll(scrollState)).padding(top = 8.dp),
                    ) {
                        PageContent(page, generation, scrollState)
                    }
                }
            }
            if (page != Page.ReaderBackground && diagnostics == null) SaveActions(saving)
        }
    }

    private fun refresh() {
        revision++
    }

    private fun syncBroadcast() {
        if (session.saving) return
        session.popupPage.broadcastEditable = canChangeBroadcast()
        if (draft.broadcastEnabled != session.saved.broadcastEnabled && session.popupPage.broadcastEditable) return
        val value = readBroadcastEnabled()
        if (value == draft.broadcastEnabled && value == session.saved.broadcastEnabled) return
        session.saved.broadcastEnabled = value
        draft.broadcastEnabled = value
        refresh()
    }

    @Composable
    private fun SaveActions(saving: Boolean) {
        Row(
            modifier = Modifier.fillMaxWidth().cancelMovedTaps().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SaveButton("保存并重启", saving, primary = false) { save(SettingsAction.Restart) }
            SaveButton("保存并应用", saving, primary = true) { save(SettingsAction.Apply) }
        }
    }

    @Composable
    private fun RowScope.SaveButton(title: String, saving: Boolean, primary: Boolean, onClick: () -> Unit) {
        val colors = COUITheme.colorScheme
        val fill = when {
            saving -> colors.cardBackground
            primary -> colors.primary
            else -> colors.cardPressed
        }
        val textColor = when {
            saving -> colors.disabledNeutral
            primary -> colors.onPrimary
            else -> colors.labelPrimary
        }
        Card(
            modifier = Modifier.weight(1f).semantics {
                role = Role.Button
                if (saving) disabled()
            },
            colors = CardDefaults.defaultColors(
                color = fill,
                pressedColor = if (primary) colors.primary.copy(alpha = 0.85f) else colors.cardBackground,
            ),
            onClick = if (saving) null else onClick,
        ) {
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 8.dp), Alignment.Center) {
                Text(title, color = textColor, style = COUITheme.textStyles.buttonL)
            }
        }
    }

    @Composable
    private fun PageContent(page: Page, generation: Int, scrollState: ScrollState) {
        val settings = remember(generation) { draft.copy() }
        when (page) {
            Page.TextInteraction -> {
                val strings = LocalResources.current
                ModuleGroup {
                    CardListGroup {
                        toggle(
                            strings.getString(R.string.settings_reader_copy),
                            strings.getString(R.string.settings_reader_copy_summary),
                            settings.libraryTools.readerCopy,
                            icon = Lucide.drawable.lucide_ic_type,
                        ) { draft.libraryTools = draft.libraryTools.copy(readerCopy = it) }
                        toggle(
                            strings.getString(R.string.settings_paragraph_copy),
                            strings.getString(R.string.settings_paragraph_copy_summary),
                            settings.libraryTools.paragraphCopy,
                            icon = Lucide.drawable.lucide_ic_message_square,
                        ) { draft.libraryTools = draft.libraryTools.copy(paragraphCopy = it) }
                        toggle(
                            strings.getString(R.string.settings_review_copy),
                            strings.getString(R.string.settings_review_copy_summary),
                            settings.libraryTools.reviewCopy,
                            icon = Lucide.drawable.lucide_ic_messages_square,
                        ) { draft.libraryTools = draft.libraryTools.copy(reviewCopy = it) }
                        toggle(
                            strings.getString(R.string.settings_intro_copy),
                            strings.getString(R.string.settings_intro_copy_summary),
                            settings.libraryTools.introCopy,
                            icon = Lucide.drawable.lucide_ic_book_open,
                        ) { draft.libraryTools = draft.libraryTools.copy(introCopy = it) }
                    }
                }
            }
            Page.FullTextSearch -> {
                val strings = LocalResources.current
                ModuleGroup {
                    CardListGroup {
                        toggle(
                            strings.getString(R.string.settings_search_auto_download),
                            strings.getString(R.string.settings_search_auto_download_summary),
                            settings.libraryTools.searchAutoDownload,
                            icon = Lucide.drawable.lucide_ic_download,
                        ) { draft.libraryTools = draft.libraryTools.copy(searchAutoDownload = it) }
                    }
                }
            }
            Page.ChapterBackup -> ChapterBackup(generation)
            Page.ReaderFont -> ReaderFonts(generation, scrollState)
            Page.Overview, Page.Diagnostics, Page.ReadTime, Page.ReaderBackground, Page.GlassBars,
            Page.Popups, Page.Performance, Page.Shield -> Unit
            Page.BottomTab -> BottomTabSettings(
                bottomTabState, bottomTabState.toConfig(settings.bottomTab), settings.startupTab, scrollState, ::toast, menu,
                pinPreview = pinTabPreview,
                onStartupChanged = {
                    draft.startupTab = it
                    refresh()
                },
                onChanged = {
                    draft.bottomTab = bottomTabState.toConfig(draft.bottomTab)
                    refresh()
                },
            )
        }
    }

    @Composable
    private fun Overview(generation: Int, settings: ModuleSettingsDraft) {
        val strings = LocalResources.current
        val scope = rememberCoroutineScope()
        // 首页与底栏编辑共用标题栏、保存栏和安全区。预先确定预览能否固定，免去子页二次组合。
        val pinnedHeight = with(LocalDensity.current) { 320.dp.roundToPx() + 8.dp.roundToPx() }
        LazyColumn(
            modifier = Modifier.fillMaxSize().onSizeChanged { pinTabPreview = it.height >= pinnedHeight },
            state = overviewList,
            contentPadding = PaddingValues(top = 8.dp),
        ) {
            item(key = "navigation") {
                ModuleGroup(stringResource(R.string.settings_group_navigation)) {
                    CardListGroup {
                        toggle(
                            strings.getString(R.string.settings_status_bar), null, settings.statusBar.enabled,
                            icon = Lucide.drawable.lucide_ic_panel_top,
                        ) {
                            draft.statusBar = draft.statusBar.copy(enabled = it)
                        }
                        toggle(
                            strings.getString(Page.GlassBars.titleRes),
                            if (settings.glassBars.active) "已启用 ${settings.glassBars.enabledCount}/3 处" else "主界面、详情和目录",
                            settings.glassBars.active,
                            icon = Lucide.drawable.lucide_ic_panel_bottom,
                            onOpen = { render(Page.GlassBars) },
                        ) { draft.glassBars = draft.glassBars.toggleAll() }
                        item {
                            ArrowPreference(
                                stringResource(Page.BottomTab.titleRes), modifier = Modifier.cancelMovedTaps(),
                                startAction = settingsIcon(Lucide.drawable.lucide_ic_layout_grid),
                                insideMargin = settingsRowInsets,
                                summary = bottomTabSummary(), onClick = { render(Page.BottomTab) },
                            )
                        }
                        toggle(
                            strings.getString(R.string.settings_tab_to_top),
                            strings.getString(R.string.settings_tab_to_top_summary),
                            settings.bottomTab.scrollToTop,
                            icon = Lucide.drawable.lucide_ic_arrow_up_to_line,
                        ) {
                            draft.bottomTab = draft.bottomTab.copy(scrollToTop = it)
                        }
                    }
                }
            }
            item(key = "library") {
                ModuleGroup(stringResource(R.string.settings_group_search)) {
                    CardListGroup {
                        toggle(
                            strings.getString(R.string.advanced_search_title),
                            strings.getString(R.string.settings_advanced_search_summary),
                            settings.libraryTools.advancedSearch,
                            icon = Lucide.drawable.lucide_ic_list_filter,
                        ) {
                            draft.libraryTools = draft.libraryTools.copy(advancedSearch = it)
                        }
                        toggle(
                            strings.getString(Page.FullTextSearch.titleRes),
                            strings.getString(R.string.settings_full_text_search_summary),
                            settings.libraryTools.fullTextSearch,
                            icon = Lucide.drawable.lucide_ic_search,
                            onOpen = { render(Page.FullTextSearch) },
                        ) { draft.libraryTools = draft.libraryTools.copy(fullTextSearch = it) }
                        toggle(
                            strings.getString(R.string.settings_tag_search), null, settings.libraryTools.tagSearch,
                            icon = Lucide.drawable.lucide_ic_tag,
                        ) {
                            draft.libraryTools = draft.libraryTools.copy(tagSearch = it)
                        }
                        toggle(
                            strings.getString(R.string.settings_shelf_search),
                            strings.getString(R.string.settings_shelf_search_summary),
                            settings.libraryTools.shelfSearch,
                            icon = Lucide.drawable.lucide_ic_book_search,
                        ) {
                            draft.libraryTools = draft.libraryTools.copy(shelfSearch = it)
                        }
                        toggle(
                            strings.getString(Page.Shield.titleRes),
                            strings.getString(R.string.shield_summary),
                            settings.shield.enabled,
                            icon = Lucide.drawable.lucide_ic_book_x,
                            onOpen = { render(Page.Shield) },
                        ) { draft.shield = draft.shield.copy(enabled = it) }
                    }
                }
            }
            item(key = "bookDetail") {
                ModuleGroup(stringResource(R.string.settings_group_book_detail)) {
                    CardListGroup {
                        toggle(
                            strings.getString(R.string.settings_detail_blur), null, settings.libraryTools.bookDetailBlur,
                            icon = Lucide.drawable.lucide_ic_book_open,
                        ) {
                            draft.libraryTools = draft.libraryTools.copy(bookDetailBlur = it)
                        }
                        toggle(
                            strings.getString(R.string.settings_original_cover),
                            strings.getString(R.string.settings_original_cover_summary),
                            settings.libraryTools.originalCover,
                            icon = Lucide.drawable.lucide_ic_book_image,
                        ) {
                            draft.libraryTools = draft.libraryTools.copy(originalCover = it)
                        }
                        toggle(
                            strings.getString(R.string.settings_classic_tags),
                            strings.getString(R.string.settings_classic_tags_summary),
                            settings.libraryTools.classicBookDetailTags,
                            icon = Lucide.drawable.lucide_ic_book_marked,
                        ) {
                            draft.libraryTools = draft.libraryTools.copy(classicBookDetailTags = it)
                        }
                    }
                }
            }
            item(key = "reader") {
                val fontCount = remember(generation) { readerFontPaths().size }
                val fontSummary = if (fontCount == 0) {
                    stringResource(R.string.settings_no_fonts)
                } else {
                    stringResource(R.string.settings_font_count, fontCount)
                }
                ModuleGroup(stringResource(R.string.settings_group_reader)) {
                    CardListGroup {
                        toggle(
                            strings.getString(R.string.settings_listening),
                            strings.getString(R.string.settings_listening_summary),
                            settings.libraryTools.listening,
                            icon = Lucide.drawable.lucide_ic_headphones,
                            onOpen = { openVoiceLibrary() },
                        ) { draft.libraryTools = draft.libraryTools.copy(listening = it) }
                        toggle(
                            strings.getString(Page.TextInteraction.titleRes),
                            strings.getString(R.string.settings_text_interaction_summary),
                            settings.libraryTools.textInteraction,
                            icon = Lucide.drawable.lucide_ic_copy,
                            onOpen = { render(Page.TextInteraction) },
                        ) { draft.libraryTools = draft.libraryTools.copy(textInteraction = it) }
                        item {
                            SettingsSwitchRow(
                                title = stringResource(Page.ReaderBackground.titleRes),
                                summary = readerBackgroundSummary(),
                                checked = settings.readerBackground.enabled,
                                startAction = settingsIcon(Lucide.drawable.lucide_ic_wallpaper),
                                onOpen = { render(Page.ReaderBackground) },
                                onCheckedChange = { saveBackground(session.saved.readerBackground.copy(enabled = it)) },
                            )
                        }
                        toggle(
                            strings.getString(Page.ReaderFont.titleRes), fontSummary, settings.readerFont.enabled,
                            icon = Lucide.drawable.lucide_ic_type,
                            onOpen = { render(Page.ReaderFont) },
                        ) { draft.readerFont = draft.readerFont.copy(enabled = it) }
                        toggle(
                            strings.getString(R.string.settings_save_illustrations), null,
                            settings.libraryTools.saveReaderImage,
                            icon = Lucide.drawable.lucide_ic_image_down,
                        ) {
                            draft.libraryTools = draft.libraryTools.copy(saveReaderImage = it)
                        }
                        if (settings.chapterBackup.unlocked) {
                            toggle(
                                strings.getString(Page.ReadTime.titleRes),
                                strings.getString(R.string.settings_read_time_summary),
                                settings.libraryTools.readTime,
                                icon = Lucide.drawable.lucide_ic_clock,
                                onOpen = { render(Page.ReadTime) },
                            ) { draft.libraryTools = draft.libraryTools.copy(readTime = it) }
                            toggle(
                                strings.getString(Page.ChapterBackup.titleRes),
                                strings.getString(R.string.settings_export_summary),
                                settings.chapterBackup.enabled,
                                icon = Lucide.drawable.lucide_ic_file_down,
                                onOpen = { render(Page.ChapterBackup) },
                            ) { draft.chapterBackup = draft.chapterBackup.copy(enabled = it) }
                        }
                    }
                }
            }
            item(key = "behavior") {
                ModuleGroup(stringResource(R.string.settings_group_behavior)) {
                    CardListGroup {
                        toggle(
                            strings.getString(Page.Performance.titleRes),
                            performanceSummary(strings, settings.performance),
                            settings.performance.enabled,
                            icon = Lucide.drawable.lucide_ic_gauge,
                            onOpen = { render(Page.Performance) },
                        ) { draft.performance = draft.performance.withEnabled(it) }
                        toggle(
                            strings.getString(Page.Popups.titleRes),
                            strings.getString(R.string.popup_summary),
                            settings.popups.enabled,
                            icon = Lucide.drawable.lucide_ic_message_square_off,
                            onOpen = { render(Page.Popups) },
                        ) { draft.popups = draft.popups.copy(enabled = it) }
                        toggle(
                            strings.getString(R.string.settings_keep_night_follow),
                            strings.getString(R.string.settings_keep_night_follow_summary),
                            settings.libraryTools.keepNightFollow,
                            icon = Lucide.drawable.lucide_ic_palette,
                        ) {
                            draft.libraryTools = draft.libraryTools.copy(keepNightFollow = it)
                        }
                        item {
                            BasicComponent(
                                modifier = Modifier.cancelMovedTaps(),
                                title = stringResource(R.string.settings_auto_sign_in),
                                startAction = settingsIcon(Lucide.drawable.lucide_ic_calendar_check),
                                insideMargin = settingsRowInsets,
                                endActions = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        ManualSignInButton()
                                        VerticalDivider(Modifier.height(22.dp))
                                        ModuleToggle(
                                            checked = settings.autoSignIn.enabled,
                                            onCheckedChange = {
                                                draft.autoSignIn = draft.autoSignIn.copy(enabled = it)
                                                refresh()
                                            },
                                        )
                                    }
                                },
                            )
                        }
                        toggle(
                            strings.getString(R.string.settings_weekly_box),
                            strings.getString(R.string.settings_restart_required),
                            settings.rewardAdSkip.enabled,
                            icon = Lucide.drawable.lucide_ic_gift,
                        ) {
                            draft.rewardAdSkip = draft.rewardAdSkip.copy(enabled = it)
                        }
                    }
                }
            }
            item(key = "diagnostics") {
                ModuleGroup(stringResource(R.string.settings_group_diagnostics)) {
                    CardListGroup {
                        item {
                            ArrowPreference(
                                stringResource(Page.Diagnostics.titleRes), modifier = Modifier.cancelMovedTaps(),
                                summary = stringResource(R.string.settings_diagnostics_summary),
                                startAction = settingsIcon(Lucide.drawable.lucide_ic_activity),
                                insideMargin = settingsRowInsets,
                                onClick = { render(Page.Diagnostics) },
                            )
                        }
                        toggle(
                            strings.getString(R.string.settings_detailed_logs),
                            strings.getString(R.string.settings_detailed_logs_summary),
                            settings.debug.detailedFileLogEnabled,
                            icon = Lucide.drawable.lucide_ic_logs,
                        ) {
                            draft.debug = draft.debug.copy(detailedFileLogEnabled = it)
                        }
                        item {
                            ModuleActionRow(
                                title = stringResource(R.string.settings_export_logs),
                                summary = stringResource(R.string.settings_export_logs_summary),
                                icon = Lucide.drawable.lucide_ic_file_archive,
                                action = RowAction.EXPORT,
                            ) { scope.launch { SettingsFiles.exportLogs(activity) } }
                        }
                        item {
                            val title = stringResource(R.string.settings_clear_logs)
                            val message = stringResource(R.string.settings_clear_logs_message)
                            val confirm = stringResource(R.string.settings_clear)
                            ModuleActionRow(title, Lucide.drawable.lucide_ic_file_text, RowAction.DELETE) {
                                menu.confirm(title, message, confirm) {
                                    scope.launch {
                                        val cleared = SettingsFiles.clearLogs()
                                        val result = if (cleared) R.string.settings_logs_cleared else R.string.settings_clear_logs_failed
                                        toast(strings.getString(result))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item(key = "about") {
                ModuleGroup(stringResource(R.string.settings_group_about)) {
                    CardListGroup {
                        item {
                            BasicComponent(
                                modifier = Modifier.cancelMovedTaps(),
                                title = stringResource(R.string.settings_version),
                                startAction = settingsIcon(Lucide.drawable.lucide_ic_info),
                                insideMargin = settingsRowInsets,
                                summary = stringResource(R.string.settings_version_summary, hostVersion, BuildConfig.VERSION_NAME),
                                onClick = if (settings.chapterBackup.unlocked) null else ::handleVersionTap,
                            )
                        }
                        item {
                            ArrowPreference(
                                stringResource(R.string.settings_developer), modifier = Modifier.cancelMovedTaps(),
                                startAction = settingsIcon(Lucide.drawable.lucide_ic_user),
                                insideMargin = settingsRowInsets,
                                summary = "xiyunmn", onClick = { openExternalUrl(AUTHOR_URL) },
                            )
                        }
                        item {
                            ArrowPreference(
                                stringResource(R.string.settings_repository), modifier = Modifier.cancelMovedTaps(),
                                startAction = settingsIcon(Lucide.drawable.lucide_ic_github),
                                insideMargin = settingsRowInsets,
                                summary = "xiyunmn/CWMHook", onClick = { openExternalUrl(REPOSITORY_URL) },
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ManualSignInButton() {
        val running by manualSignInRunning.collectAsState()
        IconButton(
            onClick = onManualAutoSignIn,
            enabled = !running,
            modifier = Modifier.size(44.dp).semantics {
                role = Role.Button
                if (running) disabled()
            },
            material = false,
        ) {
            val colors = COUITheme.colorScheme
            if (running) {
                val motion = rememberInfiniteTransition(label = "签到中")
                val angle by motion.animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
                    label = "签到进度",
                )
                ModuleIcon(
                    Lucide.drawable.lucide_ic_loader_circle,
                    modifier = Modifier.size(22.dp).rotate(angle),
                    description = stringResource(R.string.settings_sign_in_running),
                    tint = colors.primaryText,
                )
            } else {
                ModuleIcon(
                    R.drawable.ic_sign_in_now,
                    modifier = Modifier.size(24.dp),
                    description = stringResource(R.string.settings_sign_in_now),
                    tint = colors.primaryText,
                )
            }
        }
    }

    private fun CardListGroupScope.toggle(
        title: String,
        summary: String?,
        checked: Boolean,
        icon: Int? = null,
        onOpen: (() -> Unit)? = null,
        change: (Boolean) -> Unit,
    ) {
        val update: (Boolean) -> Unit = {
            change(it)
            refresh()
        }
        item {
            SettingsSwitchRow(
                checked, update, title, summary = summary, onOpen = onOpen,
                startAction = icon?.let(::settingsIcon),
            )
        }
    }

    @Composable
    private fun ChapterBackup(generation: Int) {
        val label = remember(generation) { chapterBackupPathLabel() }
        val strings = LocalResources.current
        val includeIllustrations = draft.chapterBackup.includeIllustrations
        ModuleGroup {
            CardListGroup {
                toggle(
                    strings.getString(R.string.settings_export_illustrations),
                    strings.getString(R.string.settings_export_illustrations_summary),
                    includeIllustrations,
                    icon = Lucide.drawable.lucide_ic_image_down,
                ) { draft.chapterBackup = draft.chapterBackup.copy(includeIllustrations = it) }
                item {
                    ArrowPreference(
                        "选择导出路径", modifier = Modifier.cancelMovedTaps(), insideMargin = settingsRowInsets,
                        startAction = settingsIcon(Lucide.drawable.lucide_ic_folder_open),
                        summary = label,
                        onClick = {
                            onChooseChapterBackupDirectory()
                            scheduleChapterBackupPathRefresh()
                        },
                    )
                }
                item {
                    val message = stringResource(R.string.settings_clear_export_message)
                    val clear = stringResource(R.string.settings_clear)
                    ModuleActionRow(
                        title = "清除导出路径",
                        icon = Lucide.drawable.lucide_ic_folder_closed,
                        summary = "恢复到宿主私有导出路径",
                        action = RowAction.DELETE,
                    ) {
                        menu.confirm("清除导出路径", message, clear) { save(SettingsAction.ClearDirectory) }
                    }
                }
            }
        }
    }

    @Composable
    private fun ReaderFonts(generation: Int, scrollState: ScrollState) {
        val paths = remember(generation) { readerFontPaths() }
        val enableFirst = stringResource(R.string.settings_enable_first, stringResource(Page.ReaderFont.titleRes))
        val selected = remember(generation) { currentReaderFontPath() }
        val title = stringResource(R.string.settings_delete_font)
        val message = stringResource(R.string.settings_delete_font_message)
        val confirm = stringResource(R.string.settings_delete)
        ReaderFontSettings(
            paths, selected, scrollState,
            onImport = {
                if (draft.readerFont.enabled) save(SettingsAction.ImportFonts)
                else toast(enableFirst)
            },
            onSelect = ::selectReaderFont,
            onOrderChanged = { save(SettingsAction.ReorderFonts(it)) },
            onDelete = { path ->
                menu.confirm(title, message.format(fontDisplayName(path)), confirm) {
                    save(SettingsAction.DeleteFont(path))
                }
            },
        )
    }

    @Composable
    private fun ColumnScope.ReaderBackground(config: ReaderBackgroundConfig) {
        ModuleGroup {
            CardListGroup {
                item {
                    SettingsSwitchRow(checked = config.enabled, title = "自定义背景", onCheckedChange = {
                        saveBackground(config.copy(enabled = it))
                    })
                }
            }
        }
        val controller = remember {
            ReaderBackgroundLibrary(activity, session, ::showBackgroundEditor, ::saveBackground, ::refresh)
        }
        DisposableEffect(controller) {
            library = controller
            onDispose {
                controller.rememberScroll()
                if (library === controller) library = null
            }
        }
        controller.Content(config, Modifier.weight(1f))
    }

    internal fun showBackgroundEditor(state: BackgroundEditorState) {
        if (editing || closing || session.saving) return
        library?.rememberScroll()
        session.backgroundEdit = state
        session.backgroundNightSlot = state.night
        editing = true
    }

    @Composable
    private fun BackgroundEditor() {
        val state = session.backgroundEdit ?: return
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val controller = remember(state, focus, keyboard) {
            ReaderBackgroundEditor(activity, { focus.clearFocus(force = true); keyboard?.hide() }, state.edit, state.night) { result ->
                val current = session.saved.readerBackground
                if (result != null) {
                    saveBackground(current.withPreset(result, state.night, state.otherForNew))
                } else {
                    if (current.customItems.none { it.imagePath == state.edit.original.imagePath }) {
                        ReaderBackgroundImporter.discardDraftImage(activity, state.edit.original.imagePath)
                    }
                    finishBackgroundEdit(cancelled = true)
                }
            }
        }
        DisposableEffect(controller) {
            editor = controller
            onDispose { if (editor === controller) editor = null }
        }
        controller.Content(Modifier.moduleSafeDrawing())
    }

    private fun saveBackground(config: ReaderBackgroundConfig) {
        if (session.saving || closing) return
        if (config == session.saved.readerBackground) {
            draft.readerBackground = config
            if (editing) finishBackgroundEdit() else refresh()
            return
        }
        save(SettingsAction.SaveBackground(config))
    }

    private fun finishBackgroundEdit(cancelled: Boolean = false) {
        if (!cancelled && session.backgroundEdit?.otherForNew != null) {
            session.backgroundListIndex = 0
            session.backgroundScrollY = 0
        }
        session.backgroundEdit = null
        editing = false
        render(Page.ReaderBackground)
    }

    private fun discardTemporaryBackgrounds() {
        draft.readerBackground.customItems.forEach { ReaderBackgroundImporter.discardDraftImage(activity, it.imagePath) }
    }

    private fun save(action: SettingsAction) {
        if (session.saving || closing) return
        if (action !is SettingsAction.SaveBackground) {
            syncChapterBackupPathFromStore()
            revision++
        }
        val state = session
        state.saving = true
        onSave(action, state.saved, draft.copy()) { result -> state.complete(action, result) }
    }

    internal fun deliverSaveResult() {
        if (session.page !== this || activity.isFinishing || activity.isDestroyed) return
        val (action, result) = session.pending ?: return
        session.pending = null
        val original = session.saved
        session.saved = result.saved
        if (original.shield != result.saved.shield) draft.shield = result.saved.shield
        if (original.readerBackground != result.saved.readerBackground) {
            draft.readerBackground = result.saved.readerBackground
            if (currentPage == Page.ReaderBackground && result.failures.isNotEmpty()) render(currentPage)
        }
        session.saving = false
        revision++
        onApply(original, result.saved)
        if (result.failures.isNotEmpty()) {
            val failed = result.failures.joinToString("、")
            val message = if (action is SettingsAction.ImportConfig) {
                "$failed 导入失败，已保留草稿，可重新保存。"
            } else if (action == SettingsAction.Apply || action == SettingsAction.Restart) {
                "保存失败（$failed），已保留草稿，请重试"
            } else {
                "保存失败（$failed），请重试"
            }
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
            return
        }
        when (action) {
            SettingsAction.UnlockHiddenFeatures -> {
                draft.chapterBackup = draft.chapterBackup.copy(unlocked = result.saved.chapterBackup.unlocked)
                toast(ModuleComposeEnvironment.resources(activity).getString(R.string.settings_hidden_unlocked))
            }
            is SettingsAction.ImportConfig -> {
                syncSavedDraft()
                toast(if (action.restart) "配置已导入，部分设置重启后生效" else "配置已导入")
            }
            SettingsAction.Apply -> {
                toast(if (result.saved.requiresRestartFrom(original)) "已保存，部分设置下次启动生效" else "已保存")
                if (currentPage != entryPage) {
                    syncSavedDraft()
                    render(entryPage)
                } else {
                    closing = true
                    onClose("save")
                }
            }
            SettingsAction.Restart -> {
                closing = true
                onClose("save-restart")
                ModuleViewTaskRegistry.post(activity.window.decorView, 250L) { onRestartHost() }
            }
            is SettingsAction.SaveBackground -> if (editing) finishBackgroundEdit()
            SettingsAction.ImportFonts -> onImportReaderFonts()
            SettingsAction.ClearDirectory -> {
                draft.chapterBackup = draft.chapterBackup.copy(exportTreeUri = null)
                toast("导出路径已清除")
                render(currentPage)
            }
            is SettingsAction.ReorderFonts -> {
                toast("字体顺序已保存")
                render(currentPage)
            }
            is SettingsAction.DeleteFont -> {
                if (File(currentReaderFontPath()).absolutePath == File(action.path).absolutePath) {
                    resetCurrentReaderFont()
                }
                toast("已删除 ${fontDisplayName(action.path)}")
                render(currentPage)
            }
        }
    }

    private fun syncSavedDraft() {
        session.draft = session.saved.copy()
        bottomTabState = BottomTabPanelState.from(draft.bottomTab)
    }

    internal fun previewImport(
        original: ModuleSettingsDraft,
        preview: SettingsBackup.Preview,
    ): Boolean {
        fun valid() = !closing && !session.saving && session.page === this && currentPage == Page.Overview &&
            !editing && voiceHost?.showing != true && session.saved == original
        if (!valid() || menu.showing) return false
        if (preview.changes.isEmpty()) {
            toast(if (preview.skipped == 0) "配置与已保存的设置相同" else "没有可更新的设置，已跳过 ${preview.skipped} 项")
            return true
        }
        val message = buildString {
            append("将更新 ").append(preview.changes.size).append(" 组设置，包括")
            append(preview.changes.joinToString("、")).append("。")
            if (preview.skipped > 0) append("已跳过 ${preview.skipped} 个不可用的选项。")
            if (draft != original) append("\n当前未保存的更改将被替换。")
            if (preview.restart) append("\n部分设置重启后生效。")
        }
        menu.confirm("导入配置", message, "导入并应用", recommended = true) {
            if (!valid()) {
                toast("设置已变化，请重新导入")
                return@confirm
            }
            session.draft = preview.settings
            bottomTabState = BottomTabPanelState.from(draft.bottomTab)
            save(SettingsAction.ImportConfig(preview.restart))
        }
        return true
    }

    private fun confirmResetDrafts() {
        menu.confirm(
            title = "恢复默认设置",
            message = "保存后将重置模块设置，清空本地书籍屏蔽规则，并删除自定义背景及其私有副本。相册原图会保留。",
            confirmText = "恢复默认",
        ) {
            resetDrafts()
        }
    }

    private fun resetDrafts() {
        discardTemporaryBackgrounds()
        // 模块重置只清除自己的规则，宿主宝箱广播由用户单独选择。
        session.draft = ModuleSettingsDraft(
            broadcastEnabled = session.saved.broadcastEnabled,
            chapterBackup = ChapterBackupConfigStore.defaultConfig().copy(unlocked = session.saved.chapterBackup.unlocked),
        )
        bottomTabState = BottomTabPanelState.from(draft.bottomTab)
        toast("已恢复默认草稿，保存后生效")
        render(currentPage)
    }

    private fun readerBackgroundSummary(): String {
        val bg = draft.readerBackground
        if (!bg.enabled) return "日间和夜间可分别设置"
        if (bg.nightPolicy == ReaderBgNightPolicy.AUTO_PAUSE) return "夜间使用默认背景"
        if (bg.dayPreset().id == bg.nightPreset().id) return "日夜共用背景"
        return "日间和夜间分别设置"
    }

    @Composable
    private fun bottomTabSummary(): String {
        val bottom = draft.bottomTab
        val total = BottomTabConfigStore.TABS.size
        val visible = if (bottom.enabled) total - bottom.hidden.size else total
        val startup = StartupTabConfigStore.effectiveTabKey(draft.startupTab, bottom)
        val label = startup?.let { BottomTabConfigStore.tabByKey(it)?.label }
        val target = if (label == null) {
            stringResource(R.string.settings_startup_follow)
        } else {
            stringResource(R.string.settings_startup_page, label)
        }
        return stringResource(R.string.settings_bottom_tabs_summary, visible, total, target)
    }

    private fun chapterBackupPathLabel(): String {
        return ChapterBackupDestination(activity, draft.chapterBackup.exportTreeUri, CHAPTER_EXPORT_LOG_TAG)
            .exportDirectoryLabel()
    }

    private fun syncChapterBackupPathFromStore(): Boolean {
        if (session.saving) return false
        val persisted = ChapterBackupConfigStore.readLocal(activity)
        val original = session.saved.chapterBackup
        // 选择器只写非空目录。清空由本页在提交成功后确认，不能采纳失败后留在内存的 null。
        val path = persisted.exportTreeUri ?: original.exportTreeUri
        if (path != original.exportTreeUri) {
            session.saved.chapterBackup = original.copy(
                exportTreeUri = path,
                version = persisted.version,
            )
        }
        if (draft.chapterBackup.exportTreeUri == path) return false
        draft.chapterBackup = draft.chapterBackup.copy(exportTreeUri = path)
        return true
    }

    private fun scheduleChapterBackupPathRefresh() {
        listOf(600L, 1500L, 3000L, 6000L, 12000L, 24000L).forEach { delay ->
            ModuleViewTaskRegistry.post(overlay, delay) {
                if (session.page === this && syncChapterBackupPathFromStore()) {
                    render(currentPage)
                }
            }
        }
    }

    internal fun onFontsImported() {
        if (!closing && (currentPage == Page.ReaderFont || currentPage == Page.Overview)) render(currentPage)
    }

    private fun readerFontPaths(): List<String> {
        return ReaderFontConfigStore.readFonts(activity)
            .filter { isFontFile(it) }
            .distinctBy { File(it).absolutePath }
    }

    private fun selectReaderFont(path: String) {
        val file = File(path)
        if (!file.isFile) {
            toast("字体文件不存在")
            return
        }
        val front = activity.getSharedPreferences("front", Activity.MODE_PRIVATE)
        val textType = front.getString("textType1", "jian").orEmpty().ifBlank { "jian" }
        front.edit()
            .putString("textTypePath1", file.absolutePath)
            .putString("textType1", textType)
            .apply()
        toast("已选择 ${fontDisplayName(path)}")
        render(Page.ReaderFont)
    }

    private fun resetCurrentReaderFont() {
        val front = activity.getSharedPreferences("front", Activity.MODE_PRIVATE)
        val textType = front.getString("textType1", "jian").orEmpty().ifBlank { "jian" }
        front.edit()
            .putString("textTypePath1", "syht.otf")
            .putString("textType1", textType)
            .apply()
    }

    private fun currentReaderFontPath(): String {
        return activity.getSharedPreferences("front", Activity.MODE_PRIVATE)
            .getString("textTypePath1", "syht.otf")
            .orEmpty()
            .ifBlank { "syht.otf" }
    }

    private fun fontDisplayName(path: String): String {
        val name = File(path).name.ifBlank { path }
        return name.substringBeforeLast('.', name)
    }

    private fun isFontFile(path: String): Boolean {
        val lower = path.lowercase(java.util.Locale.US)
        return lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc")
    }

    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    private fun openExternalUrl(url: String) {
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            toast("无法打开链接")
        }
    }

    private fun handleVersionTap() {
        if (session.saving || closing || session.saved.chapterBackup.unlocked) return
        if (++versionTapCount < HIDDEN_UNLOCK_TAPS) return
        versionTapCount = 0
        save(SettingsAction.UnlockHiddenFeatures)
    }

    private fun hostVersionName(): String {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                activity.packageManager.getPackageInfo(
                    activity.packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                activity.packageManager.getPackageInfo(activity.packageName, 0)
            }.versionName?.takeIf { it.isNotBlank() } ?: UNKNOWN_VERSION
        }.getOrDefault(UNKNOWN_VERSION)
    }

    data class RestoreState(
        val session: ModuleSettingsSession,
        val entryPage: Page = Page.Overview,
        val page: Page = entryPage,
        val scrollPositions: Map<Page, Int> = emptyMap(),
        val overviewIndex: Int = 0,
        val overviewOffset: Int = 0,
        val voices: VoiceLibraryState? = null,
    )

    enum class Page(val titleRes: Int) {
        Overview(R.string.settings_title),
        Diagnostics(R.string.settings_diagnostics),
        FullTextSearch(R.string.settings_full_text_search),
        TextInteraction(R.string.settings_text_interaction),
        ReadTime(R.string.settings_read_time),
        ChapterBackup(R.string.chapter_export_title),
        ReaderFont(R.string.settings_reader_font),
        ReaderBackground(R.string.reader_bg_title),
        Performance(R.string.performance_title),
        Popups(R.string.popup_title),
        Shield(R.string.shield_title),
        BottomTab(R.string.settings_bottom_tabs),
        GlassBars(R.string.settings_glass_bars),
    }

    companion object {
        // 首次排版会初始化 Compose 文本布局和系统字体缓存，在已有的低优先级任务内完成。
        fun prepareText(app: Context, title: String) {
            Paragraph(
                text = title,
                style = TextStyle(fontSize = 17.sp),
                constraints = Constraints(maxWidth = app.resources.displayMetrics.widthPixels),
                density = Density(app),
                fontFamilyResolver = createFontFamilyResolver(app),
            )
        }

        private const val PREFETCH_SLICE_NS = 3_000_000L
        private const val CHAPTER_EXPORT_LOG_TAG = "CWMHook.ChapterExport"
        private const val HIDDEN_UNLOCK_TAPS = 5
        private const val UNKNOWN_VERSION = "未知"
        private const val AUTHOR_URL = "https://github.com/xiyunmn"
        private const val REPOSITORY_URL = "https://github.com/xiyunmn/CWMHook"
    }
}
