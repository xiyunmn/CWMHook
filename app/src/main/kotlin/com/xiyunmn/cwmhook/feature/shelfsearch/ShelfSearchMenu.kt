package com.xiyunmn.cwmhook.feature.shelfsearch

import android.view.View
import android.widget.PopupWindow
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.host.bookshelf.ShelfHost
import com.xiyunmn.cwmhook.host.bookshelf.ShelfMenuHost
import com.xiyunmn.cwmhook.host.bookshelf.ShelfTitle
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

/** 原生弹窗、确认框和异步回调都沿用同一条 DAO 记录，不使用搜索结果的下标。 */
internal class ShelfSearchMenu(private val host: ShelfHost, val api: ShelfMenuHost) {
    private data class Origin(val reader: String, val groupId: String, val bookId: String)
    private class OpenMenu(val owner: Any, val popup: PopupWindow, val row: Any, val origin: Origin)

    private var open: OpenMenu? = null
    private var pinning: OpenMenu? = null
    private var preserveFilter = false
    // 移动选择器和删除确认框可以比主弹窗存活得更久。值中不保留记录、窗口或 Activity。
    private val origins = Collections.synchronizedMap(WeakHashMap<Any, Origin>())

    fun install(module: XposedModule) {
        fun hook(method: Method, action: (XposedInterface.Chain) -> Any?) {
            check(XposedCompat.interceptProtective(module, method, "CWMHook.ShelfSearch.menu", action))
        }

        for (method in listOf(api.moveClick, api.topClick, api.detailClick, api.deleteClick)) {
            hook(method) { chain ->
                val menu = open
                val button = chain.args.firstOrNull() as? View
                if (menu == null || button?.rootView !== menu.popup.contentView.rootView) return@hook chain.proceed()
                if (host.currentReader() != menu.origin.reader) {
                    menu.popup.dismiss()
                    return@hook null
                }
                if (method == api.topClick) return@hook togglePin(menu, chain)
                api.withRow(menu.owner, menu.row) {
                    if (method == api.moveClick) {
                        api.withFilter(menu.owner, true) { chain.proceed() }
                    } else chain.proceed()
                }
            }
        }
        for (method in api.topActions) {
            hook(method) { chain ->
                val menu = pinning
                val ids = chain.args[0] as? List<*>
                if (menu == null || chain.thisObject !== menu.owner || ids?.singleOrNull() != menu.origin.bookId) {
                    return@hook chain.proceed()
                }
                chain.proceed(arrayOf(ids, menu.origin.groupId))
            }
        }
        hook(api.updateViews) { chain ->
            // 普通置顶分支会重载当前整架，不能用它覆盖宿主原先的筛选结果。
            if (preserveFilter && pinning?.owner === chain.thisObject) null else chain.proceed()
        }
        hook(api.moveSuccess) { chain ->
            // 371 在原书架处于筛选状态时，还会按原下标回写 BookInfo.shelf_id。
            val (owner, row) = api.filteredMoveTarget(chain.thisObject!!) ?: return@hook chain.proceed()
            if (!origins.containsKey(row)) return@hook chain.proceed()
            api.withRow(owner, row) { chain.proceed() }
        }
        hook(api.confirmDelete) { chain ->
            val (owner, row) = api.deleteTarget(chain.thisObject!!)
            val origin = origins[row] ?: return@hook chain.proceed()
            if (host.currentReader() != origin.reader) return@hook null
            api.withFilter(owner, true) { chain.proceed() }
        }
        hook(api.deleteRow) { chain ->
            // 371 即使在筛选分支也按当前书架删除本地缓存。仅校正从搜索弹窗发起的单本删除。
            val row = chain.args[1]
            val origin = origins[row] ?: return@hook chain.proceed()
            chain.proceed(arrayOf(origin.groupId, row))
        }
    }

    private fun togglePin(menu: OpenMenu, chain: XposedInterface.Chain): Any? {
        // 371 的筛选分支只会置顶。复用普通分支按 top_time 在置顶和取消置顶之间切换。
        preserveFilter = api.isFiltered(menu.owner)
        pinning = menu
        return try {
            api.withFilter(menu.owner, false) { chain.proceed() }
        } finally {
            pinning = null
            preserveFilter = false
        }
    }

    fun show(title: ShelfTitle, row: Any, reader: String, groupId: String, bookId: String): Boolean {
        val popup = api.show(title.fragment, row) ?: return false
        val origin = Origin(reader, groupId, bookId)
        origins[row] = origin
        open = OpenMenu(title.fragment, popup, row, origin)
        popup.setOnDismissListener {
            if (open?.popup === popup) open = null
            popup.setOnDismissListener(null)
        }
        return true
    }

    fun dismiss(title: ShelfTitle): Boolean {
        val menu = open?.takeIf { it.owner === title.fragment } ?: return false
        menu.popup.dismiss()
        return true
    }
}
