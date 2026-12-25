package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.widget.AbsListView
import android.widget.ListView
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.BASE_TASK_NEW
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost

/** 371 的作品页与独立搜索结果页共用接口 41。仅凭任务类型不能区分书城、标签和搜索。 */
internal class SearchPagingHost(host: PerformanceHost) {
    private companion object {
        const val BOOKS = "$NOVEL.activity.search.SearchBookFrag"
        const val LIST = "$NOVEL.view.Xlistview.XListView"
        const val TASK = LibraryActionsHost.CATEGORY_BOOK_LIST_TASK
    }

    private val result = host.type("$NOVEL.task.newtask.Result")
    val submit = host.method(TASK, "doHttpRequest", Array<Any>::class.java)
    val deliver = host.method(TASK, "getData", result)
    val offline = host.method("$BASE_TASK_NEW\$1", "resultNullCallback")
    private val offlineOwner = host.field(offline.declaringClass.name, "this\$0")
    private val success = host.field(BASE_TASK_NEW, "asyncTaskSuccessCallback")
    private val failure = host.field(BASE_TASK_NEW, "asyncTaskFailCallback")
    private val context = host.field(BASE_TASK_NEW, "context")
    private val cancel = host.method(BASE_TASK_NEW, "cancelTag")
    private val succeeded = host.method(result.name, "isSuccess")
    private val value = host.method(result.name, "getValue")
    private val books = host.method("$NOVEL.task.data.bookcity.GetFilterBookListData1", "getBook_list")

    val start = host.method(LIST, "startLoadMore")
    val release = host.method(LIST, "resetFooterHeight")
    private val stop = host.method(LIST, "stopLoadMore")
    private val stopRefresh = host.method(LIST, "stopRefresh")
    private val enable = host.method(LIST, "setPullLoadEnable", java.lang.Boolean.TYPE)
    private val enabled = host.field(LIST, "mEnablePullLoad")
    private val listener = host.field(LIST, "mScrollListener")
    private val startY = host.field(LIST, "startY")
    private val endY = host.field(LIST, "endY")
    private val footer = host.field(LIST, "mFooterView")
    private val margin = host.method(footer.type.name, "getBottomMargin")

    val works = Page(host, BOOKS)
    val standalone = Page(host, LibraryActionsHost.SEARCH_RESULT)

    init {
        check(ListView::class.java.isAssignableFrom(start.declaringClass))
        check(listener.type == AbsListView.OnScrollListener::class.java)
        check(offlineOwner.type.name == BASE_TASK_NEW && books.returnType.isArray)
        check(submit.returnType == Void.TYPE && deliver.returnType == Void.TYPE)
    }

    class Page(host: PerformanceHost, type: String) {
        private val onSuccess = host.field("$type\$5", "this\$0")
        private val onFailure = host.field("$type\$6", "this\$0")
        private val list = host.field(type, "listView")
        private val index = host.field(type, "page")
        private val refresh = host.method(type, "doPullDownRefresh")
        private val activity = if (type == BOOKS) host.field(type, "act") else null

        init {
            check(onSuccess.type.name == type && onFailure.type.name == type)
            check(list.type.name == LIST && index.type == Integer.TYPE && refresh.returnType == Void.TYPE)
        }

        fun owner(success: Any?, failure: Any?): Any? {
            if (!onSuccess.declaringClass.isInstance(success) || !onFailure.declaringClass.isInstance(failure)) return null
            return onSuccess.get(success)?.takeIf { onFailure.get(failure) === it }
        }

        fun activity(owner: Any) = (if (activity == null) owner else activity.get(owner)) as? Activity
        fun list(owner: Any) = list.get(owner) as? ListView
        fun page(owner: Any) = index.getInt(owner)
        fun rollback(owner: Any, page: Int) = index.setInt(owner, page - 1)
        fun refresh(owner: Any) { refresh.invoke(owner) }
    }

    fun target(task: Any): Pair<Page, Any>? {
        val ok = success.get(task)
        val fail = failure.get(task)
        val target = works.owner(ok, fail)?.let { works to it }
            ?: standalone.owner(ok, fail)?.let { standalone to it }
            ?: return null
        val (page, owner) = target
        val activity = page.activity(owner) ?: return null
        return target.takeIf { activity === context.get(task) && !activity.isDestroyed && !activity.isFinishing }
    }

    fun offlineTask(callback: Any?) = offlineOwner.get(callback)
    fun cancel(task: Any) { cancel.invoke(task) }
    fun success(response: Any?) = response != null && succeeded.invoke(response) == true
    fun empty(response: Any?) = (books.invoke(value.invoke(response)) as Array<*>).isEmpty()
    fun listener(list: ListView) = listener.get(list)
    fun canLoad(list: ListView) = enabled.getBoolean(list)
    fun enable(list: ListView, allow: Boolean) { enable.invoke(list, allow) }
    fun load(list: ListView) { start.invoke(list) }
    fun stop(list: ListView) { stop.invoke(list) }
    fun stopRefresh(list: ListView) { stopRefresh.invoke(list) }

    // XListView 只在释放时检查固定的 50 px 页脚边距。短上拉按设备触控阈值判断。
    fun pulled(list: ListView, slop: Int) = startY.getFloat(list) - endY.getFloat(list) >= slop
    fun belowThreshold(list: ListView) = (margin.invoke(footer.get(list)) as Int) <= 50

    class Cards(host: PerformanceHost) {
        private val type = "$BOOKS\$3"
        val create = host.type(type).getDeclaredConstructor(host.type(BOOKS))
        val deliver = host.method(type, "successCallback", host.type("$NOVEL.task.newtask.Result"))
        private val fragment = host.field(type, "this\$0")
        fun owner(callback: Any) = fragment.get(callback)
    }
}
