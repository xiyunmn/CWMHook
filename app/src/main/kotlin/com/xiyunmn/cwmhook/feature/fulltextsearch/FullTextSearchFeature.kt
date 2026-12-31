package com.xiyunmn.cwmhook.feature.fulltextsearch

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.reader.ReaderSearchHost
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference

internal object FullTextSearchFeature {
    private const val TAG = "CWMHook.FullTextSearch"
    private var host: ReaderSearchHost? = null
    private var session: SearchSession? = null
    private var ready = false
    private var entry = WeakReference<TextView>(null)

    fun install(module: XposedModule, classLoader: ClassLoader) = retryDeferredHooks(module, classLoader, "install")

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        val target = "阅读器更多菜单与正文定位"
        runCatching {
            val reader = host ?: ReaderSearchHost(classLoader).also { host = it }
            val events = reader.events
            // 宿主先处理段评、打赏和听书等弹层，只有准备离开阅读器时才接管。
            check(XposedCompat.interceptProtective(module, reader.exit, "$TAG.back") { chain ->
                val current = session
                if (current != null && current.activity === chain.thisObject && current.readerBack()) null
                else chain.proceed()
            })
            check(XposedCompat.hookAfter(module, reader.saveState, "$TAG.save") { chain ->
                val current = session ?: return@hookAfter
                if (current.activity === chain.thisObject) current.save(chain.getArg(0) as Bundle)
            })
            check(XposedCompat.hookAfter(module, reader.create, "$TAG.create") { chain ->
                session?.reattach(chain.thisObject as Activity, chain.getArg(0) as? Bundle)
            })
            check(XposedCompat.interceptProtective(module, events.destroy, "$TAG.destroy") { chain ->
                val current = session
                if (current != null && current.activity === chain.thisObject) current.detach()
                chain.proceed()
            })
            check(XposedCompat.hookAfter(module, reader.setColorStyle, "$TAG.paper") { chain ->
                val current = session ?: return@hookAfter
                if (current.activity === chain.getArg(0)) current.refreshTheme()
            })
            check(XposedCompat.hookAfter(module, events.pause, "$TAG.pause") {
                session?.takeIf { current -> current.activity === it.thisObject }?.pause()
            })
            check(XposedCompat.hookAfter(module, events.resume, "$TAG.resume") {
                session?.takeIf { current -> current.activity === it.thisObject }?.resume()
            })
            check(XposedCompat.hookAfter(module, reader.pages.showPage, "$TAG.layout") {
                session?.takeIf { current -> current.activity === it.thisObject }?.onLayout()
            })
            // 371 侧栏目录与书签都走 getNewChapter，宿主负责关抽屉、校验权限并打开指定页。
            check(XposedCompat.interceptProtective(module, events.chapter, "$TAG.catalog") { chain ->
                val current = session?.takeIf { it.activity === chain.thisObject }
                val id = chain.getArg(0) as? String
                current?.beforeCatalogJump()
                val result = chain.proceed()
                if (id != null && current != null && session === current) current.afterCatalogJump(id)
                result
            })
            // 只拦截搜索定位期间的宿主自动订阅，用户主动下单仍由宿主处理。
            check(XposedCompat.interceptProtective(module, events.order, "$TAG.order") { chain ->
                val active = session
                if (active != null && active.activity === chain.thisObject && active.jumping &&
                    chain.getArg(3) == "遇到收费章节自动购买"
                ) null else chain.proceed()
            })
            check(XposedCompat.hookAfter(module, reader.bindMenu, "$TAG.menu") {
                val menu = it.thisObject as? PopupWindow ?: return@hookAfter
                bind(reader, menu)
            })
            ready = true
            HookDiagnostics.resolved(target)
        }.onFailure { HookDiagnostics.unavailable(target, "$reason · ${HookDiagnostics.failure(it)}") }
    }

    fun canSearchSelection(activity: Activity): Boolean =
        ready && LibraryToolsConfigStore.readLocal(activity).fullTextSearch && session?.jumping != true

    fun searchSelection(activity: Activity, query: String) {
        if (query.isBlank() || !canSearchSelection(activity)) return
        open(activity, host ?: return, query)
    }

    private fun open(activity: Activity, reader: ReaderSearchHost, query: String? = null) {
        if (activity.isDestroyed || activity.isFinishing || XposedCompat.isRetiring()) return
        val settings = LibraryToolsConfigStore.readLocal(activity)
        if (!settings.fullTextSearch) return
        runCatching {
            if (reader.menuVisible(activity)) reader.pages.closeMenu.invoke(activity)
            val current = session?.takeIf { it.activity === activity && it.valid() }
            if (current != null) {
                current.showList(query)
            } else {
                close()
                val next = SearchSession(activity, reader, settings.searchAutoDownload) {
                    if (session === it) session = null
                }
                session = next
                next.showList(query)
            }
        }.onFailure {
            close()
            Toast.makeText(activity, "无法打开全文搜索，请等待正文加载后重试", Toast.LENGTH_SHORT).show()
        }
    }

    private fun bind(reader: ReaderSearchHost, menu: PopupWindow) {
        val activity = reader.activity(menu) ?: return
        if (!LibraryToolsConfigStore.readLocal(activity).fullTextSearch) return
        val anchor = reader.anchor(menu) ?: return
        val group = anchor.parent as? LinearLayout ?: return
        if (group.orientation != LinearLayout.VERTICAL || group.findViewWithTag<View>(TAG) != null) return
        val row = TextView(activity).apply {
            tag = TAG
            text = "全文搜索"
            gravity = anchor.gravity
            setTextColor(anchor.textColors)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, anchor.textSize)
            setPadding(anchor.paddingLeft, anchor.paddingTop, anchor.paddingRight, anchor.paddingBottom)
            compoundDrawablePadding = anchor.compoundDrawablePadding
            val side = anchor.compoundDrawables[0]?.bounds?.height() ?: anchor.lineHeight
            val resource = reader.searchIcon(activity)
            val icon = if (resource == 0) HostActionUi.searchDrawable(anchor.currentTextColor, side)
                else checkNotNull(activity.getDrawable(resource)).mutate().apply { setTint(anchor.currentTextColor) }
            icon.setBounds(0, 0, side, side)
            setCompoundDrawables(icon, null, null, null)
            background = RippleDrawable(ColorStateList.valueOf(0x22888888), null, null)
            setOnClickListener {
                menu.dismiss()
                open(activity, reader)
            }
        }
        group.addView(row, group.indexOfChild(anchor), LinearLayout.LayoutParams(anchor.layoutParams))
        entry = WeakReference(row)
        // 横屏短窗口下原有六行就可能占满高度，保留菜单顶部箭头，只滚动操作区域。
        val root = group.parent as? LinearLayout ?: return
        val height = activity.window.decorView.height
        val rowHeight = anchor.layoutParams.height
        if (rowHeight > 0 && height > 0 && (group.childCount + 2) * rowHeight > height) {
            val index = root.indexOfChild(group)
            val params = group.layoutParams
            root.removeView(group)
            val scroll = ScrollView(activity)
            scroll.addView(group, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            params.height = (height - 2 * rowHeight).coerceAtLeast(rowHeight)
            root.addView(scroll, index, params)
        }
    }

    fun close() {
        entry.get()?.let { (it.parent as? ViewGroup)?.removeView(it) }
        entry.clear()
        session?.close()
    }
}
