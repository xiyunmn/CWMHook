package com.xiyunmn.cwmhook.feature.fulltextsearch

import android.content.Context
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.feature.chapterbackup.ChapterAccess
import com.xiyunmn.cwmhook.host.listening.ReaderCatalogHost
import com.xiyunmn.cwmhook.host.listening.ReaderCatalogHost.Chapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal data class ScanProgress(
    val total: Int = 0,
    val checked: Int = 0,
    val searched: Int = 0,
    val locked: Int = 0,
    val failed: Int = 0,
) {
    val missing get() = checked - searched - locked - failed
}

internal class SearchBatch(
    val progress: ScanProgress,
    val rows: List<Passage>,
    val hits: Int,
    val missing: List<Chapter>? = null,
    val chapters: Map<String, ChapterHits>? = null,
)

/** 预检可能耗时。只允许两次目录检查都可读、且宿主仍明确授权的同一章入队。 */
internal fun confirmedDownloads(
    candidates: List<Chapter>,
    lookup: (String) -> Chapter?,
    authorized: (String) -> Boolean,
    cached: (Chapter) -> Boolean,
): List<Chapter> = candidates.mapNotNull { before ->
    if (!before.readable || before.needsSubscription || before.id.isBlank()) return@mapNotNull null
    val now = lookup(before.id) ?: return@mapNotNull null
    now.takeIf {
        it.id == before.id && it.readable && !it.needsSubscription && it.paid == before.paid &&
            authorized(it.id) && !cached(it)
    }
}

internal class SearchBook(
    private val context: Context,
    private val catalog: ReaderCatalogHost,
    val id: String,
    val account: String,
    private val visibleChapter: String?,
    private val visibleText: String?,
) {
    private val access = ChapterAccess(context.classLoader, "CWMHook.FullTextSearch")
    private val storageId = catalog.storageId()
    private val worker = Dispatchers.IO.limitedParallelism(3)
    private val cache = ChapterTextCache(access)

    fun release() = cache.clear()

    fun current() = !XposedCompat.isRetiring() && catalog.accountId() == account && catalog.storageId() == storageId

    private suspend fun checkSession() {
        currentCoroutineContext().ensureActive()
        if (!current()) throw CancellationException("阅读账号已切换")
    }

    private suspend fun chapters(): List<Chapter> {
        checkSession()
        val entries = catalog.searchChapters(id, account).filter { it.id.isNotBlank() }.distinctBy { it.id }
        checkSession()
        return entries
    }

    suspend fun load(chapterId: String, readContent: Boolean = true): String? = withContext(worker) {
        checkSession()
        val chapter = checkNotNull(catalog.chapter(id, chapterId, account))
        check(access.hasAuth(id, chapterId))
        if (!readContent) return@withContext null
        val raw = if (storageId == null) access.readAuthorized(context, id, chapterId, null, chapter.paid)
            else access.readCachedContent(context, id, chapterId, storageId, allowShared = !chapter.paid)
        checkSession()
        raw
    }

    private class Read(val chapter: Chapter, val text: String? = null, val failed: Boolean = false)

    private fun read(chapter: Chapter, files: ChapterAccess.BookFiles): Read {
        // getChapterInfo 已读取 hasAuth 所查的同一 catalog1.auth_access。
        if (!chapter.readable) return Read(chapter)
        return try {
            val source = files.source(chapter.id, chapter.paid)
            if (source == null) Read(chapter, visibleText.takeIf { chapter.id == visibleChapter })
            else {
                val text = cache.read(chapter.id, source)
                Read(chapter, text, failed = text == null)
            }
        } catch (_: Exception) {
            Read(chapter, failed = true)
        }
    }

    private suspend fun readWindow(window: List<Chapter>, files: ChapterAccess.BookFiles) = coroutineScope {
        // 少量并发隐藏文件等待，按目录次序合并。取消换词时最多只剩当前几次文件读取。
        window.chunked(4).map { part ->
            async(worker) {
                part.map {
                    ensureActive()
                    read(it, files)
                }
            }
        }.awaitAll().flatten()
    }

    // 目录可能直接跳到很靠后的章节。只读取命中章，避免为中间所有页生成摘要。
    suspend fun find(index: ChapterHits, word: String, ordinal: Int) = withContext(worker) {
        val chapter = index.chapter
        val raw = load(chapter.id)
        val text = raw?.let(SearchText::body) ?: visibleText?.takeIf { chapter.id == visibleChapter }
        text?.let { index.match(it, word, ordinal) }
    }

    fun scan(word: String, demand: StateFlow<Int>) = flow {
        val entries = chapters()
        val files = access.BookFiles(context, id, storageId)
        val results = SearchResults(word)
        val missing = ArrayList<Chapter>()
        val ranges = LinkedHashMap<String, ChapterHits>(entries.size)
        var progress = ScanProgress(total = entries.size)
        var lastUpdate = System.nanoTime()
        var first = true
        emit(SearchBatch(progress, emptyList(), 0))
        for (window in entries.chunked(12)) {
            checkSession()
            val loaded = readWindow(window, files)
            checkSession()
            for (item in loaded) {
                val before = results.hits
                progress = progress.copy(checked = progress.checked + 1)
                when {
                    !item.chapter.readable -> progress = progress.copy(locked = progress.locked + 1)
                    item.failed -> progress = progress.copy(failed = progress.failed + 1)
                    item.text == null -> missing.add(item.chapter)
                    else -> {
                        progress = progress.copy(searched = progress.searched + 1)
                        results.add(item.chapter, item.text, demand.value)
                    }
                }
                ranges[item.chapter.id] = ChapterHits(item.chapter, before, results.hits - before)
            }
            val paging = results.pending && demand.value > results.size
            if (paging) results.expand(demand.value) { chapter -> loadPage(chapter, files) }
            val now = System.nanoTime()
            if (paging || (first && results.hits > 0) || now - lastUpdate >= 50_000_000L) {
                emit(SearchBatch(progress, results.takeRows(), results.hits))
                first = results.hits == 0
                lastUpdate = now
            }
        }
        checkSession()
        emit(SearchBatch(progress, results.takeRows(), results.hits, missing, ranges))
        // 首轮已算出全书命中数。后续只为滚到的命中生成摘要。
        while (results.pending) {
            val limit = demand.first { it > results.size }
            checkSession()
            results.expand(limit) { chapter -> loadPage(chapter, files) }
            emit(SearchBatch(progress, results.takeRows(), results.hits))
        }
    }.flowOn(worker).buffer(0)

    private suspend fun loadPage(chapter: Chapter, files: ChapterAccess.BookFiles): String {
        checkSession()
        val current = catalog.chapter(id, chapter.id, account)
        if (current == null || current.paid != chapter.paid) error("章节权限已变更")
        return read(current, files).text ?: error("章节缓存已变更")
    }

    private fun cached(chapter: Chapter): Boolean = storageId != null &&
        access.isChapterCached(context, id, chapter.id, storageId, chapter.paid)

    private suspend fun preflight(reader: String) = suspendCancellableCoroutine<String?> { continuation ->
        val cancel = access.runHostDownloadPreflight(context, reader, { continuation.resume(it) }) {
            continuation.resume(null)
        }
        continuation.invokeOnCancellation { cancel() }
    }

    /** 只向宿主提交明确、已授权的章节 ID。停止时让已提交的小批次自行收尾。 */
    suspend fun download(
        candidates: List<Chapter>?,
        onSubmitted: () -> Unit,
        progress: (String) -> Unit,
    ): String {
        val reader = storageId?.takeIf(catalog::canDownload) ?: return "当前账号无法下载，请先登录"
        val missing = candidates ?: withContext(worker) {
            val entries = chapters()
            if (entries.isEmpty()) return@withContext null
            val files = access.BookFiles(context, id, reader)
            entries.filter { chapter ->
                checkSession()
                chapter.readable && files.source(chapter.id, chapter.paid) == null
            }
        } ?: return "尚未取得本书目录"
        if (missing.isEmpty()) return "没有需要下载的可读章节"
        checkSession()
        progress("正在检查下载权限")
        if (preflight(reader) != null) return "下载检查失败，请稍后重试"
        var completed = 0
        var downloaded = 0
        for (batch in missing.chunked(12)) {
            val allowed = withContext(worker) {
                checkSession()
                confirmedDownloads(batch, { catalog.chapter(id, it, account) }, { access.hasAuth(id, it) }, ::cached)
            }
            if (allowed.isNotEmpty()) {
                checkSession()
                if (catalog.purchaseVisible(id)) return "请关闭本书的批量购买页后重试"
                progress("正在下载 $completed/${missing.size} 章")
                val pending = catalog.downloadChapters(id, allowed.map { it.id }, account, reader)
                onSubmitted()
                val finished = withTimeoutOrNull(300_000L) {
                    do {
                        delay(350)
                        checkSession()
                    } while (pending())
                    true
                }
                if (finished != true) return "下载超时，请稍后重试"
                downloaded += withContext(worker) {
                    allowed.count {
                        checkSession()
                        cached(it)
                    }
                }
            }
            completed += batch.size
        }
        val skipped = completed - downloaded
        return if (skipped == 0) "已下载 $downloaded 章" else "已下载 $downloaded 章，跳过或失败 $skipped 章"
    }
}
