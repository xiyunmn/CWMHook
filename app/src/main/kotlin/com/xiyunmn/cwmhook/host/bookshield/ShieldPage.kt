package com.xiyunmn.cwmhook.host.bookshield

import android.view.View
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import com.xiyunmn.cwmhook.host.bookshield.ShieldTargets as T
import java.lang.reflect.Method

/** 371 的列表都由 XListView 分派加载，页码、筛选条件和请求类型归各自的页面管理。 */
internal class ShieldPage(host: ShieldHost, val path: String, callback: Method) {
    private val callbackType = callback.declaringClass
    val owner = host.field(callbackType.name, "this\$0")
    private val type = owner.type.name
    val create = callbackType.getDeclaredConstructor(owner.type)
    val ranking = path == T.RANK || path == T.COMIC_RANK
    // 榜单失败时由宿主回退页号并尝试本地缓存，不能再退一次。
    val failure = if (ranking) null else {
        val number = when (path) {
            T.WORKS, T.SEARCH, T.LOOKPOINT -> 6
            T.SUGGEST -> 17
            T.TAG -> 8
            T.CATEGORY, T.OLD_CATEGORY -> 3
            T.SPECIAL, T.RELATED_MORE -> 4
            T.MORE, T.OLD_TAG -> 5
            else -> error(path)
        }
        host.method("$type\$$number", "failCallback", host.result.type)
    }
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

    class Footer(host: ShieldHost) {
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
