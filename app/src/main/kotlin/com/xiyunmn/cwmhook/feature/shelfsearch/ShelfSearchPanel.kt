package com.xiyunmn.cwmhook.feature.shelfsearch

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.host.bookshelf.ShelfGroup
import java.util.Locale
import kotlin.math.roundToInt

internal class ShelfSearchPanel(
    private val activity: Activity,
    private val colors: HostSkinPalette,
    refresh: () -> Unit,
    close: () -> Unit,
    private val detail: (String) -> Unit,
) {
    private enum class Mode { BOOKS, GROUPS, TAGS }

    private var mode = Mode.BOOKS
    private var snapshot: ShelfSnapshot? = null
    private var results = emptyList<ShelfMatch>()
    private val groups = linkedSetOf<ShelfGroup>()
    private val tags = linkedSetOf<String>()

    private val surfaceFill = if (colors.night) 0xFF2B2B2B.toInt() else 0xFFF3F4F6.toInt()
    private val surfaceStroke = if (colors.night) 0xFF404040.toInt() else 0xFFE5E7EB.toInt()
    private val chipActiveFill = HostActionUi.withAlpha(colors.accent, if (colors.night) 0x34 else 0x1A)
    private val chipActiveStroke = HostActionUi.withAlpha(colors.accent, if (colors.night) 0x80 else 0x55)
    private val rippleColor = HostActionUi.withAlpha(colors.primaryText, 0x1E)

    private val query = EditText(activity).apply {
        background = null
        hint = "搜索书名或作者"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setSingleLine()
        setTextColor(colors.primaryText)
        setHintTextColor(colors.tertiaryText)
        includeFontPadding = false
    }
    private val clearQueryButton = ImageView(activity).apply {
        setImageDrawable(HostActionUi.closeDrawable(colors.secondaryText, dp(14)))
        scaleType = ImageView.ScaleType.CENTER
        background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, rippleColor, dp(16).toFloat())
        contentDescription = "清空搜索"
        visibility = View.GONE
        setOnClickListener { query.text.clear() }
    }
    private val groupButton = filterChip("全部分组 ▾") { toggle(Mode.GROUPS) }
    private val tagButton = filterChip("标签交集 ▾") { toggle(Mode.TAGS) }
    private val resetButton = filterChip("重置") {
        groups.clear()
        tags.clear()
        mode = Mode.BOOKS
        query.text.clear()
        render()
    }.apply { visibility = View.GONE }
    private val status = label(12.5f, colors.secondaryText).apply {
        setPadding(dp(2), dp(8), dp(2), dp(6))
    }
    private val rows = Rows()
    private val list = ListView(activity).apply {
        adapter = rows
        dividerHeight = 0
        clipToPadding = false
        setPadding(0, dp(2), 0, dp(8))
        setSelector(android.R.color.transparent)
        setOnItemClickListener { _, _, position, _ -> select(position) }
    }

    val root = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(10), dp(16), dp(10))

        // 顶部柔和拖手提示条
        addView(View(activity).apply {
            background = HostActionUi.pillDrawable(
                fillColor = HostActionUi.withAlpha(colors.secondaryText, 0x40),
                radiusPx = dp(2).toFloat(),
            )
        }, LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(10)
        })

        // 标题行
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label(18f, colors.primaryText).apply {
                text = "书架搜索"
                typeface = Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(iconAction(HostActionUi.refreshDrawable(colors.secondaryText, dp(18)), "刷新书架", refresh))
            addView(iconAction(HostActionUi.closeDrawable(colors.secondaryText, dp(18)), "关闭", close).apply {
                (layoutParams as? LinearLayout.LayoutParams)?.marginStart = dp(4)
            })
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })

        // 圆角胶囊搜索框
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = HostActionUi.pillDrawable(surfaceFill, surfaceStroke, dp(1).coerceAtLeast(1), dp(12).toFloat())
            setPaddingRelative(dp(12), 0, dp(6), 0)
            addView(ImageView(activity).apply {
                setImageDrawable(HostActionUi.searchDrawable(colors.secondaryText, dp(16)))
                scaleType = ImageView.ScaleType.CENTER
            }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
            addView(query, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(clearQueryButton, LinearLayout.LayoutParams(dp(30), dp(30)))
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(42)))

        // 横向筛选胶囊行
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(groupButton, LinearLayout.LayoutParams(WRAP_CONTENT, dp(32)))
            addView(tagButton, LinearLayout.LayoutParams(WRAP_CONTENT, dp(32)).apply {
                marginStart = dp(8)
            })
            addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
            addView(resetButton, LinearLayout.LayoutParams(WRAP_CONTENT, dp(32)))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(10)
        })

        addView(status, MATCH_PARENT, WRAP_CONTENT)
        addView(View(activity).apply {
            setBackgroundColor(colors.divider)
        }, MATCH_PARENT, dp(1).coerceAtLeast(1))
        addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    init {
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                clearQueryButton.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                mode = Mode.BOOKS
                render()
            }
        })
        query.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                true
            } else {
                false
            }
        }
    }

    fun message(text: String) {
        snapshot = null
        results = emptyList()
        mode = Mode.BOOKS
        groupButton.isEnabled = false
        tagButton.visibility = View.GONE
        resetButton.visibility = View.GONE
        status.text = text
        rows.notifyDataSetChanged()
    }

    fun show(data: ShelfSnapshot) {
        snapshot = data
        groups.retainAll(data.groups.toSet())
        tags.retainAll(data.tags.toSet())
        groupButton.isEnabled = data.groups.isNotEmpty()
        tagButton.visibility = if (data.tags.isNotEmpty()) View.VISIBLE else View.GONE
        tagButton.isEnabled = data.tags.isNotEmpty()
        render()
    }

    private fun toggle(filter: Mode) {
        hideKeyboard()
        mode = if (mode == filter) Mode.BOOKS else filter
        render()
    }

    private fun hideKeyboard() {
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(query.windowToken, 0)
    }

    private fun select(position: Int) {
        val data = snapshot ?: return
        when (mode) {
            Mode.BOOKS -> {
                results.getOrNull(position)?.let { detail(it.book.bookId) }
                return
            }
            Mode.GROUPS -> data.groups.getOrNull(position)?.let { if (!groups.add(it)) groups.remove(it) }
            Mode.TAGS -> data.tags.getOrNull(position)?.let { if (!tags.add(it)) tags.remove(it) }
        }
        render(scrollToTop = false)
    }

    private fun render(scrollToTop: Boolean = true) {
        val data = snapshot ?: return
        val keyword = query.text.toString().trim()
        results = data.matches.filter { it.matches(keyword, groups, tags) }

        val groupActive = mode == Mode.GROUPS || groups.isNotEmpty()
        groupButton.text = when {
            mode == Mode.GROUPS -> "完成 (${groups.size})"
            groups.isEmpty() -> "全部分组 ▾"
            groups.size == 1 -> "${groups.first().name} ▾"
            else -> "${groups.size} 个分组 ▾"
        }
        styleChip(groupButton, active = groupActive)

        val tagActive = mode == Mode.TAGS || tags.isNotEmpty()
        tagButton.text = when {
            mode == Mode.TAGS -> "完成 (${tags.size})"
            tags.isEmpty() -> "标签交集 ▾"
            tags.size == 1 -> "${tags.first()} ▾"
            else -> "${tags.size} 个标签 ▾"
        }
        styleChip(tagButton, active = tagActive)

        val hasFilter = keyword.isNotEmpty() || groups.isNotEmpty() || tags.isNotEmpty()
        resetButton.visibility = if (hasFilter) View.VISIBLE else View.GONE
        styleChip(resetButton, active = false)

        val total = data.matches.size
        status.text = when {
            mode == Mode.GROUPS -> "选择书架分组（多选为并集）· 匹配 ${results.size} / $total 本"
            mode == Mode.TAGS -> "选择书籍标签（多选为交集）· 匹配 ${results.size} / $total 本"
            data.groups.isEmpty() -> "本机暂无分组，请先同步书架"
            total == 0 -> "已同步到本机的书架中暂无书籍"
            results.isEmpty() -> "未找到匹配的书籍，试试更换关键词或重置筛选"
            else -> buildString {
                if (hasFilter) {
                    append("找到 ${results.size} / $total 本")
                } else {
                    append("本机已同步书架 · 共 $total 本")
                }
                if (data.tags.isNotEmpty() && data.withoutTags > 0) {
                    append("（${data.withoutTags} 本无本地标签）")
                }
            }
        }
        rows.notifyDataSetChanged()
        if (scrollToTop) list.setSelection(0)
    }

    private inner class Rows : BaseAdapter() {
        override fun getCount(): Int = when (mode) {
            Mode.BOOKS -> results.size
            Mode.GROUPS -> snapshot?.groups?.size ?: 0
            Mode.TAGS -> snapshot?.tags?.size ?: 0
        }

        override fun getItem(position: Int): Any = when (mode) {
            Mode.BOOKS -> results[position]
            Mode.GROUPS -> checkNotNull(snapshot).groups[position]
            Mode.TAGS -> checkNotNull(snapshot).tags[position]
        }

        override fun getItemId(position: Int) = position.toLong()

        override fun getViewTypeCount(): Int = 2

        override fun getItemViewType(position: Int): Int = if (mode == Mode.BOOKS) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = getItem(position)
            return if (item is ShelfMatch) {
                bindBookRow(item, convertView)
            } else {
                bindOptionRow(item, convertView)
            }
        }
    }

    private fun bindBookRow(match: ShelfMatch, convertView: View?): View {
        val holder = (convertView?.tag as? BookHolder) ?: createBookHolder()
        val keyword = query.text.toString().trim()
        holder.title.text = highlightMatch(match.book.title, keyword, colors.accentText)

        val author = match.book.author?.takeIf { it.isNotBlank() } ?: "未知作者"
        val words = formatWordCount(match.book.totalWordCount)
        val meta = if (words != null) "$author · $words" else author
        holder.meta.text = highlightMatch(meta, keyword, colors.accentText)

        val chapter = match.book.lastReadChapter
        if (chapter != null) {
            holder.chapter.visibility = View.VISIBLE
            holder.chapter.text = "上次读到：$chapter"
        } else {
            holder.chapter.visibility = View.GONE
        }

        holder.badges.removeAllViews()
        val groupBadges = match.groups.take(3)
        for (g in groupBadges) {
            holder.badges.addView(smallBadge(g.name, accent = false))
        }
        for (t in match.tags.take(3)) {
            holder.badges.addView(smallBadge("#$t", accent = true))
        }
        holder.badges.visibility = if (holder.badges.childCount > 0) View.VISIBLE else View.GONE
        return holder.root
    }

    private fun bindOptionRow(item: Any, convertView: View?): View {
        val holder = (convertView?.tag as? OptionHolder) ?: createOptionHolder()
        val selected = (item is ShelfGroup && item in groups) || (item is String && item in tags)
        val title = if (item is ShelfGroup) item.name else item.toString()
        holder.label.text = title
        holder.label.setTextColor(if (selected) colors.accentText else colors.primaryText)
        holder.label.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        holder.check.text = if (selected) "✓" else ""
        holder.check.setTextColor(colors.accentText)
        holder.card.background = HostActionUi.ripplePillDrawable(
            fillColor = if (selected) chipActiveFill else Color.TRANSPARENT,
            rippleColor = rippleColor,
            radiusPx = dp(10).toFloat(),
            strokeColor = if (selected) chipActiveStroke else Color.TRANSPARENT,
            strokeWidthPx = if (selected) dp(1).coerceAtLeast(1) else 0,
        )
        return holder.root
    }

    private class BookHolder(
        val root: LinearLayout,
        val title: TextView,
        val meta: TextView,
        val chapter: TextView,
        val badges: LinearLayout,
    )

    private fun createBookHolder(): BookHolder {
        val title = label(15.5f, colors.primaryText).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val meta = label(12.5f, colors.secondaryText).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val chapter = label(12f, colors.tertiaryText).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val badges = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, rippleColor, dp(10).toFloat())
            setPadding(dp(6), dp(10), dp(6), dp(10))
            addView(title, MATCH_PARENT, WRAP_CONTENT)
            addView(meta, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(3) })
            addView(chapter, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(2) })
            addView(badges, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(content, MATCH_PARENT, WRAP_CONTENT)
            addView(View(activity).apply {
                setBackgroundColor(HostActionUi.withAlpha(colors.divider, 0xB0))
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1).coerceAtLeast(1)).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            })
        }
        val holder = BookHolder(root, title, meta, chapter, badges)
        root.tag = holder
        return holder
    }

    private class OptionHolder(
        val root: FrameLayout,
        val card: LinearLayout,
        val label: TextView,
        val check: TextView,
    )

    private fun createOptionHolder(): OptionHolder {
        val label = label(15f, colors.primaryText).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val check = label(15f, colors.accentText).apply {
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(11), dp(12), dp(11))
            addView(label, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(check, LinearLayout.LayoutParams(dp(22), WRAP_CONTENT))
        }
        val root = FrameLayout(activity).apply {
            setPadding(0, dp(3), 0, dp(3))
            addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val holder = OptionHolder(root, card, label, check)
        root.tag = holder
        return holder
    }

    private fun smallBadge(text: String, accent: Boolean): TextView = label(11f, if (accent) colors.accentText else colors.secondaryText).apply {
        this.text = text
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        background = HostActionUi.pillDrawable(
            fillColor = if (accent) chipActiveFill else surfaceFill,
            radiusPx = dp(6).toFloat(),
        )
        setPadding(dp(7), dp(2), dp(7), dp(2))
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginEnd = dp(6)
        }
    }

    private fun filterChip(text: String, onClick: () -> Unit): TextView = label(12.5f, colors.primaryText).apply {
        this.text = text
        gravity = Gravity.CENTER
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = dp(132)
        setPadding(dp(12), 0, dp(12), 0)
        isClickable = true
        isFocusable = true
        styleChip(this, active = false)
        setOnClickListener { onClick() }
    }

    private fun styleChip(chip: TextView, active: Boolean) {
        chip.setTextColor(if (active) colors.accentText else colors.primaryText)
        chip.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        chip.background = HostActionUi.ripplePillDrawable(
            fillColor = if (active) chipActiveFill else surfaceFill,
            rippleColor = rippleColor,
            radiusPx = dp(16).toFloat(),
            strokeColor = if (active) chipActiveStroke else surfaceStroke,
            strokeWidthPx = dp(1).coerceAtLeast(1),
        )
    }

    private fun iconAction(drawable: HostActionUi.TintableGlyphDrawable, desc: String, onClick: () -> Unit): FrameLayout =
        FrameLayout(activity).apply {
            contentDescription = desc
            isClickable = true
            isFocusable = true
            background = HostActionUi.ripplePillDrawable(surfaceFill, rippleColor, dp(17).toFloat())
            addView(ImageView(activity).apply {
                setImageDrawable(drawable)
                scaleType = ImageView.ScaleType.CENTER
            }, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        }

    private fun highlightMatch(text: String, keyword: String, color: Int): CharSequence {
        if (keyword.isEmpty()) return text
        val lowerText = text.lowercase(Locale.ROOT)
        val lowerKey = keyword.lowercase(Locale.ROOT)
        var start = lowerText.indexOf(lowerKey)
        if (start < 0) return text
        val builder = SpannableStringBuilder(text)
        while (start >= 0) {
            val end = (start + keyword.length).coerceAtMost(text.length)
            builder.setSpan(ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            builder.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            start = lowerText.indexOf(lowerKey, end)
        }
        return builder
    }

    private fun formatWordCount(words: Long): String? = when {
        words <= 0L -> null
        words >= 10_000L -> String.format(Locale.US, "%.1f万字", words / 10_000.0)
        else -> "${words}字"
    }

    private fun label(sizeSp: Float, color: Int): TextView = TextView(activity).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        includeFontPadding = false
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).roundToInt()
}
