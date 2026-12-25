package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.xiyunmn.cwmhook.BuildConfig
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfigStore
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgNightPolicy
import com.xiyunmn.cwmhook.config.readerfont.ReaderFontConfigStore
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.feature.chapterbackup.ChapterBackupDestination
import com.xiyunmn.cwmhook.feature.listening.ListeningFeature
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundImporter
import com.xiyunmn.cwmhook.host.CiweiMaoPaths
import com.xiyunmn.cwmhook.ui.bottomtab.BottomTabPanelState
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.common.SettingsScrollView
import com.xiyunmn.cwmhook.ui.common.dp
import com.xiyunmn.cwmhook.ui.icons.IconType
import com.xiyunmn.cwmhook.ui.icons.InlineIconView
import com.xiyunmn.cwmhook.ui.readerbg.BackgroundEditorState
import com.xiyunmn.cwmhook.ui.readerbg.ReaderBackgroundEditor
import com.xiyunmn.cwmhook.ui.readerbg.ReaderBackgroundLibrary
import java.io.File

internal class ModuleSettingsPage(
    private val activity: Activity,
    private val overlay: FrameLayout,
    private val theme: PanelTheme,
    private val session: ModuleSettingsSession,
    hiddenFeaturesUnlocked: Boolean,
    private val chapterBackupUnlockAllowed: Boolean,
    restoreState: RestoreState? = null,
    private val onManualAutoSignIn: () -> Unit,
    private val onImportReaderFonts: () -> Unit,
    private val onChooseChapterBackupDirectory: () -> Unit,
    private val onExportCachedChapters: () -> Unit,
    private val onUnlockHiddenFeatures: () -> Boolean,
    private val onSave: (SettingsAction, ModuleSettingsDraft, ModuleSettingsDraft, (SettingsSaveResult) -> Unit) -> Unit,
    private val onApply: (ModuleSettingsDraft, ModuleSettingsDraft) -> Unit,
    private val onRestartHost: () -> Unit,
    private val onClose: (String) -> Unit,
) : LinearLayout(activity), ModuleSettingsPageWindow.RestorablePage {
    private val draft get() = session.draft
    private var closing = false
    private var hiddenFeaturesUnlocked = hiddenFeaturesUnlocked
    private var bottomTabState = BottomTabPanelState.from(draft.bottomTab)
    private val entryPage = restoreState?.entryPage ?: Page.Overview
    private var currentPage = restoreState?.page ?: entryPage
    private val pageScrollY = restoreState?.scrollPositions?.toMutableMap() ?: mutableMapOf()
    private var actionRowIndex = 0
    private var versionTapCount = 0
    private val menu = SettingsMenu(theme)
    private var editor: ReaderBackgroundEditor? = null
    private val hostVersion by lazy { hostVersionName() }
    private var hasRenderedPage = false

    private lateinit var titleText: TextView
    private lateinit var navBackSlot: FrameLayout
    private lateinit var navRightSlot: FrameLayout
    private lateinit var scrollView: SettingsScrollView
    private lateinit var content: LinearLayout
    private lateinit var rows: ModuleSettingsRows
    private var glassHeader: LinearLayout? = null

    init {
        orientation = VERTICAL
        isClickable = true
        setBackgroundColor(theme.panelBackground)
        buildShell()
        render(currentPage)
        session.backgroundEdit?.let(::showBackgroundEditor)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        session.page = this
        if (session.pending != null) {
            ModuleViewTaskRegistry.post(this) { deliverSaveResult() }
        }
    }

    override fun onDetachedFromWindow() {
        menu.dismiss()
        if (session.page === this) session.page = null
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        session.saving || closing || super.dispatchTouchEvent(event)

    override fun handleBack(): Boolean {
        if (session.saving || closing) return true
        editor?.let {
            it.handleBack()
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

    override fun captureRestoreState(): Any {
        syncChapterBackupPathFromStore()
        rememberCurrentScroll()
        editor?.rememberScroll()
        return RestoreState(
            session = session,
            entryPage = entryPage,
            page = currentPage,
            scrollPositions = pageScrollY.toMap(),
        )
    }

    private fun buildShell() {
        addView(createTitleBar(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 46)))
        scrollView = SettingsScrollView(activity).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setBackgroundColor(theme.panelBackground)
        }
        content = LinearLayout(activity).apply {
            orientation = VERTICAL
            setPadding(0, 0, 0, dp(activity, 8))
        }
        rows = ModuleSettingsRows(activity, theme, content)
        scrollView.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scrollView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(separator(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        addView(createFooter(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun createTitleBar(): LinearLayout {
        val sideWidth = dp(activity, 52)
        return LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.panelBackground)
            setPadding(dp(activity, 6), 0, dp(activity, 6), 0)
            navBackSlot = FrameLayout(activity).apply {
                contentDescription = "返回"
                isClickable = true
                addView(
                    InlineIconView(activity, IconType.BACK, theme.text),
                    FrameLayout.LayoutParams(dp(activity, 24), dp(activity, 24), Gravity.CENTER),
                )
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    handleBack()
                }
            }
            addView(navBackSlot, LayoutParams(sideWidth, ViewGroup.LayoutParams.MATCH_PARENT))
            titleText = TextView(activity).apply {
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(theme.text)
                includeFontPadding = false
            }
            addView(titleText, LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            navRightSlot = FrameLayout(activity).apply {
                contentDescription = "更多设置"
                isClickable = true
                addView(
                    InlineIconView(activity, IconType.OVERFLOW_MORE, theme.text),
                    FrameLayout.LayoutParams(dp(activity, 22), dp(activity, 22), Gravity.CENTER),
                )
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    menu.show(this, listOf("恢复默认设置" to ::confirmResetDrafts))
                }
            }
            addView(navRightSlot, LayoutParams(sideWidth, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun createFooter(): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = HORIZONTAL
            isBaselineAligned = false
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.rowBackground)
            setPadding(dp(activity, 12), dp(activity, 5), dp(activity, 12), dp(activity, 5))
            addView(
                footerPill("保存并重启", primary = false) {
                    save(SettingsAction.Restart)
                },
                LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = dp(activity, 10)
                },
            )
            addView(
                footerPill("保存并应用", primary = true) {
                    save(SettingsAction.Apply)
                },
                LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.35f),
            )
        }
    }

    private fun footerPill(text: String, primary: Boolean, action: () -> Unit): TextView {
        return TextView(activity).apply {
            this.text = text
            minHeight = dp(activity, 42)
            setPadding(dp(activity, 4), dp(activity, 6), dp(activity, 4), dp(activity, 6))
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(if (primary) theme.buttonText else theme.text)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(activity, 12).toFloat()
                setColor(if (primary) theme.accent else theme.panelBackground)
                if (!primary) setStroke(dp(activity, 1).coerceAtLeast(1), theme.separator)
            }
            isClickable = true
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                action()
            }
        }
    }

    private fun pageTitle() = if (session.saving) "正在保存…" else currentPage.title

    private fun render(page: Page) {
        val previousPage = currentPage
        if (hasRenderedPage) {
            rememberCurrentScroll()
        }
        currentPage = page
        glassHeader?.let(::removeView)
        glassHeader = null
        navBackSlot.visibility = if (page == Page.Overview) View.INVISIBLE else View.VISIBLE
        navRightSlot.visibility = if (page == Page.Overview) View.VISIBLE else View.INVISIBLE
        content.removeAllViews()
        rows.resetGroups()
        actionRowIndex = 0
        when (page) {
            Page.Overview -> renderOverview()
            Page.Diagnostics -> renderDiagnostics()
            Page.ChapterBackup -> renderChapterBackupPage()
            Page.ReaderFont -> renderReaderFontPage()
            Page.ReaderBackground -> renderReaderBackgroundPage()
            Page.StartupOptimize -> renderStartupOptimizePage()
            Page.StartupTab -> renderStartupTabPage()
            Page.BottomTab -> renderBottomTabPage()
            Page.GlassBars -> renderGlassBarsPage()
        }
        titleText.text = pageTitle()
        scrollView.restorePosition(pageScrollY[page] ?: 0)
        animatePageTransition(previousPage, page)
        hasRenderedPage = true
    }

    private fun rememberCurrentScroll() {
        pageScrollY[currentPage] = scrollView.savedPosition
    }

    private fun animatePageTransition(previousPage: Page, nextPage: Page) {
        if (previousPage == nextPage || !isAttachedToWindow) {
            content.alpha = 1f
            content.translationX = 0f
            return
        }
        val enteringSecondary = previousPage == Page.Overview && nextPage != Page.Overview
        val offset = dp(activity, if (enteringSecondary) 24 else -18).toFloat()
        content.animate().cancel()
        content.alpha = 0f
        content.translationX = offset
        content.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(170L)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
    }

    private fun renderOverview() {
        addSectionTitle("外观与界面")
        addOverviewRow(
            title = "状态栏背景优化",
            subtitle = "透明状态栏并按页面取色",
            enabled = draft.statusBar.enabled,
            onToggle = {
                draft.statusBar = draft.statusBar.copy(enabled = !draft.statusBar.enabled)
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.STATUS_BAR,
        )
        addOverviewRow(
            title = "悬浮底栏",
            subtitle = if (draft.glassBars.active) "已启用 ${draft.glassBars.enabledCount}/3 处" else "主界面、详情和目录",
            enabled = draft.glassBars.active,
            onToggle = {
                draft.glassBars = draft.glassBars.toggleAll()
                render(Page.Overview)
            },
            onOpen = { render(Page.GlassBars) },
            icon = IconType.GLASS_BAR,
        )
        addOverviewRow(
            title = "底栏 Tab 自定义",
            subtitle = bottomTabSummary(),
            enabled = null,
            onToggle = null,
            onOpen = { render(Page.BottomTab) },
            icon = IconType.BOTTOM_TAB,
        )
        addOverviewRow(
            title = "书籍详情模糊顶栏",
            subtitle = "滚动时，顶栏与状态栏同步模糊",
            enabled = draft.libraryTools.bookDetailBlur,
            onToggle = {
                draft.libraryTools = draft.libraryTools.copy(bookDetailBlur = !draft.libraryTools.bookDetailBlur)
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.HEADER_BLUR,
        )

        addSectionTitle("书架与找书")
        addOverviewRow(
            title = "高级搜索",
            subtitle = "在站内搜索页按标签、字数和更新时间找书",
            enabled = draft.libraryTools.advancedSearch,
            onToggle = {
                draft.libraryTools = draft.libraryTools.copy(advancedSearch = !draft.libraryTools.advancedSearch)
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.ORDER,
        )
        addOverviewRow(
            title = "书架搜索",
            subtitle = "跨分组搜索已同步到本机的书架",
            enabled = draft.libraryTools.shelfSearch,
            onToggle = {
                draft.libraryTools = draft.libraryTools.copy(shelfSearch = !draft.libraryTools.shelfSearch)
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.SEARCH,
        )
        addOverviewRow(
            title = "标签内搜索",
            subtitle = "在当前标签内搜索作品",
            enabled = draft.libraryTools.tagSearch,
            onToggle = {
                draft.libraryTools = draft.libraryTools.copy(tagSearch = !draft.libraryTools.tagSearch)
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.COMPASS,
        )
        addOverviewRow(
            title = "详情页旧版标签入口",
            subtitle = "在目录下方显示作品标签",
            enabled = draft.libraryTools.classicBookDetailTags,
            onToggle = {
                draft.libraryTools = draft.libraryTools.copy(
                    classicBookDetailTags = !draft.libraryTools.classicBookDetailTags,
                )
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.TAG,
        )
        addOverviewRow(
            title = "隐藏续读卡片",
            subtitle = "移除书架页底部“继续阅读”浮层",
            enabled = draft.bookshelf.hideContinueReadingCard,
            onToggle = {
                draft.bookshelf = draft.bookshelf.copy(
                    hideContinueReadingCard = !draft.bookshelf.hideContinueReadingCard,
                )
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.EYE_OFF,
        )

        addSectionTitle("阅读体验")
        addOverviewRow(
            title = "第三方听书",
            subtitle = "管理系统语音和在线朗读源，在阅读页点听书开始",
            enabled = draft.libraryTools.listening,
            onToggle = {
                draft.libraryTools = draft.libraryTools.copy(listening = !draft.libraryTools.listening)
                render(Page.Overview)
            },
            onOpen = { ListeningFeature.manageVoices(activity) },
            icon = IconType.HEADPHONES,
        )
        addOverviewRow(
            title = "阅读背景",
            subtitle = readerBackgroundSummary(),
            enabled = draft.readerBackground.enabled,
            onToggle = {
                draft.readerBackground = draft.readerBackground.copy(
                    enabled = !draft.readerBackground.enabled,
                )
                render(Page.Overview)
            },
            onOpen = { render(Page.ReaderBackground) },
            icon = IconType.PALETTE,
        )
        addOverviewRow(
            title = "阅读页字体自定义",
            subtitle = readerFontManageSummary(),
            enabled = draft.readerFont.enabled,
            onToggle = {
                draft.readerFont = draft.readerFont.copy(enabled = !draft.readerFont.enabled)
                render(Page.Overview)
            },
            onOpen = { render(Page.ReaderFont) },
            icon = IconType.FONT,
        )
        addOverviewRow(
            title = "正文图片保存",
            subtitle = "查看正文插图时显示保存按钮",
            enabled = draft.libraryTools.saveReaderImage,
            onToggle = {
                draft.libraryTools = draft.libraryTools.copy(saveReaderImage = !draft.libraryTools.saveReaderImage)
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.IMAGE,
        )

        addSectionTitle("启动与自动化")
        addOverviewRow(
            title = "启动加速",
            subtitle = startupOptimizeSummary(),
            enabled = draft.startupOptimize.enabled,
            onToggle = {
                draft.startupOptimize = draft.startupOptimize.copy(enabled = !draft.startupOptimize.enabled)
                render(Page.Overview)
            },
            onOpen = { render(Page.StartupOptimize) },
            icon = IconType.POWER,
        )
        addOverviewRow(
            title = "启动默认 Tab",
            subtitle = startupTabSummary(),
            enabled = draft.startupTab.enabled,
            onToggle = {
                draft.startupTab = draft.startupTab.copy(enabled = !draft.startupTab.enabled)
                render(Page.Overview)
            },
            onOpen = { render(Page.StartupTab) },
            icon = IconType.STARTUP_TAB,
        )
        addOverviewRow(
            title = "自动签到",
            subtitle = "每日自动签到，点左侧图标立即触发",
            enabled = draft.autoSignIn.enabled,
            onToggle = {
                draft.autoSignIn = draft.autoSignIn.copy(enabled = !draft.autoSignIn.enabled)
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.AUTO_SIGN_IN,
            extraActionIcon = IconType.PLAY_PAUSE,
            onExtraAction = { onManualAutoSignIn() },
        )

        if (showChapterBackupFeature() || hiddenFeaturesUnlocked) {
            addSectionTitle("数据与实验")
            if (showChapterBackupFeature()) {
                addOverviewRow(
                    title = "个人章节导出",
                    subtitle = "导出免费和已购买章节（Root 解锁）",
                    enabled = draft.chapterBackup.enabled,
                    onToggle = {
                        draft.chapterBackup = draft.chapterBackup.copy(enabled = !draft.chapterBackup.enabled)
                        render(Page.Overview)
                    },
                    onOpen = { render(Page.ChapterBackup) },
                    icon = IconType.CHAPTER_EXPORT,
                )
            }
            if (hiddenFeaturesUnlocked) {
                addOverviewRow(
                    title = "免广告得奖励",
                    subtitle = "任务中心每周宝箱跳过广告等待，保存重启后生效",
                    enabled = draft.rewardAdSkip.enabled,
                    onToggle = {
                        draft.rewardAdSkip = draft.rewardAdSkip.copy(enabled = !draft.rewardAdSkip.enabled)
                        render(Page.Overview)
                    },
                    onOpen = null,
                    icon = IconType.AD,
                )
            }
        }

        addSectionTitle("调试与关于")
        rows.addActionRow(
            title = "功能安装诊断",
            subtitle = "刺猬猫阅读 $hostVersion · 查看安装结果",
            icon = IconType.DIAGNOSTICS,
            hasDisclosure = true,
        ) {
            render(Page.Diagnostics)
        }
        addOverviewRow(
            title = "启用详细文件日志",
            subtitle = "写入 cwmhook/logs/cwmhook.log",
            enabled = draft.debug.detailedFileLogEnabled,
            onToggle = {
                draft.debug = draft.debug.copy(detailedFileLogEnabled = !draft.debug.detailedFileLogEnabled)
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.LOG_FILE,
        )
        addActionRow(
            title = "清理文件日志",
            subtitle = "删除 cwmhook/logs 下的日志文件",
            icon = IconType.DELETE,
        ) {
            val cleared = ModuleFileLogger.clear(activity)
            toast(if (cleared) "文件日志已清理" else "文件日志清理失败，请稍后重试")
        }
        addActionRow(
            title = "版本",
            subtitle = versionSummary().replace("\n", " · "),
            icon = IconType.INFO,
        ) {
            handleVersionTap()
        }
        addActionRow(
            title = "作者",
            subtitle = "xiyunmn",
            icon = IconType.USER,
        ) {
            openExternalUrl(AUTHOR_URL)
        }
        addActionRow(
            title = "仓库",
            subtitle = REPOSITORY_URL,
            icon = IconType.FOLDER_OPEN,
        ) {
            openExternalUrl(REPOSITORY_URL)
        }
    }

    private fun renderDiagnostics() {
        addSectionTitle("功能安装结果")
        content.addView(
            TextView(activity).apply {
                text = HookDiagnostics.summary().ifBlank { "暂无安装记录" }
                textSize = 13f
                setTextColor(theme.text)
                setBackgroundColor(theme.rowBackground)
                setLineSpacing(0f, 1.2f)
                setTextIsSelectable(true)
                setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12))
            },
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    private fun renderChapterBackupPage() {
        addActionRow("选择导出路径", chapterBackupPathLabel()) {
            onChooseChapterBackupDirectory()
            scheduleChapterBackupPathRefresh()
        }
        addActionRow("清除导出路径", "恢复到宿主私有导出路径") {
            save(SettingsAction.ClearDirectory)
        }
        addActionRow("导出已缓存章节", "扫描书架中当前账号可读的缓存") {
            if (!draft.chapterBackup.enabled) {
                toast("请先启用个人章节导出")
                return@addActionRow
            }
            save(SettingsAction.ExportChapters)
        }
    }

    private fun renderReaderFontPage() {
        addActionRow(
            title = "导入字体文件",
            subtitle = "支持 TTF、OTF、TTC，可多选",
            icon = IconType.FONT_IMPORT,
        ) {
            if (!draft.readerFont.enabled) {
                toast("请先启用阅读页字体自定义")
                return@addActionRow
            }
            save(SettingsAction.ImportFonts)
        }
        val paths = readerFontPaths().toMutableList()
        if (paths.isEmpty()) {
            addInfoRow("暂无本地字体", "导入后可在这里选择、排序和删除字体")
            return
        }
        addSectionTitle("本地字体（" + paths.size + "） · 长按左侧拖动排序")
        val container = LinearLayout(activity).apply {
            orientation = VERTICAL
        }
        val fontRows = ModuleSettingsReaderFontRows(
            activity = activity,
            theme = theme,
            paths = paths,
            currentPath = currentReaderFontPath(),
            onSelect = { path -> selectReaderFont(path) },
            onOrderChanged = { ordered -> save(SettingsAction.ReorderFonts(ordered)) },
            onDelete = { path -> save(SettingsAction.DeleteFont(path)) },
            onRenderRequested = { if (!session.saving) render(Page.ReaderFont) },
        )
        paths.forEach { path ->
            container.addView(fontRows.createRow(path, container), fontRows.rowParams())
        }
        rows.addCardContent(container)
    }

    private fun renderReaderBackgroundPage() {
        val config = draft.readerBackground
        addOverviewRow(
            title = "自定义背景",
            subtitle = "",
            enabled = config.enabled,
            onToggle = {
                draft.readerBackground = config.copy(enabled = !config.enabled)
                render(Page.ReaderBackground)
            },
            onOpen = null,
            icon = IconType.PALETTE,
        )
        ReaderBackgroundLibrary(activity, theme, menu, session, ::showBackgroundEditor) {
            render(Page.ReaderBackground)
        }.populate(content, rows)
    }

    internal fun showBackgroundEditor(state: BackgroundEditorState) {
        if (editor != null || closing || session.saving) return
        session.backgroundEdit = state
        session.backgroundNightSlot = state.night
        val edit = state.edit
        for (index in 0 until childCount) getChildAt(index).visibility = GONE
        val page = ReaderBackgroundEditor(activity, theme, edit, state.night) { result ->
            val current = draft.readerBackground
            if (result != null) {
                draft.readerBackground = current.withPreset(result, state.night, state.otherForNew)
                if (state.otherForNew != null) scrollView.scrollTo(0, 0)
            } else if (current.customItems.none { it.imagePath == edit.original.imagePath }) {
                ReaderBackgroundImporter.discardDraftImage(activity, edit.original.imagePath)
            }
            session.backgroundEdit = null
            removeView(editor)
            editor = null
            for (index in 0 until childCount) getChildAt(index).visibility = VISIBLE
            overlay.requestFocus()
            render(Page.ReaderBackground)
        }
        editor = page
        addView(page, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun discardTemporaryBackgrounds() {
        draft.readerBackground.customItems.forEach { ReaderBackgroundImporter.discardDraftImage(activity, it.imagePath) }
    }

    private fun renderStartupTabPage() {
        addSectionTitle("启动目标")
        val tabIconFactory = ModuleSettingsTabIconFactory(activity, theme)
        BottomTabConfigStore.TABS.forEach { tab ->
            val selected = draft.startupTab.tabKey == tab.key
            addChoiceRow(
                tab.label,
                selected,
                tabIconFactory.create(
                    spec = tab,
                    color = if (selected) theme.accent else theme.subText,
                    alpha = if (selected) 1f else 0.72f,
                ),
            ) {
                draft.startupTab = draft.startupTab.copy(
                    tabKey = tab.key,
                )
                render(Page.StartupTab)
            }
        }
    }

    private fun renderStartupOptimizePage() {
        addSectionTitle("启动链路")
        addOverviewRow(
            title = "跳过本站开屏",
            subtitle = "启动时不进入缓存广告或活动页",
            enabled = draft.startupOptimize.skipSelfSplash,
            onToggle = {
                draft.startupOptimize = draft.startupOptimize.copy(
                    skipSelfSplash = !draft.startupOptimize.skipSelfSplash,
                )
                render(Page.StartupOptimize)
            },
            onOpen = null,
            icon = IconType.AD,
        )
        addOverviewRow(
            title = "跳过第三方开屏",
            subtitle = "跳过 Tobid/WindMill 启动广告等待",
            enabled = draft.startupOptimize.skipThirdPartySplash,
            onToggle = {
                draft.startupOptimize = draft.startupOptimize.copy(
                    skipThirdPartySplash = !draft.startupOptimize.skipThirdPartySplash,
                )
                render(Page.StartupOptimize)
            },
            onOpen = null,
            icon = IconType.PLAY,
        )
        addOverviewRow(
            title = "禁用启动页预取",
            subtitle = "停止拉取和下载下次开屏素材",
            enabled = draft.startupOptimize.disableStartPagePrefetch,
            onToggle = {
                draft.startupOptimize = draft.startupOptimize.copy(
                    disableStartPagePrefetch = !draft.startupOptimize.disableStartPagePrefetch,
                )
                render(Page.StartupOptimize)
            },
            onOpen = null,
            icon = IconType.DOWNLOAD,
        )
        addOverviewRow(
            title = "兜底跳过开屏页",
            subtitle = "旧开屏页出现时立即走宿主跳转",
            enabled = draft.startupOptimize.skipAdvertisementActivity,
            onToggle = {
                draft.startupOptimize = draft.startupOptimize.copy(
                    skipAdvertisementActivity = !draft.startupOptimize.skipAdvertisementActivity,
                )
                render(Page.StartupOptimize)
            },
            onOpen = null,
            icon = IconType.CHECK,
        )
        addSectionTitle("网络与任务")
        addOverviewRow(
            title = "关闭网络详细日志",
            subtitle = "减少 native 网络请求中的日志开销",
            enabled = draft.startupOptimize.disableNativeNetworkLog,
            onToggle = {
                draft.startupOptimize = draft.startupOptimize.copy(
                    disableNativeNetworkLog = !draft.startupOptimize.disableNativeNetworkLog,
                )
                render(Page.StartupOptimize)
            },
            onOpen = null,
            icon = IconType.NETWORK,
        )
        addOverviewRow(
            title = "延后非首屏任务",
            subtitle = "版本检查、开关拉取、签到状态等在首屏稳定后执行",
            enabled = draft.startupOptimize.delayAuxiliaryStartupTasks,
            onToggle = {
                draft.startupOptimize = draft.startupOptimize.copy(
                    delayAuxiliaryStartupTasks = !draft.startupOptimize.delayAuxiliaryStartupTasks,
                )
                render(Page.StartupOptimize)
            },
            onOpen = null,
            icon = IconType.TIMER,
        )
    }

    private fun renderGlassBarsPage() {
        // 大屏上让材质滑条与预览同时可见。矮窗口保留整页滚动，避免挤掉操作区。
        val header = if (resources.configuration.screenHeightDp >= 560) {
            val container = LinearLayout(activity).apply { orientation = VERTICAL }
            glassHeader = container
            addView(container, indexOfChild(scrollView), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            ModuleSettingsRows(activity, theme, container)
        } else rows
        ModuleSettingsGlassBarRows(activity, theme, rows, session) { render(Page.GlassBars) }.render(header)
    }

    private fun renderBottomTabPage() {
        addInfoRow("拖拽排序", "长按左侧拖拽柄后上下移动，点击右侧状态可显示或隐藏。")
        val container = LinearLayout(activity).apply {
            orientation = VERTICAL
        }
        val tabRows = ModuleSettingsBottomTabRows(
            activity = activity,
            theme = theme,
            state = bottomTabState,
            onStateChanged = {
                draft.bottomTab = bottomTabState.toConfig()
            },
            onRenderRequested = {
                render(Page.BottomTab)
            },
            toast = ::toast,
        )
        bottomTabState.order.forEach { key ->
            val spec = BottomTabConfigStore.tabByKey(key) ?: return@forEach
            container.addView(tabRows.createRow(spec, container), tabRows.rowParams())
        }
        content.addView(container, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addActionRow("恢复默认底栏", "恢复为宿主原始顺序和全部显示") {
            bottomTabState.reset()
            draft.bottomTab = bottomTabState.toConfig()
            toast("已恢复默认，保存后生效")
            render(Page.BottomTab)
        }
    }

    private fun addOverviewRow(
        title: String,
        subtitle: String,
        enabled: Boolean?,
        onToggle: (() -> Unit)?,
        onOpen: (() -> Unit)?,
        icon: IconType? = null,
        extraActionIcon: IconType? = null,
        onExtraAction: (() -> Unit)? = null,
        subtitleMaxLines: Int = 2,
    ) {
        rows.addOverviewRow(
            title,
            subtitle,
            enabled,
            onToggle,
            onOpen,
            icon,
            extraActionIcon,
            onExtraAction,
            subtitleMaxLines,
        )
    }

    private fun addActionRow(title: String, subtitle: String, icon: IconType? = null, onClick: () -> Unit) {
        rows.addActionRow(title, subtitle, icon ?: defaultActionIcon(actionRowIndex), onClick = onClick)
        actionRowIndex += 1
    }

    private fun defaultActionIcon(index: Int): IconType? {
        return when (currentPage) {
            Page.ChapterBackup -> when (index) {
                0 -> IconType.FOLDER_OPEN
                1 -> IconType.DELETE
                else -> IconType.CHAPTER_EXPORT
            }
            Page.BottomTab -> IconType.RESET
            else -> null
        }
    }

    private fun addChoiceRow(title: String, selected: Boolean, leadingIcon: View? = null, onClick: () -> Unit) {
        rows.addChoiceRow(title, selected, leadingIcon, onClick)
    }

    private fun addInfoRow(title: String, subtitle: String) {
        rows.addInfoRow(title, subtitle)
    }

    private fun addSectionTitle(title: String) {
        rows.addSectionTitle(title)
    }

    private fun separator(): View {
        return View(activity).apply {
            setBackgroundColor(theme.separator)
        }
    }

    private fun save(action: SettingsAction) {
        if (session.saving || closing) return
        syncChapterBackupPathFromStore()
        val state = session
        state.saving = true
        titleText.text = "正在保存…"
        onSave(action, state.saved, draft.copy()) { result -> state.complete(action, result) }
    }

    internal fun deliverSaveResult() {
        if (session.page !== this || activity.isFinishing || activity.isDestroyed) return
        val (action, result) = session.pending ?: return
        session.pending = null
        val original = session.saved
        session.saved = result.saved
        if (original.readerBackground != result.saved.readerBackground) {
            draft.readerBackground = result.saved.readerBackground
            if (currentPage == Page.ReaderBackground && result.failures.isNotEmpty()) render(currentPage)
        }
        session.saving = false
        titleText.text = pageTitle()
        onApply(original, result.saved)
        if (result.failures.isNotEmpty()) {
            val failed = result.failures.joinToString("、")
            val message = if (action == SettingsAction.Apply || action == SettingsAction.Restart) {
                "保存失败（$failed），已保留草稿，请重试"
            } else {
                "保存失败（$failed），请重试"
            }
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
            return
        }
        when (action) {
            SettingsAction.Apply -> {
                closing = true
                toast("已保存，启动相关设置下次启动生效")
                onClose("save")
            }
            SettingsAction.Restart -> {
                closing = true
                onClose("save-restart")
                ModuleViewTaskRegistry.post(activity.window.decorView, 250L) { onRestartHost() }
            }
            SettingsAction.ImportFonts -> onImportReaderFonts()
            SettingsAction.ExportChapters -> onExportCachedChapters()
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

    private fun confirmResetDrafts() {
        ModuleSettingsConfirmDialog(activity, theme).show(
            title = "恢复默认设置",
            message = "保存后将重置模块设置，并删除自定义背景及其私有副本。相册原图会保留。",
            confirmText = "恢复默认",
        ) {
            resetDrafts()
        }
    }

    private fun resetDrafts() {
        discardTemporaryBackgrounds()
        session.draft = ModuleSettingsDraft()
        bottomTabState = BottomTabPanelState.from(draft.bottomTab)
        toast("已恢复默认草稿，保存后生效")
        render(currentPage)
    }

    private fun readerBackgroundSummary(): String {
        val bg = draft.readerBackground
        if (!bg.enabled) return "日间和夜间可分别设置"
        if (bg.nightPolicy == ReaderBgNightPolicy.AUTO_PAUSE) return "夜间使用刺猬猫默认背景"
        if (bg.dayPreset().id == bg.nightPreset().id) return "日间和夜间使用同一背景"
        return "日间和夜间分别设置"
    }

    private fun bottomTabSummary(): String {
        if (!draft.bottomTab.enabled) {
            return "跟随宿主默认"
        }
        val visibleCount = draft.bottomTab.order.count { it !in draft.bottomTab.hidden }
        return "已自定义：显示 $visibleCount/${BottomTabConfigStore.TABS.size} 个"
    }

    private fun startupTabSummary(): String {
        if (!draft.startupTab.enabled) {
            return "跟随宿主默认"
        }
        val label = BottomTabConfigStore.tabByKey(draft.startupTab.tabKey)?.label ?: "书城"
        return "启动时进入：$label"
    }

    private fun startupOptimizeSummary(): String {
        if (!draft.startupOptimize.enabled) {
            return "未启用"
        }
        val enabledItems = listOf(
            draft.startupOptimize.skipSelfSplash,
            draft.startupOptimize.skipThirdPartySplash,
            draft.startupOptimize.disableStartPagePrefetch,
            draft.startupOptimize.skipAdvertisementActivity,
            draft.startupOptimize.disableNativeNetworkLog,
            draft.startupOptimize.delayAuxiliaryStartupTasks,
        ).count { it }
        return "已启用 $enabledItems/6 项"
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

    private fun readerFontManageSummary(): String {
        val count = readerFontPaths().size
        return if (count == 0) "暂无本地字体" else "已添加 $count 个字体"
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

    private fun versionSummary(): String {
        return "刺猬猫阅读 $hostVersion\nCWMHook ${BuildConfig.VERSION_NAME}"
    }

    private fun showChapterBackupFeature(): Boolean {
        return hiddenFeaturesUnlocked && chapterBackupUnlockAllowed
    }

    private fun handleVersionTap() {
        if (hiddenFeaturesUnlocked) {
            toast(versionSummary().replace('\n', ' '))
            return
        }
        versionTapCount += 1
        if (versionTapCount < HIDDEN_FEATURE_UNLOCK_TAPS) {
            return
        }
        versionTapCount = 0
        if (!onUnlockHiddenFeatures()) {
            toast("隐藏功能解锁失败，请稍后重试")
            return
        }
        hiddenFeaturesUnlocked = true
        toast("隐藏功能已解锁")
        render(Page.Overview)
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
    )

    enum class Page(val title: String) {
        Overview("模块设置"),
        Diagnostics("功能安装诊断"),
        ChapterBackup("个人章节导出"),
        ReaderFont("阅读页字体自定义"),
        ReaderBackground("阅读背景"),
        StartupOptimize("启动加速"),
        StartupTab("启动默认 Tab"),
        BottomTab("底栏 Tab 自定义"),
        GlassBars("悬浮底栏"),
    }

    private companion object {
        const val CHAPTER_EXPORT_LOG_TAG = "CWMHook.ChapterExport"
        private const val HIDDEN_FEATURE_UNLOCK_TAPS = 5
        private const val UNKNOWN_VERSION = "未知"
        private const val AUTHOR_URL = "https://github.com/xiyunmn"
        private const val REPOSITORY_URL = "https://github.com/xiyunmn/CWMHook"
    }
}
