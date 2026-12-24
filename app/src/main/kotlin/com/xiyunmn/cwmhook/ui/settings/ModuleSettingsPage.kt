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
import com.xiyunmn.cwmhook.config.readerfont.ReaderFontConfigStore
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.feature.chapterbackup.ChapterBackupDestination
import com.xiyunmn.cwmhook.host.CiweiMaoPaths
import com.xiyunmn.cwmhook.ui.bottomtab.BottomTabPanelState
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.common.dp
import com.xiyunmn.cwmhook.ui.icons.IconType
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
    private var currentPage = restoreState?.pageName?.toPage() ?: Page.Overview
    private val pageScrollY = restoreState?.scrollPositions
        ?.mapKeys { it.key.toPage() }
        ?.toMutableMap()
        ?: mutableMapOf()
    private var actionRowIndex = 0
    private var versionTapCount = 0
    private val hostVersion by lazy { hostVersionName() }
    private var hasRenderedPage = false

    private lateinit var titleText: TextView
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
        addView(separator(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        scrollView = ScrollView(activity).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setBackgroundColor(theme.panelBackground)
        }
        content = LinearLayout(activity).apply {
            orientation = VERTICAL
            setPadding(0, dp(activity, 8), 0, dp(activity, 12))
        }
        rows = ModuleSettingsRows(activity, theme, content)
        scrollView.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scrollView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(separator(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        addView(createFooter(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 54)))
    }

    private fun createTitleBar(): LinearLayout {
        val sideWidth = dp(activity, 88)
        return LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.rowBackground)
            addView(
                TextView(activity).apply {
                    text = "保存并重启"
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTextColor(theme.accent)
                    isClickable = true
                    setOnClickListener { save(SettingsAction.Restart) }
                },
                LayoutParams(sideWidth, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            titleText = TextView(activity).apply {
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(theme.text)
                includeFontPadding = false
            }
            addView(titleText, LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(
                View(activity),
                LayoutParams(sideWidth, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }
    }

    private fun createFooter(): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(theme.rowBackground)
            addView(
                footerButton("清空模块配置", theme.text) {
                    confirmResetDrafts()
                },
                LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f),
            )
            addView(separator(), LayoutParams(1, dp(activity, 28)))
            addView(
                footerButton("保存并应用", theme.accent) {
                    save(SettingsAction.Apply)
                },
                LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f),
            )
        }
    }

    private fun footerButton(text: String, color: Int, action: () -> Unit): TextView {
        return TextView(activity).apply {
            this.text = text
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(color)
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
        content.removeAllViews()
        actionRowIndex = 0
        when (page) {
            Page.Overview -> renderOverview()
            Page.Diagnostics -> renderDiagnostics()
            Page.ChapterBackup -> renderChapterBackupPage()
            Page.ReaderFont -> renderReaderFontPage()
            Page.ReaderFontManager -> renderReaderFontManagerPage()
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
        addSectionTitle("外观")
        addOverviewRow(
            title = "状态栏背景优化",
            subtitle = "透明状态栏并按页面取色",
            enabled = draft.statusBar.enabled,
            onToggle = {
                draft.statusBar = draft.statusBar.copy(
                    enabled = !draft.statusBar.enabled,
                )
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.STATUS_BAR,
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
        addOverviewRow(
            title = "液态玻璃悬浮底栏",
            subtitle = "主界面、书籍详情、目录 · 已启用 ${draft.glassBars.enabledCount}/3 处",
            enabled = null,
            onToggle = null,
            onOpen = { render(Page.GlassBars) },
            icon = IconType.UI,
        )
        addOverviewRow(
            title = "书籍详情模糊顶栏",
            subtitle = "等比模糊封面头图，下滑时顶栏平滑磨砂渐变",
            enabled = draft.libraryTools.bookDetailBlur,
            onToggle = {
                draft.libraryTools = draft.libraryTools.copy(
                    bookDetailBlur = !draft.libraryTools.bookDetailBlur,
                )
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.STATUS_BAR,
        )

        addSectionTitle("阅读")
        addOverviewRow(
            title = "书架搜索",
            subtitle = "跨分组搜索已同步到本机的书架",
            enabled = draft.libraryTools.shelfSearch,
            onToggle = {
                draft.libraryTools = draft.libraryTools.copy(shelfSearch = !draft.libraryTools.shelfSearch)
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.BOOK,
        )
        addOverviewRow(
            title = "标签内搜索",
            subtitle = "在标签页按关键词查找作品",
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
            subtitle = "保留新版标签入口，补充直达旧版搜索标签页的入口",
            enabled = draft.libraryTools.classicBookDetailTags,
            onToggle = {
                draft.libraryTools = draft.libraryTools.copy(
                    classicBookDetailTags = !draft.libraryTools.classicBookDetailTags,
                )
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.TAB,
        )
        addOverviewRow(
            title = "正文图片保存",
            subtitle = "查看正文图片时显示保存按钮",
            enabled = draft.libraryTools.saveReaderImage,
            onToggle = {
                draft.libraryTools = draft.libraryTools.copy(saveReaderImage = !draft.libraryTools.saveReaderImage)
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.DOWNLOAD,
        )
        if (showChapterBackupFeature()) {
            addOverviewRow(
                title = "个人章节导出",
                subtitle = "导出免费和已购买章节",
                enabled = draft.chapterBackup.enabled,
                onToggle = {
                    draft.chapterBackup = draft.chapterBackup.copy(
                        enabled = !draft.chapterBackup.enabled,
                    )
                    render(Page.Overview)
                },
                onOpen = { render(Page.ChapterBackup) },
                icon = IconType.CHAPTER_EXPORT,
            )
        }
        addOverviewRow(
            title = "阅读页字体自定义",
            subtitle = "导入并管理本机字体",
            enabled = draft.readerFont.enabled,
            onToggle = {
                draft.readerFont = draft.readerFont.copy(
                    enabled = !draft.readerFont.enabled,
                )
                render(Page.Overview)
            },
            onOpen = { render(Page.ReaderFont) },
            icon = IconType.FONT,
        )

        addSectionTitle("自动化")
        addOverviewRow(
            title = "启动加速",
            subtitle = startupOptimizeSummary(),
            enabled = draft.startupOptimize.enabled,
            onToggle = {
                draft.startupOptimize = draft.startupOptimize.copy(
                    enabled = !draft.startupOptimize.enabled,
                )
                render(Page.Overview)
            },
            onOpen = { render(Page.StartupOptimize) },
            icon = IconType.POWER,
        )
        addOverviewRow(
            title = "自动签到",
            subtitle = "每日自动签到，可手动触发",
            enabled = draft.autoSignIn.enabled,
            onToggle = {
                draft.autoSignIn = draft.autoSignIn.copy(
                    enabled = !draft.autoSignIn.enabled,
                )
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.AUTO_SIGN_IN,
            extraActionIcon = IconType.PLAY_PAUSE,
            onExtraAction = { onManualAutoSignIn() },
        )
        addOverviewRow(
            title = "启动默认 Tab",
            subtitle = startupTabSummary(),
            enabled = draft.startupTab.enabled,
            onToggle = {
                draft.startupTab = draft.startupTab.copy(
                    enabled = !draft.startupTab.enabled,
                )
                render(Page.Overview)
            },
            onOpen = { render(Page.StartupTab) },
            icon = IconType.STARTUP_TAB,
        )

        if (hiddenFeaturesUnlocked) {
            addSectionTitle("实验")
            addOverviewRow(
                title = "免广告得奖励",
                subtitle = "任务中心每周宝箱跳过广告等待，保存重启后生效",
                enabled = draft.rewardAdSkip.enabled,
                onToggle = {
                    draft.rewardAdSkip = draft.rewardAdSkip.copy(
                        enabled = !draft.rewardAdSkip.enabled,
                    )
                    render(Page.Overview)
                },
                onOpen = null,
                icon = IconType.AD,
            )
        }

        addSectionTitle("调试")
        addActionRow("功能安装诊断", "刺猬猫阅读 $hostVersion · 查看安装结果", IconType.HELP) {
            render(Page.Diagnostics)
        }
        addOverviewRow(
            title = "启用详细文件日志",
            subtitle = "日志目录：${CiweiMaoPaths.MODULE_LOG_DIR}/",
            enabled = draft.debug.detailedFileLogEnabled,
            onToggle = {
                draft.debug = draft.debug.copy(
                    detailedFileLogEnabled = !draft.debug.detailedFileLogEnabled,
                )
                render(Page.Overview)
            },
            onOpen = null,
            icon = IconType.HELP,
            heightDp = 88,
            subtitleMaxLines = 3,
        )
        addActionRow(
            title = "清理文件日志",
            subtitle = "删除 cwmhook/logs 下的日志文件",
            icon = IconType.DELETE,
        ) {
            val cleared = ModuleFileLogger.clear(activity)
            toast(if (cleared) "文件日志已清理" else "文件日志清理失败，请稍后重试")
        }

        addSectionTitle("关于")
        addActionRow(
            title = "版本",
            subtitle = versionSummary(),
            icon = IconType.HELP,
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
        rows.addActionRow(title, subtitle, icon ?: defaultActionIcon(actionRowIndex), onClick)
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
