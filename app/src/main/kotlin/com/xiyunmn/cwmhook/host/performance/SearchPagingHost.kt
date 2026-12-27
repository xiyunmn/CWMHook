package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.widget.AbsListView
import android.widget.ListView
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.BASE_TASK_NEW
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.HostBookTasks
import com.xiyunmn.cwmhook.host.bookshield.ShieldTargets as T

/** 搜索、分类和标签共用接口 41，详情页的同类作品走接口 40。按任务与两端回调确认页面。 */
internal class SearchPagingHost(host: PerformanceHost) {
    private companion object {
        const val LIST = T.LIST_VIEW
        // 这些书单有各自的页码、筛选和缓存，仅修复用户主动上拉。
        val manualLists = setOf(
            T.RANK, T.COMIC_RANK, T.OLD_TAG, T.MORE, T.SPECIAL, T.SUGGEST, T.LOOKPOINT, T.RELATED_MORE,
        ).mapTo(mutableSetOf()) { it.page }
    }

    private val offlineCallback = host.empty(BASE_TASK_NEW, "<init>")
    val offline = offlineCallback.method
    private val offlineOwner = offlineCallback.owner
    private val failure = host.field(BASE_TASK_NEW, "asyncTaskFailCallback")
    private val context = host.field(BASE_TASK_NEW, "context")
    private val cancel = host.method(BASE_TASK_NEW, "cancelTag")
    private val succeeded = host.method(host.resultClass.name, "isSuccess")
    private val value = host.method(host.resultClass.name, "getValue")

    val start = host.method(LIST, "startLoadMore")
    val scrollState = host.method(LIST, "onScrollStateChanged", AbsListView::class.java, Integer.TYPE)
    val stretch = host.method(LIST, "updateFooterHeight", java.lang.Float.TYPE)
    val release = host.method(LIST, "resetFooterHeight")
    private val stop = host.method(LIST, "stopLoadMore")
    private val stopRefresh = host.method(LIST, "stopRefresh")
    private val enable = host.method(LIST, "setPullLoadEnable", java.lang.Boolean.TYPE)
    private val enabled = host.field(LIST, "mEnablePullLoad")
    private val refreshing = host.field(LIST, "mPullRefreshing")
    private val loading = host.field(LIST, "mPullLoading")
    private val listListener = host.field(LIST, "mListViewListener")

    init {
        check(ListView::class.java.isAssignableFrom(start.declaringClass))
        check(offlineOwner.type.name == BASE_TASK_NEW)
        check(start.returnType == Void.TYPE && stretch.returnType == Void.TYPE)
    }

    class Page(host: PerformanceHost, path: T.Delivery) {
        val request = HostBookTasks.ListRequest(host, path)
        private val type = path.page
        private val model = if (path == T.OLD_CATEGORY) T.FILTER else T.FILTER_TAGS
        private val books = host.method("$NOVEL.$model", "getBook_list")
        private val onSuccess = host.success(type, path.factory)
        private val onFailure = host.failure(type, path.factory)
        val callbackType get() = onSuccess.type
        private val list = host.field(type, "listView")
        private val index = host.field(type, "page")
        val refresh = host.method(type, "doPullDownRefresh")
        private val activity = when (path) {
            T.WORKS, T.CATEGORY -> host.field(type, "act")
            T.OLD_CATEGORY -> host.field("$NOVEL.activity.frame.call.CallFragment", "act")
            else -> null
        }

        init {
            check(list.type.name == LIST && index.type == Integer.TYPE && refresh.returnType == Void.TYPE)
            check(books.returnType.isArray)
            check(activity == null || activity.declaringClass.isAssignableFrom(list.declaringClass))
        }

        fun owner(task: Any, success: Any, failure: Any?): Any? {
            if (!request.submit.declaringClass.isInstance(task)) return null
            val page = onSuccess.receiver(success) ?: return null
            return page.takeIf { onFailure.receiver(failure) === it }
        }

        fun empty(data: Any?) = (books.invoke(data) as Array<*>).isEmpty()
        fun activity(owner: Any) = (if (activity == null) owner else activity.get(owner)) as? Activity
        fun list(owner: Any) = list.get(owner) as? ListView
        fun page(owner: Any) = index.getInt(owner)
        fun setPage(owner: Any, page: Int) = index.setInt(owner, page)
        fun refresh(owner: Any) { refresh.invoke(owner) }
    }

    fun target(task: Any, ok: Any, pages: Map<Class<*>, Page>): Pair<Page, Any>? {
        val page = pages[ok.javaClass] ?: return null
        val owner = page.owner(task, ok, failure.get(task)) ?: return null
        val activity = page.activity(owner) ?: return null
        if (activity !== context.get(task) || activity.isDestroyed || activity.isFinishing) return null
        return page to owner
    }

    fun offlineTask(callback: Any?) = offlineOwner.get(callback)
    fun cancel(task: Any) { cancel.invoke(task) }
    fun success(response: Any?) = response != null && succeeded.invoke(response) == true
    fun data(response: Any?) = value.invoke(response)
    fun canLoad(list: ListView) = enabled.getBoolean(list)
    fun refreshing(list: ListView) = refreshing.getBoolean(list)
    fun loading(list: ListView) = loading.getBoolean(list)
    fun manualList(list: ListView): Boolean {
        val listener = listListener.get(list) ?: return false
        return listener.javaClass.enclosingClass?.name in manualLists
    }
    fun enable(list: ListView, allow: Boolean) { enable.invoke(list, allow) }
    fun load(list: ListView) { start.invoke(list) }
    fun stop(list: ListView) { stop.invoke(list) }
    fun stopRefresh(list: ListView) { stopRefresh.invoke(list) }

    class Cards(host: PerformanceHost) {
        private val binding = host.success(T.WORKS.page, "getBlist")
        val create = binding.type.getDeclaredConstructor(host.type(T.WORKS.page))
        private val list = host.field(T.WORKS.page, "listView")
        fun list(owner: Any) = list.get(owner) as? ListView
        val deliver = binding.method
        private val fragment = binding.owner
        fun owner(callback: Any) = fragment.get(callback)
    }
}
