package com.xiyunmn.cwmhook.feature.performance

import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.ListView
import com.xiyunmn.cwmhook.config.performance.PerformanceRule.SEARCH_PAGING
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.feature.bookshield.ShieldPaging
import com.xiyunmn.cwmhook.host.HostBookTasks
import com.xiyunmn.cwmhook.host.bookshield.ShieldTargets as T
import com.xiyunmn.cwmhook.host.performance.SearchPagingHost
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

internal object SearchPaging {
    private const val RETRY_AFTER_MS = 15_000L
    private val pages = ConcurrentHashMap<Class<*>, SearchPagingHost.Page>()
    private val lists = WeakHashMap<ListView, Pager>()
    private val requests = WeakHashMap<Any, Pager>()
    private val drags = WeakHashMap<ListView, FooterDrag>()

    fun install(hooks: PerformanceHooks) {
        val api = SearchPagingHost(hooks.host)
        // 先安装所有结束路径。没有网络时 getC 同步走空回调，之后不会有 getData。
        check(hooks.after(api.offline, "search.offline") { chain ->
            if (!onMain() || requests.isEmpty()) return@after
            requests.remove(api.offlineTask(chain.thisObject))?.failed()
        })
        check(hooks.intercept(api.start, "search.loadMore") { chain ->
            val pager = lists[chain.thisObject] ?: return@intercept chain.proceed()
            pager.start(chain)
        })
        check(hooks.after(api.scrollState, "search.scrollState") { chain ->
            if (!hooks.enabled(SEARCH_PAGING)) return@after
            val list = chain.thisObject as? ListView ?: return@after
            val state = chain.getArg(1) as Int
            val pager = lists[list]
            if (state == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) {
                if (pager != null || api.manualList(list)) drags[list] = FooterDrag(list)
            } else {
                drags.remove(list)
            }
            pager?.scrollState(state)
        })
        check(hooks.intercept(api.stretch, "search.footer") { chain ->
            val list = chain.thisObject as? ListView ?: return@intercept chain.proceed()
            // 内容不足一屏时 AbsListView 可能始终空闲，但宿主仍会逐次传入页脚拖动量。
            val drag = drags.getOrPut(list) {
                if (!hooks.enabled(SEARCH_PAGING) || (list !in lists && !api.manualList(list))) {
                    return@intercept chain.proceed()
                }
                FooterDrag(list)
            }
            if (drag.pull(chain.getArg(0) as Float) && !api.refreshing(list)) {
                if (list in lists || !api.loading(list)) load(api, list)
            }
            null
        })
        check(hooks.after(api.release, "search.release") { chain ->
            val list = chain.thisObject as? ListView ?: return@after
            // onScroll 在最后一本进入视口时也会调用 resetFooterHeight，页脚尚未出现。
            if (list.lastVisiblePosition == list.count - 1) drags.remove(list)
        })
        for (path in listOf(T.WORKS, T.SEARCH, T.CATEGORY, T.TAG, T.OLD_CATEGORY)) {
            hooks.target("列表翻页 · $path") {
                val page = SearchPagingHost.Page(hooks.host, path)
                if (path == T.OLD_CATEGORY) {
                    // 同类作品下拉时直接传入 0，但宿主仍保留上次页号。先校正，再创建补页回调。
                    check(hooks.intercept(page.refresh, "search.categoryRefresh") { chain ->
                        if (hooks.enabled(SEARCH_PAGING)) chain.thisObject?.let { page.setPage(it, 0) }
                        chain.proceed()
                    })
                }
                installTask(hooks, api, page.request)
                pages[page.callbackType] = page
            }
        }
        hooks.target("搜索页头部卡片") { installCards(hooks, SearchPagingHost.Cards(hooks.host)) }
    }

    // 同一任务方法只安装一次。按回调类型查表，允许 DexKit 补装单个页面。
    private fun installTask(hooks: PerformanceHooks, api: SearchPagingHost, target: HostBookTasks.ListRequest) {
        check(hooks.intercept(target.deliver, "search.results") { chain ->
            if (!onMain()) return@intercept chain.proceed()
            val pager = requests.remove(chain.thisObject) ?: return@intercept chain.proceed()
            pager.deliver(chain)
        })
        check(hooks.intercept(target.submit, "search.submit") { chain ->
            if (!hooks.enabled(SEARCH_PAGING) || !onMain()) return@intercept chain.proceed()
            val task = chain.thisObject ?: return@intercept chain.proceed()
            val callback = target.callback(task) ?: return@intercept chain.proceed()
            val (page, owner) = api.target(task, callback, pages) ?: return@intercept chain.proceed()
            val list = page.list(owner) ?: return@intercept chain.proceed()
            val args = chain.getArg(0) as? Array<*> ?: return@intercept chain.proceed()
            val index = page.request.number(args) ?: return@intercept chain.proceed()
            if (index != page.page(owner)) return@intercept chain.proceed()
            if (index > 0) page.request.footerOnly(task)
            // 同步断网也可能在本次拖动结束前回调，避免同一手势再次请求。
            drags[list]?.consume()
            val pager = lists.getOrPut(list) { Pager(api, page, owner, list) }
            pager.submitted(task, index)
            try {
                chain.proceed()
            } catch (failure: Throwable) {
                requests.remove(task)?.failed()
                throw failure
            }
        })
    }

    // 子项接管按下事件后，宿主可能跳过松手回弹，反复上拉会把页脚撑满整屏。
    // 保留页脚和点击动作，只消费额外拉伸。加载中越过阈值也算本次已处理。
    private class FooterDrag(list: ListView) {
        private val slop = ViewConfiguration.get(list.context).scaledTouchSlop
        private var distance = 0f

        fun consume() { distance = slop.toFloat() }

        fun pull(delta: Float): Boolean {
            if (distance >= slop) return false
            distance = (distance + delta).coerceAtLeast(0f)
            return distance >= slop
        }
    }

    private fun load(api: SearchPagingHost, list: ListView) {
        if (XposedCompat.isRetiring() || !list.isShown || !list.hasWindowFocus() || !api.canLoad(list)) return
        runCatching { api.load(list) }.onFailure {
            ModuleFileLogger.w("CWMHook.SearchPaging", "作品列表翻页未能派发", it)
        }
    }

    private class Pager(
        private val api: SearchPagingHost,
        private val page: SearchPagingHost.Page,
        owner: Any,
        list: ListView,
    ) : ViewTreeObserver.OnScrollChangedListener, View.OnAttachStateChangeListener {
        private val owner = WeakReference(owner)
        private val view = WeakReference(list)
        private var task: WeakReference<Any>? = null
        private var index = 0
        private var started = 0L
        private var retryFirst = false
        private var observer: ViewTreeObserver? = null
        private var first = 0
        private var top = 0
        var card: WeakReference<Any>? = null

        fun submitted(next: Any, number: Int) {
            if (number == 0) {
                cancelPending()
                card = null
                stopObserving()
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
                if (task === delivered && success) {
                    if (api.canLoad(list) && page.empty(api.data(response))) api.enable(list, false)
                    // 排序、筛选会用首批结果替换整表，旧位置不能套到新列表上。
                    if (page.request.category && index == 0 && list.firstVisiblePosition > 0) list.setSelection(0)
                }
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
            stopObserving()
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
                page.setPage(target, index - 1)
                index--
            }
            api.stop(list)
        }

        private fun overdue() = task != null && SystemClock.elapsedRealtime() - started >= RETRY_AFTER_MS

        fun start(chain: XposedInterface.Chain): Any? {
            val list = current() ?: return chain.proceed()
            val atFooter = list.lastVisiblePosition == list.count - 1
            val filling = ShieldPaging.filling(list)
            if (!api.canLoad(list) || api.refreshing(list) || (observer == null && !atFooter && !filling)) return null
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

        // 标签页用宿主的 OnXScrollListener 固定筛选栏。仅在拖动和惯性滚动期间旁听视图树。
        fun scrollState(state: Int) {
            if (state == AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                stopObserving()
                return
            }
            if (observer != null) return
            val list = view.get() ?: return
            first = list.firstVisiblePosition
            top = list.getChildAt(0)?.top ?: 0
            observer = list.viewTreeObserver.also { it.addOnScrollChangedListener(this) }
            list.addOnAttachStateChangeListener(this)
        }

        fun stopObserving() {
            val current = observer ?: return
            observer = null
            if (current.isAlive) current.removeOnScrollChangedListener(this)
            view.get()?.removeOnAttachStateChangeListener(this)
        }

        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) = stopObserving()

        override fun onScrollChanged() {
            if (observer == null) return
            val list = view.get() ?: return
            val firstVisible = list.firstVisiblePosition
            val newTop = list.getChildAt(0)?.top ?: return
            val forward = firstVisible > first || (firstVisible == first && newTop < top)
            first = firstVisible
            top = newTop
            if (!forward || task != null || retryFirst) return
            val remaining = list.count - list.footerViewsCount - list.lastVisiblePosition - 1
            if (remaining <= list.childCount.coerceIn(3, 6)) load(api, list)
        }
    }

    // 首屏附加卡片通过另一个请求插入索引 0。晚到时以原可见书籍为锚点，避免宿主强制回顶。
    private fun installCards(hooks: PerformanceHooks, cards: SearchPagingHost.Cards) {
        check(XposedCompat.hookAfter(hooks.module, cards.create, "CWMHook.Performance.search.card") { chain ->
            val owner = chain.getArg(0) ?: return@hookAfter
            val callback = chain.thisObject ?: return@hookAfter
            lists[cards.list(owner)]?.card = WeakReference(callback)
        })
        hooks.intercept(cards.deliver, "search.cardResult") { chain ->
            val callback = chain.thisObject ?: return@intercept chain.proceed()
            val owner = cards.owner(callback) ?: return@intercept chain.proceed()
            val list = cards.list(owner) ?: return@intercept chain.proceed()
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
        lists.values.forEach(Pager::stopObserving)
        lists.clear()
        requests.clear()
        drags.clear()
        pages.clear()
    }
}
