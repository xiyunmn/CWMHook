package com.xiyunmn.cwmhook.feature.performance

import android.os.Looper
import android.os.SystemClock
import android.view.ViewConfiguration
import android.widget.AbsListView
import android.widget.ListView
import com.xiyunmn.cwmhook.config.performance.PerformanceRule.SEARCH_PAGING
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.feature.bookshield.ShieldPaging
import com.xiyunmn.cwmhook.host.performance.SearchPagingHost
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal object SearchPaging {
    private const val PREFETCH_ROWS = 2
    private const val RETRY_AFTER_MS = 15_000L
    private val lists = WeakHashMap<ListView, Pager>()
    private val requests = WeakHashMap<Any, Pager>()

    fun install(hooks: PerformanceHooks) {
        val api = SearchPagingHost(hooks.host)
        // 先安装所有结束路径。没有网络时 getC 同步走空回调，之后不会有 getData。
        check(hooks.after(api.offline, "search.offline") { chain ->
            if (!onMain() || requests.isEmpty()) return@after
            requests.remove(api.offlineTask(chain.thisObject))?.failed()
        })
        check(hooks.intercept(api.deliver, "search.results") { chain ->
            if (!onMain()) return@intercept chain.proceed()
            val pager = requests.remove(chain.thisObject) ?: return@intercept chain.proceed()
            pager.deliver(chain)
        })
        check(hooks.intercept(api.start, "search.loadMore") { chain ->
            val pager = lists[chain.thisObject] ?: return@intercept chain.proceed()
            pager.start(chain)
        })
        check(hooks.after(api.release, "search.release") { chain ->
            lists[chain.thisObject]?.released()
        })
        check(hooks.intercept(api.submit, "search.submit") { chain ->
            if (!hooks.enabled(SEARCH_PAGING) || !onMain()) return@intercept chain.proceed()
            val task = chain.thisObject ?: return@intercept chain.proceed()
            val (page, owner) = api.target(task) ?: return@intercept chain.proceed()
            val list = page.list(owner) ?: return@intercept chain.proceed()
            val args = chain.getArg(0) as? Array<*> ?: return@intercept chain.proceed()
            val index = args.firstOrNull() as? Int ?: return@intercept chain.proceed()
            if (index != page.page(owner)) return@intercept chain.proceed()
            val pager = lists.getOrPut(list) {
                // XListView 向外转发的滚动监听只容纳一个对象，保留已有监听的页面自行处理。
                if (api.listener(list) != null) return@intercept chain.proceed()
                Pager(api, page, owner, list)
            }
            pager.submitted(task, index)
            try {
                chain.proceed()
            } catch (failure: Throwable) {
                requests.remove(task)?.failed()
                throw failure
            }
        })
        hooks.target("搜索页头部卡片") { installCards(hooks, api, SearchPagingHost.Cards(hooks.host)) }
    }

    private class Pager(
        val api: SearchPagingHost,
        private val page: SearchPagingHost.Page,
        owner: Any,
        list: ListView,
    ) : AbsListView.OnScrollListener {
        private val owner = WeakReference(owner)
        private val view = WeakReference(list)
        private val slop = ViewConfiguration.get(list.context).scaledTouchSlop
        private var task: WeakReference<Any>? = null
        private var index = 0
        private var started = 0L
        private var retryFirst = false
        private var scrolling = false
        private var first = 0
        private var top = 0
        var card: WeakReference<Any>? = null

        init {
            list.setOnScrollListener(this)
        }

        fun submitted(next: Any, number: Int) {
            if (number == 0) {
                cancelPending()
                card = null
                scrolling = false
                view.get()?.let(api::stop)
            }
            retryFirst = false
            index = number
            task = WeakReference(next)
            started = SystemClock.elapsedRealtime()
            requests[next] = this
        }

        private fun cancelPending() {
            task?.get()?.let {
                requests.remove(it)
                // getC 的回包任务在主线程交付前检查 cancelTag，防止旧筛选结果写回新列表。
                api.cancel(it)
            }
            task = null
        }

        private fun current(): ListView? {
            val target = owner.get() ?: return null
            val activity = page.activity(target) ?: return null
            if (activity.isFinishing || activity.isDestroyed || page.page(target) != index) return null
            return view.get()?.takeIf { page.list(target) === it }
        }

        fun deliver(chain: XposedInterface.Chain): Any? {
            val list = current() ?: return chain.proceed()
            val delivered = task
            val response = chain.getArg(0)
            var success = false
            try {
                val result = chain.proceed()
                success = api.success(response)
                if (task === delivered && success && api.canLoad(list) && api.empty(response)) api.enable(list, false)
                return result
            } finally {
                // 宿主可能在交付中同步发起新筛选，旧请求只负责自己的收尾。
                if (task === delivered) {
                    if (success) task = null else failed()
                }
            }
        }

        fun failed() {
            task = null
            scrolling = false
            val target = owner.get() ?: return
            // 补页失败回调可能已在 getData 内回退页号并收起页脚。同步游标，避免二次回退。
            if (index > 0 && page.page(target) == index - 1 && page.list(target) === view.get()) {
                index--
                return
            }
            val list = current() ?: return
            // doScrollUpRefresh 在发送前已把页号加一。只回退这次追加，首查失败则重走刷新入口。
            retryFirst = index == 0
            if (retryFirst) {
                api.stopRefresh(list)
                if (!api.canLoad(list)) api.enable(list, true)
            } else {
                page.rollback(target, index)
                index--
            }
            api.stop(list)
        }

        private fun overdue() = task != null && SystemClock.elapsedRealtime() - started >= RETRY_AFTER_MS

        fun start(chain: XposedInterface.Chain): Any? {
            val list = current() ?: return chain.proceed()
            val atFooter = list.lastVisiblePosition == list.count - 1
            val filling = ShieldPaging.filling(list)
            if (!api.canLoad(list) || (!scrolling && !atFooter && !filling)) return null
            if (task != null) {
                // 慢请求仍可正常交付。仅用户再次在页尾操作时才允许替换长时间未返回的请求。
                if (filling || !atFooter || !overdue()) return null
                cancelPending()
                failed()
            }
            if (retryFirst) {
                owner.get()?.let(page::refresh)
                return null
            }
            return chain.proceed()
        }

        fun released() {
            val list = view.get() ?: return
            if (list.lastVisiblePosition != list.count - 1 || !api.pulled(list, slop)) return
            // 超过宿主阈值时它已自行派发；避免在同步断网出口重复请求。
            if (overdue() || (task == null && api.belowThreshold(list))) load(list)
        }

        override fun onScrollStateChanged(view: AbsListView, state: Int) {
            scrolling = state != AbsListView.OnScrollListener.SCROLL_STATE_IDLE
            first = view.firstVisiblePosition
            top = view.getChildAt(0)?.top ?: 0
        }

        override fun onScroll(view: AbsListView, firstVisible: Int, visible: Int, total: Int) {
            if (!scrolling || visible == 0) return
            val newTop = view.getChildAt(0)?.top ?: return
            val forward = firstVisible > first || (firstVisible == first && newTop < top)
            first = firstVisible
            top = newTop
            if (!forward || task != null || retryFirst) return
            val list = view as ListView
            if (total - firstVisible - visible <= list.footerViewsCount + PREFETCH_ROWS) load(list)
        }

        private fun load(list: ListView) {
            if (XposedCompat.isRetiring() || !list.isShown || !list.hasWindowFocus() || !api.canLoad(list)) return
            runCatching { api.load(list) }.onFailure {
                ModuleFileLogger.w("CWMHook.SearchPaging", "搜索翻页未能派发", it)
            }
        }
    }

    // 首屏附加卡片通过另一个请求插入索引 0。晚到时以原可见书籍为锚点，避免宿主强制回顶。
    private fun installCards(hooks: PerformanceHooks, api: SearchPagingHost, cards: SearchPagingHost.Cards) {
        check(XposedCompat.hookAfter(hooks.module, cards.create, "CWMHook.Performance.search.card") { chain ->
            val owner = chain.getArg(0) ?: return@hookAfter
            val callback = chain.thisObject ?: return@hookAfter
            lists[api.works.list(owner)]?.card = WeakReference(callback)
        })
        hooks.intercept(cards.deliver, "search.cardResult") { chain ->
            val callback = chain.thisObject ?: return@intercept chain.proceed()
            val owner = cards.owner(callback) ?: return@intercept chain.proceed()
            val list = api.works.list(owner) ?: return@intercept chain.proceed()
            val pager = lists[list] ?: return@intercept chain.proceed()
            if (pager.card?.get() !== callback) return@intercept null
            pager.card = null
            val first = list.firstVisiblePosition
            val top = list.getChildAt(0)?.top ?: return@intercept chain.proceed()
            val adapter = list.adapter ?: return@intercept chain.proceed()
            val count = adapter.count
            val result = chain.proceed()
            val scrolled = first > list.headerViewsCount || (first == list.headerViewsCount && top < list.paddingTop)
            if (scrolled && list.adapter === adapter) {
                list.setSelectionFromTop(first + adapter.count - count, top - list.paddingTop)
            }
            result
        }
    }

    private fun onMain() = Looper.myLooper() == Looper.getMainLooper()

    fun clear() {
        for ((list, pager) in lists) {
            if (pager.api.listener(list) === pager) list.setOnScrollListener(null)
        }
        lists.clear()
        requests.clear()
    }
}
