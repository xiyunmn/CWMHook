package com.xiyunmn.cwmhook.feature.bookdetail

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfig
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.config.statusbar.StatusBarConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.glass.GlassTopBarBackdrop
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.feature.bookshield.BookShieldFeature
import com.xiyunmn.cwmhook.feature.statusbar.ImmersiveStatusBarFeature
import com.xiyunmn.cwmhook.feature.statusbar.StatusBarBookDetailHeroController.ExpandedHeroDrawable
import com.xiyunmn.cwmhook.feature.statusbar.StatusBarWindowController
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoIds
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.host.bookdetail.BookCoverHost
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost
import com.xiyunmn.cwmhook.host.statusbar.StatusBarHost
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 书籍详情页增强（2.9.371）：
 * 1. 方案 A（bookDetailBlur）：等比强模糊氛围头图 + 与状态栏一体化的渐进式毛玻璃下滑顶栏（错峰书名滑入、图标平滑反色）；
 * 2. 恢复旧版作品标签入口（classicBookDetailTags）：保留新版顶部绿色标签栏与下方「作品印象」，在「目录」正下方按旧版位置与样式
 *    恢复「作品标签 + 更多 >」自动换行圆角描边胶囊区，点击统一跳旧版 SearchResultActivity。
 */
object BookDetailEnhanceFeature {
    private const val TAG = "CWMHook.BookDetail"
    private const val CLASSIC_TAG_SECTION = "cwmhook_classic_tags_section"
    private const val TOP_BAR_BLUR_TAG = "cwmhook_detail_topbar_blur"
    private const val BOOK_TAG_ACTIVITY = "${CiweiMaoPackages.NOVEL}.activity.booktag.BookTagActivity"
    private const val LABEL_VIEW_CLASS = "${CiweiMaoPackages.NOVEL}.view.LabelView"

    private val pages = WeakHashMap<Activity, PageSession>()
    private var scrollBinding: StatusBarHost.DetailScrollBinding? = null
    private var coverHost: BookCoverHost? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshSkin = Runnable {
        if (XposedCompat.isRetiring()) return@Runnable
        pages.values.toList().forEach { page ->
            runCatching { page.refreshTopBar() }
                .onFailure { ModuleFileLogger.w(TAG, "Failed to refresh detail top bar skin", it) }
        }
    }

    internal fun topBarBackdropFor(activity: Activity): GlassTopBarBackdrop? =
        pages[activity]?.currentBackdrop()

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val destroy = Activity::class.java.getDeclaredMethod("onDestroy")
        if (!XposedCompat.hookAfter(module, destroy, "$TAG.destroy") { chain ->
                (chain.thisObject as? Activity)?.let(::release)
            }
        ) return

        val detailClass = XposedCompat.findClassOrNull(CiweiMaoClasses.BOOK_DETAIL_ACTIVITY, classLoader)
        val topLayoutClass = XposedCompat.findClassOrNull(CiweiMaoClasses.BOOK_INFO_TOP_LAYOUT, classLoader)

        if (detailClass != null) {
            // 宿主在 onLoadSuccess 中把换肤完成回调投递到主线程，等它应用完控件颜色再读取。
            val listener = XposedCompat.findClassOrNull(StatusBarHost.SKIN_LOAD_LISTENER, classLoader)
            val loaded = runCatching { listener?.getDeclaredMethod("onLoadSuccess", String::class.java) }.getOrNull()
            if (loaded != null && loaded.returnType == Void.TYPE) {
                XposedCompat.hookAfter(module, loaded, "$TAG.skin.loaded") {
                    mainHandler.removeCallbacks(refreshSkin)
                    mainHandler.post(refreshSkin)
                }
            }
            coverHost = runCatching { BookCoverHost(detailClass) }
                .onSuccess { HookDiagnostics.resolved("封面原图") }
                .onFailure { HookDiagnostics.unavailable("封面原图", it.javaClass.simpleName) }
                .getOrNull()
            scrollBinding = runCatching { StatusBarHost.DetailScrollBinding(detailClass) }.getOrNull()
            runCatching { detailClass.getDeclaredMethod("onResume") }.getOrNull()?.let { resume ->
                HookDiagnostics.resolved("书籍详情增强")
                XposedCompat.hookAfter(module, resume, "$TAG.detail.resume") { chain ->
                    val activity = chain.thisObject as? Activity ?: return@hookAfter
                    if (activity.isFinishing || activity.isDestroyed) return@hookAfter
                    val config = LibraryToolsConfigStore.readLocal(activity)
                    val session = pages.getOrPut(activity) { PageSession(activity) }
                    session.bindScrollHookIfNeeded(module)
                    session.refreshFromActivityFields()
                    session.applyConfig(config)
                }
            } ?: HookDiagnostics.unavailable("书籍详情增强", "未找到 BookDetailActivity.onResume")
        }

        if (topLayoutClass != null) {
            // 1. 拦截 blurBitmap，直接用原始未拉伸封面生成等比强模糊氛围图
            runCatching {
                topLayoutClass.getDeclaredMethod("blurBitmap", Bitmap::class.java, View::class.java)
            }.getOrNull()?.let { blurMethod ->
                XposedCompat.interceptProtective(module, blurMethod, "$TAG.hero.blurBitmap") { chain ->
                    if (!XposedCompat.isRetiring()) {
                        val bitmap = chain.args.getOrNull(0) as? Bitmap
                        val targetView = chain.args.getOrNull(1) as? View
                        val activity = targetView?.context?.let(::findActivity)
                        if (bitmap != null && targetView != null && activity != null &&
                            activity.javaClass.name == CiweiMaoClasses.BOOK_DETAIL_ACTIVITY &&
                            LibraryToolsConfigStore.readLocal(activity).bookDetailBlur
                        ) {
                            val session = pages.getOrPut(activity) { PageSession(activity) }
                            if (session.applyEnhancedHero(targetView, bitmap)) {
                                return@interceptProtective null
                            }
                        }
                    }
                    chain.proceed()
                }
            }

            // 2. 监听 setBookInfo，兜底修复缓存早于布局到达导致的未模糊原图拉伸，并读取荣誉标签与 bookId
            topLayoutClass.declaredMethods.firstOrNull { it.name == "setBookInfo" }?.let { setInfo ->
                XposedCompat.hookAfter(module, setInfo, "$TAG.hero.setBookInfo") { chain ->
                    val topView = chain.thisObject as? View ?: return@hookAfter
                    val activity = findActivity(topView.context) ?: return@hookAfter
                    if (activity.javaClass.name != CiweiMaoClasses.BOOK_DETAIL_ACTIVITY) return@hookAfter
                    val session = pages.getOrPut(activity) { PageSession(activity) }
                    session.bindTopLayout(topView)
                    session.updateBookMetadata(chain.args.getOrNull(0))
                    session.applyConfig(LibraryToolsConfigStore.readLocal(activity))
                }
            }

            // 3. 监听 setTag(List)，收集官方标签并按旧版位置与样式渲染「作品标签」区块
            runCatching {
                topLayoutClass.getDeclaredMethod("setTag", List::class.java)
            }.getOrNull()?.let { setTagMethod ->
                XposedCompat.hookAfter(module, setTagMethod, "$TAG.tags.setTag") { chain ->
                    val topView = chain.thisObject as? View ?: return@hookAfter
                    val activity = findActivity(topView.context) ?: return@hookAfter
                    if (activity.javaClass.name != CiweiMaoClasses.BOOK_DETAIL_ACTIVITY) return@hookAfter
                    val rawList = chain.args.getOrNull(0) as? List<*>
                    val names = extractTagNames(rawList)
                    val session = pages.getOrPut(activity) { PageSession(activity) }
                    session.bindTopLayout(topView)
                    session.updateOfficialTags(names)
                    session.refreshFromActivityFields()
                    session.applyConfig(LibraryToolsConfigStore.readLocal(activity))
                }
            }
        }

        // 4. 监听 LabelView.setLabels，同步读者印象标签到旧版「作品标签」胶囊区
        XposedCompat.findClassOrNull(LABEL_VIEW_CLASS, classLoader)?.let { labelViewClass ->
            runCatching { labelViewClass.getDeclaredMethod("setLabels", List::class.java) }.getOrNull()?.let { method ->
                XposedCompat.hookAfter(module, method, "$TAG.tags.impressions") { chain ->
                    val view = chain.thisObject as? View ?: return@hookAfter
                    val activity = findActivity(view.context) ?: return@hookAfter
                    if (activity.javaClass.name != CiweiMaoClasses.BOOK_DETAIL_ACTIVITY) return@hookAfter
                    val labels = (chain.args.getOrNull(0) as? List<*>)
                        ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                        .orEmpty()
                    val session = pages.getOrPut(activity) { PageSession(activity) }
                    session.updateImpressionTags(labels)
                    if (LibraryToolsConfigStore.readLocal(activity).classicBookDetailTags) {
                        session.renderClassicTagSection()
                    }
                }
            }
        }
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        install(module, classLoader)
    }

    fun applyRuntimeConfig(activity: Activity) {
        val config = LibraryToolsConfigStore.readLocal(activity)
        pages.keys.toList().forEach { page ->
            if (page.isFinishing || page.isDestroyed) {
                release(page)
            } else {
                pages[page]?.applyConfig(config)
            }
        }
    }

    fun prepareForHotReload() {
        mainHandler.removeCallbacks(refreshSkin)
        pages.keys.toList().forEach { activity ->
            runCatching { release(activity) }
                .onFailure { ModuleFileLogger.w(TAG, "Failed to restore book detail enhancements", it) }
        }
        scrollBinding = null
        coverHost = null
    }

    private fun release(activity: Activity) {
        pages.remove(activity)?.close()
    }

    private fun extractTagNames(rawList: List<*>?): List<String> {
        if (rawList.isNullOrEmpty()) return emptyList()
        val names = linkedSetOf<String>()
        var getter: Method? = null
        for (item in rawList) {
            if (item == null) continue
            if (getter == null) {
                getter = runCatching { item.javaClass.getMethod("getTag_name") }.getOrNull()
            }
            val text = runCatching { getter?.invoke(item) as? String }.getOrNull()?.trim()
            if (!text.isNullOrEmpty()) names.add(text)
        }
        return names.toList()
    }

    private fun findActivity(context: android.content.Context?): Activity? {
        var current = context
        var depth = 0
        while (current != null && depth++ < 10) {
            if (current is Activity) return current.takeUnless { it.isFinishing || it.isDestroyed }
            current = (current as? android.content.ContextWrapper)?.baseContext
        }
        return null
    }

    private enum class PillKind { GLORY, OFFICIAL, IMPRESSION }
    private data class TagPill(val name: String, val kind: PillKind)

    private class PageSession(private val activity: Activity) {
        private var mainLayRef: WeakReference<ViewGroup>? = null
        private var hostDimOverlayRef: WeakReference<View>? = null
        private var hostDimOriginalVisibility: Int? = null
        private var rawHeroBitmap: Bitmap? = null
        private var lastBlurGeneration = 0
        private var originalHeroBackground: Drawable? = null
        private var enhancedHeroDrawable: BookDetailHeroBlur.EnhancedHeroDrawable? = null
        private var fallbackBitmap: WeakReference<Bitmap>? = null
        private var fallbackColor = Color.TRANSPARENT
        private var heroLayoutListener: View.OnLayoutChangeListener? = null
        private var topBar: TopBar? = null
        private var statusBarInset = 0
        private var lastBlurW = 0
        private var lastBlurH = 0

        private var bookId: String? = null
        private var coverEntry: BookCoverEntry? = null
        private var gloryTagName: String? = null
        private var officialTags: List<String> = emptyList()
        private var impressionTags: List<String> = emptyList()
        private var classicTagSection: View? = null

        fun currentBackdrop(): GlassTopBarBackdrop? = topBar?.backdrop

        fun bindTopLayout(topView: View) {
            val mainLay = findViewByName(topView, "mainlay") as? ViewGroup ?: return
            bindHeroLayout(mainLay)
        }

        private fun bindHeroLayout(mainLay: ViewGroup) {
            if (mainLayRef?.get() === mainLay) return
            releaseHero()
            fallbackBitmap = null
            mainLayRef = WeakReference(mainLay)
            hostDimOverlayRef = null
            for (index in 0 until mainLay.childCount) {
                val child = mainLay.getChildAt(index)
                if (child.javaClass == View::class.java && (child.background as? ColorDrawable)?.color == 0x99000000.toInt()) {
                    hostDimOverlayRef = WeakReference(child)
                    break
                }
            }
        }

        fun bindScrollHookIfNeeded(module: XposedModule) {
            val binding = scrollBinding ?: return
            val callback = runCatching { binding.resolve(activity) }.getOrNull() ?: return
            val featureId = "$TAG.scroll.${callback.method.declaringClass.name}.${callback.method.name}"
            XposedCompat.hookAfter(module, callback.method, featureId) { chain ->
                if (XposedCompat.isRetiring()) return@hookAfter
                val owner = runCatching { callback.owner.get(chain.thisObject) as? Activity }.getOrNull() ?: return@hookAfter
                val y = chain.args.getOrNull(0) as? Int ?: return@hookAfter
                pages[owner]?.onHostScrolled(y)
            }
        }

        fun updateBookMetadata(bookInfo: Any?) {
            if (bookInfo == null) return
            runCatching {
                bookId = bookInfo.javaClass.getMethod("getBook_id").invoke(bookInfo) as? String
            }
            runCatching {
                val glory = bookInfo.javaClass.getMethod("getGlory_tag").invoke(bookInfo)
                gloryTagName = glory?.javaClass?.getMethod("getTag_name")?.invoke(glory)
                    ?.toString()?.trim()?.takeIf(String::isNotEmpty)
            }
        }

        fun updateOfficialTags(names: List<String>) {
            officialTags = names
        }

        fun updateImpressionTags(names: List<String>) {
            impressionTags = names
            BookShieldFeature.observeImpressions(names)
        }

        fun refreshFromActivityFields() {
            if (bookId == null || gloryTagName == null) {
                runCatching {
                    val f = activity.javaClass.getDeclaredField("bookInfo").apply { isAccessible = true }
                    updateBookMetadata(f.get(activity))
                }
            }
            if (officialTags.isEmpty()) {
                runCatching {
                    val f = activity.javaClass.getDeclaredField("tagList").apply { isAccessible = true }
                    val list = f.get(activity) as? List<*>
                    val extracted = extractTagNames(list)
                    if (extracted.isNotEmpty()) officialTags = extracted
                }
            }
            if (impressionTags.isEmpty()) {
                runCatching {
                    val f = activity.javaClass.getDeclaredField("impression_list").apply { isAccessible = true }
                    val list = f.get(activity) as? List<*>
                    val extracted = extractTagNames(list)
                    if (extracted.isNotEmpty()) impressionTags = extracted
                }
            }
        }

        fun applyConfig(config: LibraryToolsConfig) {
            if (activity.isFinishing || activity.isDestroyed) return
            val host = coverHost
            if (config.originalCover && host != null) {
                val entry = coverEntry ?: BookCoverEntry(activity, host).also { coverEntry = it }
                entry.bind()
            } else {
                coverEntry?.close()
                coverEntry = null
            }
            if (config.bookDetailBlur) {
                enableBlurMode()
            } else {
                disableBlurMode()
            }
            if (config.classicBookDetailTags) {
                renderClassicTagSection()
            } else {
                removeClassicTagSection()
            }
        }

        fun applyEnhancedHero(targetView: View, sourceBitmap: Bitmap): Boolean {
            if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) return false
            if (targetView is ViewGroup) {
                bindHeroLayout(targetView)
                attachHeroLayoutListener(targetView)
            }
            if (topBar == null) statusBarInset = statusBarHeight()
            if (targetView.width <= 0 || targetView.height <= 0) {
                rawHeroBitmap = sourceBitmap
                return true
            }
            return renderHeroDrawable(targetView, sourceBitmap)
        }

        private fun Drawable?.heroBitmap(): Bitmap? = when (this) {
            is BitmapDrawable -> bitmap
            is ExpandedHeroDrawable -> bitmap
            else -> null
        }

        private fun updateHero(view: View) {
            if (view.width <= 0 || view.height <= 0) return
            // 缓存命中时宿主可能在测量前直接设置封面，状态栏随后也可能包装该背景。
            val background = view.background.heroBitmap()
            val source = background?.takeUnless { it === enhancedHeroDrawable?.bitmap } ?: rawHeroBitmap ?: return
            renderHeroDrawable(view, source)
        }

        private fun renderHeroDrawable(targetView: View, sourceBitmap: Bitmap): Boolean {
            if (sourceBitmap.isRecycled) return false
            val previous = enhancedHeroDrawable
            val ownsBackground = previous != null && targetView.background.heroBitmap() === previous.bitmap
            if (ownsBackground && rawHeroBitmap === sourceBitmap && lastBlurGeneration == sourceBitmap.generationId &&
                lastBlurW == targetView.width && lastBlurH == targetView.height && previous.statusBarInset == statusBarInset
            ) return true

            val built = if (sourceBitmap === fallbackBitmap?.get()) {
                // 同一页面重新启用时复用留在宿主背景上的小图，避免反复模糊、压暗。
                BookDetailHeroBlur.EnhancedHeroDrawable(activity.resources, sourceBitmap, fallbackColor, statusBarInset)
            } else {
                BookDetailHeroBlur.build(
                    resources = activity.resources,
                    source = sourceBitmap,
                    targetWidth = targetView.width,
                    targetHeight = targetView.height,
                    statusBarInset = statusBarInset,
                ) ?: return false
            }

            if (!ownsBackground) {
                // 状态栏重新捕获后会更换包装对象，恢复时只交还可被宿主独立使用的底图。
                originalHeroBackground = when (val background = targetView.background) {
                    is ExpandedHeroDrawable -> BitmapDrawable(targetView.resources, background.bitmap)
                    else -> background
                }
            }
            enhancedHeroDrawable = built
            rawHeroBitmap = sourceBitmap
            lastBlurGeneration = sourceBitmap.generationId
            lastBlurW = targetView.width
            lastBlurH = targetView.height
            targetView.background = built
            hideHostFlatDim()
            syncBackdropStatusBarExtension()
            ImmersiveStatusBarFeature.notifyDetailHeroUpdated(activity, targetView)
            return true
        }

        private fun enableBlurMode() {
            val decor = activity.window.decorView
            val titleLayout = findViewByName(decor, "titleLayout") as? ViewGroup ?: return
            val scrollView = findViewByName(decor, CiweiMaoIds.BOOK_DETAIL_SCROLL) ?: return
            val parent = titleLayout.parent as? ViewGroup ?: return
            val current = topBar
            if (current == null || current.titleLayout !== titleLayout || current.scrollView !== scrollView ||
                current.backdrop.parent !== parent
            ) {
                current?.close()
                val bar = TopBar(titleLayout, scrollView)
                topBar = bar
                parent.addView(bar.backdrop, parent.indexOfChild(titleLayout), copyTitleLayoutParams(titleLayout))
            }
            refreshTopBar()
            mainLayRef?.get()?.let { mainLay ->
                attachHeroLayoutListener(mainLay)
                updateHero(mainLay)
            }
        }

        private fun disableBlurMode() {
            val bar = topBar
            topBar = null
            bar?.close()
            releaseHero()
        }

        fun refreshTopBar() {
            val bar = topBar ?: return
            if (activity.isFinishing || activity.isDestroyed) return
            bar.refreshPalette()
            refreshStatusBarInset()
            bar.applyScroll(bar.scrollView.scrollY)
        }

        fun onHostScrolled(scrollY: Int) {
            val bar = topBar ?: return
            if (activity.isFinishing || activity.isDestroyed) return
            bar.applyScroll(scrollY)
        }

        private inner class TopBar(val titleLayout: ViewGroup, val scrollView: View) {
            private val title = findViewByName(titleLayout, "titleTv") as? TextView
            private val left = findViewByName(titleLayout, "leftIv") as? ImageView
            private val right = findViewByName(titleLayout, "rightIv") as? ImageView
            private val divider = findDividerView()
            private val titleOffset = dp(8).toFloat()
            private var titleColor = Color.WHITE
            private var titleBackground = Color.TRANSPARENT
            private var lastScrollY = Int.MIN_VALUE
            private var lastProgress = -1f
            private var iconColor = Color.TRANSPARENT
            private var iconFilter: PorterDuffColorFilter? = null
            val backdrop = GlassTopBarBackdrop(activity, scrollView) { error ->
                ModuleFileLogger.w(TAG, "Detail top bar live blur fallback", error)
            }.apply {
                tag = TOP_BAR_BLUR_TAG
                onBackdropUpdated = { ImmersiveStatusBarFeature.invalidateDetailHeader(activity) }
                setOnApplyWindowInsetsListener { _, insets ->
                    refreshStatusBarInset()
                    insets
                }
            }
            private val titleLayoutListener = View.OnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                val height = bottom - top
                if (height > 0 && backdrop.layoutParams.height != height) {
                    backdrop.layoutParams = backdrop.layoutParams.also { it.height = height }
                }
            }

            init {
                titleLayout.addOnLayoutChangeListener(titleLayoutListener)
            }

            fun refreshPalette() {
                val palette = HostSkinPalette.from(activity)
                titleColor = palette.titleText
                titleBackground = palette.titleBackground
                lastProgress = -1f
                backdrop.setPalette(palette.titleBackground, palette.divider, palette.night)
            }

            fun applyScroll(scrollY: Int) {
                if (lastScrollY != scrollY || lastProgress < 0f) {
                    lastScrollY = scrollY
                    val progress = BookDetailScrollProgress.compute(activity, scrollY)
                    if (progress != lastProgress) {
                        lastProgress = progress
                        applyTransition(progress)
                    }
                }
                // 371 在 computeScroll 中反复写回背景、书名和分隔线，同一 scrollY 也需校正宿主改动。
                if ((titleLayout.background as? ColorDrawable)?.color != Color.TRANSPARENT) {
                    titleLayout.setBackgroundColor(Color.TRANSPARENT)
                }
                // 保留宿主已设的 GONE，避免每帧跨过 GONE 边界触发 requestLayout。
                if (divider?.visibility == View.VISIBLE) divider.visibility = View.INVISIBLE
                title?.let {
                    if (it.alpha > 0f) {
                        if (it.visibility != View.VISIBLE) it.visibility = View.VISIBLE
                        if (it.currentTextColor != titleColor) it.setTextColor(titleColor)
                    } else if (it.visibility == View.VISIBLE) {
                        it.visibility = View.INVISIBLE
                    }
                }
                if (left != null && left.colorFilter !== iconFilter) left.colorFilter = iconFilter
                if (right != null && right.colorFilter !== iconFilter) right.colorFilter = iconFilter
            }

            private fun applyTransition(progress: Float) {
                backdrop.setProgress(progress)
                title?.let {
                    val fraction = ((progress - 0.65f) / 0.35f).coerceIn(0f, 1f)
                    val alpha = if (fraction <= 0.01f) 0f else fraction
                    if (it.alpha != alpha) it.alpha = alpha
                    val offset = (1f - alpha) * titleOffset
                    if (it.translationY != offset) it.translationY = offset
                }
                val color = blendArgb(Color.WHITE, titleColor, progress)
                if (iconFilter == null || iconColor != color) {
                    iconColor = color
                    iconFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
                }
            }

            fun close() {
                titleLayout.removeOnLayoutChangeListener(titleLayoutListener)
                backdrop.setOnApplyWindowInsetsListener(null)
                backdrop.close()
                (backdrop.parent as? ViewGroup)?.removeView(backdrop)
                if (left?.colorFilter === iconFilter) left?.clearColorFilter()
                if (right?.colorFilter === iconFilter) right?.clearColorFilter()
                val collapsed = scrollView.scrollY >= dp(48)
                val hostVisibility = if (collapsed) View.VISIBLE else View.GONE
                divider?.visibility = hostVisibility
                title?.apply {
                    alpha = 1f
                    translationY = 0f
                    visibility = hostVisibility
                }
                titleLayout.setBackgroundColor(if (collapsed) titleBackground else Color.TRANSPARENT)
            }
        }

        /** 按旧版书籍详情页的位置（目录正下方）与样式（作品标签 + 更多 > + 多行圆角描边胶囊）渲染旧版标签入口。 */
        fun renderClassicTagSection() {
            val layMark = findViewByName(activity.window.decorView, "lay_mark") ?: return
            val parent = layMark.parent as? LinearLayout ?: return
            removeClassicTagSectionFrom(parent)

            val pills = buildClassicPills()
            if (pills.isEmpty()) return

            val palette = HostSkinPalette.from(activity)
            val night = palette.night

            // 头部 48dp 行，与「目录」「作品印象」完全对齐
            val header = RelativeLayout(activity).apply {
                setBackgroundColor(palette.rowBackground)
                isClickable = true
                isFocusable = true
                setOnClickListener { openBookTagMore() }

                val title = TextView(activity).apply {
                    text = "作品标签"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setTextColor(palette.primaryText)
                    includeFontPadding = false
                }
                addView(title, RelativeLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    addRule(RelativeLayout.CENTER_VERTICAL)
                    marginStart = dp(16)
                })

                val arrowId = View.generateViewId()
                val arrow = ImageView(activity).apply {
                    id = arrowId
                    val hostGo = activity.resources.getIdentifier("icon_general_go", "drawable", activity.packageName)
                    if (hostGo != 0) {
                        setImageResource(hostGo)
                    } else {
                        setImageDrawable(ChevronRightDrawable(palette.secondaryText, dp(12)))
                    }
                }
                addView(arrow, RelativeLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    addRule(RelativeLayout.ALIGN_PARENT_END)
                    addRule(RelativeLayout.CENTER_VERTICAL)
                    marginEnd = dp(16)
                })

                val more = TextView(activity).apply {
                    text = "更多"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(palette.secondaryText)
                    includeFontPadding = false
                }
                addView(more, RelativeLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    addRule(RelativeLayout.START_OF, arrowId)
                    addRule(RelativeLayout.CENTER_VERTICAL)
                    marginEnd = dp(8)
                })
            }

            // 自动换行圆角胶囊流式布局（对齐旧版「作品标签」）
            val flow = FlowTagLayout(activity, horizontalGap = dp(10), verticalGap = dp(10)).apply {
                setBackgroundColor(palette.rowBackground)
                setPadding(dp(16), dp(2), dp(16), dp(16))
            }

            for (pill in pills) {
                val strokeColor = when (pill.kind) {
                    PillKind.GLORY -> if (night) 0xFFBBBBBB.toInt() else 0xFF333333.toInt()
                    PillKind.OFFICIAL -> if (night) 0xFFD6AA42.toInt() else 0xFFE5B53B.toInt()
                    PillKind.IMPRESSION -> if (night) 0xFFD07D77.toInt() else 0xFFE38E88.toInt()
                }
                val textColor = when (pill.kind) {
                    PillKind.GLORY -> palette.primaryText
                    PillKind.OFFICIAL -> if (night) 0xFFE0B856.toInt() else 0xFFD9A326.toInt()
                    PillKind.IMPRESSION -> if (night) 0xFFE08C86.toInt() else 0xFFD4746E.toInt()
                }
                val ripple = HostActionUi.withAlpha(strokeColor, 0x26)
                val pillBg = HostActionUi.ripplePillDrawable(
                    fillColor = palette.rowBackground,
                    rippleColor = ripple,
                    radiusPx = dp(14).toFloat(),
                    strokeColor = strokeColor,
                    strokeWidthPx = dp(1).coerceAtLeast(1),
                )

                val itemView: View = if (pill.kind == PillKind.GLORY) {
                    LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                        background = pillBg
                        setPadding(dp(11), 0, dp(12), 0)
                        isClickable = true
                        isFocusable = true
                        addView(ImageView(activity).apply {
                            setImageDrawable(TrophyGlyphDrawable(textColor, dp(13)))
                            scaleType = ImageView.ScaleType.CENTER
                        }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(4) })
                        addView(TextView(activity).apply {
                            text = pill.name
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                            setTextColor(textColor)
                            typeface = Typeface.DEFAULT_BOLD
                            setSingleLine()
                            includeFontPadding = false
                        })
                        setOnClickListener { openClassicTagPage(pill.name) }
                    }
                } else {
                    TextView(activity).apply {
                        text = pill.name
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setTextColor(textColor)
                        gravity = Gravity.CENTER
                        setSingleLine()
                        ellipsize = TextUtils.TruncateAt.END
                        includeFontPadding = false
                        background = pillBg
                        setPadding(dp(12), 0, dp(12), 0)
                        isClickable = true
                        isFocusable = true
                        setOnClickListener { openClassicTagPage(pill.name) }
                    }
                }
                itemView.contentDescription = "在旧版标签页打开「${pill.name}」"
                flow.addView(itemView, ViewGroup.LayoutParams(WRAP_CONTENT, dp(28)))
            }

            val section = LinearLayout(activity).apply {
                tag = CLASSIC_TAG_SECTION
                orientation = LinearLayout.VERTICAL
                addView(header, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
                addView(flow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                // 底部 9dp 区块分隔条，与宿主「作品印象」「目录」保持一致
                addView(View(activity).apply {
                    setBackgroundColor(palette.mainBackground)
                }, LinearLayout.LayoutParams(MATCH_PARENT, dp(9)))
            }

            val insertIndex = parent.indexOfChild(layMark).coerceIn(0, parent.childCount)
            parent.addView(section, insertIndex, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            classicTagSection = section
        }

        private fun buildClassicPills(): List<TagPill> {
            val seen = linkedSetOf<String>()
            val result = mutableListOf<TagPill>()
            gloryTagName?.takeIf { seen.add(it) }?.let {
                result.add(TagPill(it, PillKind.GLORY))
            }
            for (tag in officialTags) {
                if (seen.add(tag)) result.add(TagPill(tag, PillKind.OFFICIAL))
            }
            var impCount = 0
            for (imp in impressionTags) {
                if (impCount >= 8) break
                if (seen.add(imp)) {
                    result.add(TagPill(imp, PillKind.IMPRESSION))
                    impCount++
                }
            }
            return result
        }

        private fun openClassicTagPage(tagName: String) {
            if (XposedCompat.isRetiring() || activity.isFinishing || activity.isDestroyed) return
            val intent = Intent().setClassName(activity, LibraryActionsHost.SEARCH_RESULT)
                .putExtra("from", "作品标签")
                .putExtra("frompage", "书籍详情")
                .putExtra("tag", tagName)
                .putExtra(LibraryActionsHost.EXTRA_MODULE_TAG_SEARCH, true)
            runCatching { activity.startActivity(intent) }
                .onFailure {
                    ModuleFileLogger.w(TAG, "Cannot open classic tag page for $tagName", it)
                    Toast.makeText(activity, "无法打开旧版标签页", Toast.LENGTH_SHORT).show()
                }
        }

        private fun openBookTagMore() {
            if (XposedCompat.isRetiring() || activity.isFinishing || activity.isDestroyed) return
            val id = bookId?.takeIf { it.isNotBlank() } ?: run {
                findViewByName(activity.window.decorView, "rl_mark")?.performClick()
                return
            }
            val intent = Intent().setClassName(activity, BOOK_TAG_ACTIVITY)
                .putExtra("bookid", id)
                .putExtra("from", "书籍详情页")
            runCatching { activity.startActivity(intent) }
                .onFailure { findViewByName(activity.window.decorView, "rl_mark")?.performClick() }
        }

        private fun removeClassicTagSection() {
            classicTagSection?.let { (it.parent as? ViewGroup)?.removeView(it) }
            classicTagSection = null
        }

        private fun removeClassicTagSectionFrom(container: ViewGroup) {
            removeClassicTagSection()
            for (i in container.childCount - 1 downTo 0) {
                if (container.getChildAt(i)?.tag == CLASSIC_TAG_SECTION) {
                    container.removeViewAt(i)
                }
            }
        }

        private fun attachHeroLayoutListener(mainLay: View) {
            if (heroLayoutListener != null) return
            val listener = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                if (!XposedCompat.isRetiring() && topBar != null) updateHero(view)
            }
            heroLayoutListener = listener
            mainLay.addOnLayoutChangeListener(listener)
        }

        private fun releaseHero() {
            val mainLay = mainLayRef?.get()
            heroLayoutListener?.let { mainLay?.removeOnLayoutChangeListener(it) }
            heroLayoutListener = null
            restoreHostFlatDim()
            val hero = enhancedHeroDrawable
            if (mainLay != null && hero != null && mainLay.background.heroBitmap() === hero.bitmap) {
                // 首图拦截时宿主可能尚无背景，保留已显示的小图并解除对模块 Drawable 的引用。
                mainLay.background = originalHeroBackground ?: run {
                    fallbackBitmap = WeakReference(hero.bitmap)
                    fallbackColor = hero.atmosphereColor
                    BitmapDrawable(mainLay.resources, hero.bitmap)
                }
            }
            enhancedHeroDrawable = null
            originalHeroBackground = null
            rawHeroBitmap = null
            syncBackdropStatusBarExtension()
        }

        private fun hideHostFlatDim() {
            val dim = hostDimOverlayRef?.get() ?: return
            if (hostDimOriginalVisibility == null) hostDimOriginalVisibility = dim.visibility
            if (dim.visibility != View.GONE) dim.visibility = View.GONE
        }

        private fun restoreHostFlatDim() {
            val orig = hostDimOriginalVisibility ?: return
            hostDimOverlayRef?.get()?.visibility = orig
            hostDimOriginalVisibility = null
        }

        private fun refreshStatusBarInset() {
            val inset = statusBarHeight()
            if (inset != statusBarInset) {
                statusBarInset = inset
                // Insets 分发期间只同步切片高度，按新尺寸生成头图和通知状态栏留到布局后。
                if (enhancedHeroDrawable != null) mainLayRef?.get()?.requestLayout()
            }
            syncBackdropStatusBarExtension()
        }

        private fun syncBackdropStatusBarExtension() {
            val hero = enhancedHeroDrawable
            topBar?.backdrop?.setStatusBarExtension(
                heightPx = statusBarInset,
                heroAtmosphereColor = hero?.atmosphereColor ?: Color.TRANSPARENT,
                heroBackdrop = hero,
            )
        }

        private fun copyTitleLayoutParams(titleLayout: View): ViewGroup.LayoutParams {
            val h = titleLayout.height.takeIf { it > 0 } ?: dp(44)
            return when (val src = titleLayout.layoutParams) {
                is RelativeLayout.LayoutParams -> RelativeLayout.LayoutParams(MATCH_PARENT, h).apply {
                    addRule(RelativeLayout.ALIGN_PARENT_TOP)
                    topMargin = src.topMargin
                }
                else -> ViewGroup.LayoutParams(MATCH_PARENT, h)
            }
        }

        private fun findDividerView(): View? = runCatching {
            val field = activity.javaClass.getDeclaredField("divierView").apply { isAccessible = true }
            field.get(activity) as? View
        }.getOrNull()

        private fun findViewByName(root: View, name: String): View? {
            val id = activity.resources.getIdentifier(name, "id", activity.packageName)
            return if (id != 0) root.findViewById(id) else null
        }

        private fun statusBarHeight(): Int {
            if (!StatusBarConfigStore.readLocal(activity).enabled) return 0
            return StatusBarWindowController.statusBarHeight(activity.window.decorView)
        }

        private fun blendArgb(start: Int, end: Int, fraction: Float): Int {
            val f = fraction.coerceIn(0f, 1f)
            val a = (Color.alpha(start) + (Color.alpha(end) - Color.alpha(start)) * f).roundToInt()
            val r = (Color.red(start) + (Color.red(end) - Color.red(start)) * f).roundToInt()
            val g = (Color.green(start) + (Color.green(end) - Color.green(start)) * f).roundToInt()
            val b = (Color.blue(start) + (Color.blue(end) - Color.blue(start)) * f).roundToInt()
            return Color.argb(a, r, g, b)
        }

        private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).roundToInt()

        fun close() {
            coverEntry?.close()
            coverEntry = null
            disableBlurMode()
            removeClassicTagSection()
            mainLayRef = null
            hostDimOverlayRef = null
        }
    }

    /** 轻量多行自动换行流式布局，用于复刻旧版「作品标签」胶囊排版。 */
    private class FlowTagLayout(
        context: android.content.Context,
        private val horizontalGap: Int,
        private val verticalGap: Int,
    ) : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxWidth = MeasureSpec.getSize(widthMeasureSpec)
            val available = (maxWidth - paddingLeft - paddingRight).coerceAtLeast(1)
            var x = 0
            var y = 0
            var rowHeight = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                val lp = child.layoutParams
                val childWSpec = MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST)
                val childHSpec = if (lp.height > 0) {
                    MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
                } else {
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                }
                child.measure(childWSpec, childHSpec)
                val cw = child.measuredWidth
                val ch = child.measuredHeight
                if (x > 0 && x + cw > available) {
                    x = 0
                    y += rowHeight + verticalGap
                    rowHeight = 0
                }
                x += cw + horizontalGap
                rowHeight = max(rowHeight, ch)
            }
            val totalHeight = paddingTop + paddingBottom + y + rowHeight
            setMeasuredDimension(maxWidth, resolveSize(totalHeight, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val available = (r - l - paddingLeft - paddingRight).coerceAtLeast(1)
            var x = paddingLeft
            var y = paddingTop
            var rowHeight = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                val cw = child.measuredWidth
                val ch = child.measuredHeight
                if (x > paddingLeft && x - paddingLeft + cw > available) {
                    x = paddingLeft
                    y += rowHeight + verticalGap
                    rowHeight = 0
                }
                child.layout(x, y, x + cw, y + ch)
                x += cw + horizontalGap
                rowHeight = max(rowHeight, ch)
            }
        }
    }

    /** 极简矢量奖杯图标（对应旧版「🏆 精品」胶囊）。 */
    private class TrophyGlyphDrawable(color: Int, private val sizePx: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val cupRect = RectF()
        private val path = Path()

        override fun draw(canvas: Canvas) {
            val s = min(bounds.width(), bounds.height()).toFloat()
            if (s <= 0f) return
            val cx = bounds.exactCenterX()
            val top = bounds.top + s * 0.14f
            paint.strokeWidth = (s * 0.10f).coerceAtLeast(1.8f)
            cupRect.set(cx - s * 0.24f, top, cx + s * 0.24f, top + s * 0.44f)
            canvas.drawRoundRect(cupRect, s * 0.14f, s * 0.14f, paint)
            path.reset()
            path.moveTo(cx, top + s * 0.44f)
            path.lineTo(cx, top + s * 0.66f)
            path.moveTo(cx - s * 0.18f, top + s * 0.68f)
            path.lineTo(cx + s * 0.18f, top + s * 0.68f)
            canvas.drawPath(path, paint)
        }

        override fun getIntrinsicWidth(): Int = sizePx
        override fun getIntrinsicHeight(): Int = sizePx
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
        @Deprecated("Deprecated in Android") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class ChevronRightDrawable(color: Int, private val sizePx: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        override fun draw(canvas: Canvas) {
            val s = min(bounds.width(), bounds.height()).toFloat()
            if (s <= 0f) return
            val cx = bounds.exactCenterX()
            val cy = bounds.exactCenterY()
            paint.strokeWidth = (s * 0.12f).coerceAtLeast(1.8f)
            path.reset()
            path.moveTo(cx - s * 0.16f, cy - s * 0.30f)
            path.lineTo(cx + s * 0.16f, cy)
            path.lineTo(cx - s * 0.16f, cy + s * 0.30f)
            canvas.drawPath(path, paint)
        }

        override fun getIntrinsicWidth(): Int = sizePx
        override fun getIntrinsicHeight(): Int = sizePx
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
        @Deprecated("Deprecated in Android") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
