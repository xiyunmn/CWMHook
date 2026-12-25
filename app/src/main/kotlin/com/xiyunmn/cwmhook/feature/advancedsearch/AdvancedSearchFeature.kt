package com.xiyunmn.cwmhook.feature.advancedsearch

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.advancedsearch.AdvancedSearchHost as Host
import com.xiyunmn.cwmhook.host.library.AdvancedSearchEntryHost
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

object AdvancedSearchFeature {
    private const val TAG = "CWMHook.AdvancedSearch"
    private val pages = WeakHashMap<Activity, Page>()
    private val fragments = WeakHashMap<Activity, WeakReference<Any>>()

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val destroy = Activity::class.java.getDeclaredMethod("onDestroy")
        val cleanup = XposedCompat.hookAfter(module, destroy, "$TAG.destroy") { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            fragments.remove(activity)
            pages.remove(activity)?.close()
        }
        if (!cleanup) return
        val pause = Activity::class.java.getDeclaredMethod("onPause")
        XposedCompat.hookAfter(module, pause, "$TAG.pause") { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            pages[activity]?.pauseSearch()
        }

        for (name in listOf(Host.SEARCH_HOME, Host.SEARCH_BL, Host.SEARCH_RESULT)) {
            val type = XposedCompat.findClassOrNull(name, classLoader) ?: continue
            val resume = runCatching { type.getDeclaredMethod("onResume") }.getOrNull()
            if (resume == null) {
                HookDiagnostics.unavailable("$name.onResume", "缺少页面恢复方法")
                continue
            }
            HookDiagnostics.resolved("$name.onResume")
            XposedCompat.hookAfter(module, resume, "$TAG.resume") { chain ->
                val activity = chain.thisObject as? Activity ?: return@hookAfter
                refresh(activity)
                pages[activity]?.resumeSearch()
            }
        }

        val fragment = XposedCompat.findClassOrNull(Host.SEARCH_FRAGMENT, classLoader) ?: return
        val bridge = runCatching { AdvancedSearchEntryHost.FragmentBridge(fragment) }.getOrNull()
        if (bridge == null) {
            HookDiagnostics.unavailable("作品筛选条件", "无法关联作品列表与搜索页")
            return
        }
        HookDiagnostics.resolved("作品筛选条件")
        XposedCompat.hookAfter(module, bridge.create, "$TAG.results") { chain ->
            val instance = chain.thisObject ?: return@hookAfter
            val activity = bridge.activity(instance) ?: return@hookAfter
            fragments[activity] = WeakReference(instance)
        }
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        install(module, classLoader)
    }

    fun applyRuntimeConfig() {
        pages.keys.toList().forEach(::refresh)
    }

    fun prepareForHotReload() {
        fragments.clear()
        val previous = pages.values.toList()
        pages.clear()
        previous.forEach { it.close() }
    }

    private fun refresh(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || XposedCompat.isRetiring() || !Host.hasSearchEntry(activity)) {
            pages.remove(activity)?.close()
            return
        }
        val page = pages.getOrPut(activity) { Page() }
        if (LibraryToolsConfigStore.readLocal(activity).advancedSearch) page.attach(activity) else page.close()
    }

    private class Page {
        private var entry: AdvancedSearchEntryHost.Entry? = null
        private var window: AdvancedSearchWindow? = null

        private fun styleEntry(button: TextView, activity: Activity) {
            val colors = HostSkinPalette.from(activity)
            val density = activity.resources.displayMetrics.density
            val ink = HostActionUi.accentInk(colors.accent, colors.rowBackground)
            val compact = activity.resources.configuration.let { it.screenWidthDp < 345 || it.fontScale > 1.2f }
            button.setTextColor(ink)
            val icon = if (compact) null else HostActionUi.filtersDrawable(ink, (15 * density).roundToInt())
            button.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
            button.background = HostActionUi.ripplePillDrawable(
                Color.TRANSPARENT, HostActionUi.withAlpha(ink, 0x24), 15 * density,
            )
        }

        fun attach(activity: Activity) {
            window?.refreshTheme()
            entry?.button?.takeIf { it.parent != null }?.let {
                styleEntry(it, activity)
                return
            }
            removeEntry()
            val density = activity.resources.displayMetrics.density
            val button = object : TextView(activity) {
                private val divider = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = density.coerceAtLeast(1f) }

                override fun onDraw(canvas: Canvas) {
                    super.onDraw(canvas)
                    divider.color = HostActionUi.withAlpha(currentTextColor, 0x55)
                    val center = height / 2f
                    canvas.drawLine(density, center - 7 * density, density, center + 7 * density, divider)
                }
            }.apply {
                text = "高级"
                contentDescription = "高级搜索"
                textSize = 13f
                compoundDrawablePadding = (4 * density).roundToInt()
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                includeFontPadding = false
                isFocusable = true
                setSingleLine()
                val inset = (9 * density).roundToInt()
                setPadding(inset, 0, inset, 0)
            }
            styleEntry(button, activity)
            val attached = AdvancedSearchEntryHost.attach(activity, button)
            if (attached == null) {
                ModuleFileLogger.w(TAG, "Search header unavailable")
                return
            }
            entry = attached
            button.setOnClickListener {
                if (entry !== attached || window != null || XposedCompat.isRetiring() ||
                    activity.isFinishing || activity.isDestroyed
                ) return@setOnClickListener
                runCatching {
                    val query = Host.initialQuery(activity, fragments[activity]?.get())
                    activity.getSystemService(InputMethodManager::class.java)
                        ?.hideSoftInputFromWindow(attached.input.windowToken, 0)
                    val next = AdvancedSearchWindow(activity, query) { closed ->
                        if (window === closed) window = null
                    }
                    window = next
                    next.show()
                }.onFailure {
                    window?.close()
                    ModuleFileLogger.w(TAG, "Cannot open search: ${it.javaClass.simpleName}")
                    Toast.makeText(activity, "高级搜索打开失败", Toast.LENGTH_SHORT).show()
                }
            }
        }

        fun pauseSearch() = window?.pauseSearch()
        fun resumeSearch() = window?.resumeSearch()

        fun close() {
            window?.close()
            removeEntry()
        }

        private fun removeEntry() {
            entry?.remove()
            entry = null
        }
    }
}
