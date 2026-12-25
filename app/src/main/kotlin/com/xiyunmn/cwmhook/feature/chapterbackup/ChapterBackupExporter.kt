package com.xiyunmn.cwmhook.feature.chapterbackup

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfig
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.bookshelf.ShelfBooks
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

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

    fun exportCachedBooks(context: Context, callback: Callback) {
        val appContext = context.applicationContext ?: context
        startExport(callback) { tracked ->
            val readerId = currentReaderId()
            writeOnWorker(tracked) { exportCachedBooksOnWorker(appContext, readerId) }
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
                        ModuleFileLogger.e(logTag, "Load chapter export candidates failed: ${book.bookId}", failure)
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
        startExport(callback) { tracked ->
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
        startExport(callback) { tracked ->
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
                runHostDownloadPreflight(appContext, readerId, tracked::onFailure) {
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
    private fun startExport(callback: Callback, start: (DownloadCallback) -> Unit) {
        val tracked = object : DownloadCallback {
            override fun onStarted() = callback.onStarted()

            override fun onDownloadStarted(chapterCount: Int) {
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

            override fun onSuccess(result: ChapterBackupResult) = finish { callback.onSuccess(result) }
            override fun onFailure(message: String) = finish { callback.onFailure(message) }
        }
        if (!operations.begin(tracked)) {
            callback.onFailure("已有导出任务正在进行，请稍后再试")
            return
        }
        try {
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
        check(selected.all { it.readerId == readerId }) { ACCOUNT_CHANGED }
        checkReader(readerId)
        return readerId
    }

    private fun checkReader(readerId: String) {
        check(currentReaderId() == readerId) { ACCOUNT_CHANGED }
    }

    private fun currentBlockedCount(
        context: Context,
        book: ChapterBackupBook,
        selected: List<ChapterBackupCandidate>,
        readerId: String,
    ): Int {
        return runCatching {
            selected.count { candidate ->
                !cacheState(context, book.bookId, candidate.chapterId, readerId).cached && !candidate.authorized
            }
        }.getOrElse { throwable ->
            ModuleFileLogger.w(logTag, "Failed to recheck blocked chapters before export: book=${book.bookId}", throwable)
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
                    !cacheState(context, book.bookId, candidate.chapterId, readerId).cached && candidate.authorized
                }
                .map { it.chapterId }
        }.getOrElse { throwable ->
            ModuleFileLogger.w(logTag, "Failed to recheck chapter cache before export: book=${book.bookId}", throwable)
            selected
                .filter { !it.cached && it.authorized }
                .map { it.chapterId }
        }
    }

    // 朗读复用原生预检，取消只撤销本次回调，不触碰宿主队列或导出任务。
    internal fun runHostDownloadPreflight(
        context: Context,
        readerId: String,
        onFailure: (String) -> Unit,
        onSuccess: () -> Unit,
    ): () -> Unit {
        // 371 的 getC 在断网时同步调用 resultNullCallback，网络结果则投递给主线程。
        // 预检和实际下载分别终结，超时后到达的成功回调不能再启动下载。
        val completed = AtomicBoolean()
        val success = Runnable { onSuccess() }
        val timeout = Runnable {
            if (completed.compareAndSet(false, true)) onFailure("下载前检查超时，请稍后重试")
        }
        fun complete(error: String?) {
            if (!completed.compareAndSet(false, true)) return
            mainHandler.removeCallbacks(timeout)
            if (error != null) {
                onFailure(error)
            } else if (!mainHandler.post(success)) {
                onFailure("无法提交章节下载")
            }
        }
        try {
            checkReader(readerId)
            val taskClass = Class.forName(CiweiMaoClasses.CHECK_DOWN_TASK, false, classLoader)
            val base = Class.forName(CiweiMaoClasses.BASE_TASK_NEW, false, classLoader)
            val task = taskClass.getConstructor(Context::class.java).newInstance(context)
            fun bind(name: String, methodName: String, result: (Any?) -> String?) {
                val type = Class.forName(base.name + "$" + name, false, classLoader)
                val proxy = Proxy.newProxyInstance(classLoader, arrayOf(type)) { _, method, args ->
                    if (method.name == methodName) complete(result(args?.firstOrNull()))
                    null
                }
                base.getMethod("set$name", type).invoke(task, proxy)
            }
            bind("AsyncTaskSuccessCallback", "successCallback") { if (it == null) "下载前检查结果为空" else null }
            bind("AsyncTaskFailCallback", "failCallback") {
                it?.stringMethod("getMessage")?.takeIf(String::isNotBlank) ?: "下载前检查失败"
            }
            bind("AsyncTaskResultNullCallback", "resultNullCallback") { "下载前检查失败，请检查网络连接" }
            check(mainHandler.postDelayed(timeout, PREFLIGHT_TIMEOUT_MS))
            base.getMethod("execute", Array<Any>::class.java).invoke(task, emptyArray<Any>())
        } catch (failure: Throwable) {
            ModuleFileLogger.e(logTag, "Host download preflight failed", failure)
            complete(failure.message ?: "下载前检查失败")
        }
        return {
            completed.set(true)
            mainHandler.removeCallbacks(timeout)
            mainHandler.removeCallbacks(success)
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
                ModuleFileLogger.w(logTag, "Host chapter download timeout: book=$bookId")
                writeCached()
            } else if (!mainHandler.postDelayed(writeCached, EXPORT_AFTER_DOWNLOAD_DELAY_MS)) {
                callback.onFailure("无法提交导出任务")
            }
        }
        timeout = Runnable { finish(timedOut = true) }
        try {
            checkReader(readerId)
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
                            checkReader(readerId)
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

    private fun exportCachedBooksOnWorker(context: Context, readerId: String): ChapterBackupResult {
        checkReader(readerId)
        val config = ChapterBackupConfigStore.readLocal(context)
        requireEnabled(config)
        val destination = ChapterBackupDestination(context, config.exportTreeUri, logTag)
        val books = shelfBooks()
        val batchName = "刺猬猫章节导出_${timestamp()}"
        var exportedBooks = 0
        var exportedChapters = 0
        var skipped = 0

        books.forEach { book ->
            checkReader(readerId)
            val chapters = cachedReadableChapters(context, book, readerId)
            if (chapters.isEmpty()) {
                skipped += 1
                return@forEach
            }
            checkReader(readerId)
            destination.writeBookBackup(batchName, book, chapters)
            exportedBooks += 1
            exportedChapters += chapters.size
        }

        if (exportedChapters == 0) {
            error("没有找到可导出的已缓存章节")
        }
        val result = ChapterBackupResult(
            bookCount = exportedBooks,
            chapterCount = exportedChapters,
            skippedCount = skipped,
            outputLabel = destination.rootLabel(batchName),
        )
        ModuleFileLogger.i(
            logTag,
            "Cached chapter export finished: books=${result.bookCount}, chapters=${result.chapterCount}, skipped=${result.skippedCount}, output=${result.outputLabel}",
        )
        return result
    }

    private fun loadBookCandidatesOnWorker(
        context: Context,
        book: ChapterBackupBook,
    ): List<ChapterBackupCandidate> {
        val readerId = currentReaderId()
        val divisions = divisionNames(book.bookId)
        return catalogChapters(book.bookId).mapNotNull { chapterInfo ->
            val chapterId = chapterInfo.stringMethod("getChapter_id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val divisionId = chapterInfo.stringMethod("getDivision_id")
            val authorized = hasAuth(book.bookId, chapterId)
            val cacheState = cacheState(context, book.bookId, chapterId, readerId)
            ChapterBackupCandidate(
                readerId = readerId,
                chapterId = chapterId,
                title = chapterInfo.stringMethod("getChapter_title") ?: chapterId,
                index = chapterInfo.intMethod("getChapter_index"),
                divisionId = divisionId,
                divisionTitle = divisionId?.let { divisions[it] } ?: "作品相关",
                authorized = authorized,
                cached = cacheState.cached,
                estimatedBytes = cacheState.estimatedBytes,
            )
        }.also { checkReader(readerId) }.sortedWith(compareBy<ChapterBackupCandidate> { it.index < 0 }.thenBy { it.index })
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
            val content = readCachedContent(context, book.bookId, candidate.chapterId, readerId)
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
        checkReader(readerId)
        destination.writeBookBackup(null, book, chapters, effectiveNaming, format)
        val result = ChapterBackupResult(
            bookCount = 1,
            chapterCount = chapters.size,
            skippedCount = skipped,
            outputLabel = destination.pathLabel(listOf(effectiveNaming.directoryName)),
        )
        ModuleFileLogger.i(
            logTag,
            "Selected chapter export finished: book=${book.bookId}, format=${format.displayName}, chapters=${result.chapterCount}, skipped=${result.skippedCount}, output=${result.outputLabel}",
        )
        return result
    }

    private fun cachedReadableChapters(context: Context, book: ChapterBackupBook, readerId: String): List<ChapterBackupChapter> {
        val divisions = divisionNames(book.bookId)
        val chapters = catalogChapters(book.bookId)
        return chapters.mapNotNull { chapterInfo ->
            val chapterId = chapterInfo.stringMethod("getChapter_id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val divisionId = chapterInfo.stringMethod("getDivision_id")
            val content = readCachedContent(context, book.bookId, chapterId, readerId)
                ?: return@mapNotNull null
            ChapterBackupChapter(
                chapterId = chapterId,
                title = chapterInfo.stringMethod("getChapter_title") ?: chapterId,
                index = chapterInfo.intMethod("getChapter_index"),
                divisionTitle = divisionId?.let { divisions[it] } ?: "作品相关",
                content = content,
            )
        }.sortedBy { it.index }
    }

    /** 调用方在工作线程按当前目录核实授权。付费章仅接受与当前账号配对的缓存。 */
    internal fun readForListening(
        context: Context,
        bookId: String,
        chapterId: String,
        readerId: String?,
        paid: Boolean,
    ): String? {
        if (readerId != null) checkReader(readerId)
        if (!hasAuth(bookId, chapterId)) return null
        if (readerId == null) {
            if (paid) return null
            val file = hostFile("getDownloadingPathG", bookId, chapterId) ?: return null
            return file.takeIf { it.isFile }?.readText(StandardCharsets.UTF_8)?.takeIf { it.isNotBlank() }
        }
        return readCachedContent(context, bookId, chapterId, readerId, allowShared = !paid)
    }

    private fun readCachedContent(
        context: Context,
        bookId: String,
        chapterId: String,
        readerId: String,
        allowShared: Boolean = true,
    ): String? {
        val paths = chapterCachePaths(context, bookId, chapterId, readerId)
        val gzipFile = paths.gzipFile
        if (allowShared && gzipFile.exists()) {
            return gzipFile.readText(StandardCharsets.UTF_8).takeIf { it.isNotBlank() }
        }

        val textFile = paths.textFile
        val keyFile = paths.keyFile
        if (!textFile.exists() || !keyFile.exists()) {
            return null
        }
        val cipherText = textFile.readText(StandardCharsets.UTF_8)
        val key = keyFile.readText(StandardCharsets.UTF_8)
        return runCatching { decrypt(cipherText, key).takeIf { it.isNotBlank() } }
            .getOrElse { throwable ->
                ModuleFileLogger.w(logTag, "Failed to read chapter cache: ${throwable.javaClass.simpleName}")
                null
            }
    }

    private fun cacheState(context: Context, bookId: String, chapterId: String, readerId: String): ChapterCacheState {
        val paths = chapterCachePaths(context, bookId, chapterId, readerId)
        val gzipFile = paths.gzipFile
        if (gzipFile.exists()) {
            return ChapterCacheState(cached = true, estimatedBytes = gzipFile.length().coerceAtLeast(0L))
        }
        val textFile = paths.textFile
        val keyFile = paths.keyFile
        return ChapterCacheState(
            cached = textFile.exists() && keyFile.exists(),
            estimatedBytes = if (textFile.exists()) textFile.length().coerceAtLeast(0L) else 0L,
        )
    }

    private fun shelfBooks(): List<ChapterBackupBook> =
        ShelfBooks(classLoader).allForExport().map { it.toChapterBackupBook() }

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
            ModuleFileLogger.w(logTag, "Failed to read division names: book=$bookId", throwable)
            emptyMap()
        }
    }

    private fun hasAuth(bookId: String, chapterId: String): Boolean {
        return runCatching {
            val daoFactory = Class.forName(CiweiMaoClasses.DAO_FACTORY, false, classLoader)
            val catalogDao = daoFactory.getMethod("getCatalogdao").invoke(null) ?: return false
            val auth = catalogDao.javaClass.getMethod("hasAuth", String::class.java, String::class.java)
                .invoke(catalogDao, bookId, chapterId) as? Int
            auth == 1
        }.getOrElse { throwable ->
            ModuleFileLogger.w(logTag, "Failed to read chapter auth: book=$bookId chapter=$chapterId", throwable)
            false
        }
    }

    private fun decrypt(cipherText: String, key: String): String {
        val keyBytes = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(StandardCharsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CBC/PKCS7Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(keyBytes, "AES"),
            IvParameterSpec(ByteArray(AES_BLOCK_SIZE_BYTES)),
        )
        val encryptedBytes = Base64.decode(cipherText.toByteArray(StandardCharsets.UTF_8), Base64.DEFAULT)
        return String(cipher.doFinal(encryptedBytes), StandardCharsets.UTF_8)
    }

    private fun currentReaderId(): String {
        val userClass = Class.forName(CiweiMaoClasses.LOGINED_USER, false, classLoader)
        val user = userClass.getMethod("getLoginedUser").invoke(null) ?: error(ACCOUNT_CHANGED)
        val readerInfo = user.javaClass.getMethod("getReaderInfo").invoke(user) ?: error(ACCOUNT_CHANGED)
        return readerInfo.stringMethod("getReader_id")?.takeIf { it.isNotBlank() } ?: error(ACCOUNT_CHANGED)
    }

    private fun chapterCachePaths(
        context: Context,
        bookId: String,
        chapterId: String,
        readerId: String,
    ): ChapterCachePaths {
        val bookDir = File(context.filesDir, "novelCiwei/reader/booksnew/$bookId")
        val fallbackText = File(bookDir, "$chapterId.txt")
        val fallbackGzip = File(bookDir, "${chapterId}gz.txt")
        val fallbackKey = File(context.filesDir, "Yrhlcsy8/${readerChapterKey(chapterId, readerId)}")
        return ChapterCachePaths(
            textFile = hostFile("getDownloadingPath", bookId, chapterId) ?: fallbackText,
            gzipFile = hostFile("getDownloadingPathG", bookId, chapterId) ?: fallbackGzip,
            keyFile = hostKeyFile(chapterId, readerId) ?: fallbackKey,
        )
    }

    private fun hostFile(methodName: String, bookId: String, chapterId: String): File? {
        return runCatching {
            val downThreadClass = Class.forName(CiweiMaoClasses.BUY_DOWN_THREAD, false, classLoader)
            downThreadClass.getDeclaredMethod(methodName, String::class.java, String::class.java)
                .also { it.isAccessible = true }
                .invoke(null, bookId, chapterId) as? String
        }.getOrNull()?.let(::File)
    }

    private fun hostKeyFile(chapterId: String, readerId: String): File? {
        return runCatching {
            val downThreadClass = Class.forName(CiweiMaoClasses.BUY_DOWN_THREAD, false, classLoader)
            downThreadClass.getDeclaredMethod("g1", String::class.java)
                .also { it.isAccessible = true }
                .invoke(null, readerChapterKey(chapterId, readerId)) as? String
        }.getOrNull()?.let(::File)
    }

    private fun readerChapterKey(chapterId: String, readerId: String): String {
        return runCatching {
            val base64Class = Class.forName(CiweiMaoClasses.BASE64_HELPER, false, classLoader)
            base64Class.getMethod("b1", String::class.java)
                .invoke(null, "$chapterId$readerId") as? String
        }.getOrNull() ?: android.util.Base64.encodeToString(
            "$chapterId$readerId".toByteArray(StandardCharsets.UTF_8),
            android.util.Base64.DEFAULT,
        ).trim()
    }

    private fun timestamp(): String {
        return SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    }

    private fun requireEnabled(config: ChapterBackupConfig) {
        if (!config.enabled) {
            error("个人章节导出未启用")
        }
    }

    private data class ChapterCacheState(
        val cached: Boolean,
        val estimatedBytes: Long,
    )

    private data class ChapterCachePaths(
        val textFile: File,
        val gzipFile: File,
        val keyFile: File,
    )

    private companion object {
        const val AES_BLOCK_SIZE_BYTES = 16
        const val ACCOUNT_CHANGED = "登录账号已变化，请重新打开导出页面"
        // CheckDownTask 与 SignTask 同走 371 的 getC，请求排队和连接共用这个等待上限。
        const val PREFLIGHT_TIMEOUT_MS = 330_000L
        const val DOWNLOAD_TIMEOUT_MS = 5 * 60 * 1000L
        const val EXPORT_AFTER_DOWNLOAD_DELAY_MS = 350L
    }
}
