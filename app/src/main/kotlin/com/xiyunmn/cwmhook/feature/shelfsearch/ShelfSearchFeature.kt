package com.xiyunmn.cwmhook.feature.shelfsearch

import android.app.Activity
import android.widget.Toast
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.bookshelf.ShelfHost
import com.xiyunmn.cwmhook.host.bookshelf.ShelfMenuHost
import com.xiyunmn.cwmhook.host.bookshelf.ShelfTitle
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.Executors

internal object ShelfSearchFeature {
    internal const val TAG = "CWMHook.ShelfSearch"
    private var activeHost: ShelfHost? = null
    private var menu: ShelfSearchMenu? = null
    private var menuReady = false
    private val entries = WeakHashMap<Any, WeakReference<ShelfSearchEntry>>()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "CWMHook-ShelfSearch") }
    @Volatile private var window: ShelfSearchWindow? = null

    fun install(module: XposedModule, classLoader: ClassLoader) {
        retryDeferredHooks(module, classLoader, "install")
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        val fragment = XposedCompat.findClassOrNull(CiweiMaoClasses.BOOK_SHELF_FRAGMENT, classLoader) ?: return
        val target = "书架筛选栏与本地分组读取"
        val host = runCatching { ShelfHost(fragment, classLoader) }.getOrElse {
            HookDiagnostics.unavailable(target, "${it.javaClass.simpleName}: ${it.message}")
            ModuleFileLogger.w(TAG, "Shelf binding deferred ($reason)", it)
            return
        }
        HookDiagnostics.resolved(target)
        activeHost = host
        if (!menuReady) {
            val label = "书架搜索原生书籍菜单"
            runCatching {
                val actions = menu ?: ShelfSearchMenu(host, ShelfMenuHost(fragment, host.books)).also { menu = it }
                actions.install(module)
                menuReady = true
                HookDiagnostics.resolved(label)
            }.onFailure {
                HookDiagnostics.unavailable(label, HookDiagnostics.failure(it))
                ModuleFileLogger.w(TAG, "Shelf menu unavailable", it)
            }
        }
        XposedCompat.hookAfter(module, host.create, "$TAG.entry") { chain ->
            chain.thisObject?.let { attach(it) }
        }
        XposedCompat.hookAfter(module, host.pause, "$TAG.pause") { chain ->
            entries[chain.thisObject ?: return@hookAfter]?.get()?.let { dismiss(it.title) }
        }
        XposedCompat.hookAfter(module, host.destroy, "$TAG.destroy") { chain ->
            entries.remove(chain.thisObject ?: return@hookAfter)?.get()?.release()
        }

        // 同步、分组编辑和切号各自独立。未打开搜索时不读配置、不排队。
        for ((label, resolve) in host.changeNotifications()) {
            val method = try {
                resolve()
            } catch (failure: Throwable) {
                HookDiagnostics.unavailable(label, "${failure.javaClass.simpleName}: ${failure.message}")
                continue
            }
            HookDiagnostics.resolved(label)
            XposedCompat.hookAfter(module, method, "$TAG.invalidate") { window?.invalidateBooks() }
        }
    }

    fun attach(fragment: Any) {
        val host = activeHost ?: return
        runCatching {
            val title = host.title(fragment)
            val previous = entries[fragment]?.get()
            if (previous?.title?.filterRow === title.filterRow) return
            previous?.release()
            val entry = ShelfSearchEntry(title) { open(host, it) }
            entries[fragment] = WeakReference(entry)
            entry.bind()
        }.onFailure { ModuleFileLogger.w(TAG, "Cannot attach shelf search", it) }
    }

    private fun open(host: ShelfHost, title: ShelfTitle) {
        val activity = title.activity
        if (XposedCompat.isRetiring() || activity.isFinishing || activity.isDestroyed ||
            !title.bar.isAttachedToWindow || !LibraryToolsConfigStore.readLocal(activity).shelfSearch
        ) return
        window?.close()
        runCatching {
            val search = ShelfSearchWindow(host, title, worker, menu.takeIf { menuReady }) { closed ->
                if (window === closed) window = null
            }
            window = search
            search.show()
        }.onFailure {
            window?.close()
            ModuleFileLogger.e(TAG, "Cannot open shelf search", it)
            Toast.makeText(activity, "无法打开书架搜索", Toast.LENGTH_SHORT).show()
        }
    }

    internal fun dismiss(title: ShelfTitle) {
        window?.takeIf { it.title === title }?.close()
    }

    fun applyRuntimeConfig(activity: Activity) {
        if (XposedCompat.isRetiring()) return
        val enabled = LibraryToolsConfigStore.readLocal(activity).shelfSearch
        if (!enabled) window?.close()
        entries.values.mapNotNull { it.get() }.forEach { it.render(enabled) }
    }

    fun prepareForHotReload() {
        window?.close()
        entries.values.mapNotNull { it.get() }.forEach { it.release() }
        entries.clear()
        menu = null
        menuReady = false
        activeHost = null
        worker.shutdown()
    }
}
