package com.xiyunmn.cwmhook.host.listening

import android.view.View
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import java.io.Serializable
import java.util.UUID

internal class ReaderCatalogHost(private val loader: ClassLoader) {
    class Chapter(
        val id: String,
        val title: String,
        val paid: Boolean,
        val readable: Boolean,
        val needsSubscription: Boolean,
    )

    private val user = loader.loadClass(CiweiMaoClasses.LOGINED_USER).getMethod("getLoginedUser")
    private val reader = user.returnType.getMethod("getReaderInfo")
    private val id = reader.returnType.getMethod("getReader_id")
    private val accountName = reader.returnType.getMethod("getAccount")
    private val token = user.returnType.getMethod("getLoginToken")
    private val factory = loader.loadClass(CiweiMaoClasses.DAO_FACTORY)
    private val catalog = factory.getMethod("getCatalogdao")
    private val divisions = factory.getMethod("getDivisiondao")
    private val volumes = divisions.returnType.getMethod("getDivisionInfo", String::class.java)
    private val volumeId = loader.loadClass("${CiweiMaoPackages.NOVEL}.task.data.common.DivisionInfo")
        .getMethod("getDivision_id")
    private val byVolume = catalog.returnType.getMethod(
        "getChapterInfo_division", String::class.java, String::class.java,
    )
    private val one = catalog.returnType.getMethod("getChapterInfoOne", String::class.java, String::class.java)
    private val chapterId = one.returnType.getMethod("getChapter_id")
    private val title = one.returnType.getMethod("getChapter_title")
    private val book = one.returnType.getMethod("getBook_id")
    private val valid = one.returnType.getMethod("getIs_valid")
    private val paid = one.returnType.getMethod("getIs_paid")
    private val auth = one.returnType.getMethod("getAuth_access")
    private val all by lazy { catalog.returnType.getMethod("getChapterInfo", String::class.java) }
    private val chapterVolume by lazy { one.returnType.getMethod("getDivision_id") }
    private val chapterOrder by lazy { one.returnType.getMethod("getChapter_index") }
    private val shelf = factory.getMethod("getShelfBookInfoDao")
    private val findBook = shelf.returnType.getMethod("queryByBookId", String::class.java)
    private val shelfInfo = findBook.returnType.getMethod("getBook_info")

    fun accountId(): String {
        val current = user.invoke(null) ?: return GUEST
        val info = reader.invoke(current) ?: return GUEST
        val readerId = (id.invoke(info) as? String).orEmpty()
        if (readerId.isNotBlank() && readerId != "0" && !(token.invoke(current) as? String).isNullOrBlank()) {
            return readerId
        }
        // 游客断点区分宿主已有的身份。账号原文和凭据都不写入偏好键。
        val name = (accountName.invoke(info) as? String).orEmpty()
        if (readerId.isBlank() && name.isBlank()) return GUEST
        return "$GUEST:" + UUID.nameUUIDFromBytes("$readerId\u0000$name".toByteArray())
    }

    fun idOf(chapter: Any): String = chapterId.invoke(chapter) as String

    fun shelfBook(bookId: String): Serializable? {
        val row = findBook.invoke(shelf.invoke(null), bookId) ?: return null
        return shelfInfo.invoke(row) as? Serializable
    }

    // 公开的 guest 只标识会话。缓存和下载需要宿主真实的 reader_id，包括宿主给出的 "0"。
    fun storageId(): String? {
        val current = user.invoke(null) ?: return null
        val info = reader.invoke(current) ?: return null
        return (id.invoke(info) as? String)?.takeIf { it.isNotBlank() }
    }

    fun canDownload(readerId: String): Boolean {
        val current = user.invoke(null) ?: return false
        val info = reader.invoke(current) ?: return false
        return id.invoke(info) == readerId && accountName.invoke(info) != null
    }

    fun describe(chapter: Any, bookId: String, account: String): Chapter {
        val cost = paid.invoke(chapter) as Int
        val signedIn = account.isNotBlank() && account != GUEST && !account.startsWith("$GUEST:")
        val available = book.invoke(chapter) == bookId && valid.invoke(chapter) == 1
        val access = auth.invoke(chapter)
        val readable = available && access == 1 && (cost == 0 || cost == 1 && signedIn)
        val needsSubscription = available && access == 0 && cost == 1
        return Chapter(idOf(chapter), title.invoke(chapter) as? String ?: "", cost != 0, readable, needsSubscription)
    }

    fun chapter(bookId: String, chapterId: String, account: String): Chapter? {
        val row = one.invoke(catalog.invoke(null), bookId, chapterId) ?: return null
        return describe(row, bookId, account).takeIf { it.id == chapterId && it.readable }
    }

    // 371 的 getChapterInfo 与分卷方法共用 ChapterInfoM。一次读取全书，按宿主卷序和章序排列。
    fun searchChapters(bookId: String, account: String): List<Chapter> {
        val groups = volumes.invoke(divisions.invoke(null), bookId) as? List<*> ?: return emptyList()
        val rows = all.invoke(catalog.invoke(null), bookId) as? List<*> ?: return emptyList()
        val buckets = groups.associate { volumeId.invoke(it) to ArrayList<Pair<Int, Chapter>>() }
        for (row in rows) {
            if (row == null || valid.invoke(row) != 1) continue
            val bucket = buckets[chapterVolume.invoke(row)] ?: continue
            bucket.add((chapterOrder.invoke(row) as Int) to describe(row, bookId, account))
        }
        return buildList {
            for (bucket in buckets.values) {
                bucket.sortBy { it.first }
                for ((_, chapter) in bucket) add(chapter)
            }
        }
    }

    // ReaderActivity4.getList 按卷读取，单卷内部由宿主按 chapter_index 排序。
    fun chapters(bookId: String, account: String): List<Chapter> {
        val dao = catalog.invoke(null)
        val groups = volumes.invoke(divisions.invoke(null), bookId) as? List<*> ?: return emptyList()
        return buildList {
            for (group in groups) {
                val rows = byVolume.invoke(dao, bookId, volumeId.invoke(group)) as? List<*> ?: break
                for (row in rows) add(describe(checkNotNull(row), bookId, account))
            }
        }
    }

    // 仅提交已授权章节的明确 ID。观察原队列中的任务实例，避免占用导出和宿主共用的 oncomplete。
    private val downloads by lazy { Downloads(loader) }

    // 371 的购买页按 bookid 接收单例下载事件。仅在同书购买窗口实际可见时让行。
    fun purchaseVisible(bookId: String): Boolean = HostProcessInspector.activities().any { activity ->
        val name = activity.javaClass.name
        if (name != BUY_ACTIVITY && name != "${BUY_ACTIVITY}_LANDSCAPE") return@any false
        if (activity.isFinishing || activity.isDestroyed) return@any false
        val decor = activity.window?.peekDecorView() ?: return@any false
        decor.isAttachedToWindow && decor.isShown && decor.windowVisibility == View.VISIBLE &&
            activity.intent?.getStringExtra("bookid") == bookId
    }

    fun download(bookId: String, chapterId: String, account: String, storageId: String): () -> Boolean =
        downloadChapters(bookId, listOf(chapterId), account, storageId)

    fun downloadChapters(bookId: String, ids: List<String>, account: String, storageId: String): () -> Boolean {
        require(ids.isNotEmpty() && ids.none { it.isBlank() })
        return downloads.enqueue(bookId, ids) { accountId() == account && canDownload(storageId) }
    }

    private class Downloads(loader: ClassLoader) {
        private val type = loader.loadClass(CiweiMaoClasses.BUY_DOWN_THREAD)
        private val instance = type.getMethod("getIntance")
        private val queue = type.getMethod("getDownMap")
        private val enqueue = type.getMethod("downList", String::class.java, List::class.java, String::class.java)

        fun enqueue(bookId: String, ids: List<String>, sameAccount: () -> Boolean): () -> Boolean {
            val thread = instance.invoke(null)
            val map = queue.invoke(thread) as Map<*, *>
            val task = synchronized(map) {
                check(!map.containsKey(bookId)) { "本书已有下载任务，请稍后重试" }
                check(sameAccount()) { "阅读账号已切换" }
                enqueue.invoke(thread, bookId, ArrayList(ids), null)
                map[bookId]
            }
            return { task != null && synchronized(map) { map[bookId] === task } }
        }
    }

    private companion object {
        const val GUEST = "guest"
        const val BUY_ACTIVITY = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.buy.ChaptersBuyActivity"
    }
}
