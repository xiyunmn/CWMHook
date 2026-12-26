package com.xiyunmn.cwmhook.feature.bookshield

import android.graphics.Rect
import android.widget.ListView
import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.host.bookshield.ShieldPage
import java.util.WeakHashMap

/** 每次用户翻页独立补齐。宿主继续持有页码、请求、回调和页脚，模块只在上一页结束后发起下一页。 */
internal object ShieldPaging {
    private const val MAX_EXTRA_PAGES = 8
    private const val MAX_EMPTY_PAGES = 3
    private class Round(val missing: Int, val extra: Int, val empty: Int, val ids: MutableSet<String>)
    private class Request(val index: Int, val round: Round?)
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

    fun watch(hooks: ShieldHooks, page: ShieldPage) {
        val prefix = "CWMHook.BookShield.page.${page.path}"
        check(XposedCompat.hookAfter(hooks.module, page.create, prefix) { chain ->
            val owner = chain.getArg(0) ?: return@hookAfter
            val list = page.view(owner) ?: return@hookAfter
            val callback = chain.thisObject ?: return@hookAfter
            if (!BookShieldFeature.rules.config.active) {
                latest.remove(list)
                return@hookAfter
            }
            val request = Request(page.index(owner), nextRound.takeIf { filling(list) })
            latest[list] = request
            callbacks[callback] = request
        })
        val failure = page.failure ?: return
        val create = failure.declaringClass.getDeclaredConstructor(page.owner.type)
        check(XposedCompat.hookAfter(hooks.module, create, "$prefix.fail") { chain ->
            val list = dispatching ?: return@hookAfter
            val owner = chain.getArg(0) ?: return@hookAfter
            if (page.view(owner) !== list) return@hookAfter
            val callback = chain.thisObject ?: return@hookAfter
            callbacks[callback] = latest[list] ?: return@hookAfter
        })
        val owner = hooks.host.field(failure.declaringClass.name, "this\$0")
        check(hooks.intercept(failure, "page.fail.${page.path}") { chain ->
            val request = callbacks.remove(chain.thisObject) ?: return@intercept chain.proceed()
            val target = owner.get(chain.thisObject) ?: return@intercept chain.proceed()
            val list = page.view(target) ?: return@intercept chain.proceed()
            if (latest[list] !== request || page.index(target) != request.index) return@intercept null
            val result = chain.proceed()
            if (latest[list] === request && page.index(target) == request.index) {
                latest.remove(list)
                page.rollback(target, request.index)
                hooks.footer.finish(list)
            }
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
            Request(page.index(owner), null).also { latest[list] = it }
        } else callbacks.remove(callback) ?: return
        if (latest[list] !== request || page.index(owner) != request.index || original == 0) return
        if (!page.supportsMore(owner)) return
        val ids = batch.pageIds ?: return
        val capacity = page.size(owner)
        if (capacity <= 0 || original < capacity || batch.repeatedPage) return
        val previous = request.round
        val missing = (previous?.missing ?: original) - visible
        if (missing <= 0) return
        val extra = previous?.extra ?: 0
        val empty = if (visible == 0) (previous?.empty ?: 0) + 1 else 0
        if (visible == 0 && footer.available(list) && (empty >= MAX_EMPTY_PAGES || extra >= MAX_EXTRA_PAGES)) {
            footer.hint(list)?.text = "本页已屏蔽 ${original} 本 · 查看更多"
        }
        if (extra >= MAX_EXTRA_PAGES || empty >= MAX_EMPTY_PAGES || !list.isAttachedToWindow) return
        // 等本次回调、适配器布局和搜索性能优化的请求收尾全部完成，手动加载优先。
        list.postDelayed({
            if (XposedCompat.isRetiring() || latest[list] !== request || BookShieldFeature.rules !== batch.rules) return@postDelayed
            if (BookShieldFeature.showSearch && (batch.area == ShieldArea.SEARCH || batch.area == ShieldArea.TAG)) return@postDelayed
            if (!list.isShown || !list.hasWindowFocus() || !list.getGlobalVisibleRect(Rect())) return@postDelayed
            if (list !== page.view(owner) || page.index(owner) != request.index || !footer.available(list)) return@postDelayed
            dispatching = list
            nextRound = Round(missing, extra + 1, empty, ids)
            try {
                footer.load(list)
            } catch (error: Exception) {
                footer.finish(list)
                BookShieldFeature.failed(batch.area.title, error)
            } finally {
                dispatching = null
                nextRound = null
            }
        }, 160)
    }
}
