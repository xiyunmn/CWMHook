package com.xiyunmn.cwmhook.feature.performance

import android.app.Activity
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.host.performance.ShelfRefreshHost
import com.xiyunmn.cwmhook.host.performance.ShelfRefreshHost.Query
import java.lang.ref.WeakReference
import java.time.LocalDate
import java.util.WeakHashMap

internal object ShelfRefresh {
    private const val WAIT_MS = 5_000L
    private val main by lazy { Handler(Looper.getMainLooper()) }

    // 三种书架广播/回调会同步发起书单查询。只有这个调用区间内的同一书架才算自动来源。
    private var automaticShelf: Any? = null
    private var retrying: Request? = null
    private var reminder: Reminder? = null
    private var sequence = 0L
    private val running = WeakHashMap<Any, Request>()
    private val waiting = mutableSetOf<Recovery>()

    private class Reminder(val activity: Activity, val message: String)

    private class Request(
        val shelf: ShelfRefreshHost.Shelf,
        val task: ShelfRefreshHost.Task,
        fragment: Any,
        val session: ShelfRefreshHost.Session,
        val page: ShelfRefreshHost.Page?,
    ) {
        val owner = WeakReference(fragment)
        val automatic = task.query != Query.BOOKS || automaticShelf === fragment
        val order = ++sequence
        val day = LocalDate.now()
        var network: Network? = null
        var retried = false
        var obsolete = false

        fun sameQuery(other: Request): Boolean =
            task.query == other.task.query && owner.get() === other.owner.get() &&
                page == other.page && day == other.day && session.matches(other.session)

        fun inFlight(): Boolean = running.any { (instance, other) ->
            !other.obsolete && sameQuery(other) && !other.task.cancelled(instance)
        }

        fun stale(): Boolean {
            val fragment = owner.get() ?: return true
            return obsolete || (task.query.refresh != null && day != LocalDate.now()) ||
                shelf.inactive(fragment) || !session.matches(shelf.session()) ||
                (page != null && task.groupChanged(page))
        }

        fun connectivity(): ConnectivityManager? {
            val fragment = owner.get() ?: return null
            return shelf.activity(fragment)?.applicationContext?.getSystemService(ConnectivityManager::class.java)
        }
    }

    fun install(hooks: PerformanceHooks) {
        val host = hooks.host
        hooks.target("书架刷新来源与会话") {
            val shelf = ShelfRefreshHost.Shelf(host)
            val result = ShelfRefreshHost.Result(host)
            hooks.target("书架签到记录") { hooks.track(shelf, result, Query.SIGN, "signRecord") }
            hooks.target("书架萌新任务") { hooks.track(shelf, result, Query.NEW_USER, "newUser") }
            hooks.target("书架分组自动刷新") { hooks.track(shelf, result, Query.GROUPS, "groups") }
            hooks.target("书架书单刷新") { hooks.track(shelf, result, Query.BOOKS, "books") }
            hooks.target("签到完成后更新书架查询状态") {
                val sign = ShelfRefreshHost.Sign(host)
                hooks.after(sign.deliver, "shelf.signed") { chain ->
                    val data = chain.getArg(0) ?: return@after
                    val reader = runCatching { if (result.succeeded(data)) sign.readerId(data) else null }
                        .getOrNull() ?: return@after
                    onMain { invalidate { it.task.query == Query.SIGN && it.session.reader == reader } }
                }
            }
            fun sessionChanged() = onMain {
                if (running.isEmpty() && waiting.isEmpty()) return@onMain
                val current = shelf.session()
                invalidate { !it.session.matches(current) }
            }
            hooks.target("书架查询退出登录") {
                hooks.after(ShelfRefreshHost.logout(host), "shelf.logout") { sessionChanged() }
            }
            hooks.target("书架查询登录变化") {
                hooks.after(ShelfRefreshHost.login(host), "shelf.login") { sessionChanged() }
            }
            hooks.target("书架查询读者切换") {
                hooks.after(ShelfRefreshHost.reader(host), "shelf.reader") { sessionChanged() }
            }
        }
        hooks.target("书架刷新广播") { hooks.source(ShelfRefreshHost.broadcast(host), "broadcast") }
        hooks.target("书籍更新广播") { hooks.source(ShelfRefreshHost.bookUpdate(host), "bookUpdate") }
        hooks.target("书架分组加载后刷新") { hooks.source(ShelfRefreshHost.groupsLoaded(host), "groupsLoaded") }
        hooks.target("书架离线查询提示") { hooks.offlineNotice(ShelfRefreshHost.OfflineNotice(host)) }
        hooks.target("书架过期传输提示") {
            hooks.intercept(ShelfRefreshHost.reminder(host), "shelf.staleReminder") { chain ->
                val expected = if (mainThread()) reminder else null
                if (expected != null && chain.getArg(0) === expected.activity && chain.getArg(1) === expected.message &&
                    hooks.enabled(PerformanceRule.STALE_ERRORS)
                ) {
                    reminder = null
                    null
                } else {
                    chain.proceed()
                }
            }
        }
        hooks.target("书架暂停时取消待查") {
            hooks.after(ShelfRefreshHost.pause(host), "shelf.pause") { chain ->
                val fragment = chain.thisObject
                onMain { cancelWaiting { it.owner.get() === fragment } }
            }
        }
        hooks.target("书架销毁时清理查询") {
            hooks.after(ShelfRefreshHost.destroy(host), "shelf.destroy") { chain ->
                val fragment = chain.thisObject
                onMain { invalidate { it.owner.get() === fragment } }
            }
        }
    }

    private fun PerformanceHooks.source(source: ShelfRefreshHost.Source, id: String) {
        intercept(source.method, "shelf.source.$id") { chain ->
            if (!mainThread() || !enabled(PerformanceRule.STALE_ERRORS)) return@intercept chain.proceed()
            val previous = automaticShelf
            automaticShelf = runCatching { source.fragment(chain.thisObject) }.getOrNull()
            try {
                chain.proceed()
            } finally {
                automaticShelf = previous
            }
        }
    }

    private fun PerformanceHooks.track(
        shelf: ShelfRefreshHost.Shelf,
        result: ShelfRefreshHost.Result,
        query: Query,
        id: String,
    ) {
        val binding = ShelfRefreshHost.Task(host, query)
        // 先确保能识别终结，再接管提交。主线程以外的同类任务直接透传。
        val installed = intercept(binding.deliver, "shelf.$id.result") { chain ->
            if (!mainThread()) return@intercept chain.proceed()
            val task = chain.thisObject ?: return@intercept chain.proceed()
            val request = running.remove(task) ?: return@intercept chain.proceed()
            val data = chain.getArg(0) ?: return@intercept chain.proceed()
            val success = runCatching { result.succeeded(data) }.getOrDefault(false)
            val message = if (success || !request.automatic) null else {
                runCatching { result.transportError(data) }.getOrNull()
            }
            // 分组失败回调仍需 stopRefresh 并按分组 updateViews。只匹配同一 Activity 和 Result 中的字符串实例。
            val previous = reminder
            reminder = runCatching {
                if (message == null || !enabled(PerformanceRule.STALE_ERRORS) || !request.stale()) return@runCatching null
                val fragment = request.owner.get() ?: return@runCatching null
                shelf.activity(fragment)?.let { Reminder(it, message) }
            }.getOrNull()
            val value = try {
                chain.proceed()
            } finally {
                reminder = previous
            }
            runCatching {
                if (success) invalidate { it.order < request.order && it.sameQuery(request) }
                if (message != null) recoverAfterSwitch(request)
            }
            value
        }
        if (!installed) return
        intercept(binding.submit, "shelf.$id.submit") { chain ->
            val task = chain.thisObject ?: return@intercept chain.proceed()
            val refresh = query.refresh != null && enabled(PerformanceRule.REFRESH)
            if (!mainThread() || (!refresh && !enabled(PerformanceRule.STALE_ERRORS))) {
                return@intercept chain.proceed()
            }
            val skip = runCatching {
                val fragment = binding.shelf(task) ?: return@runCatching false
                val session = shelf.session() ?: return@runCatching false
                val page = if (query == Query.BOOKS) {
                    val args = chain.getArg(0) as? Array<*> ?: return@runCatching false
                    binding.page(args) ?: return@runCatching false
                } else null
                val request = Request(shelf, binding, fragment, session, page)
                if (refresh && deferOrMerge(request)) return@runCatching true
                running[task] = request
                false
            }.getOrDefault(false)
            if (skip) return@intercept null
            try {
                chain.proceed()
            } catch (failure: Throwable) {
                running.remove(task)
                throw failure
            }
        }
    }

    private fun PerformanceHooks.deferOrMerge(request: Request): Boolean {
        if (request.inFlight()) return true
        request.retried = retrying?.sameQuery(request) == true
        val manager = request.connectivity() ?: return false
        request.network = manager.connectedDefault()
        if (request.network != null) {
            cancelWaiting { it.sameQuery(request) }
            return false
        }
        if (request.retried) return true
        return Recovery(this, request, manager).start()
    }

    private fun PerformanceHooks.offlineNotice(notice: ShelfRefreshHost.OfflineNotice) {
        // 默认空结果回调既投递提示也处理 ListenStat。预检恰好断网时只接管提示 Runnable。
        intercept(notice.run, "shelf.offlineNotice") { chain ->
            if (!mainThread() || running.isEmpty()) return@intercept chain.proceed()
            val skip = runCatching {
                val task = notice.task(chain.thisObject) ?: return@runCatching false
                val request = running.remove(task) ?: return@runCatching false
                if (request.task.query.refresh == null) return@runCatching false
                if (request.stale()) return@runCatching enabled(PerformanceRule.STALE_ERRORS)
                if (!enabled(PerformanceRule.REFRESH)) return@runCatching false
                val manager = request.connectivity() ?: return@runCatching false
                request.retried || Recovery(this, request, manager).start()
            }.getOrDefault(false)
            if (skip) null else chain.proceed()
        }
    }

    private fun PerformanceHooks.recoverAfterSwitch(request: Request) {
        // 只有 122、199 记录提交网络。已发出的查询等宿主回调结束且确实换网或断网才补查一次。
        val submitted = request.network ?: return
        if (request.retried || !enabled(PerformanceRule.REFRESH) || request.stale() || request.inFlight()) return
        val manager = request.connectivity() ?: return
        if (manager.connectedDefault() != submitted) Recovery(this, request, manager).start()
    }

    @Suppress("DEPRECATION")
    private fun ConnectivityManager.connectedDefault(): Network? {
        val network = activeNetwork ?: return null
        // 与 BaseTaskNew.hasNetwork 的两个条件一致，网络能力不代表服务端一定可达。
        val state = activeNetworkInfo ?: return null
        return network.takeIf { state.isAvailable && state.isConnected }
    }

    private class Recovery(
        private val hooks: PerformanceHooks,
        val request: Request,
        private val manager: ConnectivityManager,
    ) : ConnectivityManager.NetworkCallback() {
        private val deadline = SystemClock.elapsedRealtime() + WAIT_MS
        private var available: Network? = null
        private val expire = Runnable { cancel() }
        private val release = Runnable {
            if (this in waiting) runCatching { releaseIfReady() }.onFailure { cancel() }
        }

        fun start(): Boolean {
            if (waiting.any { it.request.sameQuery(request) }) return true
            waiting.add(this)
            return runCatching {
                manager.registerDefaultNetworkCallback(this, main)
                check(main.postDelayed(expire, WAIT_MS))
                true
            }.getOrElse {
                cancel()
                false
            }
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (this !in waiting) return
            available = network.takeIf { capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
            main.removeCallbacks(release)
            if (available != null) main.post(release)
        }

        private fun releaseIfReady() {
            if (XposedCompat.isRetiring() || !hooks.enabled(PerformanceRule.REFRESH) ||
                SystemClock.elapsedRealtime() >= deadline || request.stale()
            ) return cancel()
            if (available == null || manager.connectedDefault() != available) return
            val fragment = request.owner.get() ?: return cancel()
            if (!request.shelf.visible(fragment)) return
            cancel()
            if (request.inFlight()) return
            retrying = request
            try {
                request.task.refresh(fragment)
            } finally {
                retrying = null
            }
        }

        fun cancel() {
            if (!waiting.remove(this)) return
            main.removeCallbacks(expire)
            main.removeCallbacks(release)
            runCatching { manager.unregisterNetworkCallback(this) }
        }
    }

    private fun cancelWaiting(matches: (Request) -> Boolean) {
        waiting.filter { matches(it.request) }.forEach { it.cancel() }
    }

    private fun invalidate(matches: (Request) -> Boolean) {
        cancelWaiting(matches)
        running.values.forEach { if (matches(it)) it.obsolete = true }
    }

    private fun mainThread() = Looper.myLooper() == Looper.getMainLooper()

    private fun onMain(action: () -> Unit) {
        if (mainThread()) runCatching(action) else main.post { runCatching(action) }
    }

    fun clear() {
        if (!mainThread()) {
            main.postAtFrontOfQueue { clear() }
            return
        }
        main.removeCallbacksAndMessages(null)
        cancelWaiting { true }
        running.clear()
        automaticShelf = null
        retrying = null
        reminder = null
    }
}
