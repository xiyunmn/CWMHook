package com.xiyunmn.cwmhook.feature.bookshield

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.View
import com.xiyunmn.cwmhook.config.bookshield.RuleKind
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.host.HostBookTasks
import com.xiyunmn.cwmhook.host.bookshield.ShieldHost

/** 同一书号共享请求。手动换批优先，后台预取给可见内容保留并发槽。 */
internal object ShieldTagLookup {
    private const val TIMEOUT_MS = 8_000L
    private const val CACHE_MS = 15 * 60_000L
    private const val FAILURE_BACKOFF_MS = 30_000L
    // 空闲后首屏可连查六本及两本替补。书城跨行预取额外容纳两个三本位，持续速率仍按档位限制。
    private const val BURST = 8
    private const val STORE_BURST = BURST + 6
    private val main = Handler(Looper.getMainLooper())
    private class Entry(val tags: Set<Pair<RuleKind, String>>?, val expires: Long)
    private val cache = LruCache<String, Entry>(512)
    private val active = mutableMapOf<String, Fetch>()
    private val waiting = linkedMapOf<Any, Group>()
    private val drain = Runnable { dispatch() }
    private var nextStart = 0L
    private var nextAhead = 0L
    private var failures = 0
    private var suspendedUntil = 0L

    enum class Priority { INTERACTIVE, FOREGROUND, VISIBLE, NEXT, NEAR, AHEAD }

    private class Group(
        val owner: View,
        val api: ShieldHost.BookTags,
        val pending: MutableSet<String>,
        var priority: Priority,
        val burst: Int,
        val valid: () -> Boolean,
        val progress: (() -> Unit)?,
        val done: () -> Unit,
    )

    private fun entry(id: String) = cache.get(id)?.takeIf { SystemClock.elapsedRealtime() < it.expires }
    fun cached(id: String) = entry(id)?.tags
    fun paused() = SystemClock.elapsedRealtime() < suspendedUntil

    fun missing(book: Any?, hooks: ShieldHooks, rules: ShieldRules): String? {
        if (!rules.needsTags || book == null || hooks.bookTags == null) return null
        val id = hooks.host.id(book) ?: return null
        if (cached(id) != null) return null
        return id.takeIf { rules.needsTagLookup(hooks.host.read(book, id, rules)) }
    }

    fun resolve(
        owner: View, hooks: ShieldHooks, rules: ShieldRules, books: List<*>,
        valid: () -> Boolean, done: () -> Unit,
        priority: Priority = Priority.VISIBLE, key: Any = owner, progress: (() -> Unit)? = null,
        storeRows: Boolean = false,
    ) {
        waiting.remove(key)
        if (!rules.needsTags || paused()) return done()
        val api = hooks.bookTags ?: return done()
        val ids = linkedSetOf<String>()
        for (book in books) {
            val id = missing(book, hooks, rules) ?: continue
            if (entry(id) == null) ids += id
        }
        if (ids.isEmpty()) return done()
        val burst = if (storeRows || priority == Priority.NEXT || priority == Priority.NEAR) STORE_BURST else BURST
        waiting[key] = Group(owner, api, ids, priority, burst, valid, progress, done)
        wake()
    }

    private fun wake(delay: Long = 0) {
        main.removeCallbacks(drain)
        main.postDelayed(drain, delay)
    }

    private fun dispatch() {
        if (XposedCompat.isRetiring()) return clear()
        val budget = BookShieldFeature.rules.config.prefetch
        // 先处理本轮已返回的标签。回调可能刚好释放一个窗口，或发起优先级更高的补位。
        for ((key, group) in waiting.toList()) {
            if (waiting[key] !== group) continue
            if (!group.valid()) {
                waiting.remove(key)
                continue
            }
            val changed = group.pending.removeAll { entry(it) != null }
            if (group.pending.isEmpty() || paused()) {
                waiting.remove(key)
                runCatching(group.done).onFailure { BookShieldFeature.failed("交付作品标签", it) }
                continue
            }
            if (changed && group.progress != null) {
                runCatching(group.progress).onFailure { BookShieldFeature.failed("核实作品标签", it) }
            }
        }
        for ((key, group) in waiting.toList().sortedBy { it.second.priority }) {
            if (waiting[key] !== group || !group.valid()) continue
            val ahead = group.priority == Priority.AHEAD
            val limit = when (group.priority) {
                Priority.AHEAD -> budget.reserve
                Priority.NEXT -> budget.reserve + 2
                Priority.NEAR -> budget.reserve + 1
                else -> budget.parallel
            }
            // 空闲时可同时查一整组原书，滚动时按全局速率补充额度。后台只花实际使用的额度。
            while (active.size < limit && waiting[key] === group && !paused()) {
                val id = group.pending.firstOrNull { it !in active } ?: break
                val now = SystemClock.elapsedRealtime()
                val allowed = if (ahead) maxOf(nextStart, nextAhead) else nextStart
                if (now < allowed) {
                    wake(allowed - now)
                    return
                }
                nextStart = maxOf(nextStart, now - (group.burst - 1) * budget.tagIntervalMs) + budget.tagIntervalMs
                if (ahead) nextAhead = now + budget.tagIntervalMs
                val fetch = Fetch(id)
                active[id] = fetch
                fetch.start(group.api, group.owner)
                if (id !in active) return
            }
        }
    }

    private class Fetch(val id: String) {
        private var task: HostBookTasks.Request? = null
        private val timeout = Runnable { finish(null) }

        fun start(api: ShieldHost.BookTags, owner: View) {
            try {
                val request = api.request(owner.context, ::finish)
                task = request
                main.postDelayed(timeout, TIMEOUT_MS)
                request.start(arrayOf(id))
            } catch (error: Exception) {
                finish(null)
                BookShieldFeature.failed("补查作品标签", error)
            }
        }

        private fun finish(tags: Set<Pair<RuleKind, String>>?) {
            if (active[id] !== this) return
            active.remove(id)
            val now = SystemClock.elapsedRealtime()
            if (tags == null) {
                stop()
                failures++
                if (failures >= 3) suspendedUntil = now + FAILURE_BACKOFF_MS
            } else {
                main.removeCallbacks(timeout)
                failures = 0
            }
            cache.put(id, Entry(tags, now + if (tags == null) FAILURE_BACKOFF_MS else CACHE_MS))
            wake()
        }

        fun stop() {
            main.removeCallbacks(timeout)
            task?.stop()
            task = null
        }
    }

    fun promote(key: Any, priority: Priority) {
        waiting[key]?.let {
            if (it.priority <= priority) return
            it.priority = priority
            wake()
        }
    }

    fun cancel(key: Any) {
        waiting.remove(key)
    }

    fun cancelPending() {
        waiting.clear()
        main.removeCallbacks(drain)
    }

    fun clear() {
        cancelPending()
        active.values.forEach { it.stop() }
        active.clear()
        failures = 0
        suspendedUntil = 0
        cache.evictAll()
    }
}
