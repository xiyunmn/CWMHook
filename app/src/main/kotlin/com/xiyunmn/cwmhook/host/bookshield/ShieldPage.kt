package com.xiyunmn.cwmhook.host.bookshield

import android.view.View
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import com.xiyunmn.cwmhook.host.bookshield.ShieldTargets as T
import com.xiyunmn.cwmhook.host.HostCallbacks
import com.xiyunmn.cwmhook.host.CiweiMaoClasses

/** 371 的列表都由 XListView 分派加载，页码、筛选条件和请求类型归各自的页面管理。 */
internal class ShieldPage(host: ShieldHost, val path: T.Delivery, callback: HostCallbacks.Binding) {
    val owner = callback.owner
    private val type = owner.type.name
    val create = callback.type.getDeclaredConstructor(owner.type)
    val ranking = path == T.RANK || path == T.COMIC_RANK
    // 榜单的失败分支由宿主回退页号和读取缓存。
    val failure = if (ranking) null else host.failure(type, path.factory)
    private val index = host.field(type, "page")
    private val list = host.field(type, when (path) {
        T.SUGGEST -> "rankLv"
        T.RANK, T.COMIC_RANK, T.OLD_TAG, T.LOOKPOINT, T.RELATED_MORE -> "lv"
        else -> "listView"
    })
    private val count = when (path) {
        T.OLD_TAG -> null // getList 的请求参数固定为 10
        T.SPECIAL, T.MORE, T.OLD_CATEGORY -> host.field(type, "bookNum")
        else -> host.field(type, "count")
    }
    private val mode = if (path == T.SPECIAL) host.field(type, "mode") else null
    private val emptyTip = if (path == T.SPECIAL || path == T.MORE) host.field(type, "noDataTip") else null
    private val preserveHeader = path == T.WORKS || path == T.OLD_TAG
    private val rows = if (preserveHeader) host.field(type, "list") else null
    private val adapter = if (preserveHeader) host.field(type, "ada") else null

    init {
        check(index.type == Integer.TYPE && ListView::class.java.isAssignableFrom(list.type))
        check(owner.type.name == path.page)
        check(failure == null || failure.owner.type == owner.type)
    }

    fun view(page: Any) = list.get(page) as? ListView
    fun index(page: Any) = index.getInt(page)
    fun size(page: Any) = count?.get(page)?.toString()?.toIntOrNull() ?: 10
    fun supportsMore(page: Any) = mode == null || mode.getInt(page) == 1
    fun rollback(page: Any, failedIndex: Int) {
        if (failedIndex > 0 && index(page) == failedIndex) index.setInt(page, failedIndex - 1)
    }

    fun hideEmptyTip(page: Any) {
        (emptyTip?.get(page) as? View)?.visibility = View.GONE
    }

    // 作品页用原首书决定是否请求头卡，旧标签首批为空时会提前返回并跳过刷新收尾。
    // 在原回调返回后、下一帧绑定前只替换刚刚追加的那段，保留已有头卡和之前的页。
    fun compactTail(page: Any, raw: List<*>, visible: List<*>): Boolean {
        @Suppress("UNCHECKED_CAST")
        val current = rows?.get(page) as? MutableList<Any?> ?: return false
        val target = adapter?.get(page) as? BaseAdapter ?: return false
        val start = current.size - raw.size
        if (start < 0 || raw.indices.any { current[start + it] !== raw[it] }) return false
        current.subList(start, current.size).clear()
        current.addAll(visible)
        target.notifyDataSetChanged()
        return true
    }

    // 默认空回调同步触发，必须通过同一任务上的成功回调确认是哪一次补页。
    class Offline(host: ShieldHost) {
        private val binding = host.empty(CiweiMaoClasses.BASE_TASK_NEW, "<init>")
        private val success = host.field(CiweiMaoClasses.BASE_TASK_NEW, "asyncTaskSuccessCallback")
        val method = binding.method
        fun callback(empty: Any?) = binding.receiver(empty)?.let(success::get)
    }

    class Footer(host: ShieldHost) {
        val scroll by lazy {
            host.method(T.LIST_VIEW, "onScroll", AbsListView::class.java, Integer.TYPE, Integer.TYPE, Integer.TYPE)
        }
        private val enabled = host.field(T.LIST_VIEW, "mEnablePullLoad")
        private val loading = host.field(T.LIST_VIEW, "mPullLoading")
        private val refreshing = host.field(T.LIST_VIEW, "mPullRefreshing")
        private val footer = host.field(T.LIST_VIEW, "mFooterView")
        private val hint = host.field(footer.type.name, "mHintView")
        private val start = host.method(T.LIST_VIEW, "startLoadMore")
        private val stop = host.method(T.LIST_VIEW, "stopLoadMore")
        private val enable = host.method(T.LIST_VIEW, "setPullLoadEnable", Boolean::class.javaPrimitiveType!!)

        fun available(view: ListView) = enabled.getBoolean(view) && !loading.getBoolean(view) && !refreshing.getBoolean(view)
        fun load(view: ListView) { start.invoke(view) }
        fun finish(view: ListView) { stop.invoke(view) }
        fun restorePaging(view: ListView) {
            if (!enabled.getBoolean(view)) enable.invoke(view, true)
        }
        fun hint(view: ListView) = footer.get(view)?.let { hint.get(it) as? TextView }
    }
}
