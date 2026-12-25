package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL

internal object ShelfQueriesHost {
    private const val DAO = "$NOVEL.dao.ShelfBookInfoDao"
    private const val DB = "com.xuan.bigapple.lib.db"
    private const val SELECTOR = "$DB.sqlmarker.Selector"
    private const val SHELF = CiweiMaoClasses.BOOK_SHELF_FRAGMENT
    private const val INFO = "$NOVEL.task.data.common.ShelfInfo"
    private const val TASKS = "$NOVEL.task.task.bookshelf"
    private const val ALL = "$SHELF\$40"
    private const val BOOKS = "$ALL\$1"

    class Empty(host: PerformanceHost) {
        val hasBook = host.method(DAO, "hasBook", String::class.java)
        private val from = host.method(SELECTOR, "from", String::class.java)
        private val where = host.method(SELECTOR, "where", String::class.java, String::class.java)
        private val limit = host.method(SELECTOR, "limit", Integer.TYPE)
        private val mapper = host.type("$DAO\$ShelfBookInfoM").getDeclaredConstructor().apply { isAccessible = true }
        private val query = host.method(
            "$DB.BPBaseDao", "bpQuery", host.type(SELECTOR), host.type("$DB.callback.MultiRowMapper"),
        )

        init {
            check(hasBook.returnType == java.lang.Boolean.TYPE && query.returnType == List::class.java)
            check(query.declaringClass.isAssignableFrom(hasBook.declaringClass))
            check(query.parameterTypes[1].isAssignableFrom(mapper.declaringClass))
        }

        // 371 hasBook 只判断多行映射结果是否为空。bpQuery 捕获异常后仍返回已成功映射的行。
        fun hasFirstRow(dao: Any, shelfId: String): Boolean? {
            val table = from.invoke(null, "shelf_book_info")
            val selection = where.invoke(table, "shelf_id = ?", shelfId)
            val first = limit.invoke(selection, 1)
            val rows = query.invoke(dao, first, mapper.newInstance()) as? List<*> ?: return null
            return rows.isNotEmpty()
        }
    }

    class InitialSync(host: PerformanceHost) {
        val create = host.method(
            SHELF, "onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java,
        )
        val pause = host.method(SHELF, "onPause")
        val destroy = host.method(SHELF, "onDestroyView")
        val groups = host.method("$TASKS.GetShelfListTask", "doHttpRequest", Array<Any>::class.java)
        val received = host.method(ALL, "successCallback", host.type("$NOVEL.task.newtask.Result"))
        val books = host.method("$TASKS.GetShelfBookListTask", "doHttpRequest", Array<Any>::class.java)

        private val success = host.field(CiweiMaoClasses.BASE_TASK_NEW, "asyncTaskSuccessCallback")
        private val context = host.field(CiweiMaoClasses.BASE_TASK_NEW, "context")
        private val fragment = host.field(ALL, "this\$0")
        private val parent = host.field(BOOKS, "this\$1")
        private val group = host.field(BOOKS, "val\$info")
        private val activity = host.field(SHELF, "act")
        private val view = host.field(SHELF, "v")
        private val first = host.field(SHELF, "isFirst")
        private val filter = host.field(SHELF, "isFilter")
        private val current = host.field(SHELF, "currentShelf")
        private val shelfId = host.field(INFO, "shelf_id")
        private val owner = host.field(INFO, "reader_id")
        private val user = host.field(CiweiMaoClasses.LOGINED_USER, "loginedUser")
        private val loginToken = host.field(CiweiMaoClasses.LOGINED_USER, "loginToken")
        private val reader = host.field(CiweiMaoClasses.LOGINED_USER, "readerInfo")
        private val readerId = host.field(reader.type.name, "reader_id")
        val logout = host.method(CiweiMaoClasses.LOGINED_USER, "clearLoginedUser", Context::class.java)
        val login = host.method(CiweiMaoClasses.LOGINED_USER, "setLoginToken", String::class.java)
        val changeReader = host.method(CiweiMaoClasses.LOGINED_USER, "setReaderInfo", reader.type)

        init {
            check(groups.returnType == Void.TYPE && books.returnType == Void.TYPE && received.returnType == Void.TYPE)
            check(fragment.type == create.declaringClass && parent.type == received.declaringClass)
            check(group.type == current.type && current.type == shelfId.declaringClass)
            check(success.type.isAssignableFrom(parent.declaringClass) && success.type.isAssignableFrom(parent.type))
        }

        // 沿用书架搜索的读者判定，避免 getLoginedUser() 在回调里触发文件读取。
        fun account(): String? {
            val login = user.get(null) ?: return null
            if ((loginToken.get(login) as? String).isNullOrBlank()) return null
            val info = reader.get(login) ?: return null
            return (readerId.get(info) as? String)?.takeIf { it.isNotBlank() && it != "0" }
        }

        fun allGroupsCallback(task: Any): Any? =
            success.get(task)?.takeIf { it.javaClass == received.declaringClass }

        fun belongsTo(callback: Any, page: Any): Boolean = fragment.get(callback) === page

        fun firstPage(callback: Any): Boolean {
            val page = fragment.get(callback) ?: return false
            val act = activity.get(page) as? Activity ?: return false
            val root = view.get(page) as? View ?: return false
            return first.getBoolean(page) && !filter.getBoolean(page) && !act.isFinishing && !act.isDestroyed &&
                root.isAttachedToWindow && root.isShown
        }

        fun selectedId(): String? = current.get(null)?.let { shelfId.get(it) as? String }

        // 只有 $40 的循环创建 $40$1 并捕获对应的 ShelfInfo。当前组、下拉、翻页走 $43。
        fun backgroundGroup(task: Any, args: Array<*>, callback: Any, readerId: String): String? {
            if (args.size != 5 || args[1] != "0" || args[2] != "prev" || args[3] != 0 || args[4] != 100) return null
            val id = (args[0] as? String)?.takeIf { it.isNotBlank() } ?: return null
            val child = success.get(task) ?: return null
            if (child.javaClass != parent.declaringClass || parent.get(child) !== callback) return null
            if (context.get(task) !== activity.get(fragment.get(callback))) return null
            val info = group.get(child) ?: return null
            if (shelfId.get(info) != id || owner.get(info) != readerId) return null
            val selected = current.get(null) ?: return null
            if (owner.get(selected) != readerId) return null
            val selectedId = shelfId.get(selected) as? String ?: return null
            return id.takeUnless { selectedId.isBlank() || it == selectedId }
        }
    }
}
