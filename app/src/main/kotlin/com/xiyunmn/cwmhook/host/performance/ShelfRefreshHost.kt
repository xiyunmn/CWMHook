package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.content.Context
import android.view.View
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import java.lang.ref.WeakReference
import java.lang.reflect.Method

internal object ShelfRefreshHost {
    private const val NOVEL = CiweiMaoPackages.NOVEL
    private const val SHELF = CiweiMaoClasses.BOOK_SHELF_FRAGMENT
    private const val USER = CiweiMaoClasses.LOGINED_USER
    private const val BASE = CiweiMaoClasses.BASE_TASK_NEW
    private const val RESULT = "$NOVEL.task.newtask.Result"
    private const val FRAGMENT = "androidx.fragment.app.Fragment"
    private const val NETWORK_ERROR = "网络异常,请稍后重试"

    // 371 书架的失败回调类能区分同名任务的其他消费者，包括 SignLay 和首次全量同步。
    enum class Query(val task: String, val failure: String, val refresh: String? = null) {
        SIGN("my.SignRecordTask", "$SHELF\$72", "getSign"),
        NEW_USER("bookshelf.GetNewUserTask", "$SHELF\$36", "getNew"),
        GROUPS("bookshelf.GetShelfListTask", "$SHELF\$31"),
        BOOKS("bookshelf.GetShelfBookListTask", "$SHELF\$44"),
    }

    class Session(val reader: String, token: String) {
        private val login = WeakReference(token)

        fun matches(other: Session?): Boolean =
            other != null && reader == other.reader && login.get()?.let { it === other.login.get() } == true
    }

    class Shelf(host: PerformanceHost) {
        private val user = host.field(USER, "loginedUser")
        private val token = host.field(USER, "loginToken")
        private val reader = host.field(USER, "readerInfo")
        private val readerId = host.field(reader.type.name, "reader_id")
        private val activity = host.field(SHELF, "act")
        private val root = host.field(SHELF, "v")
        private val resumed = host.method(FRAGMENT, "isResumed")
        private val hidden = host.method(FRAGMENT, "isHidden")

        // getLoginedUser 和 getCurrentShelf 在缓存未命中时会读盘。回调只看内存中已确认的值。
        fun session(): Session? {
            val account = user.get(null) ?: return null
            val info = reader.get(account) ?: return null
            val id = readerId.get(info) as? String ?: return null
            val login = token.get(account) as? String ?: return null
            if (id.isBlank() || id == "0" || login.isBlank()) return null
            return Session(id, login)
        }

        fun activity(fragment: Any) = activity.get(fragment) as? Activity

        fun inactive(fragment: Any): Boolean {
            val owner = activity(fragment) ?: return true
            return owner.isFinishing || owner.isDestroyed || resumed.invoke(fragment) != true ||
                hidden.invoke(fragment) == true
        }

        fun visible(fragment: Any): Boolean {
            val view = root.get(fragment) as? View ?: return false
            return !inactive(fragment) && view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE
        }
    }

    data class Page(val group: String, val index: Int, val count: Int)

    class Task(host: PerformanceHost, val query: Query) {
        private val owner = "$NOVEL.task.task.${query.task}"
        val submit = host.method(owner, "doHttpRequest", Array<Any>::class.java)
            .apply { check(returnType == Void.TYPE) }
        val deliver = host.method(owner, "getData", host.type(RESULT))
        private val failure = host.field(BASE, "asyncTaskFailCallback")
        private val cancelled = host.field(BASE, "isCancel")
        private val fragment = host.field(query.failure, "this\$0").apply { check(type.name == SHELF) }
        private val refresh = query.refresh?.let { host.method(SHELF, it) }
        private val filter = if (query == Query.NEW_USER) host.field(SHELF, "isFilter") else null
        private val newUser = if (query == Query.NEW_USER) host.field(SHELF, "isNewUser") else null
        private val current = if (query == Query.BOOKS) host.field(SHELF, "currentShelf") else null
        private val groupId = current?.let { host.field(it.type.name, "shelf_id") }

        fun shelf(task: Any): Any? {
            val callback = failure.get(task)
            return if (fragment.declaringClass.isInstance(callback)) fragment.get(callback) else null
        }

        fun cancelled(task: Any) = cancelled.getBoolean(task)

        fun page(args: Array<*>): Page? {
            if (args.size != 5) return null
            val group = args[0] as? String ?: return null
            val index = args[3] as? Int ?: return null
            val count = args[4] as? Int ?: return null
            return Page(group, index, count)
        }

        fun groupChanged(page: Page): Boolean {
            val group = current?.get(null) ?: return false
            val id = groupId?.get(group) as? String ?: return false
            return id.isNotBlank() && id != page.group
        }

        fun refresh(shelf: Any) {
            if (filter?.getBoolean(shelf) == true || newUser?.getBoolean(shelf) == false) return
            refresh?.invoke(shelf)
        }
    }

    class Result(host: PerformanceHost) {
        private val success = host.field(RESULT, "success")
        private val code = host.field(RESULT, "code")
        private val message = host.field(RESULT, "message")

        fun succeeded(result: Any) = success.getBoolean(result)

        // BaseTaskNew$8 仅在空响应或 herror 分支拼接英文逗号前缀。业务码和其他文案原样交付。
        fun transportError(result: Any): String? {
            if (code.getInt(result) != 0 || succeeded(result)) return null
            val text = message.get(result) as? String ?: return null
            return text.takeIf {
                it == NETWORK_ERROR || it == "${NETWORK_ERROR}null" || it.startsWith("${NETWORK_ERROR}herror")
            }
        }
    }

    class Sign(host: PerformanceHost) {
        val deliver = host.method(CiweiMaoClasses.SIGN_TASK, "getData", host.type(RESULT))
        private val value = host.field(RESULT, "value")
        private val reader = host.field("$NOVEL.task.data.my.MissionRewardData", "reader_info")
        private val id = host.field(reader.type.name, "reader_id")

        fun readerId(result: Any): String? {
            val reward = value.get(result) ?: return null
            val info = reader.get(reward) ?: return null
            return id.get(info) as? String
        }
    }

    class Source(host: PerformanceHost, owner: String, name: String, argument: Class<*>) {
        val method = host.method(owner, name, argument)
        private val shelf = host.field(owner, "this\$0").apply { check(type.name == SHELF) }
        fun fragment(callback: Any?) = shelf.get(callback)
    }

    fun broadcast(host: PerformanceHost) = Source(host, "$SHELF\$3", "refreshShelf", String::class.java)
    fun bookUpdate(host: PerformanceHost) =
        Source(host, "$SHELF\$2", "bookUpdate", host.type("$NOVEL.task.data.common.BookInfo"))
    fun groupsLoaded(host: PerformanceHost) = Source(host, "$SHELF\$30", "successCallback", host.type(RESULT))

    class OfflineNotice(host: PerformanceHost) {
        val run = host.method("$BASE\$1\$1", "run")
        private val callback = host.field("$BASE\$1\$1", "this\$1")
        private val task = host.field("$BASE\$1", "this\$0")
        fun task(runnable: Any?) = task.get(callback.get(runnable))
    }

    fun reminder(host: PerformanceHost): Method =
        host.method("$NOVEL.utils.ToastUtil", "diaplayKindlyReminder", Context::class.java, String::class.java)

    fun pause(host: PerformanceHost) = host.method(SHELF, "onPause")
    fun destroy(host: PerformanceHost) = host.method(SHELF, "onDestroyView")
    fun logout(host: PerformanceHost) = host.method(USER, "clearLoginedUser", Context::class.java)
    fun login(host: PerformanceHost) = host.method(USER, "setLoginToken", String::class.java)
    fun reader(host: PerformanceHost) = host.method(USER, "setReaderInfo", host.type("$NOVEL.task.data.common.ReaderInfo"))
}
