package com.xiyunmn.cwmhook.feature.advancedsearch

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.XposedCompat
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.squircle.squircleClip
import io.github.suqi8.coui.kmp.basic.InfiniteProgressIndicator
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

internal class AdvancedSearchResults(
    private val activity: Activity,
    private val session: AdvancedSearchSession,
    private val canPreload: () -> Boolean,
) {
    private val main = Handler(Looper.getMainLooper())
    private var state by mutableStateOf(AdvancedSearchState())
    private var pending by mutableStateOf(false)
    private var reveal by mutableStateOf(false)
    private val visible get() = if (reveal) null else state.shield?.visible
    private val confirmed get() = visible?.books ?: state.books
    private val unconfirmed get() = visible?.pending ?: state.pending
    private var expanded by mutableStateOf(false)
    private var confirmedList = LazyListState()
    private var pendingList = LazyListState()
    private val list get() = if (pending) pendingList else confirmedList
    private val books get() = if (pending) unconfirmed else confirmed
    private var closed = false
    private var armed = false
    private var queuedAtEnd = false
    private var posted = false
    private val preload = Runnable {
        posted = false
        if (!armed || closed || !canPreload() || state.loading || !state.hasMore ||
            state.error != null || !nearEnd()
        ) return@Runnable
        armed = false
        session.loadMore()
    }

    private fun nearEnd(): Boolean {
        val visible = list.layoutInfo.visibleItemsInfo
        val last = visible.lastOrNull()?.index ?: return false
        return books.lastIndex - last <= maxOf(8, visible.size * 2)
    }

    private fun considerPreload() {
        if (!armed || posted || !nearEnd()) return
        if (state.loading) {
            queuedAtEnd = !state.continuous
            armed = false
        } else {
            posted = main.post(preload)
        }
    }

    fun stopPreload() {
        armed = false
        queuedAtEnd = false
        if (posted) main.removeCallbacks(preload)
        posted = false
    }

    private fun scanMore() {
        if (closed || state.continuous || XposedCompat.isRetiring()) return
        stopPreload()
        when {
            state.error != null -> session.retry()
            state.hasMore -> session.loadMore(continuous = true)
        }
    }

    private fun switchList(showPending: Boolean) {
        stopPreload()
        pending = showPending
    }

    val showingPending get() = pending

    fun back(): Boolean {
        if (!pending) return false
        switchList(false)
        return true
    }

    fun update(next: AdvancedSearchState) {
        if (closed) return
        val previous = state
        val changed = previous.shield?.rules !== next.shield?.rules ||
            next.shield != null && (next.shield.visible.books.size < confirmed.size ||
                next.shield.visible.pending.size < unconfirmed.size)
        if (changed) stopPreload()
        val queued = queuedAtEnd && previous.loading && !next.loading && next.query == previous.query &&
            next.hasMore && next.error == null
        if (next.query != previous.query || next.loading != previous.loading || next.continuous || next.error != null) {
            stopPreload()
        }
        if (next.query != previous.query) {
            reveal = false
            pending = false
            confirmedList = LazyListState()
            pendingList = LazyListState()
        } else {
            // 已经向下浏览时交给书籍 ID 锚定。停留在顶部时应展示补查后排到最前的新书。
            if (previous.books !== next.books) keepTop(confirmedList)
            if (previous.pending !== next.pending) keepTop(pendingList)
        }
        state = next
        if (pending && unconfirmed.isEmpty()) switchList(false)
        if (next.pages == 0 && !next.loading && !next.hasMore) expanded = false
        if (queued) {
            armed = true
            posted = main.post(preload)
        }
    }

    private fun keepTop(scroll: LazyListState) {
        if (scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset == 0) {
            scroll.requestScrollToItem(0)
        }
    }

    fun close() {
        closed = true
        stopPreload()
    }

    @Composable
    fun Content(modifier: Modifier = Modifier, compactHeader: (@Composable () -> Unit)? = null) {
        val focus = LocalFocusManager.current
        val scroll = list
        val entries = books
        val query = state.query
        val now = state
        LaunchedEffect(scroll) {
            snapshotFlow { scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index to scroll.isScrollInProgress }
                .collect { (_, moving) ->
                    considerPreload()
                    if (!moving && !posted) armed = false
                }
        }
        Column(modifier.fillMaxWidth()) {
            if (now.pages > 0 || now.loading || now.hasMore) {
                Summary()
            }
            LazyColumn(
                state = scroll,
                contentPadding = PaddingValues(start = 11.dp, end = 11.dp, top = 10.dp, bottom = 16.dp),
                modifier = Modifier.weight(1f).fillMaxWidth().pointerInput(scroll) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        stopPreload()
                        var moved = false
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.size > 1) {
                                stopPreload()
                                break
                            }
                            val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                            val delta = pointer.position - down.position
                            if (!moved && abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) {
                                moved = true
                                focus.clearFocus()
                                armed = delta.y < 0 && !state.continuous
                            }
                            // 不足一屏时同样响应明确上滑，无需等列表产生位移。
                            if (armed) considerPreload()
                        } while (pointer.pressed)
                        if (!scroll.isScrollInProgress && !posted) armed = false
                    }
                }.pointerInput(scroll) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.type != PointerEventType.Scroll) continue
                            val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: continue
                            armed = dy > 0 && !state.continuous
                            considerPreload()
                        }
                    }
                },
            ) {
                if (compactHeader != null) item(key = "filters") { compactHeader() }
                val hidden = state.shield?.hidden?.size ?: 0
                if (hidden > 0) item(key = "shield") {
                    Text(
                        if (reveal) "已显示 $hidden 本屏蔽作品 · 重新隐藏" else "已隐藏 $hidden 本 · 本次显示",
                        Modifier.fillMaxWidth().clickable {
                            stopPreload()
                            reveal = !reveal
                            if (pending && unconfirmed.isEmpty()) switchList(false)
                        }.padding(horizontal = 8.dp, vertical = 12.dp),
                        style = searchHintStyle(), color = searchInk(),
                    )
                }
                if (pending) item(key = "pending") {
                    SearchHint("条件信息不完整，暂未计入符合结果", Modifier.padding(start = 4.dp, bottom = 8.dp))
                }
                itemsIndexed(entries, key = { _, book -> "book:${book.id}" }) { index, book ->
                    BookCard(book, query, index == 0, index == entries.lastIndex) {
                        if (!closed && !XposedCompat.isRetiring() && book in books && state.query == query) {
                            stopPreload()
                            focus.clearFocus()
                            if (!session.openBook(book)) {
                                Toast.makeText(activity, R.string.advanced_search_open_failed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                item(key = "footer") { Footer(entries.isEmpty()) }
            }
        }
    }

    @Composable
    private fun Summary() {
        val scheme = COUITheme.colorScheme
        val ink = searchInk()
        val count = if (pending) "待核实 ${unconfirmed.size}" else "符合 ${confirmed.size}"
        val paths = state.pathProgress.filterNot { it.endsWith(" 0 页") }
        val description = "$count 本，已查 ${state.pages} 页、${state.candidates} 本，${paths.joinToString("，")}"
        val label = searchHintStyle().copy(fontSize = 12.sp)
        Column(Modifier.fillMaxWidth().background(scheme.cardBackground).padding(horizontal = 12.dp)) {
            Spacer(Modifier.fillMaxWidth().height(.5.dp).background(scheme.divider))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val narrow = maxWidth / LocalDensity.current.fontScale < 310.dp
                val stopWidth = if (narrow) 40.dp else 58.dp
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 40.dp)
                            .semantics { contentDescription = description }
                            .clickable { expanded = !expanded },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "$count 本 · 已查 ${state.candidates} 本",
                            Modifier.weight(1f, fill = false),
                            style = label, color = scheme.labelSecondary,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        ModuleIcon(
                            if (expanded) Lucide.drawable.lucide_ic_chevron_up else Lucide.drawable.lucide_ic_chevron_down,
                            Modifier.padding(start = 3.dp).size(14.dp), tint = scheme.labelSecondary,
                        )
                    }
                    if (unconfirmed.isNotEmpty()) {
                        Row(
                            Modifier.width(if (narrow) 74.dp else 86.dp).heightIn(min = 40.dp)
                                .clickable { switchList(!pending) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            val target = if (pending) stringResource(R.string.advanced_search_return)
                                else "待核实 ${unconfirmed.size}"
                            Text(target, Modifier.weight(1f, fill = false), style = label, color = ink, maxLines = 2)
                            ModuleIcon(Lucide.drawable.lucide_ic_chevron_right, Modifier.size(13.dp), tint = ink)
                        }
                    }
                    // 加载结束后保留停止键的位置，避免手指落到刚移动过来的待核实入口。
                    if (state.loading) {
                        val stop = stringResource(R.string.advanced_search_stop)
                        Row(
                            Modifier.width(stopWidth).heightIn(min = 40.dp).clickable {
                                if (!closed && state.loading && !XposedCompat.isRetiring()) {
                                    stopPreload()
                                    session.cancel()
                                }
                            },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
                        ) {
                            ModuleIcon(
                                Lucide.drawable.lucide_ic_circle_stop, Modifier.size(16.dp),
                                description = stop.takeIf { narrow }, tint = scheme.error,
                            )
                            if (!narrow) Text(stop, style = label, color = scheme.error)
                        }
                    } else if (unconfirmed.isNotEmpty()) Spacer(Modifier.width(stopWidth))
                }
            }
            if (expanded) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        paths.joinToString("    "),
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        style = label, color = scheme.labelSecondary, maxLines = 1,
                    )
                    if (state.continuous) {
                        InfiniteProgressIndicator(size = 14.dp)
                        Text("持续查找中", style = label, color = scheme.labelSecondary)
                    } else if (state.hasMore && state.error == null) {
                        TextButton(
                            stringResource(R.string.advanced_search_more), ::scanMore,
                            minWidth = 0.dp, minHeight = 34.dp, cornerRadius = 17.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp),
                            textStyle = searchHintStyle(),
                            colors = ButtonDefaults.textButtonColors(color = scheme.secondary, textColor = ink),
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun Footer(empty: Boolean) {
        val message = when {
            state.error != null -> state.error.orEmpty().removeSuffix("，请重试") + " · 重试"
            state.continuous -> "正在持续查找…"
            state.loading -> "正在查找…"
            empty && !reveal && state.books.isNotEmpty() -> if (state.hasMore) "当前结果均已屏蔽，点此继续查找" else "当前结果均已屏蔽"
            state.hasMore && empty -> "暂未找到匹配作品，点此持续查找"
            state.hasMore -> stringResource(R.string.advanced_search_more)
            !empty -> "已到底"
            state.pages == 0 -> "输入关键词，或展开筛选条件查找作品"
            state.query.bookId.isNotEmpty() && state.pending.isEmpty() ->
                "已查的 ${state.candidates} 本作品中，暂无符合该 ID 和筛选条件的作品"
            else -> "已查作品中没有符合条件的结果"
        }
        val enabled = !state.loading && (state.hasMore || state.error != null)
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(enabled = enabled, onClick = ::scanMore)
                .padding(horizontal = 8.dp, vertical = if (empty) 28.dp else 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.loading) InfiniteProgressIndicator(size = 18.dp)
            Text(
                message,
                style = searchHintStyle(),
                color = if (enabled) searchInk() else COUITheme.colorScheme.labelSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }

    @Composable
    private fun BookCard(
        book: SearchBook,
        query: AdvancedSearchQuery,
        first: Boolean,
        last: Boolean,
        onClick: () -> Unit,
    ) {
        val scheme = COUITheme.colorScheme
        val accent = searchInk()
        val muted = scheme.labelSecondary
        val small = searchHintStyle().copy(fontSize = 12.sp)
        val top = if (first) 18.dp else 0.dp
        val bottom = if (last) 18.dp else 0.dp
        Column(
            Modifier.fillMaxWidth().squircleClip(top, top, bottom, bottom)
                .background(scheme.cardBackground).clickable(onClick = onClick),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 13.dp),
                horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                key(book.cover) {
                    AndroidView(
                        factory = {
                            ImageView(activity).apply {
                                scaleType = ImageView.ScaleType.CENTER_CROP
                                session.loadCover(this, book)
                            }
                        },
                        modifier = Modifier.size(68.dp, 93.dp).clip(RoundedCornerShape(7.dp))
                            .background(scheme.container8),
                        onReset = null,
                        onRelease = session::clearCover,
                        update = {},
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        highlight(book.title, SearchField.TITLE, book, query.keyword, accent),
                        style = searchTextStyle(), color = scheme.labelPrimary, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    val count = book.pages?.let { "${it}页" } ?: book.words?.let(::shortWordCount)
                    val status = book.finished?.let { if (it) "已完结" else "连载中" }
                    val price = book.paid?.let { if (it) "VIP" else "免费" }
                    val author = book.author.ifBlank { "未知作者" }
                    val fullCount = if (book.pages == null && book.words != null) "${book.words}字" else count
                    val byline = listOfNotNull(author, fullCount, status, price).joinToString(" · ")
                    Row(
                        Modifier.fillMaxWidth().semantics { contentDescription = byline },
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            highlight(author, SearchField.AUTHOR, book, query.keyword, accent),
                            Modifier.weight(1f, fill = false), style = small, color = muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (count != null || status != null) {
                            Text(listOfNotNull(count, status).joinToString(" · ", prefix = "· "), style = small,
                                color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (price != null) BookBadge(price, if (book.paid == false) accent else null)
                    }
                    val chapter = book.chapterTitle.takeIf { query.chapterTitle.isNotBlank() && it.isNotBlank() }
                    val details = listOfNotNull(chapter, book.category?.name, book.updated?.let { "$it 更新" })
                    if (details.isNotEmpty()) {
                        Text(details.joinToString(" · "), style = small, color = muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val values = metricLabels(book, query)
                    if (values.isNotEmpty()) {
                        Text(values.joinToString(" · "), style = small, color = accent,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val description = book.description.replace('\n', ' ').trim()
                    if (description.isNotBlank()) {
                        val match = if (SearchField.DESCRIPTION in book.matchedFields) {
                            description.indexOf(query.keyword, ignoreCase = true)
                        } else -1
                        val snippet = if (match > 18) "…" + description.drop(match - 12) else description
                        Text(
                            highlight(snippet, SearchField.DESCRIPTION, book, query.keyword, accent),
                            style = searchHintStyle(), color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (book.tags.isNotEmpty()) {
                        val labels = remember(book.tags, query.includeTags, book.preferredHits) {
                            book.tags.tagLabels(query.includeTags, book.preferredHits)
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            maxLines = 1,
                        ) {
                            for (label in labels) {
                                val ink = when {
                                    label.startsWith("★ ") -> searchInk(scheme.orange)
                                    label.startsWith("✓ ") -> accent
                                    else -> null
                                }
                                BookBadge(label, ink)
                            }
                        }
                    }
                }
            }
            if (!last) {
                Spacer(Modifier.padding(start = 91.dp, end = 12.dp).fillMaxWidth().height(.5.dp).background(scheme.divider))
            }
        }
    }

    @Composable
    private fun BookBadge(label: String, color: Color?) {
        val scheme = COUITheme.colorScheme
        Text(
            label,
            Modifier.background(color?.copy(alpha = .12f) ?: scheme.container8, RoundedCornerShape(5.dp))
                .padding(horizontal = 5.dp, vertical = 1.dp),
            color = color ?: scheme.labelSecondary,
            style = searchHintStyle().copy(fontSize = 11.sp, lineHeight = 16.sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun metricLabels(book: SearchBook, query: AdvancedSearchQuery): List<String> = buildList {
    if (query.bookId.isNotEmpty()) add("ID ${book.id}")
    if (query.bookSource.isNotEmpty()) {
        normalizeBookSource(book.bookSource).takeIf(String::isNotBlank)?.let(::add)
    }
    if (query.originalAuthor != null) book.originalAuthor?.let { add(if (it) "原创作者" else "UP主") }
    val selectedMetrics = linkedSetOf<SearchMetric>()
    if (query.localOrder.byMetric) selectedMetrics.add(query.sortMetric)
    selectedMetrics.addAll(query.ranges.keys)
    for (metric in selectedMetrics) {
        if (metric == SearchMetric.COMIC_PAGES && book.pages != null) continue
        book.metrics[metric]?.let { add("${metric.label} $it") }
    }
}

private fun highlight(text: String, field: SearchField, book: SearchBook, keyword: String, color: Color): AnnotatedString {
    if (keyword.isEmpty() || field !in book.matchedFields) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        var at = text.indexOf(keyword, ignoreCase = true)
        while (at >= 0) {
            val end = at + keyword.length
            addStyle(SpanStyle(color = color), at, end)
            at = text.indexOf(keyword, end, ignoreCase = true)
        }
    }
}

private fun shortWordCount(words: Long): String {
    if (words < 10_000) return "${words}字"
    val value = BigDecimal.valueOf(words, 4).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros()
    val prefix = if (words % 1_000L == 0L) "" else "约"
    return "$prefix${value.toPlainString()}万字"
}
