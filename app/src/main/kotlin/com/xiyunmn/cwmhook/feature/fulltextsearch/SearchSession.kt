package com.xiyunmn.cwmhook.feature.fulltextsearch

import android.app.Activity
import android.app.Dialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.host.listening.ReaderCatalogHost.Chapter
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost
import com.xiyunmn.cwmhook.host.reader.ReaderSearchHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal class SearchSession(
    initialActivity: Activity,
    private val reader: ReaderSearchHost,
    val autoDownload: Boolean,
    private val onClose: (SearchSession) -> Unit,
) {
    private enum class Screen { RESULTS, READER }

    var activity: Activity? = initialActivity
        private set
    private val taskId = initialActivity.taskId
    private val token = SystemClock.elapsedRealtimeNanos()
    private var pendingScreen: Screen? = null
    private var expiry: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Handler(Looper.getMainLooper()).asCoroutineDispatcher())
    private val host = reader.pages
    private val account = host.catalog.accountId()
    private val book = host.position(initialActivity, account).let { here ->
        SearchBook(initialActivity.applicationContext, host.catalog, checkNotNull(host.bookId(initialActivity)), account,
            here?.chapter?.id, here?.layout?.text)
    }
    private val navigation = SearchNavigation({ checkNotNull(activity) }, host, book, ::valid)
    private val historyStore = BookSearchHistory(initialActivity.applicationContext, account, book.id)
    private var bar: SearchBar? = null
    private var dialog: Dialog? = null
    private var scan: Job? = null
    private var pendingWord: String? = null
    private var download: Job? = null
    private var autoPending = false
    private var automatic = false
    private var submitted = false
    private var jump: Job? = null
    private var closed = false
    private var refreshPending = false
    private val limit = MutableStateFlow(40)

    var input by mutableStateOf("")
    var history by mutableStateOf(emptyList<String>())
        private set
    var word by mutableStateOf("")
        private set
    var list by mutableStateOf(LazyListState())
        private set
    val rows = mutableStateListOf<Passage>()
    var progress by mutableStateOf(ScanProgress())
        private set
    var hits by mutableStateOf(0)
        private set
    var scanning by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var downloadStatus by mutableStateOf<String?>(null)
        private set
    var downloading by mutableStateOf(false)
        private set
    var jumping by mutableStateOf(false)
        private set
    var selected by mutableStateOf(-1)
        private set
    private var occurrence = 0
    private var ordinal = 0
    private var chapters = emptyMap<String, ChapterHits>()
    private var catalogTarget: String? = null
    private var catalogPosition: CatalogSearchPosition? = null
    private var waitingForNext = false
    private var listSelection = -1
    val movedInReader get() = selected >= 0 && listSelection != selected

    init {
        historyStore.load(::acceptHistory)
    }

    private fun acceptHistory(items: List<String>) {
        if (current()) history = items
    }

    fun clearHistory() {
        if (valid()) historyStore.clear(::acceptHistory)
    }

    fun valid(): Boolean {
        val owner = activity ?: return false
        return !closed && !owner.isDestroyed && !owner.isFinishing &&
            runCatching { book.current() && host.bookId(owner) == book.id }.getOrDefault(false)
    }

    private fun current() = if (activity == null && pendingScreen != null && !closed) {
        runCatching { book.current() }.getOrDefault(false)
    } else valid()

    fun showList(query: String? = null) {
        if (!valid()) return close()
        val owner = activity ?: return
        if (dialog != null || jumping) return
        waitingForNext = false
        runCatching {
            if (query != null) input = query
            val window = searchDialog(owner, this)
            dialog = window
            window.show()
            bar?.hide()
            when {
                query != null && (query != word || pendingWord != null || error != null) -> submit()
                refreshPending -> search(word, refresh = true)
            }
        }.onFailure {
            close()
            Toast.makeText(owner, "无法打开全文搜索", Toast.LENGTH_SHORT).show()
        }
    }

    fun readerBack(): Boolean {
        val owner = activity ?: return false
        if (bar?.showing != true || dialog != null || !valid()) return false
        if (!reader.dismissMenu(owner) && bar?.drawerCovered != true) showList()
        return true
    }

    fun dismissList() {
        if (!jumping) close()
    }

    private fun hideList() {
        val old = dialog
        dialog = null
        old?.dismiss()
    }

    fun dismissed(window: Dialog) {
        if (dialog !== window) return
        if (activity?.isChangingConfigurations == true) detach() else close()
    }

    fun more() {
        if (rows.size + 8 >= limit.value) limit.value += 40
    }

    fun clearQuery() {
        if (automatic) stopDownload()
        pendingWord = null
        navigation.clearMarks()
        scan?.cancel()
        autoPending = false
        scanning = false
        rows.clear()
        hits = 0
        word = ""
        selected = -1
        chapters = emptyMap()
        catalogTarget = null
        catalogPosition = null
        listSelection = -1
        error = null
        progress = ScanProgress()
        list = LazyListState()
        limit.value = 40
        refreshPending = false
    }

    fun submit() {
        if (!valid()) return close()
        if (input.isBlank() || jumping) return
        val query = input.trim()
        if (pendingWord == query || pendingWord == null && query == word && scanning) return
        historyStore.record(query, ::acceptHistory)
        search(query)
    }

    private fun search(query: String, refresh: Boolean = false) {
        scan?.cancel()
        navigation.clearMarks()
        catalogTarget = null
        catalogPosition = null
        chapters = emptyMap()
        val sameWord = query == word
        val previous = if (sameWord) rows.getOrNull(selected) else null
        if (!sameWord) limit.value = 40
        autoPending = !refresh && autoDownload && !downloading
        refreshPending = false
        pendingWord = query
        error = null
        if (word.isEmpty()) scanning = true
        val began = SystemClock.elapsedRealtime()
        scan = scope.launch {
            var firstHitMs: Long? = null
            val staged = ArrayList<Passage>()
            try {
                book.scan(query, limit).collect { batch ->
                    if (!current()) return@collect close()
                    if (firstHitMs == null && batch.hits > 0) firstHitMs = SystemClock.elapsedRealtime() - began
                    // 同词刷新保留整页和总数直至扫描结束。换词时等首条结果或确认无命中。
                    staged.addAll(batch.rows)
                    if (pendingWord != null) {
                        if (batch.missing == null && word.isNotEmpty() && (sameWord || staged.isEmpty())) return@collect
                        pendingWord = null
                        if (!sameWord) {
                            list = LazyListState()
                            listSelection = -1
                        }
                        word = query
                        selected = -1
                        scanning = true
                        rows.clear()
                    }
                    progress = batch.progress
                    val start = rows.size
                    rows.addAll(staged)
                    hits = batch.hits
                    if (previous != null && selected < 0 && catalogPosition == null) {
                        val at = staged.indexOfFirst { it.chapterId == previous.chapterId && it.offset == previous.offset }
                        if (at >= 0) {
                            selected = start + at
                            occurrence = occurrence.coerceAtMost(rows[selected].matches.lastIndex)
                            ordinal = hitsBefore(selected) + occurrence + 1
                        }
                    }
                    staged.clear()
                    if (batch.missing != null) {
                        chapters = checkNotNull(batch.chapters)
                        resolveCatalogTarget()
                        scanning = false
                        val elapsed = SystemClock.elapsedRealtime() - began
                        val first = firstHitMs?.let { "，首条 $it ms" }.orEmpty()
                        HookDiagnostics.recordResult("fulltextsearch",
                            "已搜 ${progress.searched}/${progress.total} 章，命中 $hits 处$first，完整扫描 ${elapsed} ms")
                        if (autoPending && batch.missing.isNotEmpty()) downloadBook(batch.missing)
                        autoPending = false
                    }
                    if (bar?.showing == true) {
                        updateBar()
                        if (waitingForNext && selected < rows.lastIndex) move(1)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (pendingWord != null && !sameWord) {
                    rows.clear()
                    hits = 0
                    progress = ScanProgress()
                    word = query
                    selected = -1
                }
                error = "读取目录或章节失败，请重试"
            } finally {
                if (scan === coroutineContext[Job]) {
                    pendingWord = null
                    scanning = false
                    if (!current()) close()
                    else if (bar?.showing == true) updateBar()
                }
            }
        }
    }

    fun downloadBook(candidates: List<Chapter>? = null) {
        if (downloading || !valid()) return
        autoPending = false
        automatic = candidates != null
        submitted = false
        downloading = true
        downloadStatus = "正在检查本书缓存"
        download = scope.launch {
            try {
                val result = book.download(candidates, onSubmitted = { submitted = true }) { downloadStatus = it }
                downloadStatus = result
                HookDiagnostics.recordResult("fulltextsearch", result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                downloadStatus = "下载繁忙或启动失败，请稍后重试"
            } finally {
                if (download === coroutineContext[Job]) {
                    downloading = false
                    if (!current()) close()
                    else if (submitted && (pendingWord != null || word.isNotEmpty())) {
                        if (dialog != null && !jumping) search(pendingWord ?: word, refresh = true)
                        else refreshPending = true
                    }
                }
            }
        }
    }

    fun stopDownload() {
        if (!downloading) return
        downloadStatus = if (submitted) "已停止提交，当前批次由宿主完成" else "已取消下载"
        download?.cancel()
        downloading = false
    }

    fun select(index: Int, match: Int) {
        if (pendingWord != null) return
        val row = rows.getOrNull(index) ?: return
        navigate {
            if (!navigation.jump(row, word, match)) return@navigate false
            catalogPosition = null
            catalogTarget = null
            selected = index
            if (dialog != null) listSelection = index
            occurrence = match
            ordinal = hitsBefore(index) + match + 1
            hideList()
            updateBar()
            if (index >= rows.size - 5) more()
            true
        }
    }

    private fun move(step: Int) {
        if (jumping) return
        waitingForNext = false
        if (bar?.drawerCovered == true) return
        if (selected < 0) catalogPosition?.let { return moveFromCatalog(it.adjacent(step)) }
        val row = rows.getOrNull(selected) ?: return
        val next = occurrence + step
        when {
            next < 0 -> rows.getOrNull(selected - 1)?.let { select(selected - 1, it.matches.lastIndex) }
            next >= row.matches.size && selected == rows.lastIndex && ordinal < hits -> {
                waitingForNext = true
                more()
            }
            next >= row.matches.size -> select(selected + 1, 0)
            else -> select(selected, next)
        }
    }

    private fun updateBar() {
        val owner = activity ?: return
        val position = catalogPosition
        val title = position?.title ?: rows.getOrNull(selected)?.title ?: return
        val controls = bar ?: SearchBar(owner, reader, ::move, ::showList, ::restore, ::close).also { bar = it }
        controls.show(word, title, position?.ordinal ?: ordinal, hits, scanning,
            between = position != null && position.row == null)
    }

    fun beforeCatalogJump() {
        if (bar?.showing != true) return
        waitingForNext = false
        jump?.cancel()
        jumping = false
        navigation.clearMarks()
    }

    fun afterCatalogJump(id: String) {
        val owner = activity ?: return
        if (bar?.showing != true || !valid() || host.chapterId(owner) != id) return
        selected = -1
        catalogTarget = id
        catalogPosition = CatalogSearchPosition(reader.chapterTitle(owner), chapters[id]?.before ?: 0)
        resolveCatalogTarget()
        updateBar()
    }

    private fun resolveCatalogTarget() {
        val id = catalogTarget ?: return
        val owner = activity ?: return
        val range = chapters[id] ?: return
        if (host.chapterId(owner) != id || host.busy(owner)) return
        val layout = host.layout(owner, id) as? ReaderPageHost.Layout
        if (layout == null || range.count == 0) {
            catalogPosition = CatalogSearchPosition(range.chapter.title, range.before)
            if (range.count == 0) catalogTarget = null
            return
        }
        val page = host.pageIndex(owner)
        val start = layout.lines.firstOrNull { it.page >= page }?.start ?: layout.text.length
        val end = layout.lines.lastOrNull { it.page == page }?.end ?: start
        val point = range.atPage(layout.text, word, start, end)
        catalogTarget = null
        setCatalogPosition(point)
        point.row?.let { navigation.rebind(it, word, point.match) }
    }

    private fun setCatalogPosition(point: CatalogSearchPosition) {
        catalogPosition = point
        val row = point.row
        selected = if (row == null) -1 else rows.indexOfFirst {
            it.chapterId == row.chapterId && it.offset == row.offset
        }
        occurrence = point.match
        ordinal = point.ordinal
    }

    private fun moveFromCatalog(target: Int) {
        var before = 0
        for ((index, row) in rows.withIndex()) {
            val next = before + row.matches.size
            if (target in (before + 1)..next) return select(index, target - before - 1)
            before = next
        }
        val range = chapters.values.firstOrNull { it.contains(target) } ?: return
        navigate {
            val point = book.find(range, word, target) ?: return@navigate false
            val row = point.row ?: return@navigate false
            if (!navigation.jump(row, word, point.match)) return@navigate false
            catalogTarget = null
            setCatalogPosition(point)
            updateBar()
            true
        }
    }

    private fun hitsBefore(index: Int): Int {
        var total = 0
        for (i in 0 until index) total += rows[i].matches.size
        return total
    }

    private fun restore() = navigate {
        if (!navigation.restore()) return@navigate false
        close()
        true
    }

    private fun navigate(action: suspend () -> Boolean) {
        if (!valid()) return close()
        if (jumping) return
        jumping = true
        jump = scope.launch {
            try {
                val success = try {
                    action()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (!success && valid()) {
                    Toast.makeText(checkNotNull(activity), "无法定位原文，请检查章节权限或重新搜索", Toast.LENGTH_SHORT).show()
                }
            } finally {
                jumping = false
                if (!current()) close()
            }
        }
    }

    fun onLayout() {
        if (!valid()) return close()
        navigation.laidOut()
        if (catalogTarget != null && bar?.showing == true) {
            resolveCatalogTarget()
            updateBar()
        }
        if (bar?.needsRefresh() == true) refreshTheme()
    }

    fun pause() {
        if (!valid()) return close()
        stopInteractions()
    }

    private fun stopInteractions() {
        autoPending = false
        waitingForNext = false
        jump?.cancel()
        jumping = false
        stopDownload()
    }

    // Bundle 只携带本进程内的会话标记，正文、关键词、原进度和查询任务都留在内存中。
    fun save(state: Bundle) {
        state.putLong(STATE_KEY, token)
    }

    fun detach() {
        val owner = activity ?: return
        if (!owner.isChangingConfigurations || owner.isFinishing) return close()
        // performDestroy 可能已将旧 Activity 标记为 destroyed，此处只拆除窗口，重绑时再校验新页面。
        if (pendingScreen == null) {
            pendingScreen = if (dialog != null) Screen.RESULTS else Screen.READER
        }
        stopInteractions()
        navigation.clearMarks()
        bar?.hide()
        bar = null
        val position = list.firstVisibleItemIndex
        val offset = list.firstVisibleItemScrollOffset
        if (dialog != null) listSelection = selected
        hideList()
        list = LazyListState(position, offset)
        host.forget()
        activity = null
        expiry = scope.launch {
            delay(10_000)
            if (activity == null) close()
        }
    }

    fun reattach(owner: Activity, state: Bundle?) {
        if (closed || activity != null || pendingScreen == null || state?.getLong(STATE_KEY) != token) return
        if (owner.taskId != taskId || !LibraryToolsConfigStore.readLocal(owner).fullTextSearch) return close()
        activity = owner
        if (!valid()) return close()
        expiry?.cancel()
        expiry = null
    }

    fun resume() {
        if (!valid()) return close()
        val screen = pendingScreen
        pendingScreen = null
        when (screen) {
            Screen.RESULTS -> showList()
            Screen.READER -> {
                val row = catalogPosition?.row ?: rows.getOrNull(selected)
                if (row == null && catalogPosition == null) return showList()
                updateBar()
                if (row != null) navigation.rebind(row, word, occurrence)
            }
            null -> refreshTheme()
        }
    }

    fun refreshTheme() {
        val owner = activity ?: return
        if (bar == null) return
        ModuleViewTaskRegistry.postOnAnimation(owner.window.decorView) {
            if (activity !== owner || !valid()) return@postOnAnimation
            val controls = bar ?: return@postOnAnimation
            val showing = controls.showing
            if (controls.needsRefresh()) {
                controls.hide()
                bar = null
                if (showing) updateBar()
            }
            if (showing && !jumping) navigation.invalidateLayout()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        onClose(this)
        scope.cancel()
        book.release()
        navigation.clearMarks()
        bar?.hide()
        bar = null
        hideList()
        activity = null
        rows.clear()
        host.forget()
    }

    private companion object {
        const val STATE_KEY = "com.xiyunmn.cwmhook.fulltextsearch.session"
    }
}
