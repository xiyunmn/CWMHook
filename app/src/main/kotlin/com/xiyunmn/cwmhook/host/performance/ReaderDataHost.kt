package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.content.Context
import android.database.Cursor
import android.view.View
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import java.lang.invoke.MethodHandles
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

    class Catalog(host: PerformanceHost) {
        val getList = host.method(READER, "getList").apply { check(returnType == List::class.java) }
        private val bookId = host.field(READER, "book_id")
        private val divisionDao = host.method(CiweiMaoClasses.DAO_FACTORY, "getDivisiondao")
        private val catalogDao = host.method(CiweiMaoClasses.DAO_FACTORY, "getCatalogdao")
        private val volumes = host.method(divisionDao.returnType.name, "getDivisionInfo", String::class.java)
        private val divisionId = host.method("$NOVEL.task.data.common.DivisionInfo", "getDivision_id")
        private val byVolume = host.method(
            catalogDao.returnType.name, "getChapterInfo_division", String::class.java, String::class.java,
        )
        private val singleRow = host.type("$DB.callback.SingleRowMapper")
        private val mapCursor = host.method(singleRow.name, "mapRow", Cursor::class.java)
        private val readCursor = host.method(
            "$DB.BPBaseDao", "bpQuery", String::class.java, Array<String>::class.java, singleRow,
        )
        private val mapChapter = MethodHandles.lookup().unreflect(
            host.method("$DB.callback.MultiRowMapper", "mapRow", Cursor::class.java, Integer.TYPE),
        ).bindTo(
            host.type("$NOVEL.dao.CatalogDao\$ChapterInfoM").getDeclaredConstructor()
                .apply { isAccessible = true }.newInstance(),
        )

        fun book(reader: Any): String? = (bookId.get(reader) as? String)?.takeIf { it.isNotBlank() }

        fun divisions(book: String): List<*>? = volumes.invoke(divisionDao.invoke(null), book) as? List<*>
        fun id(volume: Any?): String? = divisionId.invoke(volume) as? String

        fun singleVolume(book: String, id: String): List<*>? =
            byVolume.invoke(catalogDao.invoke(null), book, id) as? List<*>

        // BPBaseDao 的多行重载遇到异常仍能返回部分行。单行重载把已定位首行的游标交给
        // mapper，只有遍历完整后才返回结果；锁、游标与连接仍由宿主负责。
        fun readChapters(book: String, read: (Cursor, Int, Int) -> List<Any>?): List<*>? {
            val mapper = Proxy.newProxyInstance(singleRow.classLoader, arrayOf(singleRow)) { _, method, args ->
                check(method == mapCursor)
                val cursor = args!![0] as Cursor
                read(cursor, cursor.getColumnIndexOrThrow("division_id"), cursor.getColumnIndexOrThrow("chapter_index"))
            }
            val sql = "SELECT * FROM catalog1 WHERE book_id = ? AND is_valid = ? ORDER BY chapter_index ASC"
            return readCursor.invoke(catalogDao.invoke(null), sql, arrayOf(book, "1"), mapper) as? List<*>
        }

        fun chapter(cursor: Cursor): Any = mapChapter.invokeExact(cursor, cursor.position)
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
