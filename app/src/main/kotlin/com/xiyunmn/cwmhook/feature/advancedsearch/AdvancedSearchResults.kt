package com.xiyunmn.cwmhook.feature.advancedsearch

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

internal class AdvancedSearchResults(
    private val ui: AdvancedSearchViews,
    private val session: AdvancedSearchSession,
    private val canPreload: () -> Boolean,
) {
    data class Position(val id: String, val index: Int, val top: Int)
    data class ScrollState(
        val pending: Boolean,
        val mainPosition: Position?,
        val pendingPosition: Position?,
    )

    val view = ui.column()
    private val slop = ViewConfiguration.get(ui.activity).scaledTouchSlop
    private var preloadArmed = false
    private var preloadPosted = false
    private var queuedAtEnd = false
    private var touchedBook: String? = null
    private val list: ListView = object : ListView(ui.activity) {
        private var startX = 0f
        private var startY = 0f
        private var moved = false

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    stopPreload()
                    val position = pointToPosition(event.x.toInt(), event.y.toInt())
                    touchedBook = rows.items.getOrNull(position)?.id
                    startX = event.x
                    startY = event.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = startY - event.y
                    if (!moved && abs(dy) > slop && abs(dy) > abs(event.x - startX)) {
                        moved = true
                        userScrolled = true
                        preloadArmed = dy > 0 && !state.continuous
                        if (ui.keyboardVisible(this)) ui.hideKeyboard(rootView)
                    }
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    moved = true
                    touchedBook = null
                    stopPreload()
                }
            }
            val handled = super.dispatchTouchEvent(event)
            // 结果少于一屏时没有实际滚动，仍接受一次明确的上滑。
            if (preloadArmed) considerPreload()
            return handled
        }
    }
    private val summary = ui.label("", 12, ui.colors.secondaryText)
    private val paths = ui.label("", 12, ui.colors.secondaryText)
    private val progress = ui.row()
    private val scan = ui.action("持续查找") { scanMore() }
    private val toggle = ui.action("") {
        if (!closed && state.pending.isNotEmpty()) switchList(!pending)
    }
    private val stop = ui.action("停止", ui.negative) {
        if (!closed && state.loading && !XposedCompat.isRetiring()) {
            stopPreload()
            session.cancel()
        }
    }
    private val actions = ui.row()
    private val footer = ui.action("") { scanMore() }
    private val rows = BookAdapter()
    private var state = AdvancedSearchState()
    private var mainPosition: Position? = null
    private var pendingPosition: Position? = null
    private var pending = false
    private var userScrolled = false
    private var closed = false
    private val preload = Runnable {
        preloadPosted = false
        if (!preloadArmed || closed || !canPreload() || !list.isShown || state.loading ||
            !state.hasMore || state.error != null || !nearEnd()
        ) return@Runnable
        preloadArmed = false
        session.loadMore()
    }

    init {
        with(ui) {
            view.addView(actions.apply {
                pad(12)
                summary.apply {
                    maxLines = 1
                    setAutoSizeTextTypeUniformWithConfiguration(10, 12, 1, TypedValue.COMPLEX_UNIT_SP)
                    setOnClickListener {
                        progress.showIf(progress.visibility != View.VISIBLE)
                        showCount()
                    }
                }
                addView(summary, flex(dp(40)))
                // 计数增减、切到待核实、请求结束都不能让右侧两个触控区换位。
                toggle.apply {
                    textSize = 12f
                    setSingleLine()
                    pad(3)
                }
                stop.apply {
                    setSingleLine()
                    pad(3)
                    background = HostActionUi.ripplePillDrawable(
                        Color.TRANSPARENT, HostActionUi.withAlpha(negative, 0x26), dp(18).toFloat(),
                    )
                }
                addView(toggle, dp(94), dp(40))
                addView(stop, dp(52), dp(40))
            }, MATCH_PARENT, WRAP_CONTENT)
            progress.apply {
                pad(12)
                addView(strip(row().apply { addView(paths) }), flex())
                addView(scan.apply { textSize = 13f })
            }
            progress.showIf(false)
            view.addView(progress, MATCH_PARENT, WRAP_CONTENT)
            list.apply {
                cacheColorHint = Color.TRANSPARENT
                divider = ColorDrawable(colors.divider)
                dividerHeight = 1
                selector = ColorDrawable(HostActionUi.withAlpha(colors.primaryText, 0x10))
                addFooterView(footer)
                adapter = rows
                setRecyclerListener { (it as? BookRow)?.clear() }
                setOnGenericMotionListener { _, event ->
                    if (event.action == MotionEvent.ACTION_SCROLL) {
                        userScrolled = true
                        preloadArmed = event.getAxisValue(MotionEvent.AXIS_VSCROLL) < 0 && !state.continuous
                        considerPreload()
                    }
                    false
                }
                setOnScrollListener(object : AbsListView.OnScrollListener {
                    override fun onScrollStateChanged(view: AbsListView, scrollState: Int) {
                        if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_IDLE && !preloadPosted) {
                            preloadArmed = false
                        }
                    }

                    override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                        considerPreload()
                    }
                })
                setOnItemClickListener { _, row, position, _ ->
                    val book = rows.items.getOrNull(position) ?: return@setOnItemClickListener
                    // 并发补查可能在按下和抬起间改变排序，不能打开替换到同一行的另一部书。
                    val pressed = touchedBook
                    touchedBook = null
                    if ((row as? BookRow)?.bookId != book.id || pressed != null && pressed != book.id) {
                        return@setOnItemClickListener
                    }
                    if (closed || XposedCompat.isRetiring()) return@setOnItemClickListener
                    stopPreload()
                    hideKeyboard(view.rootView)
                    if (!session.openBook(book)) {
                        Toast.makeText(activity, "无法打开作品详情", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            view.addView(list, remaining())
        }
    }

    // 大列表提前约两屏补查。小列表即使滑不动，也接受一次明确的上滑意图。
    private fun nearEnd() = rows.count - 1 - list.lastVisiblePosition <= maxOf(8, list.childCount * 2)

    private fun considerPreload() {
        if (!preloadArmed || preloadPosted || !nearEnd()) return
        if (state.loading) {
            queuedAtEnd = !state.continuous
            preloadArmed = false
            return
        }
        preloadPosted = list.post(preload)
    }

    fun stopPreload() {
        preloadArmed = false
        queuedAtEnd = false
        if (preloadPosted) list.removeCallbacks(preload)
        preloadPosted = false
    }

    private fun scanMore() {
        if (closed || state.continuous || XposedCompat.isRetiring()) return
        stopPreload()
        when {
            state.error != null -> session.retry()
            state.hasMore -> session.loadMore(continuous = true)
        }
    }

    private fun View.showAction(available: Boolean) {
        if (!available && isEnabled) {
            cancelPendingInputEvents()
            isPressed = false
        }
        isEnabled = available
        visibility = if (available) View.VISIBLE else View.INVISIBLE
    }

    private fun position(): Position? {
        // 首屏补查可能把更相关的书排到前面。只有主动向下浏览后才跟随旧书。
        if (!userScrolled || !list.canScrollVertically(-1)) return null
        val row = list.getChildAt(0) as? BookRow ?: return null
        return Position(row.bookId, list.firstVisiblePosition, row.top - list.paddingTop)
    }

    fun save(): ScrollState = if (pending) ScrollState(true, mainPosition, position())
        else ScrollState(false, position(), pendingPosition)

    fun restore(saved: ScrollState) {
        stopPreload()
        pending = saved.pending && state.pending.isNotEmpty()
        mainPosition = saved.mainPosition
        pendingPosition = saved.pendingPosition
        render(if (pending) pendingPosition else mainPosition)
    }

    fun back(): Boolean {
        if (!pending) return false
        switchList(false)
        return true
    }

    private fun switchList(showPending: Boolean) {
        stopPreload()
        if (pending) pendingPosition = position() else mainPosition = position()
        pending = showPending
        render(if (pending) pendingPosition else mainPosition)
    }

    fun update(next: AdvancedSearchState) {
        if (closed) return
        val previous = state
        val queued = queuedAtEnd && previous.loading && !next.loading && next.query == previous.query &&
            next.hasMore && next.error == null
        if (next.query != previous.query || next.loading != previous.loading || next.continuous || next.error != null) {
            stopPreload()
        }
        state = next
        when {
            next.query != previous.query -> restore(ScrollState(false, null, null))
            pending && next.pending.isEmpty() -> switchList(false)
            else -> render(position(), keepScroll = true)
        }
        if (queued) {
            preloadArmed = true
            preloadPosted = list.post(preload)
        }
    }

    private fun showCount() {
        val count = if (pending) "待核实 ${state.pending.size}" else "符合 ${state.books.size}"
        val arrow = if (progress.visibility == View.VISIBLE) "▴" else "▾"
        summary.text = "$count 本 · 已查 ${state.candidates} 本 $arrow"
        summary.contentDescription = "$count 本，已查 ${state.pages} 页、${state.candidates} 本，${paths.text}"
    }

    private fun render(anchor: Position?, keepScroll: Boolean = false) = with(ui) {
        val books = if (pending) state.pending else state.books
        paths.text = state.pathProgress.filterNot { it.endsWith(" 0 页") }.joinToString("    ")
        val hasStats = state.pages > 0 || state.loading || state.hasMore
        if (!hasStats) progress.showIf(false)
        showCount()
        actions.showIf(hasStats)
        scan.text = if (state.continuous) "持续查找中…" else "持续查找"
        scan.isEnabled = !state.continuous
        scan.showIf(state.hasMore && state.error == null)
        toggle.text = if (pending) "返回结果 ›" else "待核实 ${state.pending.size} ›"
        toggle.showAction(state.pending.isNotEmpty())
        stop.showAction(state.loading)
        val footerText = when {
            state.error != null -> state.error.orEmpty().removeSuffix("，请重试") + " · 重试"
            state.continuous -> "正在持续查找…"
            state.loading -> "正在查找…"
            state.hasMore && books.isEmpty() -> "暂未找到匹配作品，点此持续查找"
            state.hasMore -> "持续查找"
            books.isNotEmpty() -> "已到底"
            state.pages == 0 && !state.hasMore -> "输入关键词，或展开筛选条件查找作品"
            state.query.bookId.isNotEmpty() && state.pending.isEmpty() ->
                "已查的 ${state.candidates} 本作品中，暂无符合该 ID 和筛选条件的作品"
            else -> "已查作品中没有符合条件的结果"
        }
        footer.text = footerText
        footer.isEnabled = !state.loading && (state.hasMore || state.error != null)
        footer.setTextColor(if (footer.isEnabled) warm else colors.secondaryText)
        footer.textSize = 13f
        footer.pad(12, if (books.isEmpty()) 28 else 12)

        if (keepScroll && rows.items === books && rows.keyword == state.query.keyword) return@with
        rows.items = books
        rows.keyword = state.query.keyword
        rows.notifyDataSetChanged()
        val index = if (anchor == null) 0 else books.indexOfFirst { it.id == anchor.id }
            .takeIf { it >= 0 } ?: anchor.index.coerceAtMost(books.lastIndex.coerceAtLeast(0))
        if (!keepScroll) userScrolled = anchor != null
        if (!keepScroll || anchor == null || anchor.index != index) {
            list.setSelectionFromTop(index, anchor?.top ?: 0)
        }
    }

    fun close() {
        closed = true
        stopPreload()
        for (index in 0 until list.childCount) (list.getChildAt(index) as? BookRow)?.clear()
        list.setRecyclerListener(null)
        list.setOnScrollListener(null)
        list.setOnGenericMotionListener(null)
        list.adapter = null
    }

    private inner class BookAdapter : BaseAdapter() {
        var items = emptyList<SearchBook>()
        var keyword = ""
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? BookRow ?: BookRow()
            row.bind(items[position])
            return row
        }
    }

    private inner class BookRow : LinearLayout(ui.activity) {
        var bookId = ""
            private set
        private var boundBook: SearchBook? = null
        private var boundQuery: AdvancedSearchQuery? = null
        private val cover = ImageView(ui.activity)
        private val title = ui.label("", 16, bold = true)
        private val meta = ui.label("", 12, ui.colors.secondaryText)
        private val details = ui.label("", 12, ui.colors.secondaryText)
        private val highlights = ui.label("", 12, ui.warm)
        private val intro = ui.label("", 13, ui.colors.secondaryText)
        private val tags = ui.label("", 12, ui.warm)

        init {
            with(ui) {
                gravity = Gravity.TOP
                pad(13, 11)
                cover.apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = HostActionUi.pillDrawable(colors.mainBackground, radiusPx = dp(5).toFloat())
                    clipToOutline = true
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(cover, LayoutParams(dp(68), dp(93)).apply { marginEnd = dp(11) })
                val column = column()
                for (line in listOf(title, meta, details, highlights, intro, tags)) {
                    line.maxLines = if (line === intro) 2 else 1
                    column.addView(line, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        if (line !== title) topMargin = dp(4)
                    })
                }
                addView(column, flex())
            }
        }

        fun clear() {
            boundBook = null
            boundQuery = null
            session.clearCover(cover)
        }

        fun bind(book: SearchBook) = with(ui) {
            // 追加分页时，首屏仍在原位的行可沿用当前排版和封面请求。
            if (boundQuery === state.query && boundBook == book) return@with
            boundBook = book
            boundQuery = state.query
            bookId = book.id
            session.loadCover(cover, book)
            title.text = highlight(book.title, SearchField.TITLE, book)
            val count = book.pages?.let { "${it}页" } ?: book.words?.let(::shortWordCount)
            val status = book.finished?.let { if (it) "已完结" else "连载中" }
            val price = book.paid?.let { if (it) "VIP" else "免费" }
            val author = book.author.ifBlank { "未知作者" }
            fun byline(size: String?) = listOfNotNull(author, size, status, price).joinToString(" · ")
            meta.text = highlight(byline(count), SearchField.AUTHOR, book)
            meta.contentDescription = if (book.pages == null && book.words != null) byline("${book.words}字") else null
            val query = state.query
            val chapter = book.chapterTitle.takeIf { query.chapterTitle.isNotBlank() && it.isNotBlank() }
            details.text = listOfNotNull(chapter, book.category?.name, book.updated?.let { "$it 更新" }).joinToString(" · ")
            details.showIf(details.text.isNotBlank())
            val selectedMetrics = linkedSetOf<SearchMetric>()
            if (query.localOrder.byMetric) selectedMetrics.add(query.sortMetric)
            selectedMetrics.addAll(query.ranges.keys)
            val values = buildList {
                if (query.bookId.isNotEmpty()) add("ID ${book.id}")
                if (query.bookSource.isNotEmpty()) {
                    normalizeBookSource(book.bookSource).takeIf(String::isNotBlank)?.let(::add)
                }
                if (query.originalAuthor != null) {
                    book.originalAuthor?.let { add(if (it) "原创作者" else "UP主") }
                }
                for (metric in selectedMetrics) {
                    if (metric == SearchMetric.COMIC_PAGES && book.pages != null) continue
                    book.metrics[metric]?.let { add("${metric.label} $it") }
                }
            }
            highlights.text = values.joinToString(" · ")
            highlights.showIf(values.isNotEmpty())
            val description = book.description.replace('\n', ' ').trim()
            val match = if (SearchField.DESCRIPTION in book.matchedFields) description.indexOf(rows.keyword, 0, true) else -1
            val snippet = if (match > 18) "…" + description.drop(match - 12) else description
            intro.text = highlight(snippet, SearchField.DESCRIPTION, book)
            intro.showIf(snippet.isNotBlank())
            tags.text = book.tags.tagLabels(query.includeTags, book.preferredHits).joinToString("  ·  ")
            tags.showIf(book.tags.isNotEmpty())
        }

        private fun highlight(text: String, field: SearchField, book: SearchBook): CharSequence {
            val keyword = rows.keyword
            if (keyword.isEmpty() || field !in book.matchedFields) return text
            val result = SpannableString(text)
            var at = text.indexOf(keyword, ignoreCase = true)
            while (at >= 0) {
                val end = at + keyword.length
                result.setSpan(ForegroundColorSpan(ui.warm), at, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                at = text.indexOf(keyword, end, ignoreCase = true)
            }
            return result
        }
    }
}

private fun shortWordCount(words: Long): String {
    if (words < 10_000) return "${words}字"
    val value = BigDecimal.valueOf(words, 4).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros()
    val prefix = if (words % 1_000L == 0L) "" else "约"
    return "$prefix${value.toPlainString()}万字"
}
