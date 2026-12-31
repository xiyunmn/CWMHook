package com.xiyunmn.cwmhook.feature.chapterbackup

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfig
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.ArrayList
import java.util.concurrent.Executors

internal class ChapterBackupExporter(
    private val classLoader: ClassLoader,
    private val logTag: String,
) {
    interface Callback {
        fun onStarted()
        fun onSuccess(result: ChapterBackupResult)
        fun onFailure(message: String)
    }

    interface DownloadCallback : Callback {
        fun onDownloadStarted(chapterCount: Int)
        fun onDownloadProgress(progress: Int)
    }

    interface CandidateCallback {
        fun onStarted()
        fun onSuccess(book: ChapterBackupBook, candidates: List<ChapterBackupCandidate>)
        fun onFailure(message: String)
    }

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "CWMHookChapterExport").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val access = ChapterAccess(classLoader, logTag)
    private val operations = Operations()

    /** 目录读取与导出共用热重载计数。用每次导出的回调实例识别重复、过期的终结通知。 */
    internal class Operations {
        private var activeOperations = 0
        private var exportOwner: Callback? = null
        private var stopped = false

        @Synchronized fun begin(export: Callback? = null): Boolean {
            if (stopped || (export != null && exportOwner != null)) return false
            if (export != null) exportOwner = export
            activeOperations++
            return true
        }

        @Synchronized fun finish(export: Callback? = null): Boolean {
            if (export != null && exportOwner !== export) return false
            if (export != null) exportOwner = null
            activeOperations--
            return true
        }

        @Synchronized fun isIdle(): Boolean = activeOperations == 0

        @Synchronized fun stopIfIdle(): Boolean {
            if (activeOperations != 0) return false
            stopped = true
            return true
        }
    }

    fun loadBookCandidates(context: Context, bookInfo: Any?, callback: CandidateCallback) {
        val book = bookInfo?.toChapterBackupBook() ?: run {
            callback.onFailure("未识别当前作品")
            return
        }
        loadBookCandidates(context, book, callback)
    }

    fun loadBookCandidates(context: Context, book: ChapterBackupBook, callback: CandidateCallback) {
        val appContext = context.applicationContext ?: context
        if (!operations.begin()) {
            callback.onFailure("章节导出正在重新加载，请稍后重试")
            return
        }
        try {
            callback.onStarted()
            executor.execute {
                val result = runCatching { loadBookCandidatesOnWorker(appContext, book) }
                val posted = mainHandler.post {
                    operations.finish()
                    result.onSuccess { callback.onSuccess(book, it) }.onFailure { failure ->
                        ModuleFileLogger.e(logTag, "Load chapter export candidates failed", failure)
                        callback.onFailure(failure.message ?: "读取目录失败")
                    }
                }
                if (!posted) operations.finish()
            }
        } catch (failure: Throwable) {
            operations.finish()
            ModuleFileLogger.e(logTag, "Cannot submit chapter catalog read", failure)
            callback.onFailure("读取目录失败")
        }
    }

    fun exportSelectedChapters(
        context: Context,
        book: ChapterBackupBook,
        selected: List<ChapterBackupCandidate>,
        naming: ChapterBackupNaming? = null,
        format: ChapterBackupFormat = ChapterBackupFormat.TXT,
        callback: Callback,
    ) {
        if (selected.isEmpty()) {
            callback.onFailure("请先选择章节")
            return
        }
        val appContext = context.applicationContext ?: context
        startExport(callback, format, selected.size) { tracked ->
            writeOnWorker(tracked) { exportSelectedChaptersOnWorker(appContext, book, selected, naming, format) }
        }
    }

    fun exportSelectedChaptersWithHostDownload(
        context: Context,
        book: ChapterBackupBook,
        selected: List<ChapterBackupCandidate>,
        downloadType: String?,
        naming: ChapterBackupNaming? = null,
        format: ChapterBackupFormat = ChapterBackupFormat.TXT,
        callback: Callback,
    ) {
        val appContext = context.applicationContext ?: context
        val distinct = selected.distinctBy { it.chapterId }
        if (distinct.isEmpty()) {
            callback.onFailure("请先选择章节")
            return
        }
        startExport(callback, format, distinct.size) { tracked ->
            val readerId = checkedReader(distinct)
            val blocked = currentBlockedCount(appContext, book, distinct, readerId)
            if (blocked > 0) {
                tracked.onFailure("包含 $blocked 章不可导出的章节，请重新选择")
                return@startExport
            }
            fun writeCached() = writeOnWorker(tracked) {
                exportSelectedChaptersOnWorker(appContext, book, distinct, naming, format)
            }
            val pending = currentPendingDownloadIds(appContext, book, distinct, readerId)
            if (pending.isEmpty()) {
                writeCached()
                return@startExport
            }
            val posted = mainHandler.post {
                access.runHostDownloadPreflight(appContext, readerId, tracked::onFailure) {
                    startHostDownload(book.bookId, readerId, pending, downloadType, tracked, ::writeCached)
                }
            }
            if (!posted) tracked.onFailure("无法提交下载前检查")
        }
    }

    fun shutdownIfIdle(): Boolean {
        if (!operations.stopIfIdle()) return false
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        return true
    }

    fun isIdle(): Boolean = operations.isIdle()

    // 目录读取只参与热重载计数。实际导出从预检到写入完成始终独占同一个导出器。
    private fun startExport(
        callback: Callback,
        format: ChapterBackupFormat,
        count: Int,
        start: (DownloadCallback) -> Unit,
    ) {
        val startedAt = SystemClock.elapsedRealtime()
        val tracked = object : DownloadCallback {
            override fun onStarted() = callback.onStarted()

            override fun onDownloadStarted(chapterCount: Int) {
                ModuleFileLogger.i(logTag, "开始下载 $chapterCount 章")
                (callback as? DownloadCallback)?.onDownloadStarted(chapterCount)
            }

            override fun onDownloadProgress(progress: Int) {
                (callback as? DownloadCallback)?.onDownloadProgress(progress)
            }

            private fun finish(deliver: () -> Unit) {
                val result = Runnable { if (operations.finish(this)) deliver() }
                if (Looper.myLooper() == Looper.getMainLooper()) result.run()
                else if (!mainHandler.post(result)) {
                    operations.finish(this)
                }
            }

            private fun record(summary: String) {
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                HookDiagnostics.recordResult("chapterbackup", "${format.displayName} · $summary · $elapsed ms")
            }

            override fun onSuccess(result: ChapterBackupResult) = finish {
                record(buildString {
                    append("已导出 ${result.chapterCount} 章")
                    if (result.skippedCount > 0) append(" · 跳过 ${result.skippedCount} 章")
                    if (result.missingIllustrations > 0) append(" · 缺图 ${result.missingIllustrations} 张")
                })
                callback.onSuccess(result)
            }

            override fun onFailure(message: String) = finish {
                val reason = when {
                    message == ChapterAccess.ACCOUNT_CHANGED -> "登录状态变化"
                    message.contains("超时") -> "请求超时"
                    message.contains("不可导出") -> "章节不可导出"
                    message.contains("缓存") -> "缓存不可用"
                    message.contains("下载") -> "下载失败"
                    else -> "导出失败"
                }
                record(reason)
                callback.onFailure(message)
            }
        }
        if (!operations.begin(tracked)) {
            callback.onFailure("已有导出任务正在进行，请稍后再试")
            return
        }
        try {
            ModuleFileLogger.i(logTag, "开始导出 ${format.displayName}，已选 $count 章")
            tracked.onStarted()
            start(tracked)
        } catch (failure: Throwable) {
            ModuleFileLogger.e(logTag, "Cannot start chapter export", failure)
            tracked.onFailure(failure.message ?: "导出启动失败")
        }
    }

    private fun writeOnWorker(callback: Callback, write: () -> ChapterBackupResult) {
        try {
            executor.execute {
                runCatching(write).onSuccess(callback::onSuccess).onFailure { failure ->
                    ModuleFileLogger.e(logTag, "Chapter export failed", failure)
                    callback.onFailure(failure.message ?: "导出失败")
                }
            }
        } catch (failure: Throwable) {
            ModuleFileLogger.e(logTag, "Cannot submit chapter export", failure)
            callback.onFailure("无法提交导出任务")
        }
    }

    private fun checkedReader(selected: List<ChapterBackupCandidate>): String {
        val readerId = selected.first().readerId
        check(selected.all { it.readerId == readerId }) { ChapterAccess.ACCOUNT_CHANGED }
        access.checkReader(readerId)
        return readerId
    }

    private fun currentBlockedCount(
        context: Context,
        book: ChapterBackupBook,
        selected: List<ChapterBackupCandidate>,
        readerId: String,
    ): Int {
        return runCatching {
            selected.count { candidate ->
                !access.isChapterCached(context, book.bookId, candidate.chapterId, readerId) && !candidate.authorized
            }
        }.getOrElse { throwable ->
            ModuleFileLogger.w(logTag, "Failed to recheck blocked chapters before export", throwable)
            selected.count { !it.cached && !it.authorized }
        }
    }

    private fun currentPendingDownloadIds(
        context: Context,
        book: ChapterBackupBook,
        selected: List<ChapterBackupCandidate>,
        readerId: String,
    ): List<String> {
        return runCatching {
            selected
                .filter { candidate ->
                    !access.isChapterCached(context, book.bookId, candidate.chapterId, readerId) && candidate.authorized
                }
                .map { it.chapterId }
        }.getOrElse { throwable ->
            ModuleFileLogger.w(logTag, "Failed to recheck chapter cache before export", throwable)
            selected
                .filter { !it.cached && it.authorized }
                .map { it.chapterId }
        }
    }

    private fun startHostDownload(
        bookId: String,
        readerId: String,
        pendingDownloadIds: List<String>,
        downloadType: String?,
        callback: DownloadCallback,
        writeCached: () -> Unit,
    ) {
        // 371 的监听器由单例 Handler 分发，回调线程取决于其首次初始化位置。
        // 监听器替换、进度更新、超时和终结均在主线程串行处理。
        var completed = false
        var restoreHostListener: (() -> Unit)? = null
        lateinit var timeout: Runnable
        fun finish(error: String? = null, timedOut: Boolean = false) {
            if (completed) return
            completed = true
            mainHandler.removeCallbacks(timeout)
            restoreHostListener?.invoke()
            if (error != null) {
                callback.onFailure(error)
            } else if (timedOut) {
                ModuleFileLogger.w(logTag, "Host chapter download timed out, using cached chapters")
                writeCached()
            } else if (!mainHandler.postDelayed(writeCached, EXPORT_AFTER_DOWNLOAD_DELAY_MS)) {
                callback.onFailure("无法提交导出任务")
            }
        }
        timeout = Runnable { finish(timedOut = true) }
        try {
            access.checkReader(readerId)
            val downThreadClass = Class.forName(CiweiMaoClasses.BUY_DOWN_THREAD, false, classLoader)
            val instance = downThreadClass.getMethod("getIntance").invoke(null)
            val downloads = downThreadClass.getMethod("getDownMap").invoke(instance) as Map<*, *>
            // downList 对已入队的同一本书直接返回，不能将其回调当成本次请求的结果。
            check(!downloads.containsKey(bookId)) { "本书正在下载，请完成后再导出" }
            val listenerField = downThreadClass.getDeclaredField("oncomplete").apply { isAccessible = true }
            val listenerClass = listenerField.type
            val originalListener = listenerField.get(instance)
            val proxy = Proxy.newProxyInstance(classLoader, arrayOf(listenerClass)) { _, method, args ->
                invokeOriginalDownloadListener(originalListener, method, args)
                if ((method.name == "onSuc" || method.name == "onFail") && args?.getOrNull(0) == bookId) {
                    val progress = args.getOrNull(2) as? Int ?: -1
                    mainHandler.post {
                        if (completed) return@post
                        try {
                            access.checkReader(readerId)
                            callback.onDownloadProgress(progress)
                            // onFail 也按批次累计进度，达到 100% 后沿用已有缓存的导出规则。
                            if (progress >= 100) finish()
                        } catch (failure: Throwable) {
                            finish(failure.message ?: "下载进度处理失败")
                        }
                    }
                }
                null
            }
            restoreHostListener = {
                runCatching {
                    if (listenerField.get(instance) === proxy) listenerField.set(instance, originalListener)
                }.onFailure { ModuleFileLogger.w(logTag, "Failed to restore host download listener", it) }
            }
            downThreadClass.getMethod("setOnDownCompleteListener", listenerClass).invoke(instance, proxy)
            callback.onDownloadStarted(pendingDownloadIds.size)
            check(mainHandler.postDelayed(timeout, DOWNLOAD_TIMEOUT_MS))
            downThreadClass.getMethod("downList", String::class.java, List::class.java, String::class.java)
                .invoke(instance, bookId, ArrayList(pendingDownloadIds), downloadType)
            // 预检期间可能已经缓存完毕。宿主去除已缓存章节后，空队列不会发进度通知。
            if (!downloads.containsKey(bookId)) finish()
        } catch (failure: Throwable) {
            ModuleFileLogger.e(logTag, "Host chapter download failed to start", failure)
            finish(failure.message ?: "下载启动失败")
        }
    }

    private fun invokeOriginalDownloadListener(originalListener: Any?, method: Method, args: Array<out Any?>?) {
        if (originalListener == null) {
            return
        }
        runCatching {
            method.invoke(originalListener, *(args ?: emptyArray()))
        }.onFailure { throwable ->
            val cause = (throwable as? InvocationTargetException)?.targetException ?: throwable
            ModuleFileLogger.w(logTag, "Original host download listener failed", cause)
        }
    }

    private fun loadBookCandidatesOnWorker(
        context: Context,
        book: ChapterBackupBook,
    ): List<ChapterBackupCandidate> {
        val readerId = access.currentReaderId()
        val divisions = divisionNames(book.bookId)
        return catalogChapters(book.bookId).mapNotNull { chapterInfo ->
            val chapterId = chapterInfo.stringMethod("getChapter_id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val divisionId = chapterInfo.stringMethod("getDivision_id")
            val authorized = access.hasAuth(book.bookId, chapterId)
            ChapterBackupCandidate(
                readerId = readerId,
                chapterId = chapterId,
                title = chapterInfo.stringMethod("getChapter_title") ?: chapterId,
                index = chapterInfo.intMethod("getChapter_index"),
                divisionId = divisionId,
                divisionTitle = divisionId?.let { divisions[it] } ?: "作品相关",
                authorized = authorized,
                cached = access.isChapterCached(context, book.bookId, chapterId, readerId),
            )
        }.also { access.checkReader(readerId) }.sortedWith(compareBy<ChapterBackupCandidate> { it.index < 0 }.thenBy { it.index })
    }

    private fun exportSelectedChaptersOnWorker(
        context: Context,
        book: ChapterBackupBook,
        selected: List<ChapterBackupCandidate>,
        naming: ChapterBackupNaming?,
        format: ChapterBackupFormat,
    ): ChapterBackupResult {
        val config = ChapterBackupConfigStore.readLocal(context)
        requireEnabled(config)
        val readerId = checkedReader(selected)
        val destination = ChapterBackupDestination(context, config.exportTreeUri, logTag)
        val effectiveNaming = naming ?: ChapterBackupNaming(
            directoryName = book.defaultExportBaseName(),
            fileName = book.defaultExportBaseName(),
        )
        var skipped = 0
        val chapters = selected.mapNotNull { candidate ->
            val content = access.readCachedContent(context, book.bookId, candidate.chapterId, readerId)
            if (content == null) {
                skipped += 1
                return@mapNotNull null
            }
            ChapterBackupChapter(
                chapterId = candidate.chapterId,
                title = candidate.title,
                index = candidate.index,
                divisionTitle = candidate.divisionTitle,
                content = content,
            )
        }.sortedBy { it.index }
        if (chapters.isEmpty()) {
            error("没有可导出的已缓存章节")
        }
        access.checkReader(readerId)
        ModuleFileLogger.i(logTag, "已读取 ${chapters.size} 章，跳过 $skipped 章，开始写入 ${format.displayName}")
        val missingIllustrations = destination.writeBookBackup(
            book, chapters, effectiveNaming, format, config.includeIllustrations,
        ) {
            access.checkReader(readerId)
        }
        return ChapterBackupResult(
            chapterCount = chapters.size,
            skippedCount = skipped,
            outputLabel = destination.pathLabel(listOf(effectiveNaming.directoryName)),
            missingIllustrations = missingIllustrations,
        )
    }

    private fun catalogChapters(bookId: String): List<Any> {
        val daoFactory = Class.forName(CiweiMaoClasses.DAO_FACTORY, false, classLoader)
        val catalogDao = daoFactory.getMethod("getCatalogdao").invoke(null) ?: return emptyList()
        val list = catalogDao.javaClass.getMethod("getChapterInfo", String::class.java)
            .invoke(catalogDao, bookId) as? List<*> ?: return emptyList()
        return list.filterNotNull()
    }

    private fun divisionNames(bookId: String): Map<String, String> {
        return runCatching {
            val daoFactory = Class.forName(CiweiMaoClasses.DAO_FACTORY, false, classLoader)
            val divisionDao = daoFactory.getMethod("getDivisiondao").invoke(null) ?: return emptyMap()
            val list = divisionDao.javaClass.getMethod("getDivisionInfo", String::class.java)
                .invoke(divisionDao, bookId) as? List<*> ?: return emptyMap()
            list.mapNotNull { division ->
                val id = division?.stringMethod("getDivision_id") ?: return@mapNotNull null
                val name = division.stringMethod("getDivision_name") ?: id
                id to name
            }.toMap()
        }.getOrElse { throwable ->
            ModuleFileLogger.w(logTag, "Failed to read division names", throwable)
            emptyMap()
        }
    }

    private fun requireEnabled(config: ChapterBackupConfig) {
        if (!config.enabled) {
            error("章节导出未启用")
        }
    }

    private companion object {
        const val DOWNLOAD_TIMEOUT_MS = 5 * 60 * 1000L
        const val EXPORT_AFTER_DOWNLOAD_DELAY_MS = 350L
    }
}
