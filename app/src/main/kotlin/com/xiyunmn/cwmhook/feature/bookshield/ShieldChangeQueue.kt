package com.xiyunmn.cwmhook.feature.bookshield

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import com.xiyunmn.cwmhook.host.HostBookTasks

/** 223 不支持中断在途网络。换绑只撤回交付，上一笔结束后才允许下一笔出队。 */
internal object ShieldChangeQueue {
    private val main = Handler(Looper.getMainLooper())
    private val queue = linkedMapOf<ShieldRecommendations.Pool, Ticket>()
    private val active = mutableSetOf<Ticket>()
    private var next = 0L
    private var retryAt = 0L
    private val drain = Runnable { dispatch() }

    private class Ticket(
        val view: View, val hooks: ShieldHooks, val pool: ShieldRecommendations.Pool,
        var priority: ShieldTagLookup.Priority, val valid: () -> Boolean, var receive: ((List<*>?) -> Unit)?,
    ) {
        var task: HostBookTasks.Request? = null
        val timeout = Runnable { finish(this, null) }
    }

    fun submit(
        view: View, hooks: ShieldHooks, pool: ShieldRecommendations.Pool,
        priority: ShieldTagLookup.Priority, valid: () -> Boolean, receive: (List<*>?) -> Unit,
    ) {
        val running = active.firstOrNull { it.pool === pool }
        if (running != null) {
            running.receive = receive
            return
        }
        queue[pool] = Ticket(view, hooks, pool, priority, valid, receive)
        schedule()
    }

    fun promote(pool: ShieldRecommendations.Pool, priority: ShieldTagLookup.Priority) {
        queue[pool]?.let {
            if (it.priority <= priority) return
            it.priority = priority
            schedule()
        }
    }

    fun cancel(pool: ShieldRecommendations.Pool) {
        queue.remove(pool)
        active.firstOrNull { it.pool === pool }?.receive = null
    }

    fun clear() {
        queue.clear()
        main.removeCallbacks(drain)
        for (item in active) {
            main.removeCallbacks(item.timeout)
            item.task?.stop()
        }
        active.clear()
    }

    private fun schedule() {
        if (active.size >= 2 || queue.isEmpty()) return
        main.removeCallbacks(drain)
        main.postDelayed(drain, (next - SystemClock.elapsedRealtime()).coerceAtLeast(0))
    }

    private fun dispatch() {
        // 不同推荐位可以并行。单个推荐位串行更新排除列表，后台最多一笔。
        val item = queue.values.minByOrNull { it.priority } ?: return
        if (item.priority >= ShieldTagLookup.Priority.NEXT && active.isNotEmpty()) return
        queue.remove(item.pool)
        val now = SystemClock.elapsedRealtime()
        if (!item.valid() || now < retryAt || ShieldTagLookup.paused()) {
            item.receive?.invoke(null)
            schedule()
            return
        }
        active += item
        val interval = BookShieldFeature.rules.config.prefetch.changeIntervalMs
        next = maxOf(next, now - interval) + interval
        try {
            val task = item.hooks.change.request(item.view) { finish(item, it) }
            item.task = task
            main.postDelayed(item.timeout, 6000)
            task.start(arrayOf(item.pool.excluded.joinToString(","), item.pool.title))
            schedule()
        } catch (error: Exception) {
            BookShieldFeature.failed("推荐换批", error)
            finish(item, null)
        }
    }

    private fun finish(item: Ticket, books: List<*>?) {
        if (!active.remove(item)) return
        main.removeCallbacks(item.timeout)
        if (books == null) {
            item.task?.stop()
            retryAt = SystemClock.elapsedRealtime() + 15_000
        }
        runCatching { item.receive?.invoke(books) }.onFailure { BookShieldFeature.failed("补充推荐", it) }
        schedule()
    }
}
