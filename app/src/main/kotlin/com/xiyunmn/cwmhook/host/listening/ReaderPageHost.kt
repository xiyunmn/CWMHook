package com.xiyunmn.cwmhook.host.listening

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import java.io.Serializable
import java.lang.reflect.Field

internal fun Class<*>.readerField(name: String): Field = getDeclaredField(name).apply { isAccessible = true }

internal class ReaderPageHost(loader: ClassLoader, val catalog: ReaderCatalogHost) {
    val reader = loader.loadClass(CiweiMaoClasses.READER_ACTIVITY)
    private val book = reader.readerField("bookInfo")
    private val infoId = book.type.getMethod("getBook_id")
    private val readIntent = loader.loadClass("${CiweiMaoPackages.NOVEL}.utils.IntentUtil")
        .getMethod("getReadIntent", Context::class.java)
    private val bookId = reader.readerField("book_id")
    private val bookTitle = book.type.getMethod("getBook_name")
    private val cover = book.type.getMethod("getCover")
    private val chapters = reader.readerField("chapterList")
    private val currentIndex = reader.readerField("curIndex")
    private val current = reader.readerField("curChapterId")
    private val index = reader.readerField("pageIndex")
    private val pages = reader.readerField("pageList")
    private val text = reader.readerField("curContent")
    private val loading = reader.readerField("isLoading")
    private val previous = reader.readerField("ispre")
    private val mode = reader.readerField("scrollMode")
    private val pageView = reader.readerField("pageView")
    private val scrollView = reader.readerField("pageScrollView")
    private val displayedPage = pageView.type.getMethod("getPage")
    private val pageChapter = displayedPage.returnType.readerField("chapterInfo")
    private val rows = displayedPage.returnType.readerField("itemList")
    private val itemPackage = CiweiMaoClasses.READER_PAGE_UTIL.substringBeforeLast('.')
    private val item = loader.loadClass("$itemPackage.Item")
    private val textItem = loader.loadClass("$itemPackage.TextItem")
    private val buyItem = loader.loadClass("$itemPackage.BuyItem")
    private val content = textItem.readerField("content")
    private val paragraph = item.readerField("paraGraph_index")
    private val chapterIndex = item.readerField("chapterListIndex")
    private val bounds = item.readerField("rect")
    private val paint = pageView.type.readerField("paint")
    private val pageUtil = loader.loadClass(CiweiMaoClasses.READER_PAGE_UTIL)
    private val util = pageUtil.getMethod("getIns")
    private val textPaint = pageUtil.getMethod("setTextPaint", Paint::class.java)
    private val scrollList = scrollView.type.readerField("list")
    private val recycler = scrollView.type.readerField("lv")
    private val manager = scrollView.type.readerField("manager")
    private val firstVisible = manager.type.getMethod("findFirstVisibleItemPosition")
    private val lastVisible = manager.type.getMethod("findLastVisibleItemPosition")
    private val findRow = manager.type.getMethod("findViewByPosition", Integer.TYPE)
    private val scrollTo = manager.type.getMethod("scrollToPositionWithOffset", Integer.TYPE, Integer.TYPE)
    private val refreshRows = scrollView.type.getMethod("nofity")
    private val mapPages = reader.getMethod("getMapPage", String::class.java)
    private val setChapter = reader.getMethod("setCurChapter", Integer.TYPE, Integer.TYPE)
    private val reload = reader.getMethod("reloadPage")
    val closeMenu = reader.getMethod("closeTitle")
    val showPage = reader.getDeclaredMethod("showPage", List::class.java, Integer.TYPE, java.lang.Boolean.TYPE)
        .apply { isAccessible = true }
    private val parse = reader.getDeclaredMethod(
        "parserSpecificChapter", String::class.java, String::class.java, Integer.TYPE, java.lang.Boolean.TYPE,
    ).apply { isAccessible = true }

    class Line(val item: Any, val page: Int, val start: Int, val end: Int)
    sealed interface PageState {
        object Missing : PageState
        object Locked : PageState
        object Empty : PageState
    }

    class Layout(val source: List<*>, val chapter: String, val text: String, val lines: List<Line>) : PageState {
        fun lineAt(offset: Int): Line = lines.firstOrNull { it.end > offset } ?: lines.last()
    }

    class Position(
        val bookId: String,
        val title: String,
        val cover: String?,
        val chapter: ReaderCatalogHost.Chapter,
        val layout: Layout,
        val offset: Int,
        val rowTop: Int?,
    )

    private var lastLayout: Layout? = null

    fun forget() {
        lastLayout = null
    }

    fun bookId(activity: Activity) = bookId.get(activity) as? String
    fun bookInfo(activity: Activity) = book.get(activity) as? Serializable
    fun chapterId(activity: Activity) = current.get(activity) as? String
    fun pageIndex(activity: Activity) = index.getInt(activity)
    fun currentContent(activity: Activity) = text.get(activity) as? String

    fun readerIntent(context: Context, info: Serializable, id: String, chapterId: String): Intent? {
        if (!book.type.isInstance(info) || infoId.invoke(info) != id) return null
        // 宿主目录入口保留横竖屏偏好，显式给章号避免 initData 改用书架旧进度。
        val intent = readIntent.invoke(null, context) as Intent
        intent.putExtra("bookInfo", info)
        intent.putExtra("chapter_id", chapterId)
        intent.putExtra("pageIndex", 0)
        intent.putExtra("from", "catalog")
        intent.putExtra(OPENING, true)
        return intent
    }

    fun launchPending(activity: Activity) = activity.intent?.getBooleanExtra(OPENING, false) == true ||
        pageView.get(activity) == null || (pages.get(activity) as? List<*>).isNullOrEmpty()

    fun completeLaunch(activity: Activity) {
        activity.intent?.removeExtra(OPENING)
    }

    fun automaticOrder(activity: Activity, reason: Any?): Boolean =
        reason == "遇到收费章节自动购买" && activity.intent?.getBooleanExtra(OPENING, false) == true

    fun scrolling(activity: Activity) = mode.get(activity) == "6"
    fun busy(activity: Activity) = loading.getBoolean(activity)
    fun displayed(activity: Activity) = page(activity)?.let { displayedPage.invoke(it) }
    fun page(activity: Activity) = pageView.get(activity) as? View
    fun displays(view: View, layout: Layout, line: Line) =
        displayedPage.invoke(view) === layout.source[line.page]
    fun scroll(activity: Activity) = scrollView.get(activity)
    fun list(scroll: Any) = recycler.get(scroll) as ViewGroup
    fun row(scroll: Any, position: Int) = findRow.invoke(manager.get(scroll), position) as? View
    fun scrollTo(scroll: Any, position: Int, offset: Int) {
        // 371 的 ChapterRecycleAdapter2 开启了稳定 ID，但所有行都返回 -1。
        // 跨屏定位前请宿主重新绑定行，否则 RecyclerView 会把上屏的文字复用到目标行。
        refreshRows.invoke(scroll)
        scrollTo.invoke(manager.get(scroll), position, offset)
    }

    fun rowOf(scroll: Any, line: Line): Int = (scrollList.get(scroll) as List<*>).indexOfFirst { group ->
        (group as? List<*>)?.any { it === line.item } == true
    }

    fun rect(line: Line) = bounds.get(line.item) as Rect

    // 只遍历已挂载的行。连续滚动时相邻章节的行可能混在同一个列表中。
    fun visibleRows(scroll: Any, layout: Layout): List<Pair<Line, TextView>> {
        val items = scrollList.get(scroll) as List<*>
        val first = firstVisible.invoke(manager.get(scroll)) as Int
        val last = lastVisible.invoke(manager.get(scroll)) as Int
        if (first !in items.indices || last !in first..items.lastIndex) return emptyList()
        val lines = layout.lines.associateByTo(java.util.IdentityHashMap()) { it.item }
        return buildList {
            for (position in first..last) {
                val group = items[position] as? List<*> ?: continue
                val row = row(scroll, position) ?: continue
                for (part in group) {
                    val line = lines[part] ?: continue
                    val text = findText(row, layout.text.substring(line.start, line.end)) ?: continue
                    add(line to text)
                }
            }
        }
    }

    fun findText(view: View, value: String): TextView? {
        if (view is TextView && value.contentEquals(view.text)) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findText(view.getChildAt(i), value)?.let { return it }
        }
        return null
    }

    fun bodyPaint(view: View): Paint = Paint(paint.get(view) as Paint).also {
        textPaint.invoke(util.invoke(null), it)
    }

    fun position(activity: Activity, account: String): Position? {
        if (busy(activity)) return null
        val info = book.get(activity) ?: return null
        val id = bookId(activity) ?: return null
        val list = chapters.get(activity) as? List<*> ?: return null
        val visible: Any
        var rowTop: Int? = null
        val chapter: Any
        val line: Line
        val layout: Layout
        if (scrolling(activity)) {
            val scroll = scroll(activity) ?: return null
            val items = scrollList.get(scroll) as List<*>
            val layoutManager = manager.get(scroll)
            val first = firstVisible.invoke(layoutManager) as Int
            val last = lastVisible.invoke(layoutManager) as Int
            if (first !in items.indices || last !in first..items.lastIndex) return null
            visible = items.subList(first, last + 1).firstNotNullOfOrNull { group ->
                (group as? List<*>)?.firstOrNull { textItem.isInstance(it) }
            } ?: return null
            chapter = list.getOrNull(chapterIndex.getInt(visible)) ?: return null
            layout = layout(activity, catalog.idOf(chapter)) as? Layout ?: return null
            line = layout.lines.firstOrNull { it.item === visible } ?: return null
            rowTop = row(scroll, rowOf(scroll, line))?.top?.minus(this.list(scroll).paddingTop)
        } else {
            // 取消仿真翻页时，宿主先恢复索引，PageView 仍可能保留预览位图的第二页。
            val page = pageIndex(activity)
            val currentPages = pages.get(activity) as? List<*> ?: return null
            if (displayedPage.invoke(page(activity) ?: return null) == null) return null
            visible = currentPages.getOrNull(page) ?: return null
            chapter = pageChapter.get(visible) ?: return null
            val chapterId = catalog.idOf(chapter)
            if (chapterId != this.chapterId(activity)) return null
            layout = layout(activity, chapterId) as? Layout ?: return null
            line = layout.lines.firstOrNull { it.page >= page } ?: return null
        }
        val entry = catalog.describe(chapter, id, account)
        if (!entry.readable) return null
        return Position(id, bookTitle.invoke(info) as? String ?: "", cover.invoke(info) as? String, entry, layout, line.start, rowTop)
    }

    // 371 的滚动模式会跨章拼接同一批 Item，Activity.pageList 此时可能仍指向上一章。
    fun layout(activity: Activity, chapterId: String): PageState {
        val active = pages.get(activity) as? List<*>
        val source = if (!scrolling(activity) && chapterId == this.chapterId(activity) && belongsTo(active, chapterId)) {
            checkNotNull(active)
        } else {
            val mapped = mapPages.invoke(activity, chapterId) as? List<*>
            when {
                belongsTo(mapped, chapterId) -> checkNotNull(mapped)
                belongsTo(active, chapterId) -> checkNotNull(active)
                else -> return PageState.Missing
            }
        }
        lastLayout?.takeIf { it.source === source && it.chapter == chapterId }?.let { return it }
        val body = StringBuilder()
        val lines = ArrayList<Line>()
        var previousParagraph = -1
        for ((page, currentPage) in source.withIndex()) {
            for (group in rows.get(currentPage) as List<*>) {
                for (part in group as List<*>) {
                    if (buyItem.isInstance(part)) return PageState.Locked
                    if (!textItem.isInstance(part)) continue
                    val value = content.get(part) as? String ?: continue
                    if (value.isEmpty()) continue
                    val number = paragraph.getInt(part)
                    if (body.isNotEmpty() && previousParagraph != number) body.append('\n')
                    previousParagraph = number
                    val start = body.length
                    body.append(value)
                    lines.add(Line(checkNotNull(part), page, start, body.length))
                }
            }
        }
        if (body.isBlank()) return PageState.Empty
        return Layout(source, chapterId, body.toString(), lines).also { lastLayout = it }
    }

    private fun belongsTo(source: List<*>?, id: String): Boolean {
        val first = source?.firstOrNull() ?: return false
        val chapter = pageChapter.get(first) ?: return false
        return catalog.idOf(chapter) == id
    }

    fun showLine(activity: Activity, line: Line) {
        if (pageIndex(activity) == line.page) return
        val original = pageIndex(activity)
        index.setInt(activity, line.page)
        try {
            if (!scrolling(activity)) reload.invoke(activity)
        } catch (failure: Throwable) {
            index.setInt(activity, original)
            throw failure
        }
    }

    // 只排版已经通过授权检查的正文。showPage 的最后一参关闭相邻章节预取。
    fun open(activity: Activity, id: String, account: String, raw: String?, state: PageState, offset: Int): Boolean {
        // 只有宿主尚未排版时才允许提交正文。购买项和空内容均保留宿主页面。
        val layout = when (state) {
            is Layout -> state
            PageState.Missing -> null
            PageState.Locked, PageState.Empty -> return false
        }
        val list = chapters.get(activity) as? List<*> ?: return false
        val target = list.indexOfFirst { it != null && catalog.idOf(it) == id }
        val chapter = list.getOrNull(target) ?: return false
        if (!catalog.describe(chapter, bookId(activity) ?: return false, account).readable) return false
        if (layout == null && raw.isNullOrBlank()) return false
        val page = layout?.lineAt(offset)?.page ?: 0
        val oldIndex = currentIndex.getInt(activity)
        val oldPage = pageIndex(activity)
        val oldPages = pages.get(activity)
        val oldText = text.get(activity)
        val oldPrevious = previous.getBoolean(activity)
        try {
            previous.setBoolean(activity, false)
            setChapter.invoke(activity, target, page)
            if (layout == null) {
                parse.invoke(activity, raw, id, target, false)
            } else {
                pages.set(activity, layout.source)
                text.set(activity, raw)
                showPage.invoke(activity, layout.source, page, false)
            }
        } catch (failure: Throwable) {
            previous.setBoolean(activity, oldPrevious)
            pages.set(activity, oldPages)
            text.set(activity, oldText)
            setChapter.invoke(activity, oldIndex, oldPage)
            throw failure
        }
        return true
    }

    private companion object {
        const val OPENING = "com.xiyunmn.cwmhook.listening.opening"
    }
}
