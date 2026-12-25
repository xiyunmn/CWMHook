package com.xiyunmn.cwmhook.feature.advancedsearch

import android.app.DatePickerDialog
import android.graphics.Rect
import android.text.InputType
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate
import java.time.ZoneId

internal class AdvancedSearchFilters(
    private val ui: AdvancedSearchViews,
    private val draft: AdvancedSearchDraft,
    val group: SearchGroup,
    private var state: AdvancedSearchState,
    private val retryMetadata: () -> Unit,
    cancel: () -> Unit,
    apply: () -> Unit,
) {
    private var query: AdvancedSearchQuery
        get() = draft.query
        set(value) {
            draft.query = value
            message.visibility = View.GONE
        }

    private val body = ui.column()
    private val scroll = object : ScrollView(ui.activity) {
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            if (changed) (findFocus() as? EditText)?.revealInput()
        }
    }
    private val controls = ui.row()
    private val message = ui.label("", 12, ui.negative)
    private var renderedSection = draft.section
    private var renderedMetric = draft.metric
    private var picker: DatePickerDialog? = null
    private var tags: AdvancedSearchTags? = null
    private var refreshCategoryChoices: (() -> Unit)? = null
    private val root = object : LinearLayout(ui.activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = MeasureSpec.getSize(heightMeasureSpec)
            // 极矮横屏至少保留一行输入。标签页还要容纳查找框及候选，收键盘后恢复操作栏。
            val minimum = ui.dp(if (group == SearchGroup.TAGS) 198 else 102)
            val errorHeight = if (message.visibility == View.VISIBLE) {
                message.measure(widthMeasureSpec, MeasureSpec.UNSPECIFIED)
                message.measuredHeight
            } else 0
            val showControls = available >= minimum + errorHeight || !ui.keyboardVisible(this)
            with(ui) { controls.showIf(showControls) }
            // 保留一部分原列表。小窗口及输入法弹起时优先让出面板操作空间。
            val limit = if (available < ui.dp(480)) available else minOf(available - ui.dp(96), ui.dp(512))
            val spec = if (group == SearchGroup.TAGS) {
                // 首次打开还没有书目。把空白留给标签，已有结果时仍可看到下方列表。
                val height = if (state.pages == 0) available else minOf(limit, ui.dp(504))
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
            } else {
                MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST)
            }
            super.onMeasure(widthMeasureSpec, spec)
        }
    }
    val view: View get() = root

    init {
        with(ui) {
            root.orientation = LinearLayout.VERTICAL
            root.isClickable = true
            root.setBackgroundColor(colors.mainBackground)
            root.elevation = dp(5).toFloat()
            scroll.addView(body, MATCH_PARENT, WRAP_CONTENT)
            root.addView(scroll, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
            message.pad(14, 4)
            message.showIf(false)
            root.addView(message, MATCH_PARENT, WRAP_CONTENT)
            controls.apply {
                setBackgroundColor(colors.rowBackground)
                pad(10, 7)
                addView(action("取消", colors.secondaryText, cancel))
                addView(action("重置本项", colors.primaryText) {
                    hideKeyboard(root)
                    draft.reset(group)
                    message.showIf(false)
                    render()
                })
                addView(primary("完成", apply), flex().apply { marginStart = dp(10) })
            }
            root.addView(controls, MATCH_PARENT, WRAP_CONTENT)
        }
        render()
    }

    fun update(snapshot: AdvancedSearchState) {
        val changed = state.categories != snapshot.categories || state.bookSources != snapshot.bookSources ||
            state.metadataLoading != snapshot.metadataLoading || state.metadataError != snapshot.metadataError
        state = snapshot
        if (changed) refreshCategoryChoices?.invoke()
        tags?.update(snapshot)
    }

    fun error(text: String) {
        // 校验会把草稿切到出错项。同一项只更新提示，保留原输入框、选区和滚动位置。
        val metricChanged = draft.section == FilterSection.METRIC && renderedMetric != draft.metric
        if (group == SearchGroup.FILTER && (renderedSection != draft.section || metricChanged)) {
            ui.hideKeyboard(root)
            render()
        }
        message.text = text
        message.visibility = View.VISIBLE
    }

    fun close() {
        picker?.dismiss()
        picker = null
    }

    private fun EditText.revealInput() {
        val bounds = Rect()
        getDrawingRect(bounds)
        requestRectangleOnScreen(bounds, true)
    }

    private fun render(resetScroll: Boolean = true): Unit = with(ui) {
        body.removeAllViews()
        body.pad(14, 10)
        if (resetScroll) scroll.scrollTo(0, 0)
        when (group) {
            SearchGroup.SCOPE -> scope()
            SearchGroup.CATEGORY -> categories()
            SearchGroup.TAGS -> {
                tags?.let { root.removeView(it.view) }
                scroll.showIf(false)
                val panel = AdvancedSearchTags(ui, draft, retryMetadata)
                tags = panel
                root.addView(panel.view, 0, remaining())
                panel.update(state)
            }
            SearchGroup.FILTER -> filters()
            SearchGroup.ORDER -> sort()
        }
    }

    private fun title(text: String) = with(ui) {
        body.addView(label(text, 14, bold = true).apply {
            setPadding(0, if (body.childCount == 0) 0 else dp(15), 0, dp(8))
        })
    }

    private fun <T> options(
        choices: List<Pair<T, String>>,
        active: (T) -> Boolean,
        parent: LinearLayout = body,
        change: (T) -> Unit,
    ): () -> Unit = with(ui) {
        val flow = flow()
        val buttons = mutableListOf<Pair<T, TextView>>()
        val refresh = {
            buttons.forEach { (value, button) ->
                val selected = active(value)
                if (button.isSelected != selected) button.mark(selected)
            }
        }
        for ((value, title) in choices) {
            val button = chip(title, active(value)) {
                change(value)
                refresh()
            }
            buttons.add(value to button)
            flow.addView(button)
        }
        parent.addView(flow, MATCH_PARENT, WRAP_CONTENT)
        refresh
    }

    private fun scope() = with(ui) {
        title("搜索范围 · 可多选")
        val all = SearchField.entries.toSet()
        options(
            listOf(null to "全部") + SearchField.entries.map { it to it.label },
            { if (it == null) query.fields == all else it in query.fields },
        ) { field ->
            val fields = query.fields
            query = query.copy(fields = when {
                field == null -> all
                field in fields -> fields - field
                else -> fields + field
            })
        }
        title("匹配方式")
        options(listOf(false to "包含", true to "完全一致"), { query.exact == it }) {
            query = query.copy(exact = it)
        }
        title("排除词")
        body.addView(input(draft.omitted, "多个词用空格或逗号分隔") {
            draft.omitted = it
            message.showIf(false)
        }, MATCH_PARENT, WRAP_CONTENT)
        title("最新章节")
        body.addView(input(query.chapterTitle, "章名包含") {
            query = query.copy(chapterTitle = it)
        }, MATCH_PARENT, WRAP_CONTENT)
        title("书籍 ID · 仅筛选已查作品")
        body.addView(input(query.bookId, "输入完整 ID，可搭配书名缩小范围", InputType.TYPE_CLASS_NUMBER) {
            query = query.copy(bookId = it)
        }, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun categories() = with(ui) {
        title("作品分类")
        val catalog = column()
        body.addView(catalog, MATCH_PARENT, WRAP_CONTENT)
        categoryRow("作品类型", false to "小说", true to "漫画", { query.comic }) {
            query = query.copy(comic = it)
        }
        categoryRow("我的书架", true to "已在架", false to "未在架", { query.inShelf }) {
            query = query.copy(inShelf = it)
        }
        categoryRow("作者类型", true to "原创作者", false to "UP主", { query.originalAuthor }) {
            query = query.copy(originalAuthor = it)
        }
        title("首发来源")
        val sources = column()
        var markSource: () -> Unit = {}
        val sourceInput = input(query.bookSource, "手填完整来源名称") {
            query = query.copy(bookSource = it)
            markSource()
        }
        sourceInput.addOnLayoutChangeListener { _, _, top, _, _, _, oldTop, _, _ ->
            if (top != oldTop && sourceInput.hasFocus()) sourceInput.revealInput()
        }
        body.addView(sources, MATCH_PARENT, WRAP_CONTENT)
        body.addView(sourceInput, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(7) })

        // 补查会带回新的来源，只更新选项，保留手填框、光标和输入法状态。
        refreshCategoryChoices = {
            catalog.removeAllViews()
            val choices = (state.categories + listOfNotNull(query.category)).distinctBy { it.id }
            options(listOf(null to "不限") + choices.map { it to it.name }, { it?.id == query.category?.id }, catalog) {
                query = query.copy(category = it)
            }
            if (state.metadataLoading && state.categories.isEmpty()) {
                catalog.addView(label("正在加载分类…", ink = colors.secondaryText).apply { pad(0, 6) })
            } else if (!state.metadataLoading && (state.categories.isEmpty() || state.metadataError != null)) {
                catalog.addView(action("分类或标签加载不完整，重试", negative, retryMetadata))
            }
            sources.removeAllViews()
            val names = state.bookSources.map(::normalizeBookSource).filter(String::isNotBlank).distinct()
            markSource = options(
                listOf("" to "不限") + names.map { it to it },
                { normalizeBookSource(query.bookSource) == it }, sources,
            ) { name ->
                hideKeyboard(root)
                sourceInput.setText(name)
                sourceInput.setSelection(sourceInput.length())
            }
        }
        refreshCategoryChoices?.invoke()
    }

    private fun categoryRow(
        name: String,
        first: Pair<Boolean, String>,
        second: Pair<Boolean, String>,
        current: () -> Boolean?,
        change: (Boolean?) -> Unit,
    ) = with(ui) {
        val controls = column()
        options(listOf(null to "不限", first, second), { current() == it }, controls, change)
        body.addView(row().apply {
            addView(label(name, 14, bold = true))
            addView(controls, flex().apply { marginStart = dp(12) })
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
    }

    private fun sort() = with(ui) {
        title("站内排序")
        options(SearchOrder.entries.map { it to it.label }, { query.order == it }) {
            query = query.copy(order = it)
        }
        title("已查作品排序")
        val orders = LocalOrder.entries.filterNot { it.byMetric }.map { it to it.label }
        options(orders, { query.localOrder == it }) {
            query = query.copy(localOrder = it, sortMetric = SearchMetric.CHAPTERS)
            render(resetScroll = false)
        }
        title("按数值排序")
        val direction = segmentBar()
        var selected = query.localOrder.takeIf { it.byMetric }
        lateinit var openChoices: () -> Unit
        val buttons = mutableMapOf<LocalOrder, TextView>()
        for (order in listOf(LocalOrder.METRIC_DESC, LocalOrder.METRIC_ASC)) {
            val name = if (order == LocalOrder.METRIC_DESC) "↓ 从高到低" else "↑ 从低到高"
            val button = action(name) {
                selected = order
                buttons.forEach { (value, item) -> item.selectSegment(value == order) }
                // 先点方向时引导选择指标，避免无意间按章节数排序。
                if (query.localOrder.byMetric) query = query.copy(localOrder = order) else openChoices()
            }
            button.selectSegment(selected == order)
            buttons[order] = button
            direction.addView(button, flex())
        }
        openChoices = metricPicker(query.sortMetric.takeIf { selected != null }, direction) {
            query = query.copy(sortMetric = it, localOrder = selected ?: LocalOrder.METRIC_DESC)
        }
    }

    private fun filters() = with(ui) {
        renderedSection = draft.section
        renderedMetric = draft.metric
        val tabs = row()
        for (section in FilterSection.entries) {
            val tab = chip(section.title, draft.section == section) {
                if (draft.section != section) {
                    hideKeyboard(root)
                    draft.section = section
                    message.showIf(false)
                    render()
                }
            }
            tab.pad(2, 5)
            tabs.addView(tab, flex().apply { if (tabs.childCount > 0) marginStart = dp(6) })
        }
        body.addView(tabs, MATCH_PARENT, WRAP_CONTENT)
        when (draft.section) {
            FilterSection.BASIC -> basic()
            FilterSection.DATE -> dates()
            FilterSection.METRIC -> metrics()
        }
    }

    private fun basic() {
        title("连载状态")
        options(listOf(null to "不限", false to "连载中", true to "已完结"), { query.finished == it }) {
            query = query.copy(finished = it)
        }
        title("付费状态")
        options(listOf(null to "不限", false to "免费", true to "VIP"), { query.paid == it }) {
            query = query.copy(paid = it)
        }
        words()
    }

    private fun metricPicker(
        metric: SearchMetric?,
        trailing: View,
        choose: (SearchMetric) -> Unit,
    ): () -> Unit = with(ui) {
        val choices = column().apply { showIf(false) }
        val field = row()
        val name = metric?.label ?: "选择指标"
        lateinit var selector: TextView
        fun expand(open: Boolean) {
            if (open) hideKeyboard(root)
            if (open && choices.childCount == 0) {
                for (group in SearchMetric.entries.chunked(3)) {
                    val line = row()
                    for (item in group) {
                        val button = action(item.label) {
                            choose(item)
                            render(resetScroll = false)
                        }.apply {
                            metricField(item == metric)
                            textSize = 13f
                            pad(3, 6)
                            minHeight = dp(42)
                        }
                        line.addView(button, flex().apply { if (line.childCount > 0) marginStart = dp(7) })
                    }
                    line.weightSum = 3f
                    choices.addView(line, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(7) })
                }
            }
            selector.text = name + if (open) "   ▴" else "   ▾"
            selector.contentDescription = name + if (open) "，收起指标" else "，展开指标"
            selector.metricField(open || metric != null)
            choices.showIf(open)
        }
        selector = action("") { expand(choices.visibility != View.VISIBLE) }.apply {
            minHeight = dp(44)
            pad(3, 5)
        }
        field.addView(selector, flex().apply { marginEnd = dp(8) })
        field.addView(trailing, flex().apply { weight = 1.6f })
        body.addView(field, MATCH_PARENT, WRAP_CONTENT)
        choices.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (view.isShown && view.bottom > scroll.scrollY + scroll.height) {
                scroll.smoothScrollTo(0, field.top)
            }
        }
        body.addView(choices, MATCH_PARENT, WRAP_CONTENT)
        expand(false)
        return@with { expand(true) }
    }

    private fun metrics() = with(ui) {
        val metric = draft.metric
        val current = draft.ranges.getOrPut(metric) { MetricInput() }
        metricPicker(metric, label("可叠加多个条件", 12, colors.secondaryText)) {
            draft.metric = it
        }
        val active = flow()
        fun refreshRanges() {
            message.showIf(false)
            active.removeAllViews()
            for ((key, bounds) in draft.ranges) {
                if (bounds.empty) continue
                val title = key.rangeLabel(bounds.low, bounds.high)
                active.addView(chip("$title  ×", true) {
                    hideKeyboard(root)
                    draft.ranges.remove(key)
                    render(resetScroll = false)
                }.apply {
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                    contentDescription = "移除$title"
                })
            }
        }
        body.addView(row().apply {
            addView(input(current.low, "最低", InputType.TYPE_CLASS_NUMBER) {
                current.low = it
                refreshRanges()
            }, flex())
            addView(label("  至  ", ink = colors.secondaryText))
            addView(input(current.high, "最高", InputType.TYPE_CLASS_NUMBER) {
                current.high = it
                refreshRanges()
            }, flex())
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        body.addView(active, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        refreshRanges()
    }

    private fun words() = with(ui) {
        title("字数范围（万字，含上下限）")
        val kind = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        var updatePresets: () -> Unit = {}
        val low = input(draft.minimum, "最低万字", kind) {
            draft.minimum = it
            message.showIf(false)
            updatePresets()
        }
        val high = input(draft.maximum, "最高万字", kind) {
            draft.maximum = it
            message.showIf(false)
            updatePresets()
        }
        val ranges = listOf(("" to "") to "不限") + WordBand.entries.map {
            (it.min?.inTenThousands().orEmpty() to it.max?.inTenThousands().orEmpty()) to it.label
        }
        updatePresets = options(ranges, { it.first == draft.minimum && it.second == draft.maximum }) {
            low.setText(it.first)
            high.setText(it.second)
        }
        body.addView(row().apply {
            addView(low, flex())
            addView(label("  至  ", ink = colors.secondaryText))
            addView(high, flex())
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        body.addView(label("可只填一端，最多四位小数，如 45.1234", 12, colors.secondaryText).apply { pad(0, 5) })
    }

    private fun dates() = with(ui) {
        title("最近更新")
        val dates = row()
        val recent = chip("天内", !draft.earlier) {}
        val earlier = chip("天前及更早", draft.earlier) {}
        fun selectDirection(before: Boolean) {
            draft.earlier = before
            recent.mark(!before)
            earlier.mark(before)
        }
        recent.setOnClickListener { selectDirection(false) }
        earlier.setOnClickListener { selectDirection(true) }
        lateinit var dayInput: EditText
        var updatePresets: () -> Unit = {}
        fun refreshDates() {
            dates.removeAllViews()
            for (start in listOf(true, false)) {
                val date = if (start) query.updatedFrom else query.updatedTo
                val name = if (start) "起始日期" else "结束日期"
                val button = chip(date?.toString() ?: name, date != null) {
                    selectDate(date) { selected ->
                        dayInput.text.clear()
                        query = if (start) query.copy(updatedFrom = selected, updatePreset = UpdatePreset.ANY)
                        else query.copy(updatedTo = selected, updatePreset = UpdatePreset.ANY)
                        updatePresets()
                        refreshDates()
                    }
                }
                dates.addView(button, flex())
                if (date != null) {
                    dates.addView(action("×", colors.secondaryText) {
                        query = if (start) query.copy(updatedFrom = null) else query.copy(updatedTo = null)
                        updatePresets()
                        refreshDates()
                    }.apply { contentDescription = "清除$name" })
                }
                if (start) dates.addView(label(" 至 ", ink = colors.secondaryText))
            }
        }
        updatePresets = options(
            UpdatePreset.entries.map { it to it.label },
            { draft.days.isEmpty() && query.updatedFrom == null && query.updatedTo == null && query.updatePreset == it },
        ) {
            dayInput.text.clear()
            query = query.copy(updatePreset = it, updatedFrom = null, updatedTo = null)
            refreshDates()
        }
        dayInput = input(draft.days, "天数", InputType.TYPE_CLASS_NUMBER) {
            draft.days = it
            message.showIf(false)
            if (it.isNotEmpty() && (query.updatePreset != UpdatePreset.ANY ||
                    query.updatedFrom != null || query.updatedTo != null)
            ) {
                query = query.copy(updatePreset = UpdatePreset.ANY, updatedFrom = null, updatedTo = null)
                refreshDates()
            }
            updatePresets()
        }
        body.addView(row().apply {
            addView(dayInput, flex().apply { marginEnd = dp(8) })
            append(recent)
            addView(earlier)
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        title("指定日期")
        refreshDates()
        body.addView(dates, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun selectDate(date: LocalDate?, select: (LocalDate) -> Unit) = with(ui) {
        hideKeyboard(root)
        val current = date ?: LocalDate.now(ZoneId.of("Asia/Shanghai"))
        val theme = if (colors.night) android.R.style.Theme_Material_Dialog_Alert
            else android.R.style.Theme_Material_Light_Dialog_Alert
        val dialog = DatePickerDialog(activity, theme, { _, year, month, day ->
            if (root.isAttachedToWindow) select(LocalDate.of(year, month + 1, day))
        }, current.year, current.monthValue - 1, current.dayOfMonth)
        picker = dialog
        dialog.setOnDismissListener { if (picker === dialog) picker = null }
        dialog.show()
    }
}
