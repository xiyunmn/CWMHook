package com.xiyunmn.cwmhook.feature.performance

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.performance.ParagraphCountsHost
import com.xiyunmn.cwmhook.host.performance.ParagraphCountsHost.Page
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

internal object ParagraphCounts {
    private const val FRESH_MS = 5_000L
    private const val EMPTY_MS = 2_000L
    private const val MAX_CHAPTERS = 4

    private class Load(var page: Page, var expiresAt: Long, task: Any? = null) {
        val pending = WeakReference(task)
        var response: Any? = null
        @Volatile var valid = true
        @Volatile var computed = false
    }

    // 同一阅读器的请求和交付都在主线程。后台只通过具体匹配任务获取所属排版。
    private val main = Handler(Looper.getMainLooper())
    private val recent = mutableListOf<Load>()
    private val requests = WeakHashMap<Any, Load>()
    private val jobs = Collections.synchronizedMap(WeakHashMap<Any, Load>())
    private var delivering: Load? = null

    fun install(hooks: PerformanceHooks) {
        val host = ParagraphCountsHost(hooks.host)
        installInvalidation(hooks, host)
        check(XposedCompat.hookAfter(hooks.module, host.create, "CWMHook.Performance.paragraph.worker") { chain ->
            val load = delivering ?: return@hookAfter
            if (chain.getArg(0) === load.page.reader.get() && chain.getArg(2) == load.page.id &&
                chain.getArg(3) == load.page.type
            ) {
                jobs[chain.thisObject ?: return@hookAfter] = load
            }
        })
        check(hooks.intercept(host.compute, "paragraph.compute") { chain ->
            val load = jobs[chain.thisObject] ?: return@intercept chain.proceed()
            // 371 的匹配任务返回 null。相同页面已有这份结果时只跑原始 UI 交付。
            if (load.computed || !load.valid || !host.current(load.page)) return@intercept null
            chain.proceed().also { load.computed = true }
        })
        check(hooks.intercept(host.render, "paragraph.render") { chain ->
            val load = jobs.remove(chain.thisObject) ?: return@intercept chain.proceed()
            if (load.valid && load.computed && host.current(load.page)) chain.proceed() else null
        })
        check(hooks.intercept(host.deliver, "paragraph.deliver") { chain ->
            val load = requests.remove(chain.thisObject) ?: return@intercept chain.proceed()
            load.pending.clear()
            val result = chain.getArg(0)
            if (!host.succeeded(result)) {
                discard(load)
                return@intercept chain.proceed()
            }
            if (!load.valid || !host.sameSession(load.page)) {
                discard(load)
                return@intercept null
            }
            // 宿主负责解析、写 ACache 和派发匹配。成功的空数组仍走原始匹配，缺失数组不复用。
            val value = withDelivery(load) { chain.proceed() }
            val size = result?.let { runCatching { host.countSize(it) }.getOrNull() }
            if (size != null && load.valid) {
                load.response = result
                load.expiresAt = SystemClock.elapsedRealtime() + if (size == 0) EMPTY_MS else FRESH_MS
            }
            value
        })
        check(hooks.intercept(host.request, "paragraph.request") { chain ->
            val task = chain.thisObject
            if (task == null || !hooks.enabled(PerformanceRule.PARAGRAPH_COUNTS) ||
                Looper.myLooper() != Looper.getMainLooper() || (chain.getArg(0) as? Array<*>)?.isEmpty() != true
            ) return@intercept chain.proceed()
            val page = runCatching { host.page(task) }.getOrNull() ?: return@intercept chain.proceed()
            val reader = page.reader.get() ?: return@intercept chain.proceed()
            if (host.reuse(reader, page, task)) return@intercept null
            val load = Load(page, SystemClock.elapsedRealtime() + FRESH_MS, task)
            remember(load)
            requests[task] = load
            try {
                chain.proceed()
            } catch (failure: Throwable) {
                requests.remove(task)
                discard(load)
                throw failure
            }
        })
    }

    private fun ParagraphCountsHost.reuse(reader: Activity, page: Page, task: Any): Boolean {
        val old = recent.firstOrNull { it.page.reader.get() === reader && it.page.id == page.id } ?: return false
        if (SystemClock.elapsedRealtime() >= old.expiresAt || !sameSession(old.page) || !online(task, reader)) {
            discard(old)
            return false
        }
        val pending = old.pending.get()
        if (pending != null && !cancelled(pending) && old.page.type == page.type) {
            // 同一章重新排版时，原成功回调按章号取最新 pageMap。只更新待交付的布局身份。
            old.page = page
            log("合并在途请求")
            return true
        }
        val response = old.response
        discard(old)
        if (response == null || !old.computed) return false
        // 使用本次翻页方向，沿用首次响应的过期时间。排版已变化时由宿主重新匹配。
        val next = Load(page, old.expiresAt)
        next.computed = old.page.pages.get() === page.pages.get()
        next.response = response
        remember(next)
        val reused = runCatching {
            withDelivery(next) { reload.invoke(reader, response, page.id, page.type) }
        }.isSuccess
        if (reused) {
            log("复用近期计数")
        } else {
            discard(next)
            log("交回宿主重新查询")
        }
        return reused
    }

    private inline fun <T> withDelivery(load: Load, action: () -> T): T {
        val previous = delivering
        delivering = load
        return try {
            action()
        } finally {
            delivering = previous
        }
    }

    private fun installInvalidation(hooks: PerformanceHooks, host: ParagraphCountsHost) {
        fun forget(task: Any?) {
            if (task == null || !host.request.declaringClass.isInstance(task)) return
            onMain { requests.remove(task)?.let(::discard) }
        }
        check(hooks.after(host.cancel, "paragraph.cancel") { forget(it.thisObject) })
        check(hooks.after(host.offline.method, "paragraph.offline") { chain ->
            forget(host.offline.receiver(chain.thisObject))
        })
        check(hooks.intercept(host.reload, "paragraph.reload") { chain ->
            // 离线读取和取消订阅提示后的恢复直接使用宿主缓存。
            val load = delivering
            if (load == null) {
                invalidate(chain.thisObject, chain.getArg(1))
            } else if (!host.current(load.page)) {
                // 同会话切章后仍允许原成功回调写离线缓存，只拦截已经失效的排版。
                discard(load)
                return@intercept null
            }
            chain.proceed()
        })
        check(hooks.intercept(host.posted.method, "paragraph.added") { chain ->
            invalidate(host.posted.receiver(chain.thisObject))
            chain.proceed()
        })
        check(hooks.intercept(host.checkAuth, "paragraph.refreshChapter") { chain ->
            if (chain.getArg(1) == true) invalidate(chain.thisObject, chain.getArg(0))
            chain.proceed()
        })
        check(hooks.after(host.destroy, "paragraph.destroy") { invalidate(it.thisObject) })
        check(hooks.intercept(host.refresh, "paragraph.refresh") { chain ->
            val id = host.refreshChapter(chain.thisObject)
            invalidateWhere { it.id == id }
            chain.proceed()
        })
        for (change in host.changes) {
            check(hooks.intercept(change, "paragraph.change") { chain ->
                if (host.succeeded(chain.getArg(0))) invalidateWhere { true }
                chain.proceed()
            })
        }
        for (change in host.accounts) {
            check(hooks.after(change, "paragraph.account") {
                invalidateWhere { !host.sameSession(it) }
            })
        }
    }

    private fun remember(load: Load) {
        if (recent.size >= MAX_CHAPTERS) discard(recent.first())
        recent.add(load)
    }

    private fun discard(load: Load) {
        load.valid = false
        load.response = null
        recent.remove(load)
    }

    private fun invalidate(reader: Any?, id: Any? = null) = invalidateWhere {
        it.reader.get() === reader && (id == null || it.id == id)
    }

    private fun invalidateWhere(matches: (Page) -> Boolean) = onMain {
        recent.removeAll { load ->
            if (matches(load.page)) {
                load.valid = false
                load.response = null
            }
            !load.valid
        }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            main.post { if (!XposedCompat.isRetiring()) action() }
        }
    }

    fun clear() {
        main.removeCallbacksAndMessages(null)
        recent.forEach {
            it.valid = false
            it.response = null
        }
        recent.clear()
        if (XposedCompat.isRetiring()) {
            requests.clear()
            jobs.clear()
        }
    }

    private fun log(event: String) {
        if (!ModuleFileLogger.recording) return
        ModuleFileLogger.throttled("paragraph.$event", 30_000L, Log.INFO, "CWMHook.Performance", "间帖计数 · $event")
    }
}
