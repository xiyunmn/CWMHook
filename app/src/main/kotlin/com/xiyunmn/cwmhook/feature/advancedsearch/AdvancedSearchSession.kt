package com.xiyunmn.cwmhook.feature.advancedsearch

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.ImageView
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.host.advancedsearch.AdvancedSearchHost
import com.xiyunmn.cwmhook.host.advancedsearch.SearchAccount
import com.xiyunmn.cwmhook.host.advancedsearch.SearchCatalog
import com.xiyunmn.cwmhook.host.advancedsearch.SearchDetailSample
import com.xiyunmn.cwmhook.host.advancedsearch.SearchResponse
import com.xiyunmn.cwmhook.host.HostBookTasks
import com.xiyunmn.cwmhook.host.advancedsearch.SearchTaskKind
import com.xiyunmn.cwmhook.host.advancedsearch.SearchTasks
import com.xiyunmn.cwmhook.host.bookshelf.ShelfCoverLoader
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException

/** 主线程管理宿主请求和窗口。解析、游标推进、证据合并及排序在同一个工作线程完成。 */
internal class AdvancedSearchSession(
    activity: Activity,
    onState: (AdvancedSearchState) -> Unit,
) {
    private val loader = activity.classLoader
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "CWMHook-Search") }
    private val tasks by lazy { SearchTasks(loader) }
    private val account = runCatching { SearchAccount(loader) }.getOrNull()
    private val covers by lazy { ShelfCoverLoader(loader) }
    private val bound = WeakHashMap<ImageView, Boolean>()
    private var sample: SearchDetailSample? = null
    private var owner: Activity? = activity
    private var listener: ((AdvancedSearchState) -> Unit)? = onState
    private var reader = runCatching { account?.current() }.getOrNull()
    private var state = AdvancedSearchState()
    private var plan = AdvancedSearchPlan()
    private var catalog = emptyList<SearchTag>()
    private var hotTags = emptyList<SearchTag>()
    private val catalogParts = mutableMapOf<SearchTaskKind, SearchCatalog>()
    private val metadata = linkedSetOf<SearchTaskKind?>()
    private val metadataJobs = mutableMapOf<SearchTaskKind?, Job>()
    private val pages = linkedMapOf<SearchPageKey, Job>()
    private val replies = mutableMapOf<SearchPageKey, Result<SearchPage>>()
    private val details = mutableMapOf<String, Set<TagEvidence>>()
    private var pendingQuery: AdvancedSearchQuery? = null
    private var pendingRound: Boolean? = null
    private var dirty = false
    @Volatile private var update: Any? = null
    private var lastDelivery = 0L
    private var roundStart = 0L
    private var nextProgressLog = 0L
    private var requestCount = 0
    private var roundMode = ""

    init {
        val cached = lastCatalog
        if (cached != null && cached.reader == reader && SystemClock.elapsedRealtime() - cached.savedAt < CATALOG_TTL) {
            catalog = cached.tags
            hotTags = cached.hot
            state = state.copy(categories = cached.categories, tags = catalog, hotTags = hotTags)
        }
    }

    private inner class Job(val kind: SearchTaskKind?, val key: SearchPageKey? = null) {
        var request: HostBookTasks.Request? = null
        val active get() = if (key == null) metadataJobs[kind] === this else pages[key] === this
        val timeout = Runnable {
            if (active) {
                stop()
                failed(this, TimeoutException())
            }
        }

        fun stop() {
            main.removeCallbacks(timeout)
            request?.stop()
            request = null
        }
    }

    fun loadMetadata() {
        if (!available() || state.metadataLoading) return
        if (state.metadataError == null && state.categories.isNotEmpty() && catalog.isNotEmpty()) {
            publish()
            return
        }
        queueMetadata()
        publish()
        advance()
    }

    private fun queueMetadata() {
        if (metadata.isEmpty()) {
            if (state.categories.isEmpty()) metadata.add(null)
            metadata.add(SearchTaskKind.OFFICIAL)
            metadata.add(SearchTaskKind.ALL)
        }
        state = state.copy(metadataLoading = true, metadataError = null)
    }

    fun refreshAccount() {
        if (available() && plan.hasQuery && state.shield?.rules !== SearchShield.active()) {
            dirty = true
            advance()
        }
    }

    fun clearResults() {
        if (!available()) return
        sample?.close()
        stopPages()
        details.clear()
        pendingQuery = null
        plan = AdvancedSearchPlan()
        state = emptyResults(AdvancedSearchQuery())
        dirty = true
        publish()
        advance()
    }

    private fun emptyResults(query: AdvancedSearchQuery) = AdvancedSearchState(
        query = query, categories = state.categories, tags = catalog, hotTags = hotTags,
        metadataLoading = state.metadataLoading, metadataError = state.metadataError,
    )

    fun search(query: AdvancedSearchQuery, reuse: Boolean = false) {
        val value = query.snapshot()
        if (!available(value)) return
        if (reuse && state.query == value && state.error == null &&
            (state.loading || pendingQuery == null && plan.hasQuery)
        ) return
        sample?.close()
        stopPages()
        val error = value.validationError()
        if (error != null) {
            state = state.copy(loading = false, continuous = false, error = error)
        } else {
            startMetrics("search")
            pendingQuery = value
            if (metadata.isNotEmpty() && !state.metadataLoading) queueMetadata()
            if (state.query != value) state = emptyResults(value)
            state = state.copy(loading = true, continuous = false, hasMore = true, error = null)
        }
        publish()
        advance()
    }

    fun loadMore(continuous: Boolean = false, resume: Boolean = false) {
        if (!available() || !state.hasMore) return
        if (state.loading && (!continuous || state.continuous)) return
        if (!state.loading) startMetrics("more")
        if (continuous) roundMode = "continuous"
        // 加载中只升级预算，当前批的请求、回包和正在合并的前缀都沿用。
        if (metadata.isNotEmpty() && !state.metadataLoading) queueMetadata()
        if (!resume || pendingQuery == null && !plan.shouldContinue) pendingRound = continuous
        state = state.copy(loading = true, continuous = continuous, error = null)
        publish()
        advance()
    }

    fun retry() {
        if (state.error == null) return
        if (state.hasMore) {
            loadMore(resume = true)
        } else if (state.query.validationError() == null) {
            search(state.query)
        }
    }

    fun cancel() {
        if (!state.loading && !state.metadataLoading && update == null) return
        val wasLoading = state.loading
        stopPages()
        // 暂停时保留未完成的目录项。仅显式加载目录、搜索或续查可以再次派发。
        stopMetadata()
        state = state.copy(
            loading = false,
            continuous = false,
            metadataLoading = false,
            metadataError = if (state.metadataLoading) "分类或标签加载不完整" else state.metadataError,
        )
        if (wasLoading) logProgress("cancelled")
        publish()
    }

    fun openBook(book: SearchBook): Boolean {
        if (!available()) return false
        val activity = owner ?: return false
        if (!AdvancedSearchHost.openBook(activity, book.id)) return false
        val id = book.id
        runCatching {
            val watcher = sample ?: SearchDetailSample(loader).also { sample = it }
            watcher.watch(activity, id) { evidence ->
                if (!available() || evidence.isEmpty()) return@watch
                details[id] = details[id].orEmpty() + evidence
                advance()
            }
        }.onFailure {
            sample?.close()
            ModuleFileLogger.w(TAG, "detail=${it.javaClass.simpleName}")
        }
        return true
    }

    fun loadCover(view: ImageView, book: SearchBook): Boolean {
        val activity = owner
        if (activity == null || activity.isFinishing || activity.isDestroyed || book.cover.isBlank()) {
            clearCover(view)
            return false
        }
        bound[view] = true
        covers.bind(view, book.cover)
        return true
    }

    fun clearCover(view: ImageView) {
        bound.remove(view)
        covers.clear(view)
    }

    fun close() {
        if (owner == null) return
        listener = null
        owner = null
        worker.shutdown()
        bound.keys.toList().forEach(::clearCover)
        reset()
    }

    private fun reset() {
        stopPages()
        stopMetadata()
        sample?.close()
        sample = null
        state = AdvancedSearchState()
        plan = AdvancedSearchPlan()
        pendingQuery = null
        details.clear()
        dirty = false
        metadata.clear()
        catalogParts.clear()
        catalog = emptyList()
        hotTags = emptyList()
    }

    private fun available(submitted: AdvancedSearchQuery? = null): Boolean {
        val activity = owner ?: return false
        if (activity.isFinishing || activity.isDestroyed || XposedCompat.isRetiring()) {
            close()
            return false
        }
        val current = runCatching { account?.current() }.getOrNull()
        if (reader == current) return true
        val next = state.forNewReader(submitted)
        reset()
        reader = current
        state = next
        queueMetadata()
        // 主动提交由 search 继续应用新条件并统一交付，旧页回调及详情操作到此失效。
        if (submitted != null) return true
        publish()
        advance()
        return false
    }

    private fun publish() {
        val receive = listener ?: return
        try {
            lastDelivery = SystemClock.uptimeMillis()
            receive(state)
        } catch (error: Throwable) {
            close()
            ModuleFileLogger.w(TAG, "delivery=${error.javaClass.simpleName}")
            return
        }
    }

    // 首屏作品请求优先。空条件直接进入标签面板时，立即加载目录。
    private fun advance() {
        if (owner == null || update != null) return
        if (state.metadataLoading && metadataJobs.isEmpty() && (!state.loading || state.pages > 0)) {
            // 分类来自本地，两份标签目录互不依赖。先登记再派发，兼容宿主同步报告无网。
            val jobs = metadata.map { Job(it) }
            for (job in jobs) metadataJobs[job.kind] = job
            for (job in jobs) if (job.active) start(job)
            if (owner == null || update != null) return
        }
        if (readyToMerge() || pendingQuery != null || pendingRound != null || dirty || details.isNotEmpty()) {
            prepare()
            return
        }
        if (!state.loading || replies.values.any { it.isFailure }) return
        // 仅补上已提交前缀腾出的空位。路径结束或变动时，先处理旧窗口内的剩余回包。
        val keys = plan.nextBatch(waitForCatalog = state.metadataLoading)
        if (keys.size <= pages.size || keys.take(pages.size) != pages.keys.toList()) return
        for (key in keys.drop(pages.size)) {
            // 无网时宿主可能在 start 内同步失败。未派发的页不能占用后续请求的位置。
            val job = Job(if (key.path.legacy) SearchTaskKind.LEGACY else SearchTaskKind.BOOKS, key)
            pages[key] = job
            start(job)
            if (!job.active || key in replies) break
        }
    }

    private fun readyToMerge(): Boolean {
        val first = pages.keys.firstOrNull() ?: return false
        if (first !in replies) return false
        return state.pages == 0 || replies.size >= 2 || replies.size == pages.size || plan.endsEarly(pages.keys, replies)
    }

    private fun start(job: Job) {
        val activity = owner ?: return
        val kind = job.kind
        val key = job.key
        if (kind == null) {
            background({ job.active }, {
                AdvancedSearchHost.categories(loader).also { check(it.isNotEmpty()) }
            }) { result ->
                result.fold(
                    onSuccess = {
                        state = state.copy(categories = it)
                        finishMetadata(job)
                    },
                    onFailure = { failed(job, it) },
                )
            }
            return
        }
        try {
            val arguments = if (key == null) emptyArray() else tasks.arguments(state.query, key.path, key.page)
            val request = tasks.request(activity.applicationContext, kind) { raw ->
                if (!job.active || !available()) return@request
                main.removeCallbacks(job.timeout)
                job.request = null
                when {
                    raw == null -> failed(job, null)
                    key != null -> background({ job.active }, { SearchResponse.page(raw) }) {
                        replies[key] = it
                        advance()
                    }
                    else -> readCatalog(job, raw, kind)
                }
            }
            job.request = request
            check(main.postDelayed(job.timeout, 30_000L))
            if (key != null) requestCount++
            request.start(arguments)
        } catch (error: Throwable) {
            if (job.active && (key == null || key !in replies)) {
                job.stop()
                failed(job, error)
            }
        }
    }

    private fun readCatalog(job: Job, raw: String, kind: SearchTaskKind) {
        background({ job.active }, { SearchResponse.catalog(raw, kind) }) { result ->
            result.fold(
                onSuccess = {
                    catalogParts[kind] = it
                    val all = catalogParts[SearchTaskKind.ALL]
                    hotTags = all?.hot.orEmpty()
                    catalog = catalogParts[SearchTaskKind.OFFICIAL]?.tags.orEmpty() + all?.tags.orEmpty() + hotTags
                    finishMetadata(job)
                },
                onFailure = { failed(job, it) },
            )
        }
    }

    private fun failed(job: Job, error: Throwable?) {
        if (!available()) return
        val key = job.key
        if (key != null) {
            replies[key] = Result.failure(error ?: RequestFailure())
            advance()
        } else {
            ModuleFileLogger.w(TAG, "metadata=${error?.javaClass?.simpleName ?: "unavailable"}")
            state = state.copy(metadataError = "分类或标签加载不完整")
            finishMetadata(job)
        }
    }

    private fun stopMetadata() {
        metadataJobs.values.forEach { it.stop() }
        metadataJobs.clear()
    }

    private fun finishMetadata(job: Job) {
        metadataJobs.remove(job.kind)
        metadata.remove(job.kind)
        state = state.copy(metadataLoading = metadata.isNotEmpty())
        if (!state.metadataLoading && state.metadataError == null && state.categories.isNotEmpty() && catalogParts.size == 2) {
            lastCatalog = Catalog(reader, state.categories, catalog, hotTags, SystemClock.elapsedRealtime())
        }
        dirty = true
        advance()
    }

    private class RequestFailure : Exception()

    private data class Prepared(
        val plan: AdvancedSearchPlan,
        val snapshot: AdvancedSearchState,
        val consumed: Int,
        val failure: Throwable?,
        val more: Boolean,
    )

    private fun prepare() {
        val token = Any()
        update = token
        val previous = plan
        val base = state
        val tags = catalog
        val hot = hotTags
        val query = pendingQuery
        val round = pendingRound
        val evidence = details.toMap()
        val keys = pages.keys.toList()
        val results = replies.toMap()
        val refresh = dirty || query != null || round != null || evidence.isNotEmpty()
        dirty = false
        background({ update === token }, {
            check(update === token)
            val next = previous.copyForUpdate()
            if (query != null) next.applyQuery(query)
            if (round != null) next.beginRound(continuous = round)
            for ((id, value) in evidence) next.supplement(id, value)
            val prefix = runCatching { next.acceptBatch(keys, results) }
            val snapshot = if (refresh || prefix.getOrNull() != 0) next.state(base.copy(hotTags = hot), tags) else base
            Prepared(next, snapshot, prefix.getOrDefault(0), prefix.exceptionOrNull(), next.shouldContinue)
        }) { result ->
            update = null
            pendingQuery = null
            // 计算期间用户可能把普通续查提升成了持续查找。
            if (pendingRound == round) pendingRound = null
            for ((id, value) in evidence) details.remove(id, value)
            result.fold(
                onSuccess = { commit(it) },
                onFailure = { error ->
                    stopPages()
                    ModuleFileLogger.w(TAG, "Search merge failed", error)
                    if (state.loading) logProgress("failure", error)
                    if (query != null) {
                        plan = AdvancedSearchPlan()
                        state = emptyResults(query)
                    }
                    state = state.copy(loading = false, continuous = false, error = "本页加载失败，请重试")
                    publish()
                },
            )
            advance()
        }
    }

    private fun commit(result: Prepared) {
        val staleShield = result.snapshot.shield?.rules !== SearchShield.active()
        if (staleShield) dirty = true
        plan = result.plan
        repeat(result.consumed) {
            val key = pages.keys.first()
            pages.remove(key)?.stop()
            replies.remove(key)
        }
        val failure = result.failure
        if (failure != null) {
            ModuleFileLogger.w(TAG, "Search page=${plan.page} failed", failure)
            stopPages()
        }
        val previous = state
        if (previous.shield !== result.snapshot.shield) result.snapshot.shield?.committed()
        val loading = previous.loading && failure == null &&
            (pages.isNotEmpty() || pendingRound != null || result.more)
        state = result.snapshot.copy(
            loading = loading,
            continuous = loading && previous.continuous,
            error = if (failure == null) previous.error else "本页加载失败，请重试",
            categories = previous.categories,
            metadataLoading = previous.metadataLoading,
            metadataError = previous.metadataError,
        )
        if (previous.loading && !loading) {
            logProgress(when {
                failure != null -> "failure"
                !state.hasMore -> "end"
                else -> "batch"
            }, failure)
        } else if (loading && result.consumed > 0 && SystemClock.uptimeMillis() >= nextProgressLog) {
            logProgress("running")
            nextProgressLog = SystemClock.uptimeMillis() + 10_000L
        }
        if (!staleShield && (!loading || previous.pages == 0 || previous.books.isEmpty() && state.books.isNotEmpty() ||
                SystemClock.uptimeMillis() - lastDelivery >= 200L)
        ) publish()
    }

    private fun startMetrics(mode: String) {
        roundMode = mode
        roundStart = SystemClock.uptimeMillis()
        nextProgressLog = roundStart
        requestCount = 0
    }

    private fun logProgress(reason: String, failure: Throwable? = null) {
        val elapsed = SystemClock.uptimeMillis() - roundStart
        if (reason != "running") {
            val outcome = when (reason) {
                "failure" -> "查询失败 · ${failure?.javaClass?.simpleName ?: "未知异常"}"
                "cancelled" -> "已取消"
                "end" -> "已查完"
                else -> "本批完成"
            }
            HookDiagnostics.recordResult("advancedsearch", "$outcome · 累计 ${state.pages} 页 · 匹配 ${state.books.size} 本 · $elapsed ms")
        }
        if (!ModuleFileLogger.recording) return
        ModuleFileLogger.i(TAG, "pages=${state.pages} candidates=${state.candidates} " +
            "matches=${state.books.size} pending=${state.pending.size} " +
            "mode=$roundMode finish=$reason requests=$requestCount elapsedMs=$elapsed paths=${plan.pathSummary()}")
    }

    // 网络任务可由窗口关闭直接撤销交付。只在后台工作及其主线程交付期间占用本代任务计数。
    private fun <T> background(valid: () -> Boolean, read: () -> T, receive: (Result<T>) -> Unit) {
        if (!ModuleLifetime.beginTask()) {
            close()
            return
        }
        try {
            worker.execute {
                val result = runCatching(read)
                val posted = main.post {
                    try {
                        if (valid() && available()) receive(result)
                    } finally {
                        ModuleLifetime.finishTask()
                    }
                }
                if (!posted) ModuleLifetime.finishTask()
            }
        } catch (error: Throwable) {
            ModuleLifetime.finishTask()
            if (valid() && available()) receive(Result.failure(error))
        }
    }

    private fun stopPages() {
        if (update != null) dirty = true
        update = null
        pendingRound = null
        pages.values.forEach { it.stop() }
        pages.clear()
        replies.clear()
    }

    // 只缓存公开分类及标签目录，作品、筛选结果和宿主对象均随窗口释放。
    private data class Catalog(
        val reader: String?,
        val categories: List<SearchCategory>,
        val tags: List<SearchTag>,
        val hot: List<SearchTag>,
        val savedAt: Long,
    )

    private companion object {
        const val TAG = "CWMHook.AdvancedSearch"
        const val CATALOG_TTL = 10 * 60_000L
        var lastCatalog: Catalog? = null
    }
}
