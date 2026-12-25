package com.xiyunmn.cwmhook.feature.advancedsearch

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.BaseInputConnection
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows

internal class AdvancedSearchWindow(
    private val activity: Activity,
    initial: AdvancedSearchQuery,
    private val onClose: (AdvancedSearchWindow) -> Unit,
) {
    private var closed = false
    private var started = false
    private var pausedRound: Boolean? = null
    private var applied = initial.copy(
        includeTags = initial.includeTags.distinctTags(), preferredTags = initial.preferredTags.distinctTags(),
        excludeTags = initial.excludeTags.distinctTags(),
    )
    private var appliedDays = ""
    private var draft = AdvancedSearchDraft(applied)
    private var state = AdvancedSearchState(query = applied)
    private val session = AdvancedSearchSession(activity, ::update)
    private val root = ModuleSystemBarFrame(activity).apply {
        isFocusableInTouchMode = true
        isClickable = true
    }
    private val dialog = object : Dialog(activity, android.R.style.Theme_Material_NoActionBar) {
        @Deprecated("Dialog back dispatch")
        override fun onBackPressed() = back()
    }
    private lateinit var page: Page

    private fun active() = !closed && !activity.isDestroyed && !activity.isFinishing && !XposedCompat.isRetiring()

    fun show() {
        ModuleSystemBarWindows.mark(dialog.window)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener { close() }
        dialog.setContentView(root)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        bind(HostSkinPalette.from(activity))
        dialog.show()
        root.requestFocus()
        if (applied == AdvancedSearchQuery()) {
            session.loadMetadata()
            page.showGroup(SearchGroup.TAGS)
        } else {
            started = true
            session.search(applied)
            session.loadMetadata()
        }
    }

    private fun bind(colors: HostSkinPalette) {
        page = Page(AdvancedSearchViews(activity, colors))
        root.addView(page.content, MATCH_PARENT, MATCH_PARENT)
        dialog.window?.let { root.configure(it, colors.rowBackground, colors.rowBackground) }
        page.results.update(state)
        page.refreshConditions()
    }

    fun refreshTheme() {
        if (!active() || !dialog.isShowing) return
        session.refreshAccount()
        val colors = HostSkinPalette.from(activity)
        if (page.ui.colors == colors) return
        val scroll = page.results.save()
        val group = page.panel?.group
        page.release()
        root.removeAllViews()
        bind(colors)
        page.results.restore(scroll)
        if (group != null) page.showGroup(group)
    }

    private fun update(snapshot: AdvancedSearchState) {
        if (!active()) return
        state = snapshot
        page.results.update(snapshot)
        page.panel?.update(snapshot)
    }

    // 切去详情页或后台时暂停发请求。恢复时从已提交的游标继续，手动停止的任务不会复活。
    fun pauseSearch() {
        if (closed) return
        page.cancelPendingSearch()
        if (state.loading) {
            pausedRound = state.continuous
            session.cancel()
        }
    }

    fun resumeSearch() {
        val continuous = pausedRound ?: return
        pausedRound = null
        if (active() && state.error == null && state.hasMore && state.query == applied) {
            session.loadMore(continuous, resume = true)
        }
    }

    private fun submit() {
        if (!active()) return
        val query = draft.validated { group, error ->
            if (page.panel?.group != group) page.showGroup(group)
            page.panel?.error(error)
        } ?: return
        search(query)
    }

    private fun restoreDraft(): AdvancedSearchDraft {
        if (appliedDays.isEmpty()) return AdvancedSearchDraft(applied)
        return AdvancedSearchDraft(applied.copy(updatedFrom = null, updatedTo = null)).apply {
            days = appliedDays
            earlier = applied.updatedTo != null
        }
    }

    private fun search(query: AdvancedSearchQuery) {
        if (!active()) return
        val reuse = started && query == applied && (page.panel != null || state.loading) && state.error == null
        page.cancelPendingSearch()
        page.hidePanel()
        appliedDays = if (query.updatedFrom != null || query.updatedTo != null) draft.days else ""
        applied = query
        started = true
        draft = restoreDraft()
        page.refreshConditions()
        session.search(query, reuse = reuse)
    }

    private fun back() {
        if (closed) return
        when {
            page.panel != null -> page.cancelPanel()
            page.results.back() -> Unit
            else -> close()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        dialog.setOnDismissListener(null)
        if (::page.isInitialized) page.release()
        session.close()
        if (dialog.isShowing) dialog.dismiss()
        onClose(this)
    }

    private inner class Page(val ui: AdvancedSearchViews) {
        private val header = ui.row()
        private val nav = ui.row()
        val content: LinearLayout = object : LinearLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // 系统栏容器已扣除键盘。窄屏下优先保留标签查找框、匹配方式和候选。
                val height = MeasureSpec.getSize(heightMeasureSpec)
                val compact = panel != null && height < ui.dp(274) && ui.keyboardVisible(this)
                with(ui) {
                    header.showIf(!compact || keyword.hasFocus())
                    nav.showIf(!compact || height >= dp(220))
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
        val results = AdvancedSearchResults(ui, session) {
            active() && panel == null && dialog.window?.decorView?.hasWindowFocus() == true &&
                draft.query.keyword.trim() == applied.keyword
        }
        private val keyword = ui.input(draft.query.keyword, "关键词可留空") {
            draft.query = draft.query.copy(keyword = it)
            onKeywordChanged(it)
        }
        private val searchAfterTyping = Runnable {
            if (!active() || panel != null || !keyword.hasFocus() || !keyword.hasWindowFocus()) return@Runnable
            if (BaseInputConnection.getComposingSpanStart(keyword.text) >= 0) return@Runnable
            val term = keyword.text.toString().trim()
            if (term == applied.keyword) return@Runnable
            // 联想检索不收键盘、不替换输入内容。手动提交和面板草稿仍沿用显式确认。
            applied = applied.copy(keyword = term)
            started = applied != AdvancedSearchQuery()
            if (started) session.search(applied) else session.clearResults()
        }

        private fun onKeywordChanged(text: String) {
            cancelPendingSearch()
            if (panel == null && keyword.hasFocus() && text.trim() != applied.keyword) {
                if (state.loading) session.cancel()
                keyword.postDelayed(searchAfterTyping, 480L)
            }
        }

        fun cancelPendingSearch() {
            keyword.removeCallbacks(searchAfterTyping)
            results.stopPreload()
        }
        private val tabs = linkedMapOf<SearchGroup, TextView>()
        private val conditions = ui.row()
        private val summary = ui.row()
        private val overlay = FrameLayout(activity)
        private val base = ui.column()
        var panel: AdvancedSearchFilters? = null
            private set

        init {
            with(ui) {
                content.orientation = LinearLayout.VERTICAL
                content.setBackgroundColor(colors.rowBackground)
                keyword.setOnFocusChangeListener { _, focused ->
                    if (focused && !started && panel?.group == SearchGroup.TAGS &&
                        draft.tagText.isBlank() && draft.query == applied
                    ) hidePanel(hideIme = false)
                    content.requestLayout()
                }
                header.apply {
                    setPadding(dp(2), dp(6), dp(12), dp(6))
                    addView(backButton(::back), dp(40), dp(40))
                    addView(searchBox(keyword, ::submit).apply {
                        addView(action("搜索", click = ::submit).apply {
                            minHeight = 0
                            pad(13)
                            setTextColor(HostSkinPalette.readableTextOn(searchFill))
                            background = HostActionUi.ripplePillDrawable(searchFill, 0x28ffffff, dp(18).toFloat())
                        }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(32)).apply { marginEnd = dp(4) })
                    }, flex(dp(40)))
                }
                content.addView(header, MATCH_PARENT, WRAP_CONTENT)
                for (group in SearchGroup.entries) {
                    val tab = action("", colors.secondaryText) {
                        if (panel?.group == group) cancelPanel() else showGroup(group)
                    }.apply {
                        pad(0, 5)
                        maxLines = 1
                        textSize = 13f
                    }
                    tabs[group] = tab
                    nav.addView(tab, flex())
                }
                refreshTabs()
                content.addView(nav, MATCH_PARENT, WRAP_CONTENT)
                content.addView(View(activity).apply { setBackgroundColor(colors.divider) }, MATCH_PARENT, 1)
                summary.pad(10, 4)
                summary.addView(strip(conditions), flex())
                summary.addView(action("清空条件", colors.secondaryText) {
                    search(AdvancedSearchQuery(keyword = draft.query.keyword.trim()))
                }.apply { textSize = 12f })
                base.addView(summary, MATCH_PARENT, WRAP_CONTENT)
                base.addView(results.view, remaining())
                overlay.apply {
                    setBackgroundColor(Color.argb(75, 0, 0, 0))
                    setOnClickListener { cancelPanel() }
                    showIf(false)
                }
                content.addView(FrameLayout(activity).apply {
                    addView(base, MATCH_PARENT, MATCH_PARENT)
                    addView(this@Page.overlay, MATCH_PARENT, MATCH_PARENT)
                }, remaining())
            }
        }

        fun refreshConditions() = with(ui) {
            if (keyword.text.toString() != draft.query.keyword) {
                keyword.setText(draft.query.keyword)
                keyword.setSelection(keyword.length())
            }
            conditions.removeAllViews()
            for (condition in applied.conditions(appliedDays)) {
                val name = condition.label
                conditions.append(chip("$name  ×", true, condition.mode) {
                    search(condition.without.copy(keyword = draft.query.keyword.trim()))
                }.apply {
                    maxWidth = dp(240)
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                    contentDescription = "移除$name"
                })
            }
            summary.showIf(conditions.childCount != 0)
        }

        private fun refreshTabs() {
            for ((group, tab) in tabs) {
                val open = panel?.group == group
                tab.isSelected = open
                tab.text = group.title + if (open) " ▴" else " ▾"
                tab.setTextColor(if (open) ui.warm else ui.colors.secondaryText)
                tab.contentDescription = group.title + if (open) "，收起" else "，展开"
            }
        }

        fun showGroup(group: SearchGroup) {
            if (!active()) return
            cancelPendingSearch()
            if (state.continuous) session.cancel()
            ui.hideKeyboard(root)
            panel?.close()
            overlay.removeAllViews()
            val next = AdvancedSearchFilters(ui, draft, group, state, session::loadMetadata, ::cancelPanel, ::submit)
            panel = next
            overlay.addView(next.view, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
            overlay.visibility = View.VISIBLE
            base.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            refreshTabs()
        }

        fun cancelPanel() {
            draft = restoreDraft()
            hidePanel()
            refreshConditions()
        }

        fun hidePanel(hideIme: Boolean = true) {
            if (hideIme) ui.hideKeyboard(root)
            panel?.close()
            panel = null
            overlay.removeAllViews()
            overlay.visibility = View.GONE
            base.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            refreshTabs()
        }

        fun release() {
            cancelPendingSearch()
            ui.hideKeyboard(root)
            panel?.close()
            results.close()
        }
    }
}
