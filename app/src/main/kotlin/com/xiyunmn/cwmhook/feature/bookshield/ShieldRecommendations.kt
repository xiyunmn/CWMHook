package com.xiyunmn.cwmhook.feature.bookshield

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.feature.bookshield.ShieldTagLookup.Priority
import com.xiyunmn.cwmhook.host.bookshield.ShieldHost

/** 每个展示模型独占候选。未消费的同来源书籍跨换批保留，复用控件不继承上一行的候选。 */
internal object ShieldRecommendations {
    private val main = Handler(Looper.getMainLooper())
    private val jobs = mutableMapOf<Any, Fill>()

    class Prepared(val books: List<Any?>, val batch: ShieldBatch, val time: Long = SystemClock.elapsedRealtime())

    class Pool(val area: ShieldArea, val title: String, val target: Int, var books: MutableList<Any?>) {
        val excluded = linkedSetOf<String>()
        val candidates = ArrayList<Any>()
        var staged: List<Any?>? = null
        var displayed = false
        var prepared: Prepared? = null
        var attempts = 0
        var lastSwap = 0L
        var frequent = false
        var preparedAt = 0L
        val source get() = staged ?: books
        fun fresh() = SystemClock.elapsedRealtime() - preparedAt <= 120_000

        fun preview(): Prepared? = prepared?.takeIf {
            it.batch.rules === BookShieldFeature.rules && SystemClock.elapsedRealtime() - it.time < 120_000
        }

        fun exclude(items: List<*>, host: ShieldHost) {
            items.mapNotNullTo(excluded, host::id)
        }

        fun next(raw: List<*>, host: ShieldHost): Pool {
            val next = Pool(area, title, raw.size, arrayListOf())
            next.exclude(source, host)
            for (book in raw) {
                val id = host.id(book)
                if (id == null || next.excluded.add(id)) next.books.add(book)
            }
            val now = SystemClock.elapsedRealtime()
            if (fresh()) for (book in candidates) {
                val id = host.id(book) ?: continue
                if (next.excluded.add(id)) next.candidates += book
            }
            next.preparedAt = preparedAt
            next.lastSwap = now
            next.displayed = true
            next.frequent = lastSwap != 0L && now - lastSwap < 12_000
            return next
        }
    }

    class ReaderBooks(items: List<*>, raw: List<*>, host: ShieldHost) : ArrayList<Any?>(items) {
        var pool = Pool(ShieldArea.DETAIL, "书荒推荐", raw.size, this).also { it.exclude(raw, host) }
    }

    fun cancel(key: Any) {
        jobs.remove(key)?.stop()
    }

    // 离屏时按数据模型持有工作。真实行绑定后，同一任务直接提升优先级。
    fun ahead(parent: View, pool: Pool, hooks: ShieldHooks) {
        if (pool.preview() != null || jobs.values.any { it.pool === pool } || pool.staged != null) return
        val job = Fill(parent, pool, hooks, null, null)
        jobs[pool] = job
        parent.addOnAttachStateChangeListener(job)
        main.post(job)
    }

    fun prioritize(pool: Pool) {
        jobs[pool]?.prioritize(Priority.NEXT)
    }

    fun consume(pool: Pool): ShieldBatch? {
        val prepared = pool.preview() ?: return null
        cancel(pool)
        pool.prepared = null
        pool.books.clear()
        pool.books.addAll(prepared.books)
        return prepared.batch
    }

    fun changing(owner: View) {
        // 首次绑定仍在等标签时，原生换批若失败也需要有一批可用内容。
        val job = jobs[owner] ?: return
        if (!job.initialBinding) cancel(owner)
    }

    fun clear() {
        ShieldDelivery.clearAhead()
        jobs.keys.toList().forEach(::cancel)
        ShieldChangeQueue.clear()
    }

    fun prepare(
        owner: View, pool: Pool, hooks: ShieldHooks, release: (() -> Unit)? = null,
        publish: (List<Any?>) -> Boolean,
    ) {
        cancel(owner)
        val prior = jobs.remove(pool)
        if (prior != null) {
            jobs[owner] = prior
            prior.promote(owner, release, publish)
            return
        }
        val job = Fill(owner, pool, hooks, release, publish)
        jobs[owner] = job
        owner.addOnAttachStateChangeListener(job)
        main.post(job)
    }

    private class Fill(
        var owner: View, val pool: Pool, val hooks: ShieldHooks,
        var release: (() -> Unit)?, var publish: ((List<Any?>) -> Boolean)?,
    ) : Runnable, View.OnAttachStateChangeListener {
        private val rules = BookShieldFeature.rules
        private val budget = rules.config.prefetch
        private val primary = pool.source.toList()
        private val batch = ShieldBatch(hooks.host, rules, pool.area)
        private val spare = ShieldBatch(hooks.host, rules, pool.area, record = false)
        private val pictures = mutableMapOf<String, ImageView>()
        private val candidateKey = Any()
        private val ahead get() = publish == null
        private var aheadPriority = Priority.NEAR
        private val key get() = if (ahead) pool else owner
        private val foreground: Priority get() {
            val rect = Rect()
            return when {
                ahead -> aheadPriority
                !initialBinding -> Priority.INTERACTIVE
                owner.getGlobalVisibleRect(rect) && rect.height() * 5 >= owner.height * 4 -> Priority.FOREGROUND
                else -> Priority.VISIBLE
            }
        }
        private val windowExtra = maxOf(1, budget.reserve - 1)
        private val prepareGrid = pool.target == 6 && pool.area != ShieldArea.DETAIL && rules.needsTags &&
            (budget.reserve > 1 || pool.frequent)
        private val reserveCount = if (prepareGrid || pool.frequent && budget.reserve > 1) pool.target
            else ((pool.target * budget.reserve + 5) / 6).coerceAtLeast(1)
        private var checkingAhead = 0
        private val chosen = ArrayList<Any?>()
        private var pending = false
        private var began = false
        private var checking = false
        private var exhausted = false
        private var empty = 0
        private var ready = false
        private var published = false
        val initialBinding get() = !published && (ahead || release != null)
        private val deadline = Runnable { safely { finish() } }
        private val cleanup = Runnable { if (jobs[key] === this) cancel(key) }
        private val warmup = Runnable { safely { warm() } }

        private fun current() = jobs[key] === this && !XposedCompat.isRetiring() &&
            rules === BookShieldFeature.rules && rules.applies(pool.area)

        fun promote(view: View, restore: (() -> Unit)?, deliver: (List<Any?>) -> Boolean) {
            owner.removeOnAttachStateChangeListener(this)
            owner = view
            release = restore
            publish = deliver
            view.addOnAttachStateChangeListener(this)
            prioritize(Priority.VISIBLE)
            if (began) {
                main.removeCallbacks(deadline)
                main.postDelayed(deadline, 3200)
            }
        }

        fun prioritize(priority: Priority) {
            aheadPriority = priority
            ShieldTagLookup.promote(this, priority)
            ShieldTagLookup.promote(candidateKey, priority)
            ShieldChangeQueue.promote(pool, priority)
        }

        private fun visible() = current() && owner.isShown && owner.windowVisibility == View.VISIBLE &&
            owner.getGlobalVisibleRect(Rect())

        private inline fun safely(action: () -> Unit) {
            if (!current()) return
            try {
                action()
            } catch (error: Exception) {
                BookShieldFeature.failed(pool.area.title, error)
                if (jobs[key] === this) cancel(key)
            }
        }

        override fun run() = safely {
            if (began) return@safely
            if (!owner.isAttachedToWindow) {
                main.postDelayed(cleanup, 1500)
                return@safely
            }
            main.removeCallbacks(cleanup)
            began = true
            main.postDelayed(deadline, 3200)
            val unchecked = if (rules.needsTags) primary.filterNot { spare.hides(it) } else primary
            ShieldTagLookup.resolve(owner, hooks, rules, unchecked, ::current, {
                safely {
                    val verified = batch.filter(primary)
                    if (!initialBinding && verified.any { ShieldTagLookup.missing(it, hooks, rules) != null }) {
                        cancel(owner)
                    } else {
                        chosen.addAll(verified)
                        ready = true
                        advance()
                    }
                }
            }, priority = foreground, key = this, progress = ::overlap,
                storeRows = initialBinding && pool.area == ShieldArea.STORE)
            if (!ready) overlap()
        }

        // 发现第一个确定缺口就取同源候选，余下原书仍优先占用标签查询窗口。
        private fun overlap() {
            if (ready || !visible()) return
            var remaining = 0
            for (book in primary) {
                if (spare.hides(book)) continue
                remaining++
                if (book != null && pictures.size < budget.reserve - 1 && ShieldTagLookup.missing(book, hooks, rules) == null) {
                    preload(book)
                }
            }
            val missing = pool.target - remaining
            if (missing <= 0) return
            if (checkingAhead < missing && pool.candidates.isNotEmpty()) {
                checkingAhead = missing
                val books = pool.candidates.take(missing + windowExtra).filterNot { spare.hides(it) }
                ShieldTagLookup.resolve(owner, hooks, rules, books, ::current, {}, foreground, candidateKey)
            }
            if (!pending && !exhausted && missing > pool.candidates.size) request(false)
        }

        private fun request(background: Boolean) {
            if (pool.title.isBlank() || pool.excluded.isEmpty() || pool.attempts >= minOf(6, budget.extraPages) ||
                ahead && pool.attempts >= 2) {
                exhausted = true
                if (ready && !published) finish()
                return
            }
            pending = true
            val priority = if (background) Priority.AHEAD else foreground
            ShieldChangeQueue.submit(owner, hooks, pool, priority, ::visible) { result ->
                safely {
                    pending = false
                    pool.attempts++
                    if (background) {
                        replenish(result.orEmpty())
                        return@safely
                    }
                    val before = pool.candidates.size
                    for (book in result.orEmpty()) {
                        val id = hooks.host.id(book) ?: continue
                        if (book != null && pool.excluded.add(id)) pool.candidates += book
                        if (pool.candidates.size >= pool.target) break
                    }
                    exhausted = pool.candidates.size == before
                    if (!exhausted) pool.preparedAt = SystemClock.elapsedRealtime()
                    if (!ready) overlap() else if (!checking) advance()
                }
            }
        }

        private fun advance() {
            if (published || !ready || checking) return
            // 储备足够时直接交付，不被同一窗口中尚未查询的候选拖住。
            if (pool.candidates.isNotEmpty() && chosen.size < pool.target) {
                val before = chosen.size
                takeReady(pool.candidates.toList())
                if (chosen.size > before) empty = 0 else if (pool.candidates.isEmpty()) empty++
            }
            val need = pool.target - chosen.size
            if (need <= 0) return finish()
            if (pool.candidates.isEmpty()) {
                if (pending) return
                if (exhausted || empty >= 2 || !visible()) return finish()
                return request(false)
            }
            // 缺一本时也允许两到三本并行核实。先到的合规条目可直接交付。
            val window = pool.candidates.take(need + windowExtra)
            checking = true
            val before = chosen.size
            ShieldTagLookup.resolve(owner, hooks, rules, window, ::current, {
                safely {
                    checking = false
                    takeReady(window)
                    if (chosen.size < pool.target) pool.candidates.removeAll(window.toSet())
                    if (chosen.size > before) empty = 0 else if (pool.candidates.isEmpty()) empty++
                    advance()
                }
            }, foreground, candidateKey, progress = {
                safely {
                    takeReady(window)
                    if (chosen.size >= pool.target) finish()
                }
            })
        }

        private fun takeReady(books: List<Any>) {
            for (book in books) {
                if (chosen.size >= pool.target) break
                if (spare.hides(book)) {
                    pool.candidates.remove(book)
                    continue
                }
                if (ShieldTagLookup.missing(book, hooks, rules) != null || !pool.candidates.remove(book)) continue
                chosen += book
                preload(book)
            }
        }

        private fun finish() {
            if (published || !current()) return
            published = true
            main.removeCallbacks(deadline)
            ShieldTagLookup.cancel(this)
            ShieldTagLookup.cancel(candidateKey)
            ShieldChangeQueue.cancel(pool)
            if (ahead) {
                if (!ready || chosen.size < pool.target || chosen.any { ShieldTagLookup.missing(it, hooks, rules) != null }) {
                    return cancel(pool)
                }
                pool.prepared = Prepared(chosen.toList(), batch)
                chosen.filterNotNull().forEach(::preload)
                main.postDelayed(cleanup, 2500)
                return
            }
            if (!ready) {
                // 慢网先交付已核实的部分。旧批仍可用时，换批超时保留旧批。
                if (release == null) return cancel(owner)
                val known = primary.filter { ShieldTagLookup.missing(it, hooks, rules) == null }
                chosen.addAll(batch.filter(known.ifEmpty { primary }))
            }
            if (publish?.invoke(chosen) != true) return cancel(owner)
            batch.commit()
            release?.invoke()
            release = null
            if (!current()) return
            // 一次前台交付最多触发一笔额外储备。优先消费补位时已经取回的同源候选。
            main.postDelayed(cleanup, 3500)
            if (prepareGrid || pool.candidates.isNotEmpty() || (!exhausted && pool.attempts == 0 && chosen.size >= pool.target &&
                    (batch.hasHits || primary.size < pool.target || pool.frequent && budget.reserve > 1))) {
                main.postDelayed(warmup, 280)
            } else if (pictures.isEmpty()) cancel(owner)
        }

        private fun warm() {
            if (!visible() || !owner.hasWindowFocus()) return
            val books = pool.candidates.take(reserveCount)
            ShieldTagLookup.resolve(owner, hooks, rules, books, ::visible, {
                safely {
                    for (book in books) {
                        if (spare.hides(book) || ShieldTagLookup.missing(book, hooks, rules) != null) {
                            pool.candidates.remove(book)
                        } else preload(book)
                    }
                    if (!exhausted && !ShieldTagLookup.paused() && pool.candidates.size < reserveCount &&
                        (prepareGrid || pool.attempts == 0)) {
                        request(true)
                    }
                }
            }, Priority.AHEAD, this)
        }

        // 只保留通过检查的补充候选。按回包前几本截断会在再次命中时浪费同一批可用的书。
        private fun replenish(result: List<*>) {
            val room = reserveCount - pool.candidates.size
            if (room <= 0 || !visible()) return
            val additions = ArrayList<Any>()
            for (book in result) {
                val id = hooks.host.id(book) ?: continue
                if (book != null && pool.excluded.add(id) && !spare.hides(book)) additions += book
                if (additions.size >= minOf(pool.target, room + windowExtra)) break
            }
            fun collect() {
                if (!visible()) return
                for (book in additions) {
                    if (pool.candidates.size >= reserveCount) break
                    if (book in pool.candidates || ShieldTagLookup.missing(book, hooks, rules) != null || spare.hides(book)) continue
                    pool.candidates += book
                    pool.preparedAt = SystemClock.elapsedRealtime()
                    preload(book)
                }
                if (pool.candidates.size >= reserveCount) ShieldTagLookup.cancel(this)
            }
            collect()
            if (pool.candidates.size < reserveCount) {
                ShieldTagLookup.resolve(owner, hooks, rules, additions, ::visible, ::collect, Priority.AHEAD, this, ::collect)
            }
        }

        private fun preload(book: Any) {
            if (pictures.size >= (if (ahead || prepareGrid || pool.frequent) pool.target else budget.reserve) || !visible()) return
            val url = hooks.host.cover(book)?.takeIf { it.isNotBlank() } ?: return
            if (url in pictures) return
            val metrics = owner.resources.displayMetrics
            val width = when {
                pool.area == ShieldArea.DETAIL -> (metrics.widthPixels - (80 * metrics.density).toInt()) / 4
                pool.target <= 3 -> (75 * metrics.density).toInt()
                else -> (90 * metrics.density).toInt()
            }
            val image = ImageView(owner.context)
            image.layout(0, 0, width, width * 4 / 3)
            pictures[url] = image
            hooks.covers.bind(image, url)
        }

        fun stop() {
            main.removeCallbacks(this)
            main.removeCallbacks(deadline)
            main.removeCallbacks(cleanup)
            main.removeCallbacks(warmup)
            ShieldTagLookup.cancel(this)
            ShieldTagLookup.cancel(candidateKey)
            ShieldChangeQueue.cancel(pool)
            if (ahead && pool.preview() == null) {
                for (book in chosen) {
                    if (book != null && book !in primary && book !in pool.candidates) pool.candidates.add(book)
                }
            }
            for (image in pictures.values) hooks.covers.clear(image)
            owner.removeOnAttachStateChangeListener(this)
            release?.invoke()
            release = null
        }

        override fun onViewDetachedFromWindow(v: View) = cancel(key)
        override fun onViewAttachedToWindow(v: View) {
            if (began) return
            main.removeCallbacks(this)
            main.post(this)
        }
    }
}
