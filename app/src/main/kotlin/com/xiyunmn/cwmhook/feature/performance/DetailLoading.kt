package com.xiyunmn.cwmhook.feature.performance

import android.app.Activity
import android.app.Dialog
import android.os.Looper
import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.host.performance.DetailLoadingHost
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

internal object DetailLoading {
    // 同页重试会复用 progressDialog，zip 观察者和每一路的 Observable 才是本轮独有的对象。
    private class Load(val bookId: String, dialog: Dialog) {
        val window = WeakReference(dialog)
        var zip: WeakReference<Any>? = null
        var book: WeakReference<Any>? = null
        var review: WeakReference<Any>? = null
        var shownByBook = false
        var released = false

        fun owns(api: DetailLoadingHost, page: Activity): Boolean {
            val dialog = window.get() ?: return false
            return api.ordinaryBook(page) == bookId && api.loadingDialog(page) === dialog &&
                !(released && dialog.isShowing)
        }
    }

    private val loads = Collections.synchronizedMap(WeakHashMap<Activity, Load>())
    private var failingBook: Any? = null

    fun clear() = loads.clear()

    fun install(hooks: PerformanceHooks) {
        hooks.target("详情加载轮次") {
            val api = DetailLoadingHost(hooks.host)
            hooks.after(api.onDestroy, "detail.destroy") { chain ->
                (chain.thisObject as? Activity)?.let { loads.remove(it) }
            }
            hooks.intercept(api.getData, "detail.begin") { chain ->
                val page = chain.thisObject as? Activity ?: return@intercept chain.proceed()
                loads.remove(page)
                if (hooks.active()) runCatching {
                    val bookId = api.ordinaryBook(page) ?: return@runCatching
                    val dialog = api.loadingDialog(page) ?: return@runCatching
                    loads[page] = Load(bookId, dialog)
                }
                chain.proceed()
            }
            // zip 先通知下游 onSubscribe，再同步订阅主书、书单、粉丝榜和长评。
            hooks.after(api.onSubscribe, "detail.observer") { chain ->
                if (!hooks.active()) return@after
                runCatching {
                    val observer = chain.thisObject ?: return@runCatching
                    loads[api.zipPage(observer)]?.zip = WeakReference(observer)
                }
            }
            hooks.intercept(api.subscribeBook, "detail.bookSource") { chain ->
                if (!hooks.active()) return@intercept chain.proceed()
                val source = chain.thisObject ?: return@intercept chain.proceed()
                val page = runCatching { api.bookPage(source) }.getOrNull() ?: return@intercept chain.proceed()
                val load = loads[page] ?: return@intercept chain.proceed()
                // 无网时 execute 可同步进入 resultNullCallback，必须先关联来源。
                load.book = WeakReference(source)
                val dialog = load.window.get()
                val wasHidden = dialog?.isShowing == false
                val result = chain.proceed()
                // 只接管这次 subscribeActual 内由隐藏转为显示的窗口。
                load.shownByBook = wasHidden && dialog.isShowing
                result
            }
            hooks.intercept(api.onComplete, "detail.complete") { chain ->
                if (!hooks.active()) return@intercept chain.proceed()
                val observer = chain.thisObject ?: return@intercept chain.proceed()
                val page = runCatching { api.zipPage(observer) }.getOrNull() ?: return@intercept chain.proceed()
                val load = loads[page] ?: return@intercept chain.proceed()
                val zip = load.zip
                val stale = runCatching {
                    (zip != null && zip.get() !== observer) || !load.owns(api, page)
                }.getOrDefault(false)
                if (stale) return@intercept null
                // 保留本轮原生 isInit 赋值和曝光时序。
                preserveScroll(api, page, chain)
            }
            installFailures(hooks, api)
            hooks.target("详情长评失败窗口归属") { installReview(hooks, api) }
            hooks.target("详情推荐回填位置") {
                val recommendation = DetailLoadingHost.Recommendation(hooks.host)
                hooks.intercept(recommendation.success, "detail.recommendation") { chain ->
                    if (!hooks.active()) return@intercept chain.proceed()
                    val page = runCatching { recommendation.page(chain.thisObject) }.getOrNull()
                    if (page == null || !loads.containsKey(page)) return@intercept chain.proceed()
                    preserveScroll(api, page, chain)
                }
            }
            hooks.target("详情主数据就绪") { installRelease(hooks, api) }
        }
    }

    private fun installRelease(hooks: PerformanceHooks, api: DetailLoadingHost) {
        val binding = DetailLoadingHost.Binding(hooks.host)
        hooks.after(api.bookSuccess, "detail.bound") { chain ->
            if (!hooks.active()) return@after
            runCatching {
                val source = api.success(chain.thisObject)
                val page = api.bookPage(source)
                val load = loads[page] ?: return@runCatching
                if (load.book?.get() !== source || !load.shownByBook || load.released) return@runCatching
                if (!load.owns(api, page) || !binding.ready(page, chain.getArg(0), load.bookId)) return@runCatching
                val dialog = load.window.get() ?: return@runCatching
                if (dialog.isShowing) dialog.dismiss()
                load.released = true
            }
        }
    }

    private fun installFailures(hooks: PerformanceHooks, api: DetailLoadingHost) {
        // 失败先走宿主提示（含登录分支），再读缓存。过期请求只隔离后半段的回填和关窗。
        hooks.intercept(api.getCacheBook, "detail.cacheFallback") { chain ->
            val source = failingBook ?: return@intercept chain.proceed()
            if (!hooks.active()) return@intercept chain.proceed()
            val stale = runCatching { stalePage(api, source) }.getOrNull()
            if (stale === chain.thisObject) null else chain.proceed()
        }
        hooks.intercept(api.bookFailure, "detail.bookFailure") { chain ->
            if (!hooks.active()) return@intercept chain.proceed()
            val previous = failingBook
            failingBook = runCatching { api.failure(chain.thisObject) }.getOrNull()
            try {
                chain.proceed()
            } finally {
                failingBook = previous
            }
        }
        hooks.intercept(api.bookEmpty, "detail.bookEmpty") { chain ->
            if (!hooks.active()) return@intercept chain.proceed()
            // 空结果只显示网络错误层并读缓存。当前请求完整走宿主的缓存命中和未命中两条路径。
            val stale = runCatching { stalePage(api, api.empty(chain.thisObject)) }.getOrNull()
            if (stale != null) null else chain.proceed()
        }
    }

    private fun stalePage(api: DetailLoadingHost, source: Any): Activity? {
        val page = api.bookPage(source)
        val load = loads[page] ?: return null
        val current = load.book ?: return null
        return page.takeIf { current.get() !== source || !load.owns(api, page) }
    }

    private fun installReview(hooks: PerformanceHooks, api: DetailLoadingHost) {
        val review = DetailLoadingHost.Review(hooks.host)
        hooks.intercept(review.subscribe, "detail.reviewSource") { chain ->
            if (hooks.active()) runCatching {
                val source = chain.thisObject ?: return@runCatching
                loads[review.page(source)]?.review = WeakReference(source)
            }
            chain.proceed()
        }
        hooks.intercept(review.failure, "detail.reviewFailure") { chain ->
            if (!hooks.active()) return@intercept chain.proceed()
            // 371 的长评失败回调只有 progressDialog.dismiss()。
            val stale = runCatching {
                val source = review.request(chain.thisObject)
                val page = review.page(source)
                val load = loads[page] ?: return@runCatching false
                val current = load.review ?: return@runCatching false
                current.get() !== source || !load.owns(api, page)
            }.getOrDefault(false)
            if (stale) null else chain.proceed()
        }
    }

    private fun preserveScroll(api: DetailLoadingHost, page: Activity, chain: XposedInterface.Chain): Any? {
        val scroll = runCatching { api.scroll(page) }.getOrNull() ?: return chain.proceed()
        val y = scroll.scrollY
        val result = chain.proceed()
        // 两处回调均同步 scrollTo(0, 0)。同帧恢复已有位置，首次定位及主动回顶仍走宿主。
        if (y > 0 && scroll.scrollY == 0) runCatching { scroll.scrollTo(0, y) }
        return result
    }

    private fun PerformanceHooks.active(): Boolean =
        Looper.myLooper() === Looper.getMainLooper() && enabled(PerformanceRule.DETAIL)
}
