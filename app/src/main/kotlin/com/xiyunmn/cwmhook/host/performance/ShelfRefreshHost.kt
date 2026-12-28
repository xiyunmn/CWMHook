package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.content.Context
import android.view.View
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.host.HostCallbacks
import com.xiyunmn.cwmhook.host.HostDexIndex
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

    // 相同任务也由 SignLay 和全量同步发起，必须核实页面及成功、失败两个回调的来源。
    enum class Query(val task: String, val factory: String, val refresh: String? = null) {
        SIGN("my.SignRecordTask", "getSign", "getSign"),
        NEW_USER("bookshelf.GetNewUserTask", "getNew", "getNew"),
        GROUPS("bookshelf.GetShelfListTask", "refreshShelfList"),
        BOOKS("bookshelf.GetShelfBookListTask", "updateShelfBookList"),
    }

    class Session(val reader: String, token: String) {
        private val login = WeakReference(token)

        fun matches(other: Session?): Boolean =
            other != null && reader == other.reader && login.get()?.let { it === other.login.get() } == true
    }

    class Account(host: PerformanceHost) {
        private val user = host.field(USER, "loginedUser")
        private val token = host.field(USER, "loginToken")
        private val reader = host.field(USER, "readerInfo")
        private val readerId = host.field(reader.type.name, "reader_id")

        // getLoginedUser 和 getCurrentShelf 在缓存未命中时会读盘。回调只看内存中已确认的值。
        fun session(): Session? {
            val account = user.get(null) ?: return null
            val info = reader.get(account) ?: return null
            val id = readerId.get(info) as? String ?: return null
            val login = token.get(account) as? String ?: return null
            if (id.isBlank() || id == "0" || login.isBlank()) return null
            return Session(id, login)
        }
    }

    class Shelf(host: PerformanceHost) {
        private val account = Account(host)
        private val activity = host.field(SHELF, "act")
        private val root = host.field(SHELF, "v")
        private val resumed = host.method(FRAGMENT, "isResumed")
        private val hidden = host.method(FRAGMENT, "isHidden")
        fun session(): Session? = account.session()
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
        private val success = host.field(BASE, "asyncTaskSuccessCallback")
        private val onSuccess = host.success(SHELF, query.factory)
        private val onFailure = host.failure(SHELF, query.factory)
        private val refresh = query.refresh?.let { host.method(SHELF, HostDexIndex.factory(SHELF, it)) }
        private val filter = if (query == Query.NEW_USER) host.field(SHELF, "isFilter") else null
        private val newUser = if (query == Query.NEW_USER) host.field(SHELF, "isNewUser") else null
        private val current = if (query == Query.BOOKS) host.field(SHELF, "currentShelf") else null
        private val groupId = current?.let { host.field(it.type.name, "shelf_id") }

        fun shelf(task: Any): Any? {
            val page = onSuccess.receiver(success.get(task)) ?: return null
            return page.takeIf { onFailure.receiver(failure.get(task)) === it }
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

        // getC 的工作线程仅在空响应或 herror 分支拼接英文逗号前缀。业务码和其他文案原样交付。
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

    class Source(private val binding: HostCallbacks.Binding) {
        val method = binding.method
        fun fragment(callback: Any?) = binding.receiver(callback)
    }

    fun broadcast(host: PerformanceHost) =
        Source(host.callback(SHELF, "onCreateView", "refreshShelf", String::class.java))
    fun bookUpdate(host: PerformanceHost) =
        Source(host.callback(SHELF, "onCreateView", "bookUpdate", host.type("$NOVEL.task.data.common.BookInfo")))
    fun groupsLoaded(host: PerformanceHost) = Source(host.success(SHELF, "refreshShelfList"))

    class OfflineNotice(host: PerformanceHost) {
        private val notice = host.empty(BASE, "<init>")
        private val callback = host.callback(notice.type.name, "resultNullCallback", "run")
        val run = callback.method
        fun task(runnable: Any?) = notice.receiver(callback.receiver(runnable))
    }

    fun reminder(host: PerformanceHost): Method =
        host.method("$NOVEL.utils.ToastUtil", "diaplayKindlyReminder", Context::class.java, String::class.java)

    fun pause(host: PerformanceHost) = host.method(SHELF, "onPause")
    fun destroy(host: PerformanceHost) = host.method(SHELF, "onDestroyView")
    fun logout(host: PerformanceHost) = host.method(USER, "clearLoginedUser", Context::class.java)
    fun login(host: PerformanceHost) = host.method(USER, "setLoginToken", String::class.java)
    fun reader(host: PerformanceHost) = host.method(USER, "setReaderInfo", host.type("$NOVEL.task.data.common.ReaderInfo"))
}
