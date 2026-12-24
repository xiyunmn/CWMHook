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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.xiyunmn.cwmhook.BuildConfig
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfigStore
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgNightPolicy
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.config.readerfont.ReaderFontConfigStore
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.feature.chapterbackup.ChapterBackupDestination
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundRenderer
import com.xiyunmn.cwmhook.host.CiweiMaoPaths
import com.xiyunmn.cwmhook.ui.bottomtab.BottomTabPanelState
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.common.blendColor
import com.xiyunmn.cwmhook.ui.common.dp
import com.xiyunmn.cwmhook.ui.icons.IconType
import com.xiyunmn.cwmhook.ui.icons.InlineIconView
import com.xiyunmn.cwmhook.ui.readerbg.ReaderBackgroundEditorDialog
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
    private val onImportReaderBackground: (Boolean, (ReaderBgPreset) -> Unit) -> Unit,
    private val onDeleteReaderBackground: (String) -> Boolean,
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
    private var currentPage = restoreState?.pageName?.toPage() ?: Page.Overview
    private val pageScrollY = restoreState?.scrollPositions
        ?.mapKeys { it.key.toPage() }
        ?.toMutableMap()
        ?: mutableMapOf()
    private var actionRowIndex = 0
    private var versionTapCount = 0
    private var editingBgNightSlot = false
    private val hostVersion by lazy { hostVersionName() }
    private var hasRenderedPage = false

    private lateinit var titleText: TextView
    private lateinit var navBackSlot: FrameLayout
    private lateinit var navRightSlot: FrameLayout
    private lateinit var scrollView: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var rows: ModuleSettingsRows

    init {
        orientation = VERTICAL
        isClickable = true
        setBackgroundColor(theme.panelBackground)
        buildShell()
        render(currentPage)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        session.page = this
        if (session.pending != null) {
            ModuleViewTaskRegistry.post(this) { deliverSaveResult() }
        }
    }

    override fun onDetachedFromWindow() {
        if (session.page === this) session.page = null
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        session.saving || closing || super.dispatchTouchEvent(event)

    override fun handleBack(): Boolean {
        if (session.saving || closing) return true
        if (currentPage == Page.ReaderFontManager) {
            render(Page.ReaderFont)
            return true
        }
        if (currentPage != Page.Overview) {
            render(Page.Overview)
            return true
        }
        onClose("back")
        return true
    }

    override fun captureRestoreState(): Any {
        syncChapterBackupPathFromStore()
        return RestoreState(
            session = session,
            pageName = currentPage.name,
            scrollPositions = captureScrollPositions(),
        )
    }

    private fun buildShell() {
        addView(createTitleBar(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 54)))
        scrollView = ScrollView(activity).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setBackgroundColor(theme.panelBackground)
        }
        content = LinearLayout(activity).apply {
            orientation = VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 16))
        }
        rows = ModuleSettingsRows(activity, theme, content)
        scrollView.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scrollView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(separator(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        addView(createFooter(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 60)))
    }

    private fun createTitleBar(): LinearLayout {
        val sideWidth = dp(activity, 52)
        return LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.panelBackground)
            setPadding(dp(activity, 6), 0, dp(activity, 6), 0)
            navBackSlot = FrameLayout(activity).apply {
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
                isClickable = true
                addView(
                    InlineIconView(activity, IconType.OVERFLOW_MORE, theme.subText),
                    FrameLayout.LayoutParams(dp(activity, 22), dp(activity, 22), Gravity.CENTER),
                )
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    showOverviewMenu(this)
                }
            }
            addView(navRightSlot, LayoutParams(sideWidth, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun showOverviewMenu(anchor: View) {
        val menu = android.widget.PopupMenu(activity, anchor)
        menu.menu.add(0, 1, 0, "清空模块配置")
        menu.setOnMenuItemClickListener { item ->
            if (item.itemId == 1) {
                confirmResetDrafts()
                true
            } else {
                false
            }
        }
        menu.show()
    }

    private fun createFooter(): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.rowBackground)
            setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 8))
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

    private fun render(page: Page) {
        val previousPage = currentPage
        if (hasRenderedPage) {
            rememberCurrentScroll()
        }
        currentPage = page
        titleText.text = if (session.saving) "正在保存…" else page.title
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
            Page.ReaderFontManager -> renderReaderFontManagerPage()
            Page.ReaderBackground -> renderReaderBackgroundPage()
            Page.StartupOptimize -> renderStartupOptimizePage()
            Page.StartupTab -> renderStartupTabPage()
            Page.BottomTab -> renderBottomTabPage()
            Page.GlassBars -> renderGlassBarsPage()
        }
        restoreScroll(page, previousPage)
        animatePageTransition(previousPage, page)
        hasRenderedPage = true
    }

    private fun rememberCurrentScroll() {
        if (::scrollView.isInitialized) {
            pageScrollY[currentPage] = scrollView.scrollY
        }
    }

    private fun restoreScroll(page: Page, previousPage: Page) {
        val targetScrollY = pageScrollY[page] ?: 0
        scrollView.scrollTo(0, 0)
        ModuleViewTaskRegistry.post(scrollView) {
            if (currentPage != page) return@post
            val maxScrollY = (content.height - scrollView.height).coerceAtLeast(0)
            scrollView.scrollTo(0, targetScrollY.coerceIn(0, maxScrollY))
        }
        if (page == previousPage) {
            scrollView.scrollTo(0, targetScrollY)
        }
    }

    private fun captureScrollPositions(): Map<String, Int> {
        rememberCurrentScroll()
        return pageScrollY.mapKeys { it.key.name }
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
            title = "液态玻璃悬浮底栏",
            subtitle = "主界面、书籍详情、目录 · 已启用 ${draft.glassBars.enabledCount}/3 处",
            enabled = null,
            onToggle = null,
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
            subtitle = "等比模糊封面头图，下滑时状态栏与顶栏一体磨砂渐变",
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
            subtitle = "在标签页原位按关键词查找作品",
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
            subtitle = "目录下方按旧版样式恢复作品标签，并保留新版入口",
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
            title = "阅读背景自定义",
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
            subtitle = "选择 .ttf / .otf / .ttc 文件并复制到宿主私有目录",
            icon = IconType.FONT_IMPORT,
        ) {
            if (!draft.readerFont.enabled) {
                toast("请先启用阅读页字体自定义")
                return@addActionRow
            }
            save(SettingsAction.ImportFonts)
        }
        addActionRow(
            title = "管理本地字体",
            subtitle = readerFontManageSummary(),
            icon = IconType.FONT_MANAGE,
        ) {
            render(Page.ReaderFontManager)
        }
    }

    private fun renderReaderFontManagerPage() {
        addInfoRow("拖拽排序", "长按左侧拖拽柄后上下移动，点击右侧按钮删除。")
        val paths = readerFontPaths().toMutableList()
        if (paths.isEmpty()) {
            addInfoRow("暂无本地字体", "请先返回上一页导入字体文件。")
            return
        }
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
            onRenderRequested = { if (!session.saving) render(Page.ReaderFontManager) },
        )
        paths.forEach { path ->
            container.addView(fontRows.createRow(path, container), fontRows.rowParams())
        }
        content.addView(container, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun renderReaderBackgroundPage() {
        val bgConfig = draft.readerBackground
        addSectionTitle("总控与日夜策略")
        addOverviewRow(
            title = "启用自定义阅读背景",
            subtitle = "支持翻页 1–5 与连续滚动全部模式；阅读页内也可点「自定义」实时速选",
            enabled = bgConfig.enabled,
            onToggle = {
                draft.readerBackground = bgConfig.copy(enabled = !bgConfig.enabled)
                render(Page.ReaderBackground)
            },
            onOpen = null,
            icon = IconType.PALETTE,
        )

        // 夜间策略三段切换
        val policyBar = LinearLayout(activity).apply {
            orientation = VERTICAL
            setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 12))
            addView(TextView(activity).apply {
                text = "夜间模式策略"
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(theme.subText)
            }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(activity, 8)
            })
            val row = LinearLayout(activity).apply { orientation = HORIZONTAL }
            ReaderBgNightPolicy.entries.forEachIndexed { idx, policy ->
                val selected = bgConfig.nightPolicy == policy
                row.addView(TextView(activity).apply {
                    text = policy.label
                    gravity = Gravity.CENTER
                    textSize = 12f
                    typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (selected) theme.accent else theme.subText)
                    setPadding(dp(activity, 4), dp(activity, 8), dp(activity, 4), dp(activity, 8))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(activity, 9).toFloat()
                        setColor(if (selected) blendColor(theme.accent, theme.rowBackground, 0.14f) else theme.panelBackground)
                        setStroke(dp(activity, 1).coerceAtLeast(1), if (selected) theme.accent else theme.separator)
                    }
                    setOnClickListener {
                        draft.readerBackground = bgConfig.copy(nightPolicy = policy)
                        render(Page.ReaderBackground)
                    }
                }, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(activity, 6)
                })
            }
            addView(row, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        rows.addCardContent(policyBar)

        // 当前配置槽位切换（日间背景 | 夜间背景）+ 新建/导入双入口
        val slotAndCreate = LinearLayout(activity).apply {
            orientation = VERTICAL
            setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 12))
            val slotTabs = LinearLayout(activity).apply {
                orientation = HORIZONTAL
                fun slotBtn(label: String, night: Boolean) = TextView(activity).apply {
                    val on = editingBgNightSlot == night
                    text = label
                    gravity = Gravity.CENTER
                    textSize = 13.5f
                    typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (on) theme.buttonText else theme.text)
                    setPadding(0, dp(activity, 9), 0, dp(activity, 9))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(activity, 10).toFloat()
                        setColor(if (on) theme.accent else theme.panelBackground)
                        if (!on) setStroke(dp(activity, 1).coerceAtLeast(1), theme.separator)
                    }
                    setOnClickListener {
                        if (editingBgNightSlot != night) {
                            editingBgNightSlot = night
                            render(Page.ReaderBackground)
                        }
                    }
                }
                addView(slotBtn("配置日间：${bgConfig.dayPreset().name}", false), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(activity, 8)
                })
                addView(slotBtn("配置夜间：${bgConfig.nightPreset().name}", true), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(slotTabs, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(activity, 10)
            })

            val actions = LinearLayout(activity).apply {
                orientation = HORIZONTAL
                addView(TextView(activity).apply {
                    text = "+ 新建纯色背景"
                    gravity = Gravity.CENTER
                    textSize = 13.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(theme.accent)
                    setPadding(0, dp(activity, 10), 0, dp(activity, 10))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(activity, 10).toFloat()
                        setColor(blendColor(theme.accent, theme.rowBackground, 0.14f))
                        setStroke(dp(activity, 1).coerceAtLeast(1), blendColor(theme.accent, theme.rowBackground, 0.35f))
                    }
                    setOnClickListener {
                        ReaderBackgroundEditorDialog(activity, theme).show(
                            initial = null,
                            forNightSlot = editingBgNightSlot,
                        ) { created ->
                            val next = draft.readerBackground
                            draft.readerBackground = next.copy(
                                enabled = true,
                                dayActiveId = if (!editingBgNightSlot) created.id else next.dayActiveId,
                                nightActiveId = if (editingBgNightSlot) created.id else next.nightActiveId,
                                customItems = listOf(created) + next.customItems,
                            )
                            render(Page.ReaderBackground)
                        }
                    }
                }, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(activity, 8) })

                addView(TextView(activity).apply {
                    text = "+ 从相册导入图片"
                    gravity = Gravity.CENTER
                    textSize = 13.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(theme.text)
                    setPadding(0, dp(activity, 10), 0, dp(activity, 10))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(activity, 10).toFloat()
                        setColor(theme.panelBackground)
                        setStroke(dp(activity, 1).coerceAtLeast(1), theme.separator)
                    }
                    setOnClickListener {
                        save(SettingsAction.ImportBackgroundImage)
                    }
                }, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(actions, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        rows.addCardContent(slotAndCreate)

        val currentSlotLabel = if (editingBgNightSlot) "夜间" else "日间"
        fun addPresetRow(preset: ReaderBgPreset, indexInCustom: Int?, customCount: Int) {
            val isDay = preset.id == bgConfig.dayActiveId
            val isNight = preset.id == bgConfig.nightActiveId
            val selectedForCurrent = if (editingBgNightSlot) isNight else isDay

            val row = LinearLayout(activity).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 10), dp(activity, 12))
                setBackgroundColor(if (selectedForCurrent) blendColor(theme.accent, theme.rowBackground, 0.08f) else theme.rowBackground)
                isClickable = true
                setOnClickListener {
                    val cur = draft.readerBackground
                    draft.readerBackground = cur.copy(
                        enabled = true,
                        dayActiveId = if (!editingBgNightSlot) preset.id else cur.dayActiveId,
                        nightActiveId = if (editingBgNightSlot) preset.id else cur.nightActiveId,
                    )
                    toast("已将「${preset.name}」设为${currentSlotLabel}背景")
                    render(Page.ReaderBackground)
                }

                // 左侧微型阅读预览块
                val thumb = FrameLayout(activity).apply {
                    clipToOutline = true
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(activity, 10).toFloat()
                        setColor(preset.backgroundColor)
                        setStroke(dp(activity, if (selectedForCurrent) 2 else 1).coerceAtLeast(1), if (selectedForCurrent) theme.accent else theme.separator)
                    }
                    if (preset.type == ReaderBgType.IMAGE) {
                        ReaderBackgroundRenderer.decodeThumbnail(preset.imagePath, dp(activity, 76), preset.blurRadius)?.let { bmp ->
                            addView(android.widget.ImageView(activity).apply {
                                setImageDrawable(android.graphics.drawable.BitmapDrawable(activity.resources, bmp))
                                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                        }
                        addView(View(activity).apply {
                            setBackgroundColor(android.graphics.Color.argb(
                                preset.overlayAlpha,
                                android.graphics.Color.red(preset.overlayColor),
                                android.graphics.Color.green(preset.overlayColor),
                                android.graphics.Color.blue(preset.overlayColor),
                            ))
                        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    }
                    addView(TextView(activity).apply {
                        text = "Aa"
                        textSize = 14f
                        typeface = Typeface.SERIF
                        gravity = Gravity.CENTER
                        setTextColor(preset.textColor)
                    }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
                addView(thumb, LayoutParams(dp(activity, 46), dp(activity, 52)))

                val tags = buildList {
                    if (isDay) add("日间")
                    if (isNight) add("夜间")
                }
                val meta = LinearLayout(activity).apply {
                    orientation = VERTICAL
                    setPadding(dp(activity, 12), 0, dp(activity, 8), 0)
                    addView(TextView(activity).apply {
                        text = if (tags.isEmpty()) preset.name else "${preset.name}  [${tags.joinToString("/")}]"
                        textSize = 15f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(if (selectedForCurrent) theme.accent else theme.text)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    addView(TextView(activity).apply {
                        text = when {
                            preset.type == ReaderBgType.IMAGE -> {
                                val blurStr = if (preset.blurRadius > 0) " · 模糊 ${preset.blurRadius}" else ""
                                "图片 · ${preset.scaleMode.label} · 遮罩 ${(preset.overlayAlpha * 100 / 255f).toInt()}%$blurStr"
                            }
                            preset.builtIn -> String.format(java.util.Locale.US, "内置护眼预设 · #%06X", 0xFFFFFF and preset.backgroundColor)
                            else -> String.format(java.util.Locale.US, "纯色 · 底 #%06X · 字 #%06X", 0xFFFFFF and preset.backgroundColor, 0xFFFFFF and preset.textColor)
                        }
                        textSize = 12f
                        setTextColor(theme.subText)
                        setPadding(0, dp(activity, 4), 0, 0)
                    })
                }
                addView(meta, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                if (indexInCustom != null) {
                    // 排序（上移/下移）+ 编辑/重命名 + 删除（带二次确认）
                    if (customCount > 1) {
                        addView(TextView(activity).apply {
                            text = "↑"
                            textSize = 15f
                            typeface = Typeface.DEFAULT_BOLD
                            gravity = Gravity.CENTER
                            setTextColor(if (indexInCustom > 0) theme.subText else theme.disabledIcon)
                            setOnClickListener {
                                if (indexInCustom > 0) {
                                    val list = draft.readerBackground.customItems.toMutableList()
                                    val moved = list.removeAt(indexInCustom)
                                    list.add(indexInCustom - 1, moved)
                                    draft.readerBackground = draft.readerBackground.copy(customItems = list)
                                    render(Page.ReaderBackground)
                                }
                            }
                        }, LayoutParams(dp(activity, 28), dp(activity, 34)))
                        addView(TextView(activity).apply {
                            text = "↓"
                            textSize = 15f
                            typeface = Typeface.DEFAULT_BOLD
                            gravity = Gravity.CENTER
                            setTextColor(if (indexInCustom < customCount - 1) theme.subText else theme.disabledIcon)
                            setOnClickListener {
                                if (indexInCustom < customCount - 1) {
                                    val list = draft.readerBackground.customItems.toMutableList()
                                    val moved = list.removeAt(indexInCustom)
                                    list.add(indexInCustom + 1, moved)
                                    draft.readerBackground = draft.readerBackground.copy(customItems = list)
                                    render(Page.ReaderBackground)
                                }
                            }
                        }, LayoutParams(dp(activity, 28), dp(activity, 34)))
                    }
                    addView(TextView(activity).apply {
                        text = "编辑"
                        textSize = 13f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(theme.accent)
                        setPadding(dp(activity, 8), dp(activity, 6), dp(activity, 6), dp(activity, 6))
                        setOnClickListener {
                            ReaderBackgroundEditorDialog(activity, theme).show(preset, editingBgNightSlot) { edited ->
                                val nextList = draft.readerBackground.customItems.map { if (it.id == edited.id) edited else it }
                                draft.readerBackground = draft.readerBackground.copy(customItems = nextList)
                                render(Page.ReaderBackground)
                            }
                        }
                    })
                    addView(FrameLayout(activity).apply {
                        isClickable = true
                        addView(
                            InlineIconView(activity, IconType.DELETE, theme.subText),
                            FrameLayout.LayoutParams(dp(activity, 24), dp(activity, 24), Gravity.CENTER),
                        )
                        setOnClickListener {
                            ModuleSettingsConfirmDialog(activity, theme).show(
                                title = "删除背景方案",
                                message = "确定删除「${preset.name}」吗？${if (preset.type == ReaderBgType.IMAGE) "关联的私有图片副本也会一并清理。" else ""}",
                                confirmText = "删除",
                            ) {
                                if (onDeleteReaderBackground(preset.id)) {
                                    val reloaded = ReaderBackgroundConfigStore.readLocal(activity)
                                    draft.readerBackground = reloaded
                                    session.saved.readerBackground = reloaded
                                    toast("已删除 ${preset.name}")
                                    render(Page.ReaderBackground)
                                }
                            }
                        }
                    }, LayoutParams(dp(activity, 34), dp(activity, 36)))
                } else {
                    // 内置预设支持一键「复制」为自定义方案再二次微调
                    addView(TextView(activity).apply {
                        text = "复制"
                        textSize = 12.5f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(theme.subText)
                        setPadding(dp(activity, 8), dp(activity, 6), dp(activity, 8), dp(activity, 6))
                        setOnClickListener {
                            val clone = preset.copy(
                                id = "custom_color_${System.currentTimeMillis()}",
                                name = "${preset.name} 副本",
                                builtIn = false,
                            )
                            ReaderBackgroundEditorDialog(activity, theme).show(clone, editingBgNightSlot, "复制并自定义") { created ->
                                val cur = draft.readerBackground
                                draft.readerBackground = cur.copy(
                                    enabled = true,
                                    dayActiveId = if (!editingBgNightSlot) created.id else cur.dayActiveId,
                                    nightActiveId = if (editingBgNightSlot) created.id else cur.nightActiveId,
                                    customItems = listOf(created) + cur.customItems,
                                )
                                render(Page.ReaderBackground)
                            }
                        }
                    })
                }
            }
            rows.addCardContent(row)
        }

        if (bgConfig.customItems.isNotEmpty()) {
            addSectionTitle("我的自定义方案（点击设为${currentSlotLabel}背景）")
            bgConfig.customItems.forEachIndexed { idx, preset ->
                addPresetRow(preset, idx, bgConfig.customItems.size)
            }
        }

        addSectionTitle("内置日间护眼预设")
        com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig.BUILT_IN_DAY_PRESETS.forEach { preset ->
            addPresetRow(preset, null, 0)
        }

        addSectionTitle("内置夜间护眼预设")
        com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig.BUILT_IN_NIGHT_PRESETS.forEach { preset ->
            addPresetRow(preset, null, 0)
        }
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
        ModuleSettingsGlassBarRows(rows, draft.glassBars) { next ->
            draft.glassBars = next
            render(Page.GlassBars)
        }.render()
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
        heightDp: Int? = null,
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
            heightDp,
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
        session.saving = false
        titleText.text = currentPage.title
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
            SettingsAction.ImportFonts -> {
                onImportReaderFonts()
                scheduleReaderFontListRefresh()
            }
            SettingsAction.ImportBackgroundImage -> {
                onImportReaderBackground(editingBgNightSlot) { imported ->
                    val reloaded = ReaderBackgroundConfigStore.readLocal(activity)
                    draft.readerBackground = reloaded
                    session.saved.readerBackground = reloaded
                    if (currentPage == Page.ReaderBackground || currentPage == Page.Overview) {
                        render(currentPage)
                    }
                    // 导入照片后立即弹出命名与微调工坊，支持创建时直接命名与调遮罩/模糊
                    ReaderBackgroundEditorDialog(activity, theme).show(
                        initial = imported,
                        forNightSlot = editingBgNightSlot,
                        titleOverride = "命名并调整新背景",
                    ) { edited ->
                        val cur = ReaderBackgroundConfigStore.readLocal(activity)
                        val updatedList = cur.customItems.map { if (it.id == edited.id) edited else it }
                        val next = cur.copy(
                            customItems = updatedList,
                            version = if (cur.version == Int.MAX_VALUE) 1 else cur.version + 1,
                        )
                        if (ReaderBackgroundConfigStore.writeLocal(activity, next)) {
                            val oldSaved = session.saved.copy()
                            draft.readerBackground = next
                            session.saved.readerBackground = next
                            onApply(oldSaved, session.saved)
                            if (currentPage == Page.ReaderBackground || currentPage == Page.Overview) {
                                render(currentPage)
                            }
                        }
                    }
                }
            }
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
            title = "清空模块配置",
            message = "将当前设置草稿恢复为默认值，保存并应用后生效。",
            confirmText = "清空",
        ) {
            resetDrafts()
        }
    }

    private fun resetDrafts() {
        session.draft = ModuleSettingsDraft()
        bottomTabState = BottomTabPanelState.from(draft.bottomTab)
        toast("已恢复默认草稿，保存后生效")
        render(currentPage)
    }

    private fun readerBackgroundSummary(): String {
        val bg = draft.readerBackground
        if (!bg.enabled) return "支持日/夜双套纯色护眼配色与自定义图片背景"
        return when (bg.nightPolicy) {
            ReaderBgNightPolicy.SEPARATE_NIGHT -> "日：${bg.dayPreset().name} · 夜：${bg.nightPreset().name}"
            ReaderBgNightPolicy.AUTO_PAUSE -> "日：${bg.dayPreset().name} · 夜间跟随宿主"
            ReaderBgNightPolicy.ALWAYS -> "当前：${bg.dayPreset().name}（日夜共用）"
        }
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

    private fun scheduleReaderFontListRefresh() {
        listOf(800L, 1600L, 3200L, 6400L, 12000L).forEach { delay ->
            ModuleViewTaskRegistry.post(overlay, delay) {
                if (session.page !== this || session.saving) return@post
                if (currentPage == Page.ReaderFont || currentPage == Page.ReaderFontManager) {
                    render(currentPage)
                }
            }
        }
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
        render(Page.ReaderFontManager)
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
        val pageName: String,
        val scrollPositions: Map<String, Int> = emptyMap(),
    )

    private enum class Page(val title: String) {
        Overview("模块设置"),
        Diagnostics("功能安装诊断"),
        ChapterBackup("个人章节导出"),
        ReaderFont("阅读页字体自定义"),
        ReaderFontManager("管理本地字体"),
        ReaderBackground("阅读背景自定义"),
        StartupOptimize("启动加速"),
        StartupTab("启动默认 Tab"),
        BottomTab("底栏 Tab 自定义"),
        GlassBars("液态玻璃悬浮底栏"),
    }

    private companion object {
        const val CHAPTER_EXPORT_LOG_TAG = "CWMHook.ChapterExport"
        private const val HIDDEN_FEATURE_UNLOCK_TAPS = 5
        private const val UNKNOWN_VERSION = "未知"
        private const val AUTHOR_URL = "https://github.com/xiyunmn"
        private const val REPOSITORY_URL = "https://github.com/xiyunmn/CWMHook"

        private fun String.toPage(): Page {
            return runCatching { Page.valueOf(this) }.getOrDefault(Page.Overview)
        }
    }
}
