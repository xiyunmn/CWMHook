package com.xiyunmn.cwmhook.feature.library

import android.app.Activity
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfig
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost as Host
import io.github.libxposed.api.XposedModule
import java.util.WeakHashMap

object LibraryActionsFeature {
    private const val TAG = "CWMHook.LibraryActions"
    // Track only pages that reached a supported onResume, including paused and disabled ones.
    private val pages = WeakHashMap<Activity, TagSearchAction?>()

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val destroy = Activity::class.java.getDeclaredMethod("onDestroy")
        val cleanup = XposedCompat.hookAfter(module, destroy, "$TAG.destroy") { chain ->
            (chain.thisObject as? Activity)?.let(::release)
        }
        if (!cleanup) return

        // SearchResultActivity already handles editing, reset to page 0 and continuation itself.
        if (XposedCompat.findClassOrNull(Host.SEARCH_RESULT, classLoader) != null) {
            onResume(module, classLoader, Host.TAG_DETAIL, "标签详情")
            onResume(module, classLoader, Host.TAG_RANK, "独立标签排行")
            onResume(module, classLoader, Host.SEARCH_BL, "作品标签搜索")
        }
        // The landscape override calls through to this same implementation.
        onResume(module, classLoader, Host.PICTURES, "正文图片查看")?.let {
            ReaderImageSave.installMetadataHook(module, it)
        }
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        install(module, classLoader)
    }

    private fun onResume(module: XposedModule, loader: ClassLoader, name: String, label: String): Class<*>? {
        val type = XposedCompat.findClassOrNull(name, loader) ?: return null
        val method = runCatching { type.getDeclaredMethod("onResume") }.getOrNull()
        if (method == null) {
            HookDiagnostics.unavailable(label, "未找到 onResume()")
            return null
        }
        HookDiagnostics.resolved(label)
        XposedCompat.hookAfter(module, method, "$TAG.resume") { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            refresh(activity, LibraryToolsConfigStore.readLocal(activity))
        }
        return type
    }

    fun applyRuntimeConfig(activity: Activity) {
        val config = LibraryToolsConfigStore.readLocal(activity)
        pages.keys.toList().forEach { refresh(it, config) }
    }

    private fun refresh(activity: Activity, config: LibraryToolsConfig) {
        if (XposedCompat.isRetiring() || activity.isDestroyed || activity.isFinishing) {
            release(activity)
            return
        }
        when (activity.javaClass.name) {
            Host.PICTURES, Host.PICTURES_LANDSCAPE -> {
                pages[activity] = null
                ReaderImageSave.refresh(activity, config.saveReaderImage)
            }
            Host.TAG_DETAIL, Host.TAG_RANK, Host.SEARCH_BL -> {
                val tag = if (config.tagSearch) Host.tagName(activity) else null
                val current = pages[activity]
                if (tag != null && current?.matches(tag) == true) return
                current?.close()
                pages[activity] = tag?.let { TagSearchAction.attach(activity, it) }
            }
        }
    }

    private fun release(activity: Activity) {
        if (activity !in pages) return
        pages.remove(activity)?.close()
        ReaderImageSave.restore(activity)
    }

    fun prepareForHotReload() {
        pages.keys.toList().forEach { activity ->
            runCatching { release(activity) }
                .onFailure { ModuleFileLogger.w(TAG, "Failed to restore library actions", it) }
        }
    }
}
