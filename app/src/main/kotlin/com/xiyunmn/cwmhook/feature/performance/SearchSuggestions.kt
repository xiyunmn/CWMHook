package com.xiyunmn.cwmhook.feature.performance

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpanWatcher
import android.text.Spannable
import android.text.Spanned
import android.text.SpannedString
import android.text.TextUtils
import android.view.inputmethod.BaseInputConnection
import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.host.performance.SearchSuggestionsHost
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

internal object SearchSuggestions {
    private const val DELAY_MS = 250L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    // BaseTaskNew$8$3 在主线程分发回包，和输入事件、页面生命周期及 clear 共用同一条队列。
    private val requests = WeakHashMap<Activity, Request>()
    private val paused = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    private enum class Stage { TYPING, BOOK_LISTS, KEYWORDS, DONE }

    fun install(hooks: PerformanceHooks) {
        hooks.target("原生搜索联想") {
            val host = SearchSuggestionsHost(hooks.host)
            // 两段回包和取消入口都安装成功后再接管派发，避免只延迟请求却仍接收旧结果。
            check(host.guardReply(hooks, host.bookLists, "search.bookLists", Stage.BOOK_LISTS, Stage.KEYWORDS))
            check(host.guardReply(hooks, host.keywords, "search.keywords", Stage.KEYWORDS, Stage.DONE))
            check(hooks.after(host.pause, "search.pause") { chain ->
                val page = chain.thisObject as? Activity ?: return@after
                cancel(page)
                if (hooks.enabled(PerformanceRule.SEARCH)) paused.add(page)
            })
            check(hooks.after(host.resume, "search.resume") { chain ->
                (chain.thisObject as? Activity)?.let(paused::remove)
            })
            check(hooks.after(host.selection, "search.selection") { chain ->
                host.selectedPage(chain.thisObject)?.let(::cancel)
            })
            // 键盘搜索保留输入，只有宿主确实处理了本次编辑器动作才取消。
            check(hooks.intercept(host.editor, "search.editor") { chain ->
                val handled = chain.proceed()
                if (handled == true) host.submittedPage(chain.thisObject)?.let(::cancel)
                handled
            })
            check(hooks.intercept(host.change, "search.change") { chain ->
                // 搜索按钮和两处清空入口均同步 setText("")。空文本仍交给宿主隐藏列表。
                if (requests.isEmpty()) return@intercept chain.proceed()
                val page = host.changedPage(chain.thisObject) ?: return@intercept chain.proceed()
                val previous = requests[page] ?: return@intercept chain.proceed()
                if (hooks.enabled(PerformanceRule.SEARCH) && previous.repeated(chain.getArg(0) as? Editable)) {
                    // 同一编辑缓冲区的重复通知不能清掉 102 已写入、100 尚待追加的结果。
                    return@intercept null
                }
                cancel(page)
                chain.proceed()
            })
            check(hooks.intercept(host.request, "search.request") { chain ->
                val page = chain.thisObject as? Activity ?: return@intercept chain.proceed()
                val input = chain.getArg(0)
                if (!hooks.enabled(PerformanceRule.SEARCH) || input === requests[page]?.key) {
                    return@intercept chain.proceed()
                }
                val text = host.text(page) ?: return@intercept chain.proceed()
                if (page in paused || page.isFinishing || page.isDestroyed || text.isEmpty()) return@intercept null
                if (!TextUtils.equals(input as? CharSequence, text)) return@intercept null
                cancel(page)
                val request = Request(hooks, host, page, text)
                requests[page] = request
                if (request.observe(text)) null else chain.proceed()
            })
        }
    }

    private fun SearchSuggestionsHost.guardReply(
        hooks: PerformanceHooks,
        reply: SearchSuggestionsHost.Reply,
        id: String,
        expected: Stage,
        next: Stage,
    ): Boolean = hooks.intercept(reply.success, id) { chain ->
        val page = reply.page(chain.thisObject) ?: return@intercept chain.proceed()
        val key = reply.snapshot(chain.thisObject)
        val request = requests[page]
        if (key !is SpannedString) {
            // 开启前已经发出的宿主请求仍持有可变 Editable，不能混入新一轮结果。
            if (!hooks.enabled(PerformanceRule.SEARCH)) return@intercept chain.proceed()
            val stale = request != null || page in paused || page.isFinishing || page.isDestroyed ||
                key.isNullOrEmpty() || key !== text(page)
            return@intercept if (stale) null else chain.proceed()
        }
        if (request == null || request.key !== key || request.stage != expected || !request.current(page)) {
            return@intercept null
        }
        request.stage = next
        chain.proceed()
    }

    private fun cancel(page: Activity) {
        requests.remove(page)?.release()
    }

    fun clear() {
        val active = requests.values.toList()
        requests.clear()
        paused.clear()
        active.forEach { it.release() }
    }

    private class Request(
        private val hooks: PerformanceHooks,
        private val host: SearchSuggestionsHost,
        page: Activity,
        text: Editable,
    ) : Runnable, SpanWatcher {
        // 从纯文本构造，避免复制输入法和 View 的 span。每次构造的对象身份就是本轮代次。
        val key = SpannedString(text.toString())
        var stage = Stage.TYPING
        private val owner = WeakReference(page)
        private val source = WeakReference(text)
        private var posted = false

        fun repeated(text: Editable?): Boolean {
            if (text == null || source.get() !== text || !TextUtils.equals(key, text)) return false
            if (stage != Stage.TYPING) return !composing(text)
            if (text.getSpanStart(this) < 0) return false
            compositionChanged(text)
            return stage == Stage.TYPING
        }

        fun current(page: Activity): Boolean {
            if (!hooks.enabled(PerformanceRule.SEARCH) || page.isFinishing || page.isDestroyed) return false
            val text = source.get() ?: return false
            return host.text(page) === text && TextUtils.equals(key, text)
        }

        fun observe(text: Editable): Boolean {
            text.setSpan(this, 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            compositionChanged(text)
            return stage == Stage.TYPING
        }

        // finishComposingText 可以只移除组合标记，不产生新的 afterTextChanged。
        private fun composing(text: Spannable) = BaseInputConnection.getComposingSpanStart(text) >= 0

        private fun compositionChanged(text: Spannable) {
            if (stage != Stage.TYPING) return
            if (composing(text)) {
                cancelDelay()
                return
            }
            if (posted) return
            if (!ModuleLifetime.beginTask()) return discard()
            posted = runCatching { main.postDelayed(this, DELAY_MS) }.getOrDefault(false)
            if (!posted) {
                ModuleLifetime.finishTask()
                discard()
            }
        }

        override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) = compositionChanged(text)

        override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) = compositionChanged(text)

        override fun onSpanChanged(
            text: Spannable, what: Any, oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int,
        ) = compositionChanged(text)

        private fun cancelDelay() {
            if (!posted) return
            posted = false
            main.removeCallbacks(this)
            ModuleLifetime.finishTask()
        }

        fun release() {
            if (stage != Stage.TYPING) return
            stage = Stage.DONE
            cancelDelay()
            source.get()?.removeSpan(this)
        }

        private fun discard() {
            val page = owner.get()
            if (page != null && requests[page] === this) requests.remove(page)
            release()
        }

        override fun run() {
            if (!posted) return
            posted = false
            try {
                val page = owner.get()
                if (page == null || requests[page] !== this) return release()
                val text = source.get()
                if (text == null || !current(page)) return cancel(page)
                if (composing(text)) return
                stage = Stage.BOOK_LISTS
                text.removeSpan(this)
                host.request.invoke(page, key)
            } catch (failure: Throwable) {
                discard()
                ModuleFileLogger.w("CWMHook.SearchSuggestions", "Cannot start suggestions", failure)
            } finally {
                ModuleLifetime.finishTask()
            }
        }
    }
}
