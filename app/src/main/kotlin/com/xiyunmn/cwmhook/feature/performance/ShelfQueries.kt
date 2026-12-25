package com.xiyunmn.cwmhook.feature.performance

import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.host.performance.ShelfQueriesHost
import java.lang.ref.WeakReference
import java.lang.reflect.Method

internal object ShelfQueries {
    private const val TAG = "CWMHook.ShelfQueries"
    private val main by lazy { Handler(Looper.getMainLooper()) }

    // 仅在主线程识别本次创建发起的全组任务。等待网络期间不持有页面。
    private class Initial(callback: Any, val reader: String) {
        val callback = WeakReference(callback)
    }

    private class Batch(val callback: Any, val reader: String, val previousShelf: String?)

    private var creating: Any? = null
    private var initial: Initial? = null
    private var batch: Batch? = null
    private var delivering: Any? = null
    private val pending = linkedMapOf<String, DeferredGroup>()

    fun install(hooks: PerformanceHooks) {
        hooks.target("书架分组判空") {
            val dao = ShelfQueriesHost.Empty(hooks.host)
            hooks.intercept(dao.hasBook, "shelfHasBook") { chain ->
                if (!hooks.enabled(PerformanceRule.SHELF_EMPTY)) return@intercept chain.proceed()
                val target = chain.thisObject ?: return@intercept chain.proceed()
                val id = chain.getArg(0) as? String
                if (id.isNullOrBlank()) return@intercept chain.proceed()
                runCatching { dao.hasFirstRow(target, id) }.getOrNull() ?: chain.proceed()
            }
        }
        hooks.target("书架首次全组同步") {
            installPriority(hooks, ShelfQueriesHost.InitialSync(hooks.host))
        }
    }

    private fun installPriority(hooks: PerformanceHooks, host: ShelfQueriesHost.InitialSync) {
        // getC 在提交时绑定账号。正常切号先用旧身份交付待发任务，再让宿主更新登录信息。
        fun drainBefore(method: Method, id: String) = hooks.intercept(method, id) { chain ->
            if (onMain() && (pending.isNotEmpty() || (initial != null && method != host.changeReader))) clear()
            chain.proceed()
        }
        if (!drainBefore(host.logout, "shelfPriorityLogout")) return
        if (!drainBefore(host.login, "shelfPriorityLogin")) return
        if (!drainBefore(host.changeReader, "shelfPriorityReader")) return
        if (!hooks.after(host.pause, "shelfPriorityPause") { clear() }) return
        if (!hooks.after(host.destroy, "shelfPriorityDestroy") { clear() }) return

        hooks.intercept(host.create, "shelfInitialView") { chain ->
            if (!onMain() || !hooks.enabled(PerformanceRule.SHELF_PRIORITY)) return@intercept chain.proceed()
            val page = chain.thisObject ?: return@intercept chain.proceed()
            val previous = creating
            creating = page
            try {
                chain.proceed()
            } finally {
                if (creating === page) creating = previous
            }
        }
        hooks.intercept(host.groups, "shelfInitialGroups") { chain ->
            val task = chain.thisObject
            if (onMain() && task != null && (creating != null || initial != null || pending.isNotEmpty())) {
                runCatching { observeGroups(host, task) }.onFailure { initial = null }
            }
            chain.proceed()
        }
        hooks.intercept(host.received, "shelfInitialResult") { chain ->
            if (!onMain()) return@intercept chain.proceed()
            val request = initial ?: return@intercept chain.proceed()
            val callback = chain.thisObject ?: return@intercept chain.proceed()
            if (request.callback.get() !== callback) return@intercept chain.proceed()
            initial = null
            if (!hooks.enabled(PerformanceRule.SHELF_PRIORITY)) return@intercept chain.proceed()
            val active = runCatching {
                if (host.account() == request.reader && host.firstPage(callback)) {
                    Batch(callback, request.reader, host.selectedId())
                } else null
            }.getOrNull() ?: return@intercept chain.proceed()
            val previous = batch
            batch = active
            try {
                chain.proceed()
            } finally {
                if (batch === active) batch = previous
            }
        }
        hooks.intercept(host.books, "shelfInitialBooks") { chain ->
            val task = chain.thisObject ?: return@intercept chain.proceed()
            if (!onMain() || task === delivering || (batch == null && pending.isEmpty())) {
                return@intercept chain.proceed()
            }
            val args = chain.getArg(0) as? Array<*> ?: return@intercept chain.proceed()
            val deferred = runCatching { defer(hooks, host, task, args) }.getOrDefault(false)
            if (deferred) null else chain.proceed()
        }
    }

    private fun onMain() = Looper.myLooper() === Looper.getMainLooper()

    private fun observeGroups(host: ShelfQueriesHost.InitialSync, task: Any) {
        // 新一轮刷新先交付上一轮已接管的请求。普通 onResume 的分组查询另有自己的回调。
        if (pending.isNotEmpty()) flushPending()
        val callback = host.allGroupsCallback(task) ?: return
        initial = null
        val page = creating ?: return
        if (!host.belongsTo(callback, page)) return
        initial = Initial(callback, host.account() ?: return)
    }

    private fun defer(hooks: PerformanceHooks, host: ShelfQueriesHost.InitialSync, task: Any, args: Array<*>): Boolean {
        // 用户切组、下拉或翻页时先交付同组旧请求，当前操作仍在本次调用中直接执行。
        val id = args.firstOrNull() as? String ?: return false
        val older = pending[id]
        if (older != null) {
            older.sendNow()
            return false
        }
        val active = batch ?: return false
        if (id == active.previousShelf || !hooks.enabled(PerformanceRule.SHELF_PRIORITY)) return false
        val group = host.backgroundGroup(task, args, active.callback, active.reader) ?: return false
        val request = DeferredGroup(group, active.reader, host, task, args.copyOf())
        if (!ModuleLifetime.beginTask()) return false
        var posted = false
        try {
            pending[group] = request
            // 给当前组留出提交窗口，最多错开四个 16 ms 时段，大书架也不逐组累加等待。
            posted = main.postDelayed(request, 16L * pending.size.coerceAtMost(4))
            return posted
        } finally {
            if (!posted) {
                pending.remove(group)
                ModuleLifetime.finishTask()
            }
        }
    }

    private class DeferredGroup(
        val id: String,
        val reader: String,
        val host: ShelfQueriesHost.InitialSync,
        val task: Any,
        val args: Array<*>,
    ) : Runnable {
        fun sendNow() {
            main.removeCallbacks(this)
            run()
        }

        override fun run() {
            // 定时、切组和关闭共用同一领取点。先移除再调用宿主，防止同步回调重入。
            if (pending[id] !== this) return
            pending.remove(id)
            val previous = delivering
            try {
                // 兜住非主线程已经切号的情况，避免旧分组请求携带新身份。
                if (host.account() != reader) {
                    ModuleFileLogger.w(TAG, "书架首次同步待发期间登录身份已变更，旧分组已失效")
                    return
                }
                delivering = task
                host.books.invoke(task, args as Any)
            } catch (failure: Throwable) {
                ModuleFileLogger.w(TAG, "书架首次同步分组提交失败", failure)
            } finally {
                delivering = previous
                ModuleLifetime.finishTask()
            }
        }
    }

    private fun flushPending() {
        pending.values.toList().forEach { it.sendNow() }
    }

    // 动态关闭和热重载共用。宿主已提交的任务继续由其原回调处理。
    fun clear() {
        if (!onMain()) {
            main.post { clear() }
            return
        }
        creating = null
        initial = null
        batch = null
        if (pending.isNotEmpty()) flushPending()
    }
}
