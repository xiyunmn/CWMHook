package com.xiyunmn.cwmhook.feature.bookshield

import android.graphics.Rect
import android.os.Looper
import android.widget.ListView
import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.host.HostBookTasks
import com.xiyunmn.cwmhook.host.bookshield.ShieldPage
import com.xiyunmn.cwmhook.host.bookshield.ShieldTargets as T
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** 每次用户翻页独立补齐。宿主继续持有页码、请求、回调和页脚，模块只在上一页结束后发起下一页。 */
internal object ShieldPaging {
    private const val MAX_EMPTY_PAGES = 3
    private class Round(val missing: Int, val extra: Int, val empty: Int, val ids: MutableSet<String>)
    private class Request(val page: ShieldPage, val index: Int, val round: Round?) {
        var loss = 0
        var ahead: Ahead? = null
    }
    private class Ahead(owner: Any, val rules: ShieldRules, val area: ShieldArea, var first: Int) {
        val pageOwner = WeakReference(owner)
    }
    private val latest = WeakHashMap<ListView, Request>()
    private val callbacks = WeakHashMap<Any, Request>()
    private var dispatching: ListView? = null
    private var nextRound: Round? = null

    fun filling(list: ListView) = dispatching === list

    fun previousIds(callback: Any?) = callbacks[callback]?.round?.ids

    fun clear() {
        // 保留弱引用的回调身份。切号后旧补页即使迟到，也无法再匹配当前列表。
        latest.clear()
    }

    fun watchOffline(hooks: ShieldHooks, offline: ShieldPage.Offline) {
        check(hooks.after(offline.method, "page.offline") { chain ->
            if (Looper.myLooper() !== Looper.getMainLooper()) return@after
            val list = dispatching ?: return@after
            val callback = offline.callback(chain.thisObject) ?: return@after
            val request = callbacks[callback] ?: return@after
            if (request.round == null || request !== latest[list]) return@after
            val owner = request.page.owner.get(callback) ?: return@after
            if (request.page.view(owner) !== list) return@after
            callbacks.remove(callback)
            failed(request, owner, list, hooks.footer)
        })
    }

    private fun failed(request: Request, owner: Any, list: ListView, footer: ShieldPage.Footer) {
        if (latest[list] !== request) return
        latest.remove(list)
        // 搜索翻页优化可能已先收到同一空结果。仅当前页号仍属于本次请求时回退。
        if (request.page.index(owner) == request.index) {
            request.page.rollback(owner, request.index)
            footer.finish(list)
        }
    }

    fun watch(hooks: ShieldHooks, page: ShieldPage) {
        hooks.ensureOffline()
        hooks.target("屏蔽后提前翻页") {
            val footer = hooks.footer
            check(hooks.after(footer.scroll, "page.ahead") { chain ->
                val list = chain.thisObject as? ListView ?: return@after
                val request = latest[list] ?: return@after
                val ahead = request.ahead ?: return@after
                val first = chain.getArg(1) as Int
                val moved = first - ahead.first
                ahead.first = first
                if (moved <= 0 || !list.isShown || !list.hasWindowFocus()) return@after
                val remaining = list.count - list.footerViewsCount - list.lastVisiblePosition - 1
                val lead = list.childCount.coerceIn(3, 6) + minOf(6, request.loss / 10 * ahead.rules.config.prefetch.reserve)
                if (remaining > lead || !footer.available(list)) return@after
                val owner = ahead.pageOwner.get() ?: return@after
                request.ahead = null
                enqueue(list, request, footer, owner, ahead.rules, ahead.area,
                    Round(request.page.size(owner), 0, 0, hashSetOf()), 0)
            })
        }
        if (page.path == T.CATEGORY || page.path == T.OLD_CATEGORY) {
            hooks.target("分类自动补页 · ${page.path}") {
                val api = HostBookTasks.ListRequest(hooks.host, page.path)
                // 只开屏蔽时，模块自己发起的补页也只用页脚提示。
                check(hooks.intercept(api.submit, "page.category") { chain ->
                    val list = dispatching ?: return@intercept chain.proceed()
                    if (Looper.myLooper() !== Looper.getMainLooper()) return@intercept chain.proceed()
                    val task = chain.thisObject ?: return@intercept chain.proceed()
                    val request = callbacks[api.callback(task)]
                    if (request?.round != null && request === latest[list]) api.footerOnly(task)
                    chain.proceed()
                })
            }
        }
        val prefix = "CWMHook.BookShield.page.${page.path}"
        check(XposedCompat.hookAfter(hooks.module, page.create, prefix) { chain ->
            val owner = chain.getArg(0) ?: return@hookAfter
            val list = page.view(owner) ?: return@hookAfter
            val callback = chain.thisObject ?: return@hookAfter
            if (!BookShieldFeature.rules.config.active) {
                latest.remove(list)
                return@hookAfter
            }
            val request = Request(page, page.index(owner), nextRound.takeIf { filling(list) })
            if (request.index > 0) request.loss = latest[list]?.loss ?: 0
            latest[list] = request
            callbacks[callback] = request
        })
        val failure = page.failure ?: return
        val create = failure.type.getDeclaredConstructor(page.owner.type)
        check(XposedCompat.hookAfter(hooks.module, create, "$prefix.fail") { chain ->
            val list = dispatching ?: return@hookAfter
            val owner = chain.getArg(0) ?: return@hookAfter
            if (page.view(owner) !== list) return@hookAfter
            val callback = chain.thisObject ?: return@hookAfter
            callbacks[callback] = latest[list] ?: return@hookAfter
        })
        val owner = failure.owner
        check(hooks.intercept(failure.method, "page.fail.${page.path}") { chain ->
            val request = callbacks.remove(chain.thisObject) ?: return@intercept chain.proceed()
            val target = owner.get(chain.thisObject) ?: return@intercept chain.proceed()
            val list = page.view(target) ?: return@intercept chain.proceed()
            if (latest[list] !== request || page.index(target) != request.index) return@intercept null
            val result = chain.proceed()
            failed(request, target, list, hooks.footer)
            result
        })
    }

    fun obsolete(page: ShieldPage, owner: Any, callback: Any?): Boolean {
        val request = callbacks[callback] ?: return false
        return request.round != null &&
            (latest[page.view(owner)] !== request || page.index(owner) != request.index)
    }

    fun delivered(
        page: ShieldPage, footer: ShieldPage.Footer, owner: Any, callback: Any?,
        batch: ShieldBatch, original: Int, visible: Int,
    ) {
        val list = page.view(owner) ?: return
        val request = if (callback == null) {
            // 当日榜单缓存直接追加，不经过网络成功回调。
            Request(page, page.index(owner), null).also { latest[list] = it }
        } else callbacks.remove(callback) ?: return
        if (latest[list] !== request || page.index(owner) != request.index || original == 0) return
        if (!page.supportsMore(owner)) return
        val capacity = page.size(owner)
        if (capacity <= 0 || original < capacity || batch.repeatedPage) return
        val loss = (original - visible).coerceAtLeast(0) * 100 / original
        request.loss = if (request.loss == 0) loss else (request.loss + loss) / 2
        val previous = request.round
        val missing = (previous?.missing ?: original) - visible
        if (missing <= 0) {
            if (request.loss >= 10) request.ahead = Ahead(owner, batch.rules, batch.area, list.firstVisiblePosition)
            return
        }
        val ids = batch.pageIds ?: return
        val budget = batch.rules.config.prefetch
        val extra = previous?.extra ?: 0
        val empty = if (visible == 0) (previous?.empty ?: 0) + 1 else 0
        if (visible == 0 && footer.available(list) && (empty >= MAX_EMPTY_PAGES || extra >= budget.extraPages)) {
            footer.hint(list)?.text = "本页已屏蔽 ${original} 本 · 查看更多"
        }
        if (extra >= budget.extraPages || empty >= MAX_EMPTY_PAGES || !list.isAttachedToWindow) return
        enqueue(list, request, footer, owner, batch.rules, batch.area, Round(missing, extra + 1, empty, ids),
            budget.tagIntervalMs * (empty + 1))
    }

    private fun enqueue(
        list: ListView, request: Request, footer: ShieldPage.Footer, owner: Any,
        rules: ShieldRules, area: ShieldArea, round: Round, delay: Long,
    ) {
        val page = request.page
        // 等本次回调、适配器布局和搜索性能优化的请求收尾全部完成，手动加载优先。
        list.postDelayed({
            if (XposedCompat.isRetiring() || latest[list] !== request || BookShieldFeature.rules !== rules) return@postDelayed
            if (!list.isShown || !list.hasWindowFocus() || !list.getGlobalVisibleRect(Rect())) return@postDelayed
            if (list !== page.view(owner) || page.index(owner) != request.index || !footer.available(list)) return@postDelayed
            dispatching = list
            nextRound = round
            try {
                footer.load(list)
            } catch (error: Exception) {
                footer.finish(list)
                BookShieldFeature.failed(area.title, error)
            } finally {
                dispatching = null
                nextRound = null
            }
        }, delay)
    }
}
