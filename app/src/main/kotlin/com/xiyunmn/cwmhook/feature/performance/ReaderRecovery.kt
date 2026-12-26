package com.xiyunmn.cwmhook.feature.performance

import android.app.Activity
import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.performance.ReaderRecoveryHost
import com.xiyunmn.cwmhook.host.performance.ReaderRecoveryHost.Chapter
import com.xiyunmn.cwmhook.host.performance.ReaderRecoveryHost.Position
import com.xiyunmn.cwmhook.host.performance.ReaderRecoveryHost.Recovery
import com.xiyunmn.cwmhook.host.performance.ReaderRecoveryHost.Session
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

internal object ReaderRecovery {
    private const val TAG = "CWMHook.ReaderRecovery"
    private val main = Handler(Looper.getMainLooper())

    // 每次读取都有独立身份，即使书号、章号相同也不能用前一次的失败结束本次等待。
    private class Request(
        val hooks: PerformanceHooks,
        val host: ReaderRecoveryHost,
        val session: Session,
        val chapter: Chapter,
        val recovery: Recovery? = null,
        val target: Position? = null,
        val readable: Position? = null,
        val refresh: Boolean = false,
        val sourceId: String? = null,
    ) {
        val prefetch get() = recovery == null
        @Volatile var pending: WeakReference<Any>? = null
        @Volatile var failed = false
        @Volatile var retired = false
        var retryAt: Position? = null

        fun enabled() = !retired && hooks.enabled(
            if (prefetch) PerformanceRule.PREFETCH else PerformanceRule.READER_RECOVERY,
        )

        fun retire() {
            retired = true
            pending?.get()?.let { tasks.remove(it, this) }
            pending = null
        }
    }

    // 页面和排版回调在主线程。CDN 在 OkHttp 线程交付，只通过任务实例传递归属。
    private val current = WeakHashMap<Activity, Request>()
    private val neighbors = WeakHashMap<Activity, MutableMap<String, Request>>()
    private val tasks = Collections.synchronizedMap(WeakHashMap<Any, Request>())
    // 未被本组接管的交付也划定范围，避免旧任务在清理后回调 checkAuth 时被当作新的主动读章。
    private class Scope(val request: Request?)
    private val scope = ThreadLocal<Scope>()
    private var initializing: Activity? = null

    fun install(hooks: PerformanceHooks) {
        hooks.target("阅读章节请求归属") {
            val host = ReaderRecoveryHost(hooks.host)
            installNetwork(hooks, ReaderRecoveryHost.Network(hooks.host))
            installLifecycle(hooks, host)
            hooks.target("当前章加载失败与同章重试") {
                installRecovery(hooks, host, host.Recovery())
            }
            hooks.target("相邻章节重复预取") {
                installPrefetch(hooks, host, ReaderRecoveryHost.Layout(hooks.host))
            }
        }
    }

    private fun installNetwork(hooks: PerformanceHooks, network: ReaderRecoveryHost.Network) {
        for (stage in network.stages) {
            check(hooks.intercept(stage.send, "reader.${stage.id}.send") { chain ->
                val request = scope.get()?.request
                val task = chain.thisObject
                if (request != null && task != null && request.enabled()) {
                    safely {
                        val reader = request.session.reader.get()
                        if (reader != null && network.owner(task) === reader) {
                            tasks[task] = request
                            request.pending = WeakReference(task)
                        }
                    }
                }
                chain.proceed()
            })
            check(hooks.intercept(stage.deliver, "reader.${stage.id}.result") { chain ->
                val task = chain.thisObject ?: return@intercept chain.proceed()
                val request = tasks.remove(task)
                if (request == null) {
                    val result = proceed(chain, null)
                    if (hooks.enabled(PerformanceRule.READER_RECOVERY)) {
                        safely { network.owner(task)?.let { reader -> onMain { keepRetryVisible(reader) } } }
                    }
                    return@intercept result
                }
                request.pending = null
                val failure = safely { network.failed(chain.getArg(0)) } == true
                try {
                    proceed(chain, request)
                } finally {
                    if (failure) fail(request) else completeIfIdle(request)
                }
            })
        }
        // hasNetwork 为假时直接走默认空回调，保留原提示和 ListenStat 处理。
        check(hooks.after(network.offline, "reader.network.offline") { chain ->
            safely { tasks.remove(network.offlineTask(chain.thisObject))?.let(::fail) }
        })
        check(hooks.after(network.cancel, "reader.network.cancel") { chain ->
            chain.thisObject?.let { tasks.remove(it) }?.let(::complete)
        })
        // CDN 连接失败仅打印异常。读取响应体中断时也可能完全没有 getData 回调。
        check(hooks.after(network.cdnFailure, "reader.cdn.failure") { chain ->
            safely { tasks.remove(network.cdnTask(chain.thisObject))?.let(::fail) }
        })
        check(hooks.intercept(network.cdnResponse, "reader.cdn.response") { chain ->
            try {
                chain.proceed()
            } finally {
                safely { tasks.remove(network.cdnTask(chain.thisObject))?.let(::fail) }
            }
        })
    }

    private fun installLifecycle(hooks: PerformanceHooks, host: ReaderRecoveryHost) {
        fun reset(method: Method, id: String) {
            check(hooks.intercept(method, id) { chain ->
                val reader = chain.thisObject as? Activity
                if (reader != null) onMain { forget(reader) }
                chain.proceed()
            })
        }
        reset(host.destroy, "reader.destroy")
        reset(host.reflow, "reader.reflow")
        reset(host.setList, "reader.catalog")
        check(hooks.after(host.getCurrent, "reader.select") { chain ->
            val reader = chain.thisObject as? Activity ?: return@after
            onMain {
                if (reader !in current && reader !in neighbors) return@onMain
                val request = current[reader]
                val id = host.id(reader)
                val expected = request?.retryAt ?: request?.target
                if (request != null && (id != expected?.chapter?.id || !host.matches(reader, request.session))) {
                    forgetCurrent(reader)
                }
                val neighbor = neighbors[reader]?.values?.firstOrNull() ?: return@onMain
                if (neighbor.sourceId != id || !host.matches(reader, neighbor.session)) forgetNeighbors(reader)
            }
        })
        check(hooks.after(host.showPage, "reader.pageReady") { chain ->
            val reader = chain.thisObject as? Activity ?: return@after
            onMain { forgetCurrent(reader) }
        })
        check(hooks.intercept(host.purchase, "reader.purchase") { chain ->
            val reader = chain.thisObject as? Activity
            val id = chain.getArg(1) as? String
            if (reader != null && id != null) onMain {
                if (current[reader]?.chapter?.id == id) forgetCurrent(reader)
                neighbors[reader]?.remove(id)?.retire()
            }
            chain.proceed()
        })
        check(hooks.after(host.showPurchase, "reader.purchasePanel") { chain ->
            val reader = chain.thisObject as? Activity ?: return@after
            onMain { forgetCurrent(reader) }
        })
        // downChapter 的无网分支先关进度再比较章号，旧回调与预取均不能替当前章关窗。
        check(hooks.intercept(host.dismiss, "reader.progressOwner") { chain ->
            val active = scope.get() ?: return@intercept chain.proceed()
            val reader = chain.thisObject as? Activity ?: return@intercept chain.proceed()
            val request = active.request
            val unrelated = isMain() && current[reader]?.let { it !== request && it.enabled() } == true
            if (unrelated) null else chain.proceed()
        })
    }

    private fun installRecovery(hooks: PerformanceHooks, host: ReaderRecoveryHost, ui: Recovery) {
        check(hooks.intercept(ui.retryClick, "reader.retryChapter") { chain ->
            if (!isMain() || !hooks.enabled(PerformanceRule.READER_RECOVERY)) return@intercept chain.proceed()
            val handled = safely {
                val reader = ui.retryReader(chain.thisObject, chain.getArg(0)) ?: return@safely false
                if (!ui.offline(reader)) return@safely reader in current
                retry(reader)
            }
            if (handled == true) null else chain.proceed()
        })
        check(hooks.intercept(host.initData, "reader.initialLoad") { chain ->
            val reader = chain.thisObject as? Activity ?: return@intercept chain.proceed()
            if (!isMain() || !hooks.enabled(PerformanceRule.READER_RECOVERY)) return@intercept chain.proceed()
            forget(reader)
            initializing = reader
            try {
                chain.proceed()
            } finally {
                initializing = null
                // 已有目录但无网时 initData 直接显示 nonetLay，随后又 post 了一次进度窗。
                safely {
                    val request = current[reader]
                    if (request?.failed == true) {
                        postFailure(request)
                    } else if (request == null && ui.offline(reader) && ui.loading(reader)) {
                        begin(hooks, host, ui, reader, host.id(reader), false)?.let(::fail)
                    }
                }
            }
        })
        installTurn(hooks, host, ui, ui.next, 1)
        installTurn(hooks, host, ui, ui.previous, -1)
        fun observe(method: Method, id: String) {
            check(hooks.intercept(method, id) { chain ->
                val reader = chain.thisObject as? Activity ?: return@intercept chain.proceed()
                if (!isMain() || scope.get() != null) return@intercept chain.proceed()
                val chapter = chain.getArg(0) as? String
                // 图片开关、排版等操作会直接清空 pageMap 后重读当前章，旧排版不能占用新一轮预取。
                if (reader in neighbors && chapter != null && safely { host.id(reader) } == chapter) {
                    forgetNeighbors(reader)
                }
                if (!hooks.enabled(PerformanceRule.READER_RECOVERY)) return@intercept chain.proceed()
                val request = safely {
                    begin(hooks, host, ui, reader, chapter, chain.getArg(1) == true)
                } ?: return@intercept chain.proceed()
                try {
                    proceed(chain, request)
                } finally {
                    completeIfIdle(request)
                }
            })
        }
        observe(host.checkAuth, "reader.checkChapter")
        observe(host.download, "reader.downloadChapter")
    }

    private fun begin(
        hooks: PerformanceHooks, host: ReaderRecoveryHost, ui: Recovery, reader: Activity, id: String?, refresh: Boolean,
    ): Request? {
        if (id == null || id != host.id(reader)) return null
        forgetCurrent(reader)
        if (reader.isFinishing || reader.isDestroyed || ui.purchasing(reader)) return null
        val session = host.session(reader) ?: return null
        val target = ui.position(reader, session) ?: return null
        val readable = ui.readable(reader, session)?.takeIf { it.chapter.id != id }
        return Request(hooks, host, session, target.chapter, ui, target, readable, refresh).also { current[reader] = it }
    }

    // next/pre 的本地断网出口已把索引回退到原页，宿主重试按钮却只读 curChapterId。
    private fun installTurn(
        hooks: PerformanceHooks, host: ReaderRecoveryHost, ui: Recovery, method: Method, step: Int,
    ) {
        val id = if (step > 0) "reader.nextOffline" else "reader.previousOffline"
        check(hooks.intercept(method, id) { chain ->
            val reader = chain.thisObject as? Activity ?: return@intercept chain.proceed()
            if (!isMain() || !hooks.enabled(PerformanceRule.READER_RECOVERY)) return@intercept chain.proceed()
            if (current[reader]?.retryAt != null && safely { ui.offline(reader) } == true) return@intercept false
            val result = chain.proceed()
            if (result == false && current[reader] == null) safely {
                if (!ui.offline(reader) || ui.loading(reader) || ui.purchasing(reader)) return@safely
                val session = host.session(reader) ?: return@safely
                val origin = ui.position(reader, session) ?: return@safely
                val shown = ui.readable(reader, session) ?: return@safely
                if (shown.chapter != origin.chapter || shown.page != origin.page || origin.previous != (step < 0)) {
                    return@safely
                }
                val chapter = host.chapter(session, origin.chapter.index + step) ?: return@safely
                val target = Position(chapter, 0, step < 0)
                current[reader] = Request(hooks, host, session, chapter, ui, target, origin).apply { retryAt = origin }
            }
            result
        })
    }

    private fun installPrefetch(hooks: PerformanceHooks, host: ReaderRecoveryHost, layout: ReaderRecoveryHost.Layout) {
        check(hooks.after(layout.start, "reader.prefetch.layout") { chain ->
            val job = chain.thisObject ?: return@after
            if (!isMain() || !hooks.enabled(PerformanceRule.PREFETCH)) return@after
            safely {
                // 本地和普通响应同步进入排版，CDN 则从工作线程 post 到主线程。
                val reader = layout.reader(job) ?: return@safely
                val id = layout.chapter(job) ?: return@safely
                val request = neighbors[reader]?.get(id) ?: return@safely
                val active = scope.get()
                if (active != null && active.request !== request) return@safely
                if (active == null && request.pending != null) return@safely
                if (host.matches(reader, request.session)) {
                    tasks[job] = request
                    request.pending = WeakReference(job)
                }
            }
        })
        check(hooks.after(layout.finish, "reader.prefetch.ready") { chain ->
            safely { tasks.remove(layout.owner(chain.thisObject))?.let(::complete) }
        })
        check(hooks.intercept(layout.cacheChapter, "reader.prefetch") { chain ->
            val reader = chain.thisObject as? Activity ?: return@intercept chain.proceed()
            if (!isMain()) return@intercept chain.proceed()
            if (!hooks.enabled(PerformanceRule.PREFETCH)) {
                if (reader !in current) return@intercept chain.proceed()
                val result = proceed(chain, null)
                safely { keepRetryVisible(reader) }
                return@intercept result
            }
            val request = safely {
                val at = chain.getArg(0) as Int
                if (at == host.index(reader)) return@safely null
                val session = host.session(reader) ?: return@safely null
                val chapter = host.chapter(session, at) ?: return@safely null
                val source = host.id(reader) ?: return@safely null
                if (source == chapter.id) return@safely null
                Request(hooks, host, session, chapter, sourceId = source)
            } ?: return@intercept chain.proceed()
            // cacheChapter 只调用 getChapter(id)，刷新参数固定为 false。主动读章永远另走宿主流程。
            val active = neighbors.getOrPut(reader) { mutableMapOf() }
            val old = active[request.chapter.id]
            if (old != null && old.chapter == request.chapter && old.sourceId == request.sourceId &&
                (old.pending == null || old.pending?.get() != null) &&
                safely { host.matches(reader, old.session) } == true) return@intercept null
            old?.retire()
            active[request.chapter.id] = request
            try {
                proceed(chain, request)
            } finally {
                completeIfIdle(request)
            }
        })
    }

    private fun proceed(chain: XposedInterface.Chain, request: Request?): Any? {
        val parent = scope.get()
        scope.set(Scope(request))
        return try {
            chain.proceed()
        } finally {
            if (parent == null) scope.remove() else scope.set(parent)
        }
    }

    private fun completeIfIdle(request: Request) = onMain {
        if (request.pending != null || request.failed || request.retired) return@onMain
        val reader = request.session.reader.get() ?: return@onMain
        // downChapter 的 Activity 级断网判断早于任务创建，包括成功回调里再次校验的路径。
        if (current[reader] === request && request.recovery?.offline(reader) == true) fail(request)
        else complete(request)
    }

    private fun complete(request: Request) = onMain {
        val reader = request.session.reader.get() ?: return@onMain
        if (request.prefetch) {
            if (neighbors[reader]?.remove(request.chapter.id, request) != true) return@onMain
            keepRetryVisible(reader)
        } else if (current[reader] === request) {
            current.remove(reader)
        }
    }

    // checkAuth 读取邻章文件时也会隐藏 nonetLay，只恢复仍属于当前失败轮次的按钮。
    private fun keepRetryVisible(reader: Activity) {
        val retry = current[reader] ?: return
        val ui = retry.recovery ?: return
        if (retry.retryAt != null && retry.enabled() && !ui.offline(reader) && !ui.purchasing(reader) &&
            retry.host.matches(reader, retry.session) && ui.position(reader, retry.session) == retry.retryAt) {
            ui.showRetry(reader)
        }
    }

    private fun fail(request: Request) {
        if (!request.enabled()) return
        if (request.prefetch) return complete(request)
        request.failed = true
        if (!isMain() || initializing !== request.session.reader.get()) postFailure(request)
    }

    private fun postFailure(request: Request) {
        main.post {
            val reader = request.session.reader.get() ?: return@post
            if (current[reader] !== request) return@post
            current.remove(reader)
            safely {
                val ui = request.recovery ?: return@safely
                if (!request.enabled() || !request.host.matches(reader, request.session) || ui.purchasing(reader) ||
                    ui.position(reader, request.session) != request.target) return@safely
                offerRetry(reader, request, ui)
            }
        }
    }

    private fun offerRetry(reader: Activity, request: Request, ui: Recovery) {
        val restore = request.readable?.takeIf { ui.readable(reader, request.session) == it }
        ui.offerRetry(reader, restore)
        request.retryAt = ui.position(reader, request.session) ?: return
        current[reader] = request
        // 先保存重试目标，避免关闭进度窗失败后按钮误读回退前的章节。
        request.host.dismiss.invoke(reader)
    }

    private fun retry(reader: Activity): Boolean {
        val request = current[reader] ?: return false
        val ui = request.recovery ?: return false
        val origin = request.retryAt ?: return request.failed
        val target = request.target ?: return false
        if (!request.enabled() || !request.host.matches(reader, request.session) || ui.purchasing(reader) ||
            ui.position(reader, request.session) != origin || !ui.offline(reader) ||
            request.host.chapter(request.session, target.chapter.index) != target.chapter) {
            forgetCurrent(reader)
            return true
        }
        current.remove(reader)

        // 只响应这一次按钮点击。重新走宿主文件命中和授权判断，绝不保存或复用命令、正文或购买参数。
        try {
            ui.retry(reader, target, request.refresh)
        } catch (failure: Throwable) {
            ModuleFileLogger.w(TAG, "Chapter retry failed", failure)
            safely {
                if (current[reader] == null && request.host.matches(reader, request.session) && !ui.purchasing(reader)) {
                    offerRetry(reader, request, ui)
                }
            }
        }
        return true
    }

    private fun forgetCurrent(reader: Activity) {
        val request = current.remove(reader) ?: return
        request.retire()
        // 回退成功时恢复原页。首次打开没有可读页，留下宿主原生重试按钮，仍能按当前章继续。
        if (request.retryAt != null && request.retryAt != request.target) {
            safely { request.recovery?.hideRetry(reader) }
        }
    }

    private fun forget(reader: Activity) {
        forgetCurrent(reader)
        forgetNeighbors(reader)
    }

    private fun forgetNeighbors(reader: Activity) {
        neighbors.remove(reader)?.values?.forEach { it.retire() }
    }

    fun clearDisabled() {
        current.keys.toList().forEach { reader -> if (current[reader]?.enabled() == false) forgetCurrent(reader) }
        neighbors.keys.toList().forEach { reader ->
            if (neighbors[reader]?.values?.firstOrNull()?.enabled() != true) forgetNeighbors(reader)
        }
        synchronized(tasks) { tasks.entries.removeAll { !it.value.enabled() } }
    }

    fun clear() {
        main.removeCallbacksAndMessages(null)
        current.keys.toList().forEach(::forgetCurrent)
        neighbors.keys.toList().forEach(::forgetNeighbors)
        tasks.clear()
        scope.remove()
    }

    private fun isMain() = Looper.myLooper() == Looper.getMainLooper()

    private fun onMain(action: () -> Unit) {
        if (isMain()) safely(action) else main.post { safely(action) }
    }

    private inline fun <T> safely(block: () -> T): T? = try {
        block()
    } catch (failure: Throwable) {
        ModuleFileLogger.w(TAG, "Unable to inspect reader state", failure)
        null
    }
}
