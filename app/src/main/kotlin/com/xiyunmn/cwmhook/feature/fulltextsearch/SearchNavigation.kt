package com.xiyunmn.cwmhook.feature.fulltextsearch

import android.app.Activity
import android.view.ViewTreeObserver
import com.xiyunmn.cwmhook.feature.listening.reader.ListeningReader
import com.xiyunmn.cwmhook.feature.reader.ReaderHighlight
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost.Layout
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost.PageState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** 跳转只使用现有排版或已读出的正文，绝不走宿主的翻章、订阅或联网加载入口。 */
internal class SearchNavigation(
    private val owner: () -> Activity,
    private val host: ReaderPageHost,
    private val book: SearchBook,
    private val active: () -> Boolean,
) {
    private val activity get() = owner()
    private class Origin(val chapter: String, val offset: Int, val rowTop: Int?, val raw: String?)
    private var origin: Origin? = null
    private val highlight = ReaderHighlight(host)
    private var waiting: CompletableDeferred<Unit>? = null
    private var waitingChapter: String? = null
    private var detach: (() -> Unit)? = null
    private var layoutChanged = false

    fun laidOut() {
        invalidateLayout()
        if (waitingChapter == host.chapterId(activity)) waiting?.complete(Unit)
    }

    fun invalidateLayout() {
        layoutChanged = true
        host.forget()
    }

    private suspend fun open(id: String, raw: String?, offset: Int): Layout? {
        if (!active() || host.busy(activity)) return null
        val state = host.layout(activity, id)
        if (state is Layout && host.chapterId(activity) == id) return state
        if (state !is Layout && state !== PageState.Missing) return null
        val ready = CompletableDeferred<Unit>()
        waiting = ready
        waitingChapter = id
        try {
            if (!host.open(activity, id, book.account, raw, state, offset)) return null
            if (state === PageState.Missing && withTimeoutOrNull(10_000) { ready.await() } == null) return null
            if (!active() || host.chapterId(activity) != id) return null
            return host.layout(activity, id) as? Layout
        } finally {
            waitingChapter = null
            waiting = null
        }
    }

    suspend fun jump(row: Passage, word: String, match: Int): Boolean {
        if (origin == null) {
            val here = host.position(activity, book.account) ?: return false
            val raw = host.currentContent(activity)?.takeIf { SearchText.body(it) == here.layout.text }
            origin = Origin(here.chapter.id, here.offset, here.rowTop, raw)
        }
        val current = host.chapterId(activity) == row.chapterId && host.layout(activity, row.chapterId) is Layout
        val raw = book.load(row.chapterId, readContent = !current)
        if (!active()) return false
        ListeningReader.onBrowse(activity)
        clearMarks()
        val layout = open(row.chapterId, raw, row.offset + row.matches[match]) ?: return false
        val start = row.locate(layout.text, word, match)
        if (start == null) {
            restore()
            return false
        }
        val end = start + word.length
        highlight.render(activity, layout, start, end) {
            active() && host.chapterId(activity) == row.chapterId
        }
        layoutChanged = false
        watch(row, word, match)
        return true
    }

    suspend fun restore(): Boolean {
        val point = origin ?: return false
        val raw = book.load(point.chapter) ?: point.raw
        if (!active()) return false
        clearMarks()
        val layout = open(point.chapter, raw, point.offset) ?: return false
        val line = layout.lineAt(point.offset)
        host.showLine(activity, line)
        if (host.scrolling(activity)) {
            val scroll = host.scroll(activity) ?: return false
            val position = host.rowOf(scroll, line)
            if (position < 0) return false
            host.scrollTo(scroll, position, point.rowTop ?: 0)
        }
        return true
    }

    // 换肤重建后由宿主恢复正在浏览的页，只在当前排版上重画，不再次跳章。
    fun rebind(row: Passage, word: String, match: Int) {
        clearMarks()
        layoutChanged = true
        watch(row, word, match)
    }

    private fun watch(row: Passage, word: String, match: Int) {
        val decor = activity.window.decorView
        val observer = decor.viewTreeObserver
        var shown = host.displayed(activity)
        var dirty = false
        val scrolled = ViewTreeObserver.OnScrollChangedListener { dirty = true }
        val listener = ViewTreeObserver.OnPreDrawListener {
            runCatching {
                val page = host.displayed(activity)
                if (!dirty && shown === page && !layoutChanged) return@runCatching
                dirty = false
                layoutChanged = false
                shown = page
                highlight.clear()
                if (!active() || host.busy(activity)) return@runCatching
                if (!host.scrolling(activity) && host.chapterId(activity) != row.chapterId) return@runCatching
                val layout = host.layout(activity, row.chapterId) as? Layout ?: return@runCatching
                val from = row.locate(layout.text, word, match) ?: return@runCatching
                highlight.redraw(activity, layout, from, from + word.length)
            }.onFailure { clearMarks() }
            true
        }
        observer.addOnScrollChangedListener(scrolled)
        observer.addOnPreDrawListener(listener)
        detach = {
            if (observer.isAlive) {
                observer.removeOnPreDrawListener(listener)
                observer.removeOnScrollChangedListener(scrolled)
            }
        }
    }

    fun clearMarks() {
        detach?.invoke()
        detach = null
        highlight.clear()
    }
}
