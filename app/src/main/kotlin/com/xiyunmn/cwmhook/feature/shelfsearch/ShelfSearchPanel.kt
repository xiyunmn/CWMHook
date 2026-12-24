package com.xiyunmn.cwmhook.feature.shelfsearch

import android.app.Activity
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.host.bookshelf.ShelfGroup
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
    private val query = EditText(activity).apply {
        hint = "书名或作者"
        textSize = 16f
        inputType = InputType.TYPE_CLASS_TEXT
        setSingleLine()
        setTextColor(colors.primaryText)
        setHintTextColor(colors.secondaryText)
    }
    private val groupButton = action("全部分组") { toggle(Mode.GROUPS) }
    private val tagButton = action("标签交集") { toggle(Mode.TAGS) }
    private val status = label(13f, colors.secondaryText)
    private val rows = Rows()
    private val list = ListView(activity).apply {
        adapter = rows
        dividerHeight = 0
        setOnItemClickListener { _, _, position, _ -> select(position) }
    }

    val root = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(6), dp(16), dp(10))
        addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(18f, colors.primaryText).apply {
                text = "书架搜索"
                setTypeface(typeface, Typeface.BOLD)
            }, weighted())
            addView(action("刷新", refresh))
            addView(action("关闭", close))
        }, MATCH_PARENT, WRAP_CONTENT)
        addView(query, MATCH_PARENT, WRAP_CONTENT)
        addView(LinearLayout(activity).apply {
            addView(groupButton, weighted())
            addView(tagButton, weighted())
            addView(action("重置") {
                groups.clear()
                tags.clear()
                mode = Mode.BOOKS
                query.text.clear()
                render()
            })
        }, MATCH_PARENT, WRAP_CONTENT)
        addView(status, MATCH_PARENT, WRAP_CONTENT)
        addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    init {
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                mode = Mode.BOOKS
                render()
            }
        })
    }

    fun message(text: String) {
        snapshot = null
        results = emptyList()
        mode = Mode.BOOKS
        groupButton.isEnabled = false
        tagButton.isEnabled = false
        status.text = text
        rows.notifyDataSetChanged()
    }

    fun show(data: ShelfSnapshot) {
        snapshot = data
        groups.retainAll(data.groups.toSet())
        tags.retainAll(data.tags.toSet())
        groupButton.isEnabled = data.groups.isNotEmpty()
        tagButton.isEnabled = data.tags.isNotEmpty()
        render()
    }

    private fun toggle(filter: Mode) {
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(query.windowToken, 0)
        mode = if (mode == filter) Mode.BOOKS else filter
        render()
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
        groupButton.text = when {
            mode == Mode.GROUPS -> "完成 · ${groups.size}"
            groups.isEmpty() -> "全部分组 ▾"
            groups.size == 1 -> "${groups.first().name} ▾"
            else -> "${groups.size} 个分组 ▾"
        }
        tagButton.text = when {
            mode == Mode.TAGS -> "完成 · ${tags.size}"
            tags.isEmpty() -> "标签交集 ▾"
            tags.size == 1 -> "${tags.first()} ▾"
            else -> "${tags.size} 个标签 ▾"
        }
        val count = "${results.size} / ${data.matches.size} 本"
        status.text = when {
            mode == Mode.GROUPS -> "可多选分组，不选即全部 · $count"
            mode == Mode.TAGS -> "同时包含所选标签 · $count"
            data.groups.isEmpty() -> "本机暂无分组，请先同步书架"
            data.matches.isEmpty() -> "已同步到本机的书架中暂无书籍"
            else -> buildString {
                append("已同步到本机的书架 · ").append(count)
                if (data.withoutTags > 0) append(" · ${data.withoutTags} 本无本地标签")
                if (results.isEmpty()) append("\n没有匹配的书，试试更换关键词或重置筛选")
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

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? TextView ?: label(16f, colors.primaryText).apply {
                minHeight = dp(46)
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 4
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(4), dp(9), dp(4), dp(9))
            }
            val item = getItem(position)
            val selected = (item is ShelfGroup && item in groups) || (item is String && item in tags)
            row.setTextColor(if (selected) colors.accentText else colors.primaryText)
            val mark = if (selected) "✓  " else "○  "
            row.text = when (item) {
                is ShelfMatch -> bookText(item)
                is ShelfGroup -> mark + item.name
                else -> mark + item
            }
            return row
        }
    }

    private fun bookText(match: ShelfMatch) = SpannableStringBuilder(match.book.title).apply {
        val start = length
        append("\n").append(match.book.author?.takeIf { it.isNotBlank() } ?: "未知作者")
        append(" · ").append(match.groups.joinToString("、") { it.name })
        if (match.tags.isNotEmpty()) append("\n").append(match.tags.joinToString("  "))
        setSpan(ForegroundColorSpan(colors.secondaryText), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(RelativeSizeSpan(0.82f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun label(size: Float, color: Int) = TextView(activity).apply {
        textSize = size
        setTextColor(color)
    }

    private fun action(name: String, click: () -> Unit) = label(14f, colors.accentText).apply {
        text = name
        gravity = Gravity.CENTER
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(9), 0, dp(9), 0)
        minHeight = dp(44)
        isFocusable = true
        setOnClickListener { click() }
    }

    private fun weighted() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
}
