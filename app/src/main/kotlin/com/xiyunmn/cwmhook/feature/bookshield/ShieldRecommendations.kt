package com.xiyunmn.cwmhook.feature.bookshield

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.host.HostBookTasks
import com.xiyunmn.cwmhook.host.bookshield.ShieldHost

/** 只使用同一推荐位的联网换批接口。补充书籍追加到展示副本，原来的书及其点击下标不动。 */
internal object ShieldRecommendations {
    private const val MAX_BATCHES = 6
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val jobs = mutableMapOf<View, Fill>()

    class Pool(val area: ShieldArea, val title: String, val target: Int, val books: MutableList<Any?>) {
        val excluded = linkedSetOf<String>()
        var attempts = 0
        fun exclude(items: List<*>, host: ShieldHost) {
            items.mapNotNullTo(excluded, host::id)
        }
    }

    class ReaderBooks(items: List<*>, raw: List<*>, host: ShieldHost) : ArrayList<Any?>(items) {
        val pool = Pool(ShieldArea.DETAIL, "书荒推荐", raw.size, this).also { it.exclude(raw, host) }
    }

    fun cancel(owner: View) {
        jobs.remove(owner)?.stop()
    }

    fun clear() {
        jobs.keys.toList().forEach(::cancel)
    }

    fun schedule(owner: View, pool: Pool, hooks: ShieldHooks, bind: (List<Any>) -> Unit) {
        cancel(owner)
        if (pool.books.size >= pool.target || pool.excluded.isEmpty() || pool.title.isBlank() || pool.attempts >= MAX_BATCHES ||
            !BookShieldFeature.rules.applies(pool.area)) return
        val fill = Fill(owner, pool, hooks, bind)
        jobs[owner] = fill
        owner.addOnAttachStateChangeListener(fill)
        main.postDelayed(fill, 180)
    }

    private class Fill(
        val owner: View,
        val pool: Pool,
        val hooks: ShieldHooks,
        val bind: (List<Any>) -> Unit,
    ) : Runnable, View.OnAttachStateChangeListener {
        private val rules = BookShieldFeature.rules
        private var request: HostBookTasks.Request? = null
        private val additions = mutableListOf<Any>()
        private var empty = 0
        private val timeout = Runnable { finish() }

        private fun active() = jobs[owner] === this && !XposedCompat.isRetiring() &&
            BookShieldFeature.rules === rules && rules.applies(pool.area) &&
            owner.isShown && owner.hasWindowFocus() && owner.getGlobalVisibleRect(Rect())

        override fun run() {
            if (!active() || pool.excluded.isEmpty()) return cancel(owner)
            try {
                pool.attempts++
                val task = hooks.change.request(owner) { items ->
                    main.removeCallbacks(timeout)
                    request = null
                    if (!active() || items.isNullOrEmpty()) return@request finish()
                    runCatching { append(items) }.onFailure { failed(it) }
                }
                request = task
                main.postDelayed(timeout, 10_000)
                task.start(arrayOf(pool.excluded.joinToString(","), pool.title))
            } catch (error: Exception) {
                failed(error)
            }
        }

        private fun append(items: List<*>) {
            val batch = hooks.batch(pool.area) ?: return cancel(owner)
            val before = pool.excluded.size
            val start = additions.size
            for (book in items) {
                val id = hooks.host.id(book) ?: continue
                if (book == null || !pool.excluded.add(id)) continue
                if (!batch.hides(book, id)) additions += book
                if (pool.books.size + additions.size >= pool.target) break
            }
            batch.commit()
            empty = if (start == additions.size) empty + 1 else 0
            if (pool.books.size + additions.size < pool.target && pool.attempts < MAX_BATCHES &&
                empty < 2 && pool.excluded.size > before) {
                main.postDelayed(this, 180)
            } else finish()
        }

        private fun finish() {
            if (jobs[owner] !== this) return
            val publish = active() && additions.isNotEmpty()
            cancel(owner)
            if (publish) runCatching { bind(additions) }.onFailure { BookShieldFeature.failed(pool.area.title, it) }
        }

        private fun failed(error: Throwable) {
            finish()
            BookShieldFeature.failed(pool.area.title, error)
        }

        fun stop() {
            main.removeCallbacks(this)
            main.removeCallbacks(timeout)
            owner.removeOnAttachStateChangeListener(this)
            request?.stop()
            request = null
        }

        override fun onViewDetachedFromWindow(v: View) = cancel(v)
        override fun onViewAttachedToWindow(v: View) = Unit
    }
}
