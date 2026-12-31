package com.xiyunmn.cwmhook.feature.chapterbackup

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.io.File
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 导出、听书和本书搜索共用当前账号的章节缓存与宿主预检。 */
internal class ChapterAccess(private val classLoader: ClassLoader, private val logTag: String) {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun checkReader(readerId: String) {
        check(currentReaderId() == readerId) { ACCOUNT_CHANGED }
    }

    // 取消只撤销本次回调，不触碰宿主队列或导出任务。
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

    /** 调用方在工作线程按当前目录核实授权。付费章仅接受与当前账号配对的缓存。 */
    fun readAuthorized(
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

    fun readCachedContent(
        context: Context,
        bookId: String,
        chapterId: String,
        readerId: String,
        allowShared: Boolean = true,
    ): String? {
        val paths = chapterCachePaths(context, bookId, chapterId, readerId)
        if (allowShared && paths.gzipFile.exists()) return readSource(Source(paths.gzipFile, null))
        if (!paths.textFile.exists() || !paths.keyFile.exists()) return null
        return readSource(Source(paths.textFile, paths.keyFile))
    }

    class Source(val text: File, val key: File?)

    /** 371 的两种正文共用书目录。每次查询只列一次目录，缺章无需逐个解析账号文件。 */
    inner class BookFiles(context: Context, bookId: String, private val readerId: String?) {
        private val directory = hostFile("getDownloadingPathG", bookId, "0")?.parentFile
            ?: File(context.filesDir, "novelCiwei/reader/booksnew/$bookId")
        private val names = directory.list()?.toHashSet()
        private val keyDirectory by lazy {
            readerId?.let { hostKeyFile("0", it)?.parentFile } ?: File(context.filesDir, "Yrhlcsy8")
        }

        fun source(chapterId: String, paid: Boolean): Source? {
            if (!paid && contains("${chapterId}gz.txt")) {
                return Source(File(directory, "${chapterId}gz.txt"), null)
            }
            if (readerId == null || !contains("$chapterId.txt")) return null
            val key = File(keyDirectory, readerChapterKey(chapterId, readerId))
            return if (key.isFile) Source(File(directory, "$chapterId.txt"), key) else null
        }

        private fun contains(name: String) = names?.contains(name) ?: File(directory, name).isFile
    }

    fun readSource(source: Source): String? {
        val keyFile = source.key ?: return source.text.readText(StandardCharsets.UTF_8).takeIf { it.isNotBlank() }
        val cipherText = source.text.readText(StandardCharsets.UTF_8)
        val key = keyFile.readText(StandardCharsets.UTF_8)
        return runCatching { decrypt(cipherText, key).takeIf { it.isNotBlank() } }
            .getOrElse { throwable ->
                ModuleFileLogger.w(logTag, "Failed to read chapter cache: ${throwable.javaClass.simpleName}")
                null
            }
    }

    fun isChapterCached(context: Context, bookId: String, chapterId: String, readerId: String, paid: Boolean = false): Boolean {
        val paths = chapterCachePaths(context, bookId, chapterId, readerId)
        return (!paid && paths.gzipFile.exists()) || (paths.textFile.exists() && paths.keyFile.exists())
    }

    fun hasAuth(bookId: String, chapterId: String): Boolean {
        return runCatching {
            val daoFactory = Class.forName(CiweiMaoClasses.DAO_FACTORY, false, classLoader)
            val catalogDao = daoFactory.getMethod("getCatalogdao").invoke(null) ?: return false
            val auth = catalogDao.javaClass.getMethod("hasAuth", String::class.java, String::class.java)
                .invoke(catalogDao, bookId, chapterId) as? Int
            auth == 1
        }.getOrElse { throwable ->
            ModuleFileLogger.w(logTag, "Failed to read chapter auth", throwable)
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

    fun currentReaderId(): String {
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

    private val keyPath by lazy {
        runCatching {
            classLoader.loadClass(CiweiMaoClasses.BUY_DOWN_THREAD)
                .getDeclaredMethod("g1", String::class.java).apply { isAccessible = true }
        }.getOrNull()
    }

    private val encodeId by lazy {
        runCatching { classLoader.loadClass(CiweiMaoClasses.BASE64_HELPER).getMethod("b1", String::class.java) }.getOrNull()
    }

    private fun hostKeyFile(chapterId: String, readerId: String): File? {
        return runCatching {
            keyPath?.invoke(null, readerChapterKey(chapterId, readerId)) as? String
        }.getOrNull()?.let(::File)
    }

    private fun readerChapterKey(chapterId: String, readerId: String): String {
        return runCatching {
            encodeId?.invoke(null, "$chapterId$readerId") as? String
        }.getOrNull() ?: android.util.Base64.encodeToString(
            "$chapterId$readerId".toByteArray(StandardCharsets.UTF_8),
            android.util.Base64.DEFAULT,
        ).trim()
    }

    private data class ChapterCachePaths(
        val textFile: File,
        val gzipFile: File,
        val keyFile: File,
    )

    companion object {
        private const val AES_BLOCK_SIZE_BYTES = 16
        const val ACCOUNT_CHANGED = "登录账号已变化，请重新打开导出页面"
        // CheckDownTask 与 SignTask 同走 371 的 getC，请求排队和连接共用这个等待上限。
        private const val PREFLIGHT_TIMEOUT_MS = 330_000L
    }
}
