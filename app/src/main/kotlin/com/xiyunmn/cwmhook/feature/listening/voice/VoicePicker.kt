package com.xiyunmn.cwmhook.feature.listening.voice

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ListView
import android.widget.TextView
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.feature.listening.ListeningIcon
import com.xiyunmn.cwmhook.feature.listening.PlayerIcon
import com.xiyunmn.cwmhook.feature.listening.listenDp

internal enum class VoiceGroup(val label: String) { ALL("全部音色"), FAVORITES("收藏"), RECENT("最近使用") }

/** 半屏与全屏共享列表行。搜索、筛选、已选和实际使用的音色分别更新。 */
internal class VoicePicker(private val manager: VoiceManager) {
    private val window = manager.window
    private val activity = window.activity
    private val full = manager.full
    private val colors = window.colors
    private val header = row()
    private val summary = row()
    private val sourceBar = row()
    private val sourceScroll = HorizontalScrollView(activity)
    private val searchBar = row()
    private val sourceButtons = linkedMapOf<String, TextView>()
    private var shownFilter: String? = null
    private val navigation = row()
    private val selection = row()
    private val root: LinearLayout = object : LinearLayout(activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val height = MeasureSpec.getSize(heightMeasureSpec)
            val space = height - if (full && message.visibility == VISIBLE) dp(52) else 0
            val compact = space < dp(325)
            if (full) {
                header.visibility = if (space < dp(244)) GONE else VISIBLE
                sourceScroll.visibility = if (compact) GONE else VISIBLE
                navigation.visibility = if (space < dp(215)) GONE else VISIBLE
                selection.visibility = if (compact && search?.hasFocus() == true) GONE else VISIBLE
            } else summary.visibility = if (space < dp(170)) GONE else VISIBLE
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply { orientation = LinearLayout.VERTICAL }
    private val currentName = label(15, colors.text, true)
    private val currentSource = label(12, colors.sub)
    private val inheritance = button("", manager::inheritance)
    private val appFilter = button("", manager::chooseEngine)
    private val sourceInfo = label(13, colors.sub)
    private val refresh = glyph(PlayerIcon.RETRY, "刷新音色", manager::refreshSource)
    private val settings = glyph(PlayerIcon.MANAGE, "编辑来源", manager::editSource)
    private val addTone = button("＋ 添加音色", manager::addTone)
    private val importSources = button("导入", manager::importSources)
    private val clear = glyph(PlayerIcon.EXIT, "清空搜索", ::resetSearch)
    private val tabs = mutableMapOf<VoiceGroup, TextView>()
    private val search = if (full) searchInput() else null
    private val selected = label(14, colors.text, true)
    private val scope = label(13, colors.link)
    private val apply = button("", manager::applyChoice)
    private val message = button("", manager::statusAction)
    private val next = button("") { if (full) manager.more() else manager.expand() }
    private val adapter = Voices()
    private val list = ListView(activity)
    private var items = emptyList<ListeningVoice>()

    init {
        if (full) {
            root.setBackgroundColor(colors.page)
            root.addView(header.apply {
                setPadding(dp(4), 0, dp(6), 0)
                addView(glyph(PlayerIcon.ARROW_BACK, "返回", window::close), dp(44), dp(48))
                addView(label(19, colors.text, true).apply { text = "音色库" }, flex())
                addView(button("管理来源", manager::manage))
                addView(button("＋ 添加", manager::add).apply { typeface = Typeface.DEFAULT_BOLD })
            }, MATCH_PARENT, WRAP_CONTENT)
            sourceScroll.apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                sourceBar.setPadding(dp(14), 0, dp(14), 0)
                addView(sourceBar, WRAP_CONTENT, dp(46))
            }
            root.addView(sourceScroll, MATCH_PARENT, dp(46))
            root.addView(searchBar.apply {
                background = HostActionUi.pillDrawable(colors.quiet, radiusPx = dp(14).toFloat())
                addView(checkNotNull(search), flex())
                addView(clear, dp(44), dp(44))
            }, margins(16, 5))
        } else {
            window.headerAction("音色库 ›", manager::expand)
            root.addView(summary.apply {
                background = HostActionUi.pillDrawable(colors.soft, radiusPx = dp(16).toFloat())
                setPadding(dp(12), dp(7), dp(6), dp(7))
                addView(column().apply {
                    addView(currentName)
                    addView(currentSource)
                }, flex())
                addView(inheritance)
            }, margins(0, 4))
        }
        root.addView(navigation.apply {
            if (full) setPadding(dp(12), 0, dp(8), 0)
            for (group in VoiceGroup.entries) {
                if (!full && group == VoiceGroup.ALL) continue
                val tab = button(group.label) { manager.group(group) }
                tabs[group] = tab
                addView(tab)
            }
            if (full) {
                appFilter.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                addView(appFilter, flex())
                addView(sourceInfo, flex().apply { marginStart = dp(6) })
                addView(importSources)
                addView(addTone)
                addView(refresh, dp(44), dp(44))
                addView(settings, dp(44), dp(44))
            }
        }, MATCH_PARENT, WRAP_CONTENT)
        if (full) {
            message.setSingleLine(false)
            message.maxLines = 3
            message.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            message.background = HostActionUi.ripplePillDrawable(colors.soft, colors.ripple, dp(12).toFloat())
            root.addView(message, margins(16, 2))
        }
        next.setSingleLine(false)
        next.maxLines = 2
        next.textSize = 13f
        list.apply {
            isVerticalScrollBarEnabled = false
            divider = ColorDrawable(colors.quiet)
            dividerHeight = 1
            selector = ColorDrawable(Color.TRANSPARENT)
            cacheColorHint = Color.TRANSPARENT
            setItemsCanFocus(true)
            addFooterView(next, null, false)
            adapter = this@VoicePicker.adapter
            setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
                private var scrolling = false

                override fun onScrollStateChanged(view: android.widget.AbsListView, state: Int) {
                    scrolling = state != android.widget.AbsListView.OnScrollListener.SCROLL_STATE_IDLE
                    if (scrolling) hideKeyboard()
                }
                override fun onScroll(view: android.widget.AbsListView, start: Int, count: Int, total: Int) {
                    if (scrolling && start > 0 && start + count >= total - 3 && manager.canLoadMore) {
                        view.post { if (window.alive && list.lastVisiblePosition >= list.count - 4) manager.more() }
                    }
                }
            })
        }
        root.addView(list, LayoutParams(MATCH_PARENT, 0, 1f).apply {
            if (full) setMargins(dp(12), 0, dp(12), 0)
        })
        if (full) {
            root.addView(View(activity).apply { setBackgroundColor(colors.quiet) }, MATCH_PARENT, 1)
            selection.setPadding(dp(16), dp(10), dp(16), dp(12))
            selection.setBackgroundColor(colors.surface)
            selection.addView(column().apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                addView(selected)
                addView(scope.apply {
                    gravity = Gravity.START
                    setPadding(0, dp(3), 0, 0)
                })
                if (manager.canChangeScope) {
                    background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, colors.ripple, dp(10).toFloat())
                    setOnClickListener { manager.chooseScope() }
                }
            }, flex().apply { marginEnd = dp(8) })
            apply.typeface = Typeface.DEFAULT_BOLD
            apply.textSize = 15f
            apply.setPadding(dp(18), dp(6), dp(18), dp(6))
            apply.minWidth = dp(100)
            selection.addView(apply)
            root.addView(selection, MATCH_PARENT, WRAP_CONTENT)
            root.isFocusableInTouchMode = true
            window.content(root)
            root.requestFocus()
        }
    }

    private fun dp(n: Int) = activity.listenDp(n)
    private fun flex() = LayoutParams(0, WRAP_CONTENT, 1f)
    private fun margins(horizontal: Int, vertical: Int) = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        setMargins(dp(horizontal), dp(vertical), dp(horizontal), dp(vertical))
    }
    private fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun label(size: Int, color: Int, bold: Boolean = false) = TextView(activity).apply {
        setTextColor(color)
        textSize = size.toFloat()
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun button(title: String, click: () -> Unit) = label(14, colors.link).apply {
        text = title
        minHeight = dp(44)
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, colors.ripple, dp(12).toFloat())
        setOnClickListener { if (window.alive) click() }
    }
    private fun glyph(icon: PlayerIcon, title: String, click: () -> Unit) =
        ListeningIcon(activity, icon, colors.text, 21).apply {
            contentDescription = title
            background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, colors.ripple, dp(22).toFloat())
            setOnClickListener { if (window.alive) click() }
        }

    private fun searchInput() = EditText(activity).apply {
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
        setTextColor(colors.text)
        setHintTextColor(colors.sub)
        textSize = 15f
        hint = "搜索音色、语言或风格"
        minHeight = dp(44)
        background = null
        setPadding(dp(14), dp(5), dp(12), dp(5))
        setCompoundDrawablesRelativeWithIntrinsicBounds(HostActionUi.searchDrawable(colors.sub, dp(17)), null, null, null)
        compoundDrawablePadding = dp(8)
        setText(manager.query)
        setSelection(length())
        setOnFocusChangeListener { _, _ -> root.requestLayout() }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { manager.search(s.toString()) }
        })
        setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            hideKeyboard()
            manager.search(text.toString(), immediate = true)
            true
        }
    }

    private fun hideKeyboard() {
        val field = search ?: return
        if (!field.hasFocus()) return
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(field.windowToken, 0)
        root.requestFocus()
    }

    fun finishEditing() = hideKeyboard()

    fun resetSearch() {
        if (search?.text?.isNotEmpty() == true) search.text.clear()
    }

    fun position() = list.firstVisiblePosition to (list.getChildAt(0)?.top ?: 0)
    fun restore(position: Pair<Int, Int>) = list.setSelectionFromTop(position.first, position.second)

    private fun renderSources() {
        val filters = manager.filters
        if (sourceButtons.mapValues { it.value.text.toString() } != filters) {
            sourceButtons.clear()
            sourceBar.removeAllViews()
            shownFilter = null
            for ((id, name) in filters) {
                val chip = button(name) { manager.browse(id) }.apply {
                    minHeight = dp(38)
                    maxWidth = dp(175)
                    setPadding(dp(15), 0, dp(15), 0)
                }
                sourceButtons[id] = chip
                sourceBar.addView(chip, LayoutParams(WRAP_CONTENT, dp(38)).apply { marginEnd = dp(6) })
            }
        }
        val active = if (manager.showingApps) "system" else manager.filter
        if (shownFilter != active) {
            shownFilter = active
            for ((id, chip) in sourceButtons) {
                val chosen = id == active
                chip.isSelected = chosen
                chip.typeface = if (chosen) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                chip.setTextColor(if (chosen) colors.link else colors.sub)
                chip.background = HostActionUi.ripplePillDrawable(if (chosen) colors.soft else colors.quiet,
                    colors.ripple, dp(20).toFloat(), if (chosen) colors.accent else Color.TRANSPARENT, dp(1))
                if (chosen) chip.post { centerSource(chip, id) }
            }
        }
        val profile = manager.activeProfile
        val custom = active == "custom"
        val apps = manager.showingApps
        val all = active.isEmpty()
        clear.visibility = if (manager.query.isEmpty()) View.GONE else View.VISIBLE
        search?.hint = if (all) "搜索音色、语言或应用" else "搜索当前来源的音色"
        appFilter.visibility = if (apps) View.VISIBLE else View.GONE
        appFilter.text = manager.appLabel + " ▾"
        sourceInfo.visibility = if (apps) View.GONE else View.VISIBLE
        sourceInfo.text = if (custom) "自定义朗读源" else profile?.detail.orEmpty()
        addTone.visibility = if (profile != null) View.VISIBLE else View.GONE
        importSources.visibility = if (custom) View.VISIBLE else View.GONE
        settings.visibility = if (custom || profile != null) View.VISIBLE else View.GONE
        refresh.visibility = if (custom || profile?.fishAudio == true || all && manager.group != VoiceGroup.ALL) {
            View.GONE
        } else View.VISIBLE
    }

    private fun centerSource(chip: View, id: String) {
        if (!window.alive || shownFilter != id || chip.parent !== sourceBar) return
        if (chip.width == 0) {
            chip.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                    v.removeOnLayoutChangeListener(this)
                    if (r > l) centerSource(v, id)
                }
            })
            return
        }
        val x = (chip.left + chip.right - sourceScroll.width) / 2
        sourceScroll.scrollTo(x.coerceAtLeast(0), 0)
    }

    fun render(voices: List<ListeningVoice>, reset: Boolean) {
        val current = manager.current
        val picked = manager.selected
        val follows = manager.follows
        val same = picked.id == current.id && !(follows && manager.explicitPick) && !manager.needsConfirmation
        currentName.text = (if (manager.local) "本书正在使用 · " else "默认音色 · ") + current.label
        currentSource.text = listOfNotNull(if (follows) "跟随默认" else null, manager.origin(current)).joinToString(" · ")
        inheritance.visibility = if (manager.local) View.VISIBLE else View.GONE
        inheritance.text = if (follows) "详情" else "恢复默认"
        for ((group, tab) in tabs) {
            tab.visibility = if (manager.filter.isEmpty()) View.VISIBLE else View.GONE
            tab.text = if (group == VoiceGroup.RECENT && manager.showQuickDefaults) "可用音色" else group.label
            val active = manager.group == group
            tab.isSelected = active
            tab.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tab.setTextColor(if (active) colors.link else colors.sub)
            tab.background = HostActionUi.ripplePillDrawable(if (active) colors.soft else Color.TRANSPARENT,
                colors.ripple, dp(12).toFloat())
        }
        if (full) {
            renderSources()
            selected.text = (if (same) "" else "已选 · ") + picked.label
            val scopeLabel = when {
                !manager.local -> "默认音色"
                follows && same -> "本书跟随默认"
                else -> "仅本书"
            }
            scope.text = scopeLabel + if (manager.canChangeScope) " ▾" else ""
            apply.isEnabled = !same && !manager.saving
            apply.setTextColor(if (same) colors.sub else colors.onAccent)
            apply.background = HostActionUi.ripplePillDrawable(if (same) colors.quiet else colors.accent,
                colors.ripple, dp(23).toFloat())
            apply.text = when {
                manager.saving -> "正在保存…"
                same -> "使用中"
                manager.needsConfirmation && picked.id == current.id -> "确认使用"
                manager.local -> "用于本书"
                else -> "设为默认"
            }
            val issue = manager.problem
            message.visibility = if (issue == null) View.GONE else View.VISIBLE
            message.text = issue
        } else {
            window.useList(root, dp(116 + voices.size.coerceIn(1, 4) * 66))
        }
        next.text = manager.footer(voices.isEmpty())
        next.visibility = if (next.text.isEmpty()) View.GONE else View.VISIBLE
        next.isEnabled = manager.canLoadMore || !full && voices.isEmpty() && manager.group == VoiceGroup.RECENT
        if (!next.isEnabled) next.setTextColor(colors.sub) else next.setTextColor(colors.link)
        val pos = position()
        val anchor = items.getOrNull(pos.first)?.id
        items = voices
        adapter.notifyDataSetChanged()
        if (reset) list.setSelection(0) else if (anchor != null) {
            val newPos = items.indexOfFirst { it.id == anchor }
            if (newPos >= 0) list.setSelectionFromTop(newPos, pos.second)
        }
    }

    private inner class Voices : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun isEnabled(position: Int) = false
        override fun areAllItemsEnabled() = false
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            (convertView as? VoiceRow ?: VoiceRow()).apply { bind(getItem(position)) }
    }

    private inner class VoiceRow : LinearLayout(activity) {
        private lateinit var item: ListeningVoice
        private val listen = ListeningIcon(activity, PlayerIcon.PLAY, colors.link, 18)
        private val playTarget = FrameLayout(activity).apply {
            addView(listen, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
            setOnClickListener { if (window.alive) manager.preview(item) }
        }
        private val favorite = glyph(PlayerIcon.HEART, "收藏") { manager.favorite(item) }
        private val more = glyph(PlayerIcon.OPTIONS, "更多") { manager.options(item) }
        private val title = label(15, colors.text, true)
        private val subtitle = label(12, colors.sub)
        private val check = ListeningIcon(activity, PlayerIcon.CHECK, colors.link, 17)
        init {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(66)
            addView(playTarget, dp(44), dp(48))
            addView(column().apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(62)
                setPadding(dp(5), dp(6), dp(2), dp(6))
                background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, colors.ripple, dp(12).toFloat())
                addView(row().apply {
                    addView(title, flex())
                    addView(check, dp(22), dp(20))
                })
                addView(subtitle, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(3) })
                setOnClickListener { if (window.alive) manager.pick(item) }
            }, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(favorite, dp(44), dp(48))
            if (full) addView(more, dp(44), dp(48))
        }

        fun bind(voice: ListeningVoice) {
            if (::item.isInitialized && item.id != voice.id) cancelPendingInputEvents()
            item = voice
            val active = voice.id == manager.selected.id && full
            val playing = voice.id == manager.audition
            val starred = voice.id in manager.starIds
            title.text = voice.label
            title.setTextColor(if (active) colors.link else colors.text)
            check.visibility = if (active) VISIBLE else GONE
            val status = when {
                playing -> "正在试听"
                voice.id == manager.current.id -> "使用中"
                else -> null
            }
            subtitle.text = listOfNotNull(status, manager.origin(voice), voice.language.takeIf { it.isNotBlank() }).joinToString(" · ")
            listen.icon = if (playing) PlayerIcon.PAUSE else PlayerIcon.PLAY
            listen.background = HostActionUi.ripplePillDrawable(if (active) colors.surface else colors.soft,
                colors.ripple, dp(18).toFloat())
            listen.color = colors.link
            playTarget.contentDescription = (if (playing) "停止试听" else "试听") + voice.label
            favorite.icon = if (starred) PlayerIcon.FAVORITE else PlayerIcon.HEART
            favorite.color = if (starred) colors.link else colors.sub
            favorite.contentDescription = (if (starred) "取消收藏" else "收藏") + voice.label
            more.color = colors.sub
            more.contentDescription = "管理" + voice.label
            background = if (active) HostActionUi.pillDrawable(colors.soft, radiusPx = dp(14).toFloat()) else null
        }
    }
}
