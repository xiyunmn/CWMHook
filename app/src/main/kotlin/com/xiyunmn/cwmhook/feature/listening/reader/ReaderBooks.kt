package com.xiyunmn.cwmhook.feature.listening.reader

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.feature.chapterbackup.ChapterBackupExporter
import com.xiyunmn.cwmhook.host.listening.ReaderCatalogHost
import java.io.Serializable
import java.util.concurrent.Executors

internal data class ReaderAnchor(
    val readerId: String,
    val bookId: String,
    val bookTitle: String,
    val coverUrl: String?,
    val chapterId: String,
    val chapterTitle: String,
    val offset: Int,
)

internal data class ReaderChapter(val id: String, val title: String)
internal class ReaderCatalog(val chapters: List<ReaderChapter>, val nextNeedsSubscription: Boolean)
internal data class ReaderText(val text: String, val title: String)

internal class ReaderBooks(loader: ClassLoader, val host: ReaderCatalogHost) {
    private val cache = ChapterBackupExporter(loader, "CWMHook.Listening")
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "CWMHookReader").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    private val requests = mutableSetOf<Request>()
    private var released = false

    class Displayed(val text: String, val raw: String?)
    class Loaded(
        val anchor: ReaderAnchor,
        val chapterId: String,
        val body: ReaderText,
        val raw: String?,
        val book: Serializable?,
    )
    private val recent = ArrayDeque<Loaded>()

    fun loaded(anchor: ReaderAnchor, chapterId: String): Loaded? = recent.lastOrNull {
        it.anchor.readerId == anchor.readerId && it.anchor.bookId == anchor.bookId && it.chapterId == chapterId
    }

    fun catalog(anchor: ReaderAnchor): ReaderCatalog? {
        if (host.accountId() != anchor.readerId) return null
        val rows = host.chapters(anchor.bookId, anchor.readerId)
        val at = rows.indexOfFirst { it.id == anchor.chapterId }
        if (at < 0 || !rows[at].readable || host.accountId() != anchor.readerId) return null
        // 只展示连续可读的部分，另外保留下一个断点的原因，停在章末时交给读者处理。
        var first = at
        var last = at
        while (first > 0 && rows[first - 1].readable) first--
        while (last < rows.lastIndex && rows[last + 1].readable) last++
        val chapters = rows.subList(first, last + 1).map { ReaderChapter(it.id, it.title) }
        return ReaderCatalog(chapters, rows.getOrNull(last + 1)?.needsSubscription == true)
    }

    fun load(
        context: Context,
        anchor: ReaderAnchor,
        chapterId: String,
        book: Serializable?,
        displayed: Displayed?,
        callback: (Result<ReaderText>) -> Unit,
    ): () -> Unit {
        val info = book ?: recent.lastOrNull {
            it.anchor.readerId == anchor.readerId && it.anchor.bookId == anchor.bookId
        }?.book
        val request = Request(context.applicationContext, anchor, chapterId, info, displayed, callback)
        requests.add(request)
        request.read()
        return request::cancel
    }

    fun release() {
        released = true
        requests.toList().forEach { it.cancel() }
        recent.clear()
        worker.shutdown()
        cache.shutdownIfIdle()
    }

    private inner class Request(
        private val context: Context,
        private val anchor: ReaderAnchor,
        private val chapterId: String,
        private val book: Serializable?,
        private val displayed: Displayed?,
        private var callback: ((Result<ReaderText>) -> Unit)?,
    ) {
        private val account = anchor.readerId
        private val storageId = runCatching { host.storageId() }.getOrNull()
        private val bookId = anchor.bookId
        private var cancelCheck: (() -> Unit)? = null
        private val active get() = callback != null && !released && !XposedCompat.isRetiring()

        fun cancel() {
            callback = null
            requests.remove(this)
            main.removeCallbacksAndMessages(this)
            cancelCheck?.invoke()
            cancelCheck = null
        }

        private fun deliver(result: Result<ReaderText>) {
            val notify = callback ?: return
            val send = active
            cancel()
            if (send) notify(result)
        }

        private fun fail(reason: String) = deliver(Result.failure(IllegalStateException(reason)))

        private fun sameAccount() = runCatching {
            host.accountId() == account && host.storageId() == storageId
        }.getOrDefault(false)

        private fun readChapter(): Loaded? {
            check(sameAccount())
            val entry = host.chapter(bookId, chapterId, account) ?: return null
            // 预加载的翻页与连续滚动不一定更新 curContent，先和实际排版逐章核对。
            val source = displayed?.raw?.takeIf { plainText(it) == displayed.text }
            val raw = source ?: runCatching {
                cache.readForListening(context, bookId, chapterId, storageId, entry.paid)
            }.getOrElse { if (displayed == null) throw it else null }
            val body = displayed?.text ?: raw?.let(::plainText)
            val info = book ?: runCatching { host.shelfBook(bookId) }.getOrNull()
            return Loaded(anchor, chapterId, ReaderText(body.orEmpty(), entry.title), raw, info)
        }

        private fun accept(data: Loaded, checked: Boolean, downloaded: Boolean) {
            when {
                data.body.text.isNotBlank() -> {
                    recent.removeAll {
                        it.anchor.readerId != account || it.anchor.bookId != bookId || it.chapterId == chapterId
                    }
                    recent.addLast(data)
                    if (recent.size > 2) recent.removeFirst()
                    deliver(Result.success(data.body))
                }
                data.raw != null -> fail("本章没有可朗读的正文")
                downloaded -> fail("未能取得本章正文，请在阅读器中打开后重试")
                !runCatching { storageId?.let(host::canDownload) == true }.getOrDefault(false) ->
                    fail("宿主未提供下载身份，请先在阅读器中打开本章")
                checked -> download()
                else -> preflight()
            }
        }

        fun read(checked: Boolean = false, downloaded: Boolean = false) {
            if (!active) return
            if (!ModuleLifetime.beginTask()) return cancel()
            try {
                worker.execute {
                    try {
                        val result = runCatching { readChapter() }
                        main.postAtTime({
                            if (!active) return@postAtTime
                            if (!sameAccount()) return@postAtTime fail("阅读账号已切换，请重新开始朗读")
                            val data = result.getOrElse { return@postAtTime fail("读取章节失败，请稍后重试") }
                                ?: return@postAtTime fail("章节未订阅或没有阅读权限")
                            accept(data, checked, downloaded)
                        }, this, SystemClock.uptimeMillis())
                    } finally {
                        ModuleLifetime.finishTask()
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                ModuleLifetime.finishTask()
                fail("朗读已停止")
            }
        }

        private fun preflight() {
            cancelCheck = cache.runHostDownloadPreflight(context, checkNotNull(storageId), {
                main.post { if (active) fail("宿主下载检查失败，请稍后重试") }
            }) {
                if (active) read(checked = true)
            }
        }

        private fun download() {
            if (runCatching { host.purchaseVisible(bookId) }.getOrDefault(false)) {
                return fail("请关闭本书的批量购买页后重试")
            }
            val pending = runCatching {
                host.download(bookId, chapterId, account, checkNotNull(storageId))
            }.getOrElse {
                if (!sameAccount()) return fail("阅读账号已切换，请重新开始朗读")
                return fail("宿主下载繁忙或无法启动，请稍后重试")
            }
            val deadline = SystemClock.uptimeMillis() + 300_000L
            fun observe() {
                if (!active) return
                when {
                    !sameAccount() -> fail("阅读账号已切换，请重新开始朗读")
                    !pending() -> read(downloaded = true)
                    SystemClock.uptimeMillis() >= deadline -> fail("章节下载超时，请稍后重试")
                    else -> main.postAtTime(::observe, this, SystemClock.uptimeMillis() + 350L)
                }
            }
            main.postAtTime(::observe, this, SystemClock.uptimeMillis() + 350L)
        }
    }

    // 与分页中的 TextItem 保持同一坐标，图、推荐书卡和宿主加书架提示不属于正文。
    private fun plainText(raw: String): String = raw.splitToSequence('\n')
        .filterNot { it.isEmpty() || it.contains("<img") || it.contains("<Book") }
        .joinToString("\n")
}
