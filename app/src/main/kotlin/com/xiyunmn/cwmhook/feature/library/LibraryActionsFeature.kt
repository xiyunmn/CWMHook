package com.xiyunmn.cwmhook.feature.library

import android.app.Activity
import android.content.Context
import android.view.KeyEvent
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfig
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost as Host
import io.github.libxposed.api.XposedModule
import java.util.WeakHashMap

object LibraryActionsFeature {
    private const val TAG = "CWMHook.LibraryActions"

    // Track only pages that reached a supported onResume, including paused and disabled ones.
    private val pages = WeakHashMap<Activity, TagSearchAction?>()
    private val searchResultPages = WeakHashMap<Activity, String?>()

    @Volatile
    private var tagDetailBridge: Host.TagDetailInPageBridge? = null

    @Volatile
    private var searchResultBridge: Host.SearchResultTagBridge? = null

    @Volatile
    private var tagSearchEnabled = false

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val destroy = Activity::class.java.getDeclaredMethod("onDestroy")
        val cleanup = XposedCompat.hookAfter(module, destroy, "$TAG.destroy") { chain ->
            (chain.thisObject as? Activity)?.let(::release)
        }
        if (!cleanup) return

        val tagDetailClass = onResume(module, classLoader, Host.TAG_DETAIL, "标签详情")
        if (tagDetailClass != null) {
            installTagDetailInPageHooks(module, tagDetailClass)
        }

        val searchResultClass = XposedCompat.findClassOrNull(Host.SEARCH_RESULT, classLoader)
        if (searchResultClass != null) {
            onResume(module, classLoader, Host.TAG_RANK, "独立标签排行")
            onResume(module, classLoader, Host.SEARCH_BL, "作品标签搜索")
            installSearchResultTagHooks(module, classLoader, searchResultClass)
        }

        // The landscape override calls through to this same implementation.
        onResume(module, classLoader, Host.PICTURES, "正文图片查看")?.let {
            ReaderImageSave.installMetadataHook(module, it)
        }
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        install(module, classLoader)
    }

    private fun installTagDetailInPageHooks(module: XposedModule, tagDetailClass: Class<*>) {
        val bridge = runCatching { Host.TagDetailInPageBridge(tagDetailClass) }
            .onFailure { ModuleFileLogger.w(TAG, "TagDetail in-page bridge unavailable", it) }
            .getOrNull()
        tagDetailBridge = bridge ?: return

        runCatching { tagDetailClass.getDeclaredMethod("cancelFilter") }.getOrNull()?.let { cancelMethod ->
            XposedCompat.hookAfter(module, cancelMethod, "$TAG.tagDetail.cancelFilter") { chain ->
                val activity = chain.thisObject as? Activity ?: return@hookAfter
                pages[activity]?.onHostFilterCancelled()
            }
        }

        runCatching {
            tagDetailClass.getDeclaredMethod("onKeyDown", Int::class.javaPrimitiveType, KeyEvent::class.java)
        }.getOrNull()?.let { keyDownMethod ->
            XposedCompat.interceptProtective(module, keyDownMethod, "$TAG.tagDetail.back") { chain ->
                if (!XposedCompat.isRetiring()) {
                    val activity = chain.thisObject as? Activity
                    val keyCode = chain.args.getOrNull(0) as? Int
                    if (activity != null && keyCode == KeyEvent.KEYCODE_BACK &&
                        pages[activity]?.handleBack() == true
                    ) {
                        return@interceptProtective true
                    }
                }
                chain.proceed()
            }
        }
    }

    private fun installSearchResultTagHooks(
        module: XposedModule,
        classLoader: ClassLoader,
        searchResultClass: Class<*>,
    ) {
        val bridge = Host.SearchResultTagBridge(searchResultClass)
        searchResultBridge = bridge

        runCatching { searchResultClass.getDeclaredMethod("onResume") }.getOrNull()?.let { method ->
            XposedCompat.hookAfter(module, method, "$TAG.searchResult.resume") { chain ->
                val activity = chain.thisObject as? Activity ?: return@hookAfter
                refreshSearchResultUi(activity, LibraryToolsConfigStore.readLocal(activity))
            }
        }

        runCatching { searchResultClass.getDeclaredMethod("setTitleStusts") }.getOrNull()?.let { method ->
            XposedCompat.hookAfter(module, method, "$TAG.searchResult.titleStatus") { chain ->
                val activity = chain.thisObject as? Activity ?: return@hookAfter
                if (tagSearchEnabled) applySearchResultTagBadge(activity)
            }
        }

        searchResultClass.declaredMethods
            .filter { it.name == "addView" || it.name == "addView2" }
            .forEach { method ->
                XposedCompat.hookAfter(module, method, "$TAG.searchResult.preserveTag.${method.name}") { chain ->
                    if (!tagSearchEnabled) return@hookAfter
                    val activity = chain.thisObject as? Activity ?: return@hookAfter
                    val pinned = searchResultBridge?.pinnedTag(activity) ?: return@hookAfter
                    searchResultBridge?.ensureTagPreserved(activity, pinned)
                }
            }

        val taskClass = XposedCompat.findClassOrNull(Host.CATEGORY_BOOK_LIST_TASK, classLoader) ?: return
        val doHttp = runCatching {
            taskClass.getDeclaredMethod("doHttpRequest", Array<Any>::class.java)
        }.getOrNull() ?: return
        XposedCompat.interceptProtective(module, doHttp, "$TAG.categoryList.tagAnd") { chain ->
            if (XposedCompat.isRetiring()) return@interceptProtective chain.proceed()
            val rawParams = chain.args.getOrNull(0) as? Array<*>
            if (rawParams != null && rawParams.size == 10 && shouldEnforceTagAnd(chain.thisObject, rawParams)) {
                val expanded = Array<Any?>(11) { idx -> if (idx < 10) rawParams[idx] else 1 }
                ModuleFileLogger.i(
                    TAG,
                    "Enforced tag_and=1 for key=${rawParams[2]} tags=${rawParams[4]}",
                )
                return@interceptProtective chain.proceed(arrayOf(expanded))
            }
            chain.proceed()
        }
    }

    private fun shouldEnforceTagAnd(task: Any?, params: Array<*>): Boolean {
        val tagsJson = params.getOrNull(4)?.toString()?.trim().orEmpty()
        if (tagsJson.isEmpty() || tagsJson == "[]") return false
        if (tagSearchEnabled) return true
        val context = runCatching {
            var c: Class<*>? = task?.javaClass
            var ctx: Context? = null
            while (c != null && ctx == null) {
                val field = runCatching { c.getDeclaredField("context").apply { isAccessible = true } }.getOrNull()
                ctx = field?.get(task) as? Context
                c = c.superclass
            }
            ctx
        }.getOrNull() ?: return false
        val enabled = LibraryToolsConfigStore.readLocal(context).let { it.tagSearch || it.classicBookDetailTags }
        tagSearchEnabled = enabled
        return enabled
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
        tagSearchEnabled = config.tagSearch || config.classicBookDetailTags
        pages.keys.toList().forEach { refresh(it, config) }
        searchResultPages.keys.toList().forEach { refreshSearchResultUi(it, config) }
    }

    private fun refresh(activity: Activity, config: LibraryToolsConfig) {
        tagSearchEnabled = config.tagSearch || config.classicBookDetailTags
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
                pages[activity] = tag?.let {
                    val inPage = if (activity.javaClass.name == Host.TAG_DETAIL) tagDetailBridge else null
                    TagSearchAction.attach(activity, it, inPage)
                }
            }
        }
    }

    private fun refreshSearchResultUi(activity: Activity, config: LibraryToolsConfig) {
        val active = config.tagSearch || config.classicBookDetailTags
        tagSearchEnabled = active
        if (XposedCompat.isRetiring() || activity.isDestroyed || activity.isFinishing) {
            restoreSearchResultUi(activity)
            searchResultPages.remove(activity)
            return
        }
        if (!active) {
            restoreSearchResultUi(activity)
            searchResultPages[activity] = null
            return
        }
        val bridge = searchResultBridge ?: return
        val pinned = bridge.pinnedTag(activity)
        searchResultPages[activity] = pinned
        if (pinned != null) {
            bridge.ensureTagPreserved(activity, pinned)
            applySearchResultTagBadge(activity)
        }
    }

    private fun applySearchResultTagBadge(activity: Activity) {
        val bridge = searchResultBridge ?: return
        val label = bridge.tagFilterLabel(activity) ?: return
        val tags = bridge.activeTags(activity)
        val pinned = bridge.pinnedTag(activity)
        val effective = when {
            tags.isNotEmpty() -> tags
            pinned != null -> listOf(pinned)
            else -> return
        }
        val palette = HostSkinPalette.from(activity)
        val display = if (effective.size == 1) effective.first() else "${effective.first()}+${effective.size - 1}"
        label.text = display
        label.setTextColor(palette.accentText)
        label.paint.isFakeBoldText = true
    }

    private fun restoreSearchResultUi(activity: Activity) {
        val label = searchResultBridge?.tagFilterLabel(activity) ?: return
        label.text = "标签"
        label.paint.isFakeBoldText = false
    }

    private fun release(activity: Activity) {
        if (activity in pages) {
            pages.remove(activity)?.close()
        }
        if (activity in searchResultPages) {
            restoreSearchResultUi(activity)
            searchResultPages.remove(activity)
        }
        ReaderImageSave.restore(activity)
    }

    fun prepareForHotReload() {
        pages.keys.toList().forEach { activity ->
            runCatching { release(activity) }
                .onFailure { ModuleFileLogger.w(TAG, "Failed to restore library actions", it) }
        }
        searchResultPages.keys.toList().forEach { activity ->
            runCatching {
                restoreSearchResultUi(activity)
                searchResultPages.remove(activity)
            }.onFailure { ModuleFileLogger.w(TAG, "Failed to restore search result tag label", it) }
        }
        tagDetailBridge = null
        searchResultBridge = null
    }
}
