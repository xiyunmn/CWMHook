package com.xiyunmn.cwmhook.feature.shelfsearch

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ListView
import android.widget.TextView
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.host.bookshelf.ShelfGroup
import kotlin.math.roundToInt

/** 复用书架标题与推荐区，搜索框和结果列表占用原筛选行以下的空间。 */
internal class ShelfSearchPanel(
    private val activity: Activity,
    private val colors: HostSkinPalette,
    private val refresh: () -> Unit,
    private val close: () -> Unit,
    detail: (String) -> Unit,
    private val more: (ShelfMatch, ShelfGroup) -> Unit,
) {
    private var snapshot: ShelfSnapshot? = null
    private val groups = linkedSetOf<ShelfGroup>()
    private val tags = linkedSetOf<String>()
    private var sheet: Dialog? = null
    private var entrance: ValueAnimator? = null
    private val surface = if (colors.night) 0xFF28292B.toInt() else 0xFFF4F5F6.toInt()
    private val ripple = HostActionUi.withAlpha(colors.primaryText, 0x1E)
    private val query = EditText(activity).apply {
        background = null
        setPadding(0, 0, 0, 0)
        hint = "搜书名、作者"
        textSize = 15.5f
        inputType = InputType.TYPE_CLASS_TEXT
        setSingleLine()
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setTextColor(colors.primaryText)
        setHintTextColor(colors.tertiaryText)
        includeFontPadding = false
    }
    private val clear = ImageView(activity).apply {
        contentDescription = "清空关键词"
        setImageDrawable(HostActionUi.closeDrawable(colors.secondaryText, px(15)))
        scaleType = ImageView.ScaleType.CENTER
        visibility = View.GONE
        setOnClickListener { query.text.clear() }
    }
    private val magnifier = ImageView(activity).apply {
        setImageDrawable(HostActionUi.searchDrawable(colors.secondaryText, px(15)))
        scaleType = ImageView.ScaleType.CENTER
    }
    private val search = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(px(13), 0, px(2), 0)
        background = HostActionUi.pillDrawable(surface, radiusPx = px(22).toFloat())
        addView(magnifier, LayoutParams(px(18), px(22)).apply { marginEnd = px(8) })
        addView(query, LayoutParams(0, MATCH_PARENT, 1f))
        addView(clear, px(38), MATCH_PARENT)
    }
    private val groupButton = filterButton("全部分组") { chooseGroups() }
    private val tagButton = filterButton("标签") { chooseTags() }
    private val count = label(13f, colors.secondaryText).apply {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        setSingleLine()
        setOnClickListener { refresh() }
    }
    private val rows = ShelfSearchResults(activity, colors, detail, ::showMenu)
    private val list = ListView(activity).apply {
        adapter = rows
        divider = null
        clipToPadding = false
        setSelector(android.R.color.transparent)
        setRecyclerListener(rows::recycle)
    }
    private val info = label(14f, colors.secondaryText).apply {
        gravity = Gravity.CENTER
        setPadding(px(16), px(22), px(16), px(12))
    }
    private val retry = label(14f, colors.accentText).apply {
        gravity = Gravity.CENTER
        minimumHeight = px(44)
    }
    private val empty = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(info, MATCH_PARENT, WRAP_CONTENT)
        addView(retry, MATCH_PARENT, WRAP_CONTENT)
    }
    val imeBackground = ColorDrawable(colors.rowBackground)
    val root: LinearLayout = object : LinearLayout(activity) {
        private val searchBounds = Rect()
        private var outsideSearch = false

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                search.getDrawingRect(searchBounds)
                offsetDescendantRectToMyCoords(search, searchBounds)
                outsideSearch = query.hasFocus() && !searchBounds.contains(event.x.toInt(), event.y.toInt())
            }
            val handled = super.dispatchTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP && outsideSearch && isAttachedToWindow) hideKeyboard()
            return handled
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) close()
            return true
        }
    }.apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        isFocusableInTouchMode = true
        tag = "cwmhook_shelf_search_panel"
        setBackgroundColor(colors.rowBackground)
        outlineProvider = null
        addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(9), px(10), 0)
            addView(search, LayoutParams(0, px(38), 1f))
            addView(label(15f, colors.accentText).apply {
                text = "取消"
                gravity = Gravity.CENTER
                setPadding(px(12), 0, px(5), 0)
                setOnClickListener { close() }
            }, WRAP_CONTENT, px(42))
        }, MATCH_PARENT, WRAP_CONTENT)
        addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(7), px(15), px(10))
            addView(groupButton, WRAP_CONTENT, px(32))
            addView(tagButton, LayoutParams(WRAP_CONTENT, px(32)).apply { marginStart = px(8) })
            addView(count, LayoutParams(0, px(32), 1f))
        }, MATCH_PARENT, WRAP_CONTENT)
        addView(View(activity).apply { setBackgroundColor(colors.divider) }, MATCH_PARENT, 1)
        addView(FrameLayout(activity).apply {
            addView(list, MATCH_PARENT, MATCH_PARENT)
            addView(empty, MATCH_PARENT, WRAP_CONTENT)
        }, LayoutParams(MATCH_PARENT, 0, 1f))
    }

    init {
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                clear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                render()
            }
        })
        query.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            hideKeyboard()
            true
        }
        root.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                val limit = ((right - left - px(122)) / 2).coerceAtLeast(px(64))
                groupButton.maxWidth = limit
                tagButton.maxWidth = limit
            }
        }
    }

    /** 从实际入口展开圆角轮廓，图标和文字保持原始比例。 */
    fun revealFrom(button: View?) {
        if (button == null || button.width == 0 || search.width == 0 || !ValueAnimator.areAnimatorsEnabled()) return
        val location = IntArray(2)
        button.getLocationInWindow(location)
        val left = location[0]
        val centerY = location[1] + button.height / 2f
        search.getLocationInWindow(location)
        val startLeft = (left - location[0]).coerceIn(0, (search.width - button.width).coerceAtLeast(0))
        val startRight = (search.width - startLeft - button.width).coerceAtLeast(0)
        val startInset = ((search.height - button.height) / 2).coerceAtLeast(0)
        val shiftY = (centerY - location[1] - search.height / 2f).coerceIn(-search.top.toFloat(), 0f)
        val clip = Rect()
        search.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(clip, clip.height() / 2f)
            }
        }
        search.clipToOutline = true
        entrance = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300L
            interpolator = PathInterpolator(0.25f, 0f, 0.2f, 1f)
            addUpdateListener { animation ->
                val progress = animation.animatedFraction
                val remaining = 1f - progress
                val inset = (startInset * remaining).roundToInt()
                val x = startLeft * remaining
                clip.set(x.roundToInt(), inset, search.width - (startRight * remaining).roundToInt(), search.height - inset)
                search.invalidateOutline()
                search.translationY = shiftY * remaining
                magnifier.translationX = x
                query.translationX = x
                root.alpha = (progress * 1.6f).coerceAtMost(1f)
                query.alpha = (2f * progress - 1f).coerceAtLeast(0f)
                // 快速读完的书架直接呈现结果，避免短暂闪过加载提示。
                empty.alpha = (1f - 6f * remaining).coerceAtLeast(0f)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    search.clipToOutline = false
                    search.outlineProvider = ViewOutlineProvider.BACKGROUND
                    entrance = null
                }
            })
        }
        entrance?.start()
    }

    fun focus() {
        if (!query.isShown || !query.requestFocus()) return
        activity.getSystemService(InputMethodManager::class.java)?.showSoftInput(query, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        if (query.hasFocus()) {
            activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(query.windowToken, 0)
            finishEditing()
        }
    }

    fun finishEditing() {
        // 保留面板的返回键处理，避免焦点落到下层宿主书架。
        if (query.hasFocus()) root.requestFocus()
    }

    fun dispose() {
        entrance?.cancel()
        dismissSheet()
        hideKeyboard()
        query.clearFocus()
        for (i in 0 until list.childCount) rows.recycle(list.getChildAt(i))
        list.adapter = null
        snapshot = null
    }

    fun message(text: String, canRetry: Boolean = false) {
        dismissSheet()
        snapshot = null
        rows.submit(emptyList(), "")
        groupButton.isEnabled = false
        tagButton.visibility = View.GONE
        count.text = ""
        count.isEnabled = false
        showMessage(text, if (canRetry) "重新加载" else null, refresh)
    }

    private fun showMessage(text: String, action: String? = null, onClick: () -> Unit = {}) {
        empty.visibility = View.VISIBLE
        info.text = text
        retry.visibility = if (action == null) View.GONE else View.VISIBLE
        retry.text = action
        retry.setOnClickListener { onClick() }
    }

    fun show(data: ShelfSnapshot) {
        if (snapshot == data) return
        val updating = snapshot != null
        if (updating) dismissSheet()
        snapshot = data
        val selectedIds = groups.mapTo(hashSetOf()) { it.id }
        groups.clear()
        data.groups.filterTo(groups) { it.id in selectedIds }
        tags.retainAll(data.tags.toSet())
        groupButton.isEnabled = data.groups.isNotEmpty()
        tagButton.visibility = if (data.tags.isEmpty()) View.GONE else View.VISIBLE
        count.isEnabled = true
        render(keepPosition = updating)
    }

    private fun render(keepPosition: Boolean = false) {
        val data = snapshot ?: return
        val keyword = query.text.toString().trim()
        val results = data.matches.filter { it.matches(keyword, groups, tags) }
        val first = list.firstVisiblePosition
        val top = if (keepPosition) list.getChildAt(0)?.top else null
        if (rows.submit(results, keyword) && results.isNotEmpty()) {
            if (top == null) list.setSelection(0)
            else list.setSelectionFromTop(first.coerceIn(0, results.lastIndex), top - list.paddingTop)
        }
        groupButton.text = when (groups.size) {
            0 -> "全部分组 ▾"
            1 -> groups.first().name + " ▾"
            else -> "${groups.size} 个分组 ▾"
        }
        tagButton.text = when (tags.size) {
            0 -> "标签 ▾"
            1 -> tags.first() + " ▾"
            else -> "${tags.size} 个标签 ▾"
        }
        styleChoice(groupButton, groups.isNotEmpty())
        styleChoice(tagButton, tags.isNotEmpty())
        count.text = "共 ${results.size} 本"
        count.contentDescription = count.text.toString() + "，点击刷新书架"
        when {
            results.isNotEmpty() -> empty.visibility = View.GONE
            data.matches.isEmpty() -> showMessage("本机书架暂无书籍", "刷新书架", refresh)
            else -> showMessage("没有符合条件的书", "清空搜索和筛选") {
                groups.clear()
                tags.clear()
                if (query.text.isEmpty()) render() else query.text.clear()
            }
        }
    }

    private fun chooseGroups() {
        val data = snapshot ?: return
        val keyword = query.text.toString().trim()
        choose("选择分组", "显示所选分组中的书", data.groups, groups, { it.name }) {
            book, picked -> book.matches(keyword, picked, tags)
        }
    }

    private fun chooseTags() {
        val data = snapshot ?: return
        val note = if (data.withoutTags > 0) "，${data.withoutTags} 本书缺少本地标签" else ""
        val keyword = query.text.toString().trim()
        choose("选择标签", "只显示同时包含所选标签的书" + note, data.tags, tags, { it }) {
            book, picked -> book.matches(keyword, groups, picked)
        }
    }

    private fun <T : Any> choose(
        title: String, summary: String, choices: List<T>, selected: MutableSet<T>,
        name: (T) -> String, matches: (ShelfMatch, Set<T>) -> Boolean,
    ) {
        val data = snapshot ?: return
        if (choices.isEmpty()) return
        val pending = LinkedHashSet(selected)
        val apply = label(14f, colors.buttonText).apply {
            gravity = Gravity.CENTER
            background = HostActionUi.ripplePillDrawable(colors.accent, ripple, px(13).toFloat())
            setOnClickListener {
                if (snapshot !== data) return@setOnClickListener
                selected.clear()
                selected.addAll(pending)
                dismissSheet()
                render()
            }
        }
        val options = object : BaseAdapter() {
            override fun getCount() = choices.size
            override fun getItemId(position: Int) = position.toLong()
            override fun getItem(position: Int) = choices[position]
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = choices[position]
                val cell = convertView as? TextView ?: label(13f, colors.primaryText).apply {
                    gravity = Gravity.CENTER
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    height = px(40)
                    setPadding(px(6), 0, px(6), 0)
                }
                cell.text = name(item)
                styleChoice(cell, item in pending)
                return cell
            }
        }
        fun changed() {
            options.notifyDataSetChanged()
            val size = data.matches.count { matches(it, pending) }
            apply.text = "查看 $size 本"
        }
        val content = sheetContent(title, summary)
        val width = activity.window.decorView.width
        val columns = ((width - px(24)) / px(100)).coerceIn(2, 6)
        val wanted = ((choices.size + columns - 1) / columns) * px(48)
        val maxHeight = (activity.window.decorView.height * 0.45f).toInt().coerceAtLeast(px(48))
        content.addView(GridView(activity).apply {
            numColumns = columns
            verticalSpacing = px(8)
            horizontalSpacing = px(8)
            adapter = options
            setSelector(android.R.color.transparent)
            setOnItemClickListener { _, _, position, _ ->
                val item = choices[position]
                if (!pending.add(item)) pending.remove(item)
                changed()
            }
        }, MATCH_PARENT, minOf(wanted, maxHeight))
        content.addView(LinearLayout(activity).apply {
            addView(label(14f, colors.primaryText).apply {
                text = "重置"
                gravity = Gravity.CENTER
                background = HostActionUi.ripplePillDrawable(surface, ripple, px(13).toFloat())
                setOnClickListener {
                    pending.clear()
                    changed()
                }
            }, LayoutParams(0, px(44), 1f).apply { marginEnd = px(10) })
            addView(apply, LayoutParams(0, px(44), 1.5f))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(12) })
        changed()
        showSheet(content)
    }

    private fun showMenu(item: ShelfMatch) {
        hideKeyboard()
        val sources = item.groups.filter { groups.isEmpty() || it in groups }
        if (sources.size == 1) {
            more(item, sources.single())
            return
        }
        // 搜索按书籍合并结果。多组同时命中时必须先确定操作的来源分组。
        if (sources.isEmpty()) return
        val content = sheetContent("选择所在分组", item.book.title)
        for (group in sources) {
            content.addView(label(15f, colors.primaryText).apply {
                text = group.name
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener {
                    dismissSheet()
                    more(item, group)
                }
            }, MATCH_PARENT, px(48))
        }
        showSheet(content)
    }

    private fun sheetContent(title: String, summary: String) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(16), px(18), px(16), px(18))
        addView(label(17f, colors.primaryText).apply {
            text = title
            typeface = Typeface.DEFAULT_BOLD
        }, MATCH_PARENT, WRAP_CONTENT)
        addView(label(13f, colors.secondaryText).apply {
            text = summary
            setPadding(0, px(6), 0, px(14))
        }, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun showSheet(content: View) {
        hideKeyboard()
        dismissSheet()
        val dialog = Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(content)
            setCanceledOnTouchOutside(true)
            window?.apply {
                setGravity(Gravity.BOTTOM)
                setDimAmount(0.26f)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
                setBackgroundDrawable(GradientDrawable().apply {
                    val r = px(20).toFloat()
                    cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                    setColor(this@ShelfSearchPanel.colors.rowBackground)
                })
                setLayout(MATCH_PARENT, WRAP_CONTENT)
            }
        }
        sheet = dialog
        dialog.setOnDismissListener { if (sheet === dialog) sheet = null }
        dialog.show()
    }

    private fun dismissSheet() {
        val current = sheet ?: return
        sheet = null
        current.setOnDismissListener(null)
        if (current.isShowing) current.dismiss()
    }

    private fun filterButton(title: String, click: () -> Unit) = label(13f, colors.primaryText).apply {
        text = "$title ▾"
        gravity = Gravity.CENTER
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        setPadding(px(11), 0, px(11), 0)
        setOnClickListener { click() }
        styleChoice(this, false)
    }

    private fun styleChoice(view: TextView, selected: Boolean) {
        val fill = if (selected) HostActionUi.withAlpha(colors.accent, 0x22) else surface
        val edge = if (selected) HostActionUi.withAlpha(colors.accent, 0x90) else colors.divider
        view.isSelected = selected
        view.setTextColor(if (selected) colors.accentText else colors.primaryText)
        view.background = HostActionUi.ripplePillDrawable(fill, ripple, px(20).toFloat(), edge, 1)
    }

    private fun label(size: Float, color: Int) = TextView(activity).apply {
        textSize = size
        setTextColor(color)
        includeFontPadding = false
    }

    private fun px(dp: Int) = (dp * activity.resources.displayMetrics.density).roundToInt()
}
