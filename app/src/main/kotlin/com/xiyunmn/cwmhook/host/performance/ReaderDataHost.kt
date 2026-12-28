package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.content.Context
import android.database.Cursor
import android.view.View
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics.ResolutionFailure
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.host.HostDexIndex
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy

internal object ReaderDataHost {
    private const val NOVEL = CiweiMaoPackages.NOVEL
    private const val READER = CiweiMaoClasses.READER_ACTIVITY
    private const val BOOKMARK = "$NOVEL.activity.bookshelf.reader.catalog.FragmentBookmark"
    private const val MARK_TASK = "$NOVEL.task.task.bookshelf.GetBookMarkListTask"
    private const val TASK = CiweiMaoClasses.BASE_TASK_NEW
    private const val USER = CiweiMaoClasses.LOGINED_USER
    private const val DB = "com.xuan.bigapple.lib.db"

    private fun verifyQuery(name: String) {
        if (name !in HostDexIndex.special("catalog.verified")) throw ResolutionFailure("目录查询条件不匹配 · $name")
    }

    // 单行重载只在拿到首行时回调，异常返回 null。锁、游标与连接均由宿主负责。
    private class CatalogQuery(host: PerformanceHost) {
        private val singleRow = host.type("$DB.callback.SingleRowMapper")
        private val mapCursor = host.method(singleRow.name, "mapRow", Cursor::class.java)
        private val query = host.method(
            "$DB.BPBaseDao", "bpQuery", String::class.java, Array<String>::class.java, singleRow,
        )

        fun mapper(read: (Cursor) -> Any?): Any =
            Proxy.newProxyInstance(singleRow.classLoader, arrayOf(singleRow)) { _, method, args ->
                check(method == mapCursor)
                read(args!![0] as Cursor)
            }

        fun read(dao: Any, sql: String, args: Array<String>, mapper: Any): Any? =
            query.invoke(dao, sql, args, mapper)
    }

    class ChapterExists(host: PerformanceHost) {
        val exists = host.method("$NOVEL.dao.CatalogDao", "is_chapter_exists", String::class.java)
            .apply {
                verifyQuery(name)
                check(returnType == java.lang.Boolean.TYPE)
            }
        private val query = CatalogQuery(host)
        private val mapper = query.mapper { it.getInt(0) != 0 }

        // 外层 SELECT 保证未命中也返回一行，避免把数据库异常误判成新增章节。
        fun read(dao: Any, id: String): Boolean? = query.read(
            dao, "SELECT EXISTS(SELECT 1 FROM catalog1 WHERE chapter_id = ? LIMIT 1)", arrayOf(id), mapper,
        ) as? Boolean
    }

    class Catalog(host: PerformanceHost) {
        private val divisionDao = host.method(CiweiMaoClasses.DAO_FACTORY, "getDivisiondao")
        private val catalogDao = host.method(CiweiMaoClasses.DAO_FACTORY, "getCatalogdao")
        val volumes = host.method(divisionDao.returnType.name, "getDivisionInfo", String::class.java)
        private val divisionId = host.method("$NOVEL.task.data.common.DivisionInfo", "getDivision_id")
        val byVolume = host.method(
            catalogDao.returnType.name, "getChapterInfo_division", String::class.java, String::class.java,
        ).apply { verifyQuery(name) }
        private val query = CatalogQuery(host)
        private val mapper = host.type("$NOVEL.dao.CatalogDao\$ChapterInfoM").getDeclaredConstructor()
            .apply { isAccessible = true }.newInstance()
        private val mapChapter = host.method(mapper.javaClass.name, "mapRow", Cursor::class.java, Integer.TYPE)

        fun divisions(book: String): List<*>? = volumes.invoke(divisionDao.invoke(null), book) as? List<*>
        fun id(volume: Any?): String? = divisionId.invoke(volume) as? String

        fun singleVolume(book: String, id: String): List<*>? =
            byVolume.invoke(catalogDao.invoke(null), book, id) as? List<*>

        // 371 倒序包含无效章节。多行重载遇到异常会返回部分行，改用单行重载校验完整游标。
        fun readChapters(book: String, descending: Boolean, read: (Cursor, Int, Int) -> Boolean): Boolean {
            val row = query.mapper { cursor ->
                read(cursor, cursor.getColumnIndexOrThrow("division_id"), cursor.getColumnIndexOrThrow("chapter_index"))
            }
            val sql = if (descending) {
                "SELECT * FROM catalog1 WHERE book_id = ? ORDER BY chapter_index DESC"
            } else {
                "SELECT * FROM catalog1 WHERE book_id = ? AND is_valid = ? ORDER BY chapter_index ASC"
            }
            val args = if (descending) arrayOf(book) else arrayOf(book, "1")
            return query.read(catalogDao.invoke(null), sql, args, row) == true
        }

        fun chapter(cursor: Cursor): Any = checkNotNull(mapChapter.invoke(mapper, cursor, cursor.position))
    }

    class ReaderCatalog(host: PerformanceHost) {
        val getList = host.method(READER, "getList").apply { check(returnType == List::class.java) }
        private val bookId = host.field(READER, "book_id")
        fun book(reader: Any): String? = (bookId.get(reader) as? String)?.takeIf { it.isNotBlank() }
    }

    class CatalogPage(host: PerformanceHost, catalog: Catalog) {
        val load = host.method(CiweiMaoClasses.CATALOG_FRAGMENT, "getList", java.lang.Boolean.TYPE)
        val volumesDesc = host.method(catalog.volumes.declaringClass.name, "getDivisionInfoDesc", String::class.java)
        val byVolumeDesc = host.method(
            catalog.byVolume.declaringClass.name, "getChapterInfo_divisionDesc", String::class.java, String::class.java,
        )

        init {
            verifyQuery(byVolumeDesc.name)
            check(load.returnType == Void.TYPE)
            check(listOf(catalog.volumes, catalog.byVolume, volumesDesc, byVolumeDesc).all { it.returnType == List::class.java })
        }
    }

    class Bookmarks(host: PerformanceHost) {
        val request = host.method(MARK_TASK, "doHttpRequest", Array<Any>::class.java)
        private val result = host.type("$NOVEL.task.newtask.Result")
        val deliver = host.method(MARK_TASK, "getData", result)
        val change = host.method(READER, "setBookMark")
        val destroy = host.method(READER, "onDestroy")
        val list = host.method(BOOKMARK, "getList")
        private val context = host.field(TASK, "context")
        private val isCancelled = host.field(TASK, "isCancel")
        private val progress = host.field(TASK, "isShowProgressDialog")
        private val connected = host.method(TASK, "hasNetwork", Context::class.java)
        val cancel = host.method(TASK, "cancelTag")
        private val success = host.field(TASK, "asyncTaskSuccessCallback")
        private val failure = host.field(TASK, "asyncTaskFailCallback")
        private val empty = host.field(TASK, "asyncTaskResultNullCallback")
        private val readerSuccess = host.success(READER, "getmarkList").owner
        private val readerFailure = host.failure(READER, "getmarkList").owner
        private val defaultEmpty = host.empty(TASK, "<init>").owner
        private val onEmpty = host.method(empty.type.name, "resultNullCallback")
        private val received = host.success(BOOKMARK, "getNetList")
        private val failed = host.failure(BOOKMARK, "getNetList")
        private val fragmentSuccess = received.owner
        private val fragmentFailure = failed.owner
        private val fragmentEmpty = host.empty(BOOKMARK, "getNetList").owner

        private val succeeded = host.method(result.name, "isSuccess")
        private val onSuccess = received.method
        private val onFailure = failed.method
        private val bookId = host.field(READER, "book_id")
        private val bookInfo = host.field(READER, "bookInfo")
        private val id = host.method(bookInfo.type.name, "getBook_id")
        private val bookmarks = host.field(READER, "frg2")
        private val activity = host.field(BOOKMARK, "act")
        private val catalog = host.field(BOOKMARK, "catalogData")
        private val catalogBook = host.method(catalog.type.name, "getBookInfo")
        private val page = host.field(BOOKMARK, "page")
        private val count = host.field(BOOKMARK, "count")
        private val refreshing = host.field(BOOKMARK, "isRefresh")
        private val view = host.field(BOOKMARK, "view")
        private val currentView = host.method("androidx.fragment.app.Fragment", "getView")
        private val currentActivity = host.method("androidx.fragment.app.Fragment", "getActivity")
        private val user = host.field(USER, "loginedUser")
        private val token = host.method(USER, "getLoginToken")
        private val info = host.method(USER, "getReaderInfo")
        private val readerId = host.method(info.returnType.name, "getReader_id")
        private val account = host.method(info.returnType.name, "getAccount")

        // 只看内存中的当前登录身份。凭据仅比较对象身份，不放入请求键或日志。
        fun sessionCheck(): (() -> Boolean)? {
            val login = user.get(null) ?: return null
            val reader = info.invoke(login) ?: return null
            val uid = (readerId.invoke(reader) as? String)?.takeIf { it.isNotBlank() } ?: return null
            val name = account.invoke(reader) as? String ?: return null
            val credential = WeakReference((token.invoke(login) as? String)?.takeIf { it.isNotBlank() } ?: return null)
            return {
                val current = user.get(null)
                val profile = current?.let { info.invoke(it) }
                profile != null && readerId.invoke(profile) == uid && account.invoke(profile) == name &&
                    credential.get()?.let { it === token.invoke(current) } == true
            }
        }

        fun owner(task: Any): Activity? = (context.get(task) as? Activity)?.takeIf { change.declaringClass.isInstance(it) }
        fun ownerOfList(fragment: Any): Activity? = activity.get(fragment) as? Activity
        fun refresh(fragment: Any): Boolean = refreshing.getBoolean(fragment)
        fun canRequest(task: Any): Boolean = !isCancelled.getBoolean(task) && !progress.getBoolean(task)
        fun online(task: Any, reader: Activity): Boolean = connected.invoke(task, reader) == true

        fun ownsBook(reader: Activity, book: String): Boolean =
            !reader.isFinishing && !reader.isDestroyed && bookId.get(reader) == book &&
                id.invoke(bookInfo.get(reader)) == book

        fun readerRequest(task: Any, reader: Activity): Boolean {
            val callback = success.get(task)
            return readerSuccess.declaringClass.isInstance(callback) && readerSuccess.get(callback) === reader &&
                readerFailure.get(failure.get(task)) === reader && defaultEmpty.get(empty.get(task)) === task
        }

        fun firstPage(task: Any, reader: Activity, book: String): View? {
            val fragment = bookmarks.get(reader) ?: return null
            if (fragmentSuccess.get(success.get(task)) !== fragment || fragmentFailure.get(failure.get(task)) !== fragment ||
                fragmentEmpty.get(empty.get(task)) !== fragment || currentActivity.invoke(fragment) !== reader ||
                activity.get(fragment) !== reader || refresh(fragment) || page.getInt(fragment) != 0 ||
                count.getInt(fragment) != 50 || id.invoke(catalogBook.invoke(catalog.get(fragment))) != book
            ) return null
            return view.get(fragment) as? View
        }

        fun attached(reader: Activity, expected: View): Boolean = currentView.invoke(bookmarks.get(reader)) === expected

        // 13726 在无网络时同步执行空回调，根本没有在途请求。只在本次提交期间观察该任务。
        fun observeOffline(task: Any, onOffline: () -> Unit): () -> Unit {
            val original = empty.get(task)
            val observer = Proxy.newProxyInstance(empty.type.classLoader, arrayOf(empty.type)) { _, method, args ->
                if (method == onEmpty) onOffline()
                method.invoke(original, *args.orEmpty())
            }
            empty.set(task, observer)
            return { if (empty.get(task) === observer) empty.set(task, original) }
        }

        fun notifyList(task: Any, response: Any) {
            if (succeeded.invoke(response) == true) onSuccess.invoke(success.get(task), response)
            else onFailure.invoke(failure.get(task), response)
        }
    }
}
