package com.xiyunmn.cwmhook.feature.advancedsearch

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import kotlin.math.ceil

internal class AdvancedSearchTags(
    private val ui: AdvancedSearchViews,
    private val draft: AdvancedSearchDraft,
    private val retry: () -> Unit,
) {
    private val header = ui.column()
    private val chosen = ui.row()
    private val groups = ui.row()
    private val scrollingHeader = ui.column()
    private val content = ui.column()
    private val rows = TagRows()
    private val scroll: ListView = object : ListView(ui.activity) {
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w != oldw && w > 0) rows.arrange(w, reset = false)
            if (firstVisiblePosition == 0 && (oldh == 0 || h < oldh) && header.parent === scrollingHeader) {
                showMatches()
            }
        }
    }
    private val empty = ui.label("", ink = ui.colors.secondaryText)
    private val status = ui.action("") { retry() }
    private val custom: TextView = ui.action("") {
        val tag = SearchTag(draft.tagText.trim(), TagType.IMPRESSION)
        if (tag.name.isNotEmpty() && tag.name != "[]" && tag !in catalog) {
            toggle(tag)
        }
    }
    private val modes = mutableListOf<TextView>()
    private val rules = mutableListOf<TextView>()
    private val ruleRow = ui.row()
    private val hint = ui.label("", 12, ui.colors.secondaryText)
    private val selection = ui.strip(chosen)
    private var catalog = emptyList<SearchTag>()
    private var typed = emptyMap<String, SearchTag>()
    private var state: AdvancedSearchState? = null
    private var ambiguous = emptySet<String>()
    private val query get() = draft.query
    private val selected get() = query.selectedTags

    // 矮窗口内让已选条和分组随标签一起滚动，避免键盘挤掉全部候选。
    val view: LinearLayout = object : LinearLayout(ui.activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val compact = MeasureSpec.getSize(heightMeasureSpec) < ui.dp(295)
            if (compact && header.parent === this) {
                removeView(header)
                scrollingHeader.addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                custom.maxLines = 1
                custom.ellipsize = TextUtils.TruncateAt.MIDDLE
            } else if (!compact && header.parent === scrollingHeader) {
                scrollingHeader.removeView(header)
                addView(header, 1, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                custom.maxLines = 2
                custom.ellipsize = TextUtils.TruncateAt.END
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    init {
        with(ui) {
            view.orientation = LinearLayout.VERTICAL
            view.pad(12, 5)
            val search = input(draft.tagText, "查找标签") {
                draft.tagText = it
                filter(reset = true)
            }
            val top = column().apply {
                addView(searchBox(search) { hideKeyboard(view) }, MATCH_PARENT, WRAP_CONTENT)
                val bar = segmentBar()
                for (mode in TagMode.entries) {
                    val button = action("${mode.symbol}  ${mode.label}") {
                        draft.tagMode = mode
                        refreshMode()
                    }
                    button.contentDescription = mode.label
                    modes.add(button)
                    bar.addView(button, flex())
                }
                addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(7) })
            }
            view.addView(top, MATCH_PARENT, WRAP_CONTENT)
            ruleRow.addView(label("包含条件", ink = colors.secondaryText), flex())
            val ruleBar = segmentBar()
            for (all in listOf(true, false)) {
                val rule = action(if (all) "全部符合" else "任一符合") {
                    draft.query = query.copy(matchAllTags = all)
                    refreshMode()
                }
                rules.add(rule)
                ruleBar.addView(rule, flex())
            }
            ruleRow.addView(ruleBar, flex().apply { weight = 2f })
            ruleRow.pad(0, 5)
            header.addView(ruleRow, MATCH_PARENT, WRAP_CONTENT)
            header.addView(hint.apply { pad(4, 6) }, MATCH_PARENT, WRAP_CONTENT)
            val names = listOf("全部", "已选", "相关", "热门") + TagType.entries.map { it.label }
            for (name in names) {
                groups.addView(action(name) {
                    val previous = names.indexOf(draft.tagGroup)
                    if (previous >= 0) (groups.getChildAt(previous) as TextView).selectTab(false)
                    draft.tagGroup = name
                    (groups.getChildAt(names.indexOf(name)) as TextView).selectTab(true)
                    filter(reset = true)
                }.apply {
                    textSize = 13f
                    minWidth = dp(43)
                    pad(7, 0)
                    selectTab(name == draft.tagGroup)
                })
            }
            header.addView(selection, MATCH_PARENT, WRAP_CONTENT)
            header.addView(strip(groups).apply { pad(0, 3) }, MATCH_PARENT, WRAP_CONTENT)
            view.addView(header, MATCH_PARENT, WRAP_CONTENT)
            content.addView(status, MATCH_PARENT, WRAP_CONTENT)
            content.addView(empty.apply { pad(0, 12) }, MATCH_PARENT, WRAP_CONTENT)
            content.addView(custom.apply { maxLines = 2 }, MATCH_PARENT, WRAP_CONTENT)
            scroll.divider = null
            scroll.dividerHeight = 0
            scroll.selector = ColorDrawable(Color.TRANSPARENT)
            scroll.setItemsCanFocus(true)
            scroll.addHeaderView(scrollingHeader, null, false)
            scroll.addHeaderView(content, null, false)
            scroll.adapter = rows
            view.addView(scroll, remaining())
        }
    }

    // 查找时跳过随列表滚动的已选条，保留提示和自定义作品印象入口。向上滚动仍可编辑已选项。
    private fun showMatches() {
        val editing = draft.tagText.isNotBlank() || ui.keyboardVisible(scroll)
        val skipHeader = header.parent === scrollingHeader && editing
        scroll.setSelectionFromTop(if (skipHeader) 1 else 0, 0)
    }

    fun update(snapshot: AdvancedSearchState) = with(ui) {
        val old = state
        state = snapshot
        val catalogChanged = old == null || old.tags != snapshot.tags ||
            old.relatedTags != snapshot.relatedTags || old.hotTags != snapshot.hotTags
        if (!catalogChanged && old?.metadataLoading == snapshot.metadataLoading &&
            old.metadataError == snapshot.metadataError
        ) return@with
        status.showIf(snapshot.metadataLoading || snapshot.metadataError != null)
        status.isEnabled = !snapshot.metadataLoading
        status.text = if (snapshot.metadataLoading) "正在加载标签…" else "标签加载不完整，点击重试"
        if (catalogChanged) rebuild(snapshot) else filter(reset = false)
    }

    private fun rebuild(snapshot: AdvancedSearchState) {
        val known = (snapshot.relatedTags + snapshot.hotTags + snapshot.tags + selected).distinct()
        val types = known.filter { it.type != TagType.UNKNOWN }.groupBy { it.name }
        typed = types.filterValues { it.size == 1 }.mapValues { it.value.single() }
        val previous = ambiguous
        ambiguous = types.filterValues { it.size > 1 }.keys
        catalog = known.filter { it.type != TagType.UNKNOWN || it.name !in types }
        if (chosen.childCount == 0 || previous != ambiguous) refreshSelection()
        filter(reset = false)
    }

    private fun display(tag: SearchTag): String =
        if (tag.name in ambiguous) "${tag.name} · ${tag.type.label}" else tag.name

    private fun resolve(tag: SearchTag): SearchTag =
        if (tag.type == TagType.UNKNOWN) typed[tag.name] ?: tag else tag

    private fun toggle(tag: SearchTag, remove: Boolean = false) {
        draft.toggleTag(tag, remove, ::resolve)
        refreshSelection()
        if (tag !in catalog && !remove) state?.let(::rebuild) else filter(reset = false)
    }

    private fun refreshMode() = with(ui) {
        for (mode in TagMode.entries) modes[mode.ordinal].selectSegment(mode == draft.tagMode, mode)
        rules[0].selectSegment(query.matchAllTags)
        rules[1].selectSegment(!query.matchAllTags)
        val showRule = draft.tagMode == TagMode.INCLUDE && query.includeTags.size > 1
        ruleRow.showIf(showRule)
        hint.showIf(!showRule)
        hint.text = when (draft.tagMode) {
            TagMode.INCLUDE -> "仅保留包含所选标签的作品"
            TagMode.PREFER -> "按匹配程度排序时，命中的标签越多，排名越靠前"
            TagMode.EXCLUDE -> "排除含有任一所选标签的作品"
        }
    }

    private fun refreshSelection() = with(ui) {
        refreshMode()
        chosen.removeAllViews()
        val active = selected.distinctTags()
        selection.showIf(active.isNotEmpty())
        for (tag in active) {
            val mode = query.modeOf(tag) ?: continue
            val title = display(tag)
            chosen.append(chip("${mode.symbol} $title  ×", true, mode) { toggle(tag, remove = true) }.apply {
                maxWidth = dp(240)
                ellipsize = TextUtils.TruncateAt.MIDDLE
                contentDescription = "移除${mode.label}条件，$title"
            })
        }
    }

    private fun filter(reset: Boolean) = with(ui) {
        val snapshot = state ?: return@with
        val term = draft.tagText.trim()
        val subset = when (draft.tagGroup) {
            "相关" -> snapshot.relatedTags
            "热门" -> snapshot.hotTags
            else -> null
        }?.mapTo(hashSetOf(), ::resolve)
        val selectedModes = selected.associate { resolve(it) to query.modeOf(it) }
        val chosenOnly = draft.tagGroup == "已选"
        val source = if (chosenOnly) selected.distinctTags().map(::resolve) else catalog
        val choices = buildList {
            for (tag in source) {
                if (!tag.name.contains(term, ignoreCase = true)) continue
                if (subset != null) {
                    if (tag !in subset) continue
                } else if (!chosenOnly && draft.tagGroup != "全部" && draft.tagGroup != tag.type.label) continue
                val mode = selectedModes[tag]
                val prefix = if (mode == null) "" else "${mode.symbol} "
                add(Choice(tag, prefix + display(tag), mode))
            }
        }
        // 旧作品印象没有全量目录，允许按完整名称补选。只在用户明确点击后加入草稿。
        val addImpression = term.isNotEmpty() && term != "[]" && !snapshot.metadataLoading &&
            ((draft.tagGroup == "全部" && choices.isEmpty()) || draft.tagGroup == TagType.IMPRESSION.label) &&
            catalog.none { it.name == term && (draft.tagGroup == "全部" || it.type == TagType.IMPRESSION) }
        custom.showIf(addImpression)
        if (addImpression) custom.text = "添加「$term」为作品印象"
        empty.showIf(choices.isEmpty() && !snapshot.metadataLoading && !addImpression)
        empty.text = if (draft.tagGroup == "已选" && term.isEmpty()) "尚未选择标签" else "这一组没有匹配的标签"
        rows.submit(choices, reset)
    }

    private data class Choice(val tag: SearchTag, val title: String, val mode: TagMode?)

    /** 仅计算换行位置。实际胶囊由 ListView 在可见行内创建和复用。 */
    private inner class TagRows : BaseAdapter() {
        private val sample = ui.chip("") {}
        private val widths = mutableMapOf<String, Int>()
        private val gap = ui.dp(7)
        private var choices = emptyList<Choice>()
        private var lines = emptyList<List<Choice>>()

        fun submit(next: List<Choice>, reset: Boolean) {
            if (choices == next) {
                if (reset) showMatches()
                return
            }
            choices = next
            if (scroll.width > 0) arrange(scroll.width, reset)
        }

        fun arrange(width: Int, reset: Boolean) {
            val first = scroll.firstVisiblePosition
            val offset = scroll.getChildAt(0)?.top ?: 0
            val anchor = lines.getOrNull(first - scroll.headerViewsCount)?.firstOrNull()?.tag
            val next = mutableListOf<List<Choice>>()
            var start = 0
            var used = 0
            for ((index, item) in choices.withIndex()) {
                val size = widths.getOrPut(item.title) {
                    ceil(sample.paint.measureText(item.title)).toInt() +
                        sample.compoundPaddingLeft + sample.compoundPaddingRight
                }
                if (index > start && used + gap + size > width) {
                    next.add(choices.subList(start, index))
                    start = index
                    used = 0
                }
                used += if (index == start) size else gap + size
            }
            if (start < choices.size) next.add(choices.subList(start, choices.size))
            lines = next
            notifyDataSetChanged()
            if (reset) {
                showMatches()
            } else if (anchor != null) {
                val row = lines.indexOfFirst { line -> line.any { it.tag == anchor } }
                if (row >= 0 && row + scroll.headerViewsCount != first) {
                    scroll.setSelectionFromTop(row + scroll.headerViewsCount, offset)
                }
            }
        }

        override fun getCount() = lines.size
        override fun getItem(position: Int) = lines[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun isEnabled(position: Int) = false
        override fun areAllItemsEnabled() = false

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? TagRow ?: TagRow()
            row.bind(lines[position])
            return row
        }

        private inner class TagRow : LinearLayout(ui.activity) {
            private var items = emptyList<Choice>()

            init {
                setPadding(0, 0, 0, gap)
            }

            fun bind(line: List<Choice>) = with(ui) {
                while (childCount < line.size) {
                    val index = childCount
                    val chip = chip("") { items.getOrNull(index)?.let { toggle(it.tag) } }
                    addView(chip, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                        if (index > 0) marginStart = gap
                    })
                }
                for (index in 0 until childCount) {
                    val button = getChildAt(index) as TextView
                    val item = line.getOrNull(index)
                    button.showIf(item != null)
                    if (item == null || item == items.getOrNull(index)) continue
                    button.text = item.title
                    button.contentDescription = item.mode?.let { it.label + "，" + display(item.tag) } ?: display(item.tag)
                    button.mark(item.mode != null, item.mode ?: TagMode.INCLUDE)
                }
                items = line
            }
        }
    }
}
