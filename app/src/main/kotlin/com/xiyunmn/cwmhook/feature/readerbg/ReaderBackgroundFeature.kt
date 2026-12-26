package com.xiyunmn.cwmhook.feature.readerbg

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.core.FeatureHooks
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import com.xiyunmn.cwmhook.feature.statusbar.ImmersiveStatusBarFeature
import com.xiyunmn.cwmhook.feature.statusbar.StatusBarReaderBackdrop
import com.xiyunmn.cwmhook.feature.statusbar.StatusBarSceneResolver
import com.xiyunmn.cwmhook.feature.statusbar.StatusBarWindowController
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoIds
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.host.ReaderPurchaseHost
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.IdentityHashMap
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 自定义阅读背景（2.9.371 全模式 + 日夜双独立槽位）：
 * - PageUtil.config / setColorStyle：覆写正文色、辅助色、分隔线与代表底色；
 * - ReaderActivity4.initReadView：按可见阅读控件的实际窗口坐标共享正文与状态栏背景；
 * - PageScrollView.setBg：连续滚动模式仅显示正文区域；
 * - PageView.drawView：翻页模式预绘背景图并临时透明化清底色；
 * - ReaderTextSettingLayout.dgInit：在阅读设置栏背景行末尾注入「自定义」入口，呼出速选抽屉并可直达全屏管理页。
 */
object ReaderBackgroundFeature {
    private const val TAG = "CWMHook.ReaderBg"
    private const val PAGE_VIEW_CLASS = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.page2.views.PageView"
    private const val PAGE_SCROLL_CLASS = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.page2.views.PageScrollView"
    private const val PAGE_CLASS = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.page.Page"
    private const val CUSTOM_ENTRY_TAG = "cwmhook_reader_bg_entry"

    /** 由 app/ModuleSettingsFeature 注册，供阅读页速选抽屉直达全屏管理页而不违反 feature -> ui 架构隔离。 */
    @Volatile
    var onOpenFullManager: ((Activity, Boolean) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val readers = IdentityHashMap<Activity, ReaderBinding>()
    private val settingButtons = WeakHashMap<View, Boolean>()
    private val openSheets = WeakHashMap<Activity, ReaderBackgroundQuickSheet>()

    @Volatile private var pageUtilGetIns: Method? = null
    @Volatile private var pageUtilGetStyle: Method? = null
    @Volatile private var pageUtilSetStyle: Method? = null
    @Volatile private var bgColorField: Field? = null
    @Volatile private var textColorField: Field? = null
    @Volatile private var textColorLightField: Field? = null
    @Volatile private var lineColorField: Field? = null
    @Volatile private var smallBadgeColorField: Field? = null
    private var pageDraw: Method? = null
    private var currentPage: Method? = null
    private var currentBitmap: Field? = null
    private var nextBitmap: Field? = null
    private var scrollSetBg: Method? = null
    private var scrollList: Field? = null
    private var fixedPurchase: ReaderPurchaseHost.Fixed? = null

    fun install(module: XposedModule, classLoader: ClassLoader) {
        ModuleFilePicker.install(module)

        val destroy = Activity::class.java.getDeclaredMethod("onDestroy")
        XposedCompat.hookAfter(module, destroy, "$TAG.destroy") { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            readers.remove(activity)?.release()
            openSheets.remove(activity)?.dismiss()
        }

        val pageUtil = XposedCompat.findClassOrNull(CiweiMaoClasses.READER_PAGE_UTIL, classLoader)
        if (pageUtil != null) {
            pageUtilGetIns = runCatching { pageUtil.getDeclaredMethod("getIns") }.getOrNull()
            pageUtilGetStyle = runCatching { pageUtil.getDeclaredMethod("getColorStyle", Context::class.java) }.getOrNull()
                ?: runCatching { pageUtil.getDeclaredMethod("getColorStyle", Activity::class.java) }.getOrNull()
            pageUtilSetStyle = runCatching {
                pageUtil.getDeclaredMethod("setColorStyle", Activity::class.java, Int::class.javaPrimitiveType)
            }.getOrNull()
            bgColorField = field(pageUtil, "backgroundColor")
            textColorField = field(pageUtil, "textColor")
            textColorLightField = field(pageUtil, "textColorLight")
            lineColorField = field(pageUtil, "lineColor")
            smallBadgeColorField = field(pageUtil, "smallBadgeColor")

            var colorHooksOk = false
            pageUtilSetStyle?.let { m ->
                if (XposedCompat.hookAfter(module, m, "$TAG.PageUtil.setColorStyle") { chain ->
                        val activity = chain.args.getOrNull(0) as? Activity ?: return@hookAfter
                        applyColorsToPageUtil(activity, chain.thisObject)
                    }
                ) colorHooksOk = true
            }
            pageUtil.declaredMethods.filter { it.name == "config" }.forEach { m ->
                if (XposedCompat.hookAfter(module, m, "$TAG.PageUtil.config.${m.parameterCount}") { chain ->
                        val activity = chain.args.firstOrNull { it is Activity } as? Activity ?: return@hookAfter
                        applyColorsToPageUtil(activity, chain.thisObject)
                    }
                ) colorHooksOk = true
            }
            if (colorHooksOk) {
                HookDiagnostics.resolved("阅读背景·配色")
            } else {
                HookDiagnostics.unavailable("阅读背景·配色", "PageUtil.setColorStyle/config 未找到")
            }
        }

        val scrollClass = XposedCompat.findClassOrNull(PAGE_SCROLL_CLASS, classLoader)
        if (scrollClass != null) {
            scrollList = field(scrollClass, "lv")
            runCatching { scrollClass.getDeclaredMethod("setBg") }.getOrNull()?.let { setBg ->
                scrollSetBg = setBg
                HookDiagnostics.resolved("阅读背景·滚动模式")
                XposedCompat.hookAfter(module, setBg, "$TAG.PageScrollView.setBg") { chain ->
                    val view = chain.thisObject as? View ?: return@hookAfter
                    val activity = findActivity(view.context) ?: return@hookAfter
                    readers[activity]?.applyScrollImage(view)
                }
            }
        }

        val pvClass = XposedCompat.findClassOrNull(PAGE_VIEW_CLASS, classLoader)
        val pClass = XposedCompat.findClassOrNull(PAGE_CLASS, classLoader)
        if (pvClass != null) {
            currentBitmap = field(pvClass, "mCurPageBitmap")
            nextBitmap = field(pvClass, "mNextPageBitmap")
            if (pClass != null) {
                runCatching { pvClass.getDeclaredMethod("drawView", Bitmap::class.java, pClass) }.getOrNull()?.let { m ->
                    pageDraw = m
                    HookDiagnostics.resolved("阅读背景·翻页模式")
                    XposedCompat.interceptProtective(module, m, "$TAG.PageView.drawView") { chain ->
                        interceptPageBitmapDraw(chain.thisObject as? View, chain.getArg(0) as? Bitmap, chain.getArg(1)) {
                            chain.proceed()
                        }
                    }
                }
            }
        }

        val readerClass = XposedCompat.findClassOrNull(CiweiMaoClasses.READER_ACTIVITY, classLoader)
        if (readerClass != null) {
            installPurchaseColors(module, classLoader)
            currentPage = runCatching { readerClass.getDeclaredMethod("getCurPage").apply { isAccessible = true } }.getOrNull()
            val init = runCatching { readerClass.getDeclaredMethod("initReadView") }.getOrNull()
            if (init != null && XposedCompat.hookAfter(module, init, "$TAG.ReaderActivity4.initReadView") { chain ->
                    (chain.thisObject as? Activity)?.let(::bindReader)
                }
            ) HookDiagnostics.resolved("阅读背景·窗口")
            else HookDiagnostics.unavailable("阅读背景·窗口", "ReaderActivity4.initReadView 缺失或安装失败")
        }

        val settingClass = XposedCompat.findClassOrNull(CiweiMaoClasses.READER_TEXT_SETTING_LAYOUT, classLoader)
        if (settingClass != null) {
            runCatching { settingClass.getDeclaredMethod("dgInit") }.getOrNull()?.let { dgInit ->
                HookDiagnostics.resolved("阅读背景·阅读设置入口")
                XposedCompat.hookAfter(module, dgInit, "$TAG.ReaderTextSetting.dgInit") { chain ->
                    val layout = chain.thisObject as? ViewGroup ?: return@hookAfter
                    val activity = findActivity(layout.context) ?: return@hookAfter
                    injectReaderSettingEntry(activity, layout)
                }
            }
        }
    }

    private fun installPurchaseColors(module: XposedModule, loader: ClassLoader) {
        val host = ReaderPurchaseHost(loader)
        val hooks = FeatureHooks(module, TAG)
        hooks.target("翻页订阅面板") {
            val fixed = ReaderPurchaseHost.Fixed(host)
            fixedPurchase = fixed
            hooks.after(fixed.setColors, "purchase.colors") { chain ->
                val reader = readers[chain.thisObject as? Activity ?: return@after] ?: return@after
                if (reader.preset != null) reader.refreshPurchase()
            }
            hooks.after(fixed.show, "purchase.show") { chain ->
                val reader = readers[chain.thisObject as? Activity ?: return@after] ?: return@after
                if (reader.preset != null && reader.page.visibility == View.VISIBLE) reader.purchases.waitForPage(fixed)
            }
        }
        hooks.target("滚动订阅面板") {
            val item = ReaderPurchaseHost.Scrolling(host)
            hooks.after(item.bind, "purchase.item") { chain ->
                val reader = readers[chain.getArg(1) as? Activity ?: return@after] ?: return@after
                val preset = reader.preset ?: return@after
                val root = item.root(chain.thisObject ?: return@after) ?: return@after
                reader.purchases.bindItem(root, preset)
            }
        }
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        install(module, classLoader)
    }

    fun applyRuntimeConfig(context: Context, saved: ReaderBackgroundConfig? = null) {
        if (context is Activity && saved != null) openSheets[context]?.applySavedConfig(saved)
        if (resolveActivePreset(context)?.type != ReaderBgType.IMAGE) ReaderBackgroundRenderer.clear()
        readers.values.toList().forEach { it.refresh() }
        settingButtons.keys.toList().forEach { btn ->
            runCatching { updateEntryButtonStyle(btn) }
        }
    }

    fun prepareForHotReload() {
        main.removeCallbacksAndMessages(null)
        openSheets.values.toList().forEach { runCatching { it.dismiss() } }
        openSheets.clear()
        settingButtons.keys.toList().forEach { btn ->
            runCatching { (btn.parent as? ViewGroup)?.removeView(btn) }
        }
        settingButtons.clear()
        readers.values.forEach { it.release() }
        readers.clear()
        onOpenFullManager = null
        ReaderBackgroundRenderer.release()
    }

    /** 371 retains the reader and its page buffers across an API 102 reload. */
    internal fun restoreReader(activity: Activity) {
        if (activity.isDestroyed || activity.isFinishing || XposedCompat.isRetiring()) return
        runCatching {
            bindReader(activity)
            injectReaderSettingEntry(activity, activity.window.decorView)
        }.onFailure { ModuleFileLogger.w(TAG, "Cannot rebind reader after reload", it) }
    }

    private fun bindReader(activity: Activity) {
        val root = StatusBarSceneResolver.find(activity.window.decorView, CiweiMaoIds.READER_CONTENT) as? ViewGroup ?: return
        val children = (0 until root.childCount).map(root::getChildAt)
        val page = children.singleOrNull { it.javaClass.name == PAGE_VIEW_CLASS } ?: return
        val scroll = children.singleOrNull { it.javaClass.name == PAGE_SCROLL_CLASS } ?: return
        readers.remove(activity)?.release()
        val binding = ReaderBinding(activity, page, scroll)
        readers[activity] = binding
        binding.refresh()
    }

    private fun resolveActivePreset(context: Context): ReaderBgPreset? {
        if (XposedCompat.isRetiring()) return null
        val config = ReaderBackgroundConfigStore.readLocal(context)
        if (!config.enabled) return null
        return config.activePresetFor(HostSkinResolver.currentSkinKey(context) == "night")
    }

    private fun refreshPalette(activity: Activity, preset: ReaderBgPreset?) {
        runCatching {
            val ins = pageUtilGetIns?.invoke(null) ?: return
            if (preset != null) {
                writeColors(ins, preset)
            } else {
                val style = pageUtilGetStyle?.invoke(ins, activity) as? Int ?: return
                pageUtilSetStyle?.invoke(ins, activity, style)
            }
        }.onFailure { ModuleFileLogger.w(TAG, "Cannot refresh PageUtil colors", it) }
    }

    private fun applyColorsToPageUtil(activity: Activity, pageUtilInstance: Any?) {
        val ins = pageUtilInstance ?: return
        val preset = resolveActivePreset(activity)
        if (preset != null) writeColors(ins, preset)
        val onMain = Looper.myLooper() == Looper.getMainLooper()
        // PageUtil.config can run in the host chapter worker. Re-read the current selection
        // on the main thread instead of publishing a stale crop from that worker.
        if (onMain && readers[activity]?.preset == preset) return
        main.post {
            if (!XposedCompat.isRetiring()) readers[activity]?.refresh()
        }
    }

    private fun writeColors(ins: Any, preset: ReaderBgPreset) {
        runCatching {
            bgColorField?.setInt(ins, ReaderBackgroundRenderer.representativeColor(preset))
            textColorField?.setInt(ins, preset.textColor)
            textColorLightField?.setInt(ins, preset.secondaryTextColor)
            lineColorField?.setInt(ins, HostActionUi.withAlpha(preset.secondaryTextColor, 0x45))
            smallBadgeColorField?.setInt(ins, HostActionUi.withAlpha(preset.secondaryTextColor, 0x26))
        }.onFailure { ModuleFileLogger.w(TAG, "Cannot write PageUtil colors", it) }
    }

    private class ReaderBinding(
        private val activity: Activity,
        val page: View,
        private val scroll: View,
    ) : ViewTreeObserver.OnGlobalLayoutListener {
        private val decor = activity.window.decorView
        private var observer: ViewTreeObserver? = null
        private val position = IntArray(2)
        private val windowSize = Point()
        private var decorWidth = 0
        private var decorHeight = 0
        private var pageArea = Rect()
        private var visiblePage: View? = null
        private var scrollImage: StatusBarReaderBackdrop.ScrollBackground? = null
        val purchases = ReaderPurchasePanels(activity)
        val pages = WeakHashMap<Bitmap, Any>()
        var preset: ReaderBgPreset? = null
            private set
        var backdrop: StatusBarReaderBackdrop? = null
            private set

        override fun onGlobalLayout() = refresh()

        fun refresh() {
            if (XposedCompat.isRetiring() || activity.isDestroyed || activity.isFinishing) return
            runCatching {
                val enabled = ReaderBackgroundConfigStore.readLocal(activity).enabled
                if (enabled && observer == null) {
                    observer = decor.viewTreeObserver.also { it.addOnGlobalLayoutListener(this) }
                } else if (!enabled) {
                    stopObserving()
                }
                update(resolveActivePreset(activity))
            }.onFailure { ModuleFileLogger.w(TAG, "Cannot refresh reader background", it) }
        }

        private fun updateWindowSize() {
            if (decorWidth == decor.width && decorHeight == decor.height) return
            readerWindowSize(activity, windowSize)
            decorWidth = decor.width
            decorHeight = decor.height
        }

        private fun update(next: ReaderBgPreset?) {
            if (next == null && backdrop == null) return
            val view = if (scroll.visibility == View.VISIBLE) scroll else page
            if (next != null && (!view.isAttachedToWindow || !view.isLaidOut || view.width <= 0 || view.height <= 0)) return
            view.getLocationInWindow(position)
            val left = position[0].coerceAtLeast(0)
            val top = position[1].coerceAtLeast(0)
            updateWindowSize()
            if (next != null && (windowSize.x <= left || windowSize.y <= top)) return
            val sameWindow = pageArea.right == windowSize.x && pageArea.bottom == windowSize.y
            val presetChanged = next != preset
            val modeChanged = view !== visiblePage
            if (!presetChanged && !modeChanged && sameWindow && pageArea.left == left && pageArea.top == top) {
                // 宿主可能单独重置滚动背景，布局和配置此时都没有变化。
                if (view === scroll && scroll.background !== scrollImage) applyScrollImage(scroll)
                return
            }

            // 系统栏移动时复用本窗口的整图，只更新正文与顶栏的分界。
            val area = Rect(left, top, windowSize.x, windowSize.y)
            val current = backdrop
            val background = when {
                next == null -> null
                !presetChanged && sameWindow && current != null ->
                    current.reposition(area, StatusBarWindowController.statusBarHeight(decor))
                else -> {
                    val image = if (next.type == ReaderBgType.IMAGE) {
                        ReaderBackgroundRenderer.resolveBitmap(next, windowSize.x, windowSize.y)
                    } else null
                    StatusBarReaderBackdrop(
                        ReaderBackgroundRenderer.representativeColor(next), image, area,
                        StatusBarWindowController.statusBarHeight(decor),
                    )
                }
            }
            val scrolling = view === scroll
            val refreshTitle = scrolling && (modeChanged || next?.secondaryTextColor != preset?.secondaryTextColor)
            val refreshText = refreshTitle || (scrolling && next?.textColor != preset?.textColor)
            preset = next
            visiblePage = view
            pageArea = area
            backdrop = background
            if (presetChanged) refreshPalette(activity, next)
            refreshPurchase()

            // 371 的 setBg 会先写入纯色。图片移动时原位更新 Drawable，避免清底和重绑正文。
            val showImage = scrolling && background?.hasImage == true
            val restoreHost = !showImage && scrollImage != null && scroll.background === scrollImage
            if (!showImage) scrollImage = null
            if (refreshTitle || restoreHost || (scrolling && presetChanged && !showImage)) {
                runCatching { scrollSetBg?.invoke(scroll) }
                    .onFailure { ModuleFileLogger.w(TAG, "Cannot refresh PageScrollView", it) }
            }
            if (showImage) applyScrollImage(scroll)
            if (refreshText) refreshScrollRecycler(scroll)

            // 翻页图已经写入两个页缓冲，起点改变时需按新的区域重画。
            val redraw = view === page && (presetChanged || modeChanged || background?.hasImage == true)
            if (redraw || (next == null && pages.isNotEmpty())) {
                runCatching { redrawPageView() }
                    .onFailure { ModuleFileLogger.w(TAG, "Cannot redraw PageView", it) }
            }
            ImmersiveStatusBarFeature.readerBackgroundChanged(activity, background)
        }

        fun refreshPurchase() {
            purchases.update(fixedPurchase, preset, backdrop)
            if (preset != null && visiblePage === page) fixedPurchase?.let(purchases::waitForPage)
        }

        fun applyScrollImage(view: View) {
            if (view !== scroll || visiblePage !== scroll) return
            val background = backdrop?.takeIf { it.hasImage } ?: return
            val drawable = scrollImage ?: StatusBarReaderBackdrop.ScrollBackground(background).also { scrollImage = it }
            drawable.update(background)
            if (scroll.background !== drawable) scroll.background = drawable
        }

        private fun redrawPageView() {
            val draw = pageDraw ?: return
            // setPage(a, b) stores b as curPage. Static animations display b unless the
            // turn was cancelled. Preserve the actual Page argument of each buffer.
            val buffers = listOfNotNull(currentBitmap?.get(page) as? Bitmap, nextBitmap?.get(page) as? Bitmap)
            val fallback = if (buffers.any { it !in pages }) currentPage?.invoke(activity) else null
            for (bitmap in buffers) {
                if (bitmap.isRecycled) continue
                val content = pages[bitmap] ?: fallback
                if (content != null) draw.invoke(page, bitmap, content)
                else if (pages.isEmpty()) drawLoadingPage(bitmap)
            }
            page.invalidate()
        }

        // 两个初始缓冲在 initReadView 返回前就已填成纯色。不能再次调用 drawInit，
        // 它会重设宿主配色并把正文共用的 TextPaint 改成居中。
        private fun drawLoadingPage(bitmap: Bitmap) {
            val canvas = Canvas(bitmap)
            val background = backdrop
            val ink = if (background != null) {
                background.drawPage(canvas)
                preset?.textColor ?: return
            } else {
                val palette = pageUtilGetIns?.invoke(null) ?: return
                canvas.drawColor(bgColorField?.getInt(palette) ?: return)
                textColorField?.getInt(palette) ?: return
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ink
                textSize = 50f // 与 371 的 PageView.drawInit 相同，单位为 px。
                textAlign = Paint.Align.CENTER
            }
            val baseline = (bitmap.height - paint.ascent() - paint.descent()) / 2f
            canvas.drawText("加载中，请稍候...", bitmap.width / 2f, baseline, paint)
        }

        private fun stopObserving() {
            val previous = observer ?: return
            val tree = if (previous.isAlive) previous else decor.viewTreeObserver
            tree.removeOnGlobalLayoutListener(this)
            observer = null
        }

        fun release() {
            stopObserving()
            purchases.restore()
            if (scrollImage != null && scroll.background === scrollImage) {
                scroll.setBackgroundColor(backdrop?.color ?: Color.TRANSPARENT)
            }
        }
    }

    private fun interceptPageBitmapDraw(
        pageView: View?,
        target: Bitmap?,
        content: Any?,
        proceed: () -> Any?,
    ): Any? {
        if (pageView == null || target == null || target.isRecycled || Looper.myLooper() != Looper.getMainLooper()) {
            return proceed()
        }
        val activity = findActivity(pageView.context) ?: return proceed()
        val reader = readers[activity]?.takeIf { it.page === pageView } ?: return proceed()
        if (content == null) {
            reader.pages.remove(target)
            return proceed()
        }
        reader.pages[target] = content
        reader.purchases.pageReady()
        val background = reader.backdrop?.takeIf { it.hasImage } ?: return proceed()
        val ins = pageUtilGetIns?.invoke(null) ?: return proceed()
        val field = bgColorField ?: return proceed()
        val saved = field.getInt(ins)
        background.drawPage(Canvas(target))
        return try {
            field.setInt(ins, Color.TRANSPARENT)
            proceed()
        } finally {
            if (field.getInt(ins) == Color.TRANSPARENT) field.setInt(ins, saved)
        }
    }

    private fun refreshScrollRecycler(scroll: View) {
        runCatching {
            val list = scrollList?.get(scroll) ?: return
            val adapter = list.javaClass.getMethod("getAdapter").invoke(list) ?: return
            adapter.javaClass.getMethod("notifyDataSetChanged").invoke(adapter)
        }.onFailure { ModuleFileLogger.w(TAG, "Cannot refresh scrolling text colors", it) }
    }

    private fun injectReaderSettingEntry(activity: Activity, settingRoot: View) {
        if (XposedCompat.isRetiring()) return
        val whiteBtnId = activity.resources.getIdentifier("btn_color_white", "id", activity.packageName)
        val whiteBtn = if (whiteBtnId != 0) settingRoot.findViewById<View>(whiteBtnId) else null
        val row = whiteBtn?.parent as? LinearLayout ?: return
        if (row.findViewWithTag<View>(CUSTOM_ENTRY_TAG) != null) {
            row.findViewWithTag<View>(CUSTOM_ENTRY_TAG)?.let(::updateEntryButtonStyle)
            return
        }
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()

        val btn = TextView(activity).apply {
            tag = CUSTOM_ENTRY_TAG
            text = "自定义"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            includeFontPadding = false
            setSingleLine()
            setPadding(dp(10), 0, dp(10), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { openQuickSheet(activity) }
        }
        updateEntryButtonStyle(btn)
        val params = LinearLayout.LayoutParams(WRAP_CONTENT, dp(32)).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = dp(10)
        }
        row.addView(btn, params)
        settingButtons[btn] = true
    }

    private fun updateEntryButtonStyle(view: View) {
        val tv = view as? TextView ?: return
        val ctx = tv.context
        val palette = HostSkinPalette.from(ctx)
        val config = ReaderBackgroundConfigStore.readLocal(ctx)
        val density = ctx.resources.displayMetrics.density
        val stroke = (1.2f * density).roundToInt().coerceAtLeast(1)
        val active = config.enabled
        tv.setTextColor(if (active) palette.accentText else palette.primaryText)
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * density
            setColor(
                if (active) HostActionUi.withAlpha(palette.accent, if (palette.night) 0x36 else 0x1E)
                else HostActionUi.withAlpha(palette.primaryText, if (palette.night) 0x18 else 0x0C),
            )
            setStroke(stroke, if (active) palette.accent else HostActionUi.withAlpha(palette.primaryText, 0x35))
        }
    }

    private fun openQuickSheet(activity: Activity) {
        openSheets.remove(activity)?.dismiss()
        val sheet = ReaderBackgroundQuickSheet(
            activity = activity,
            onChanged = { applyRuntimeConfig(activity) },
            onOpenFullManager = { night -> onOpenFullManager?.invoke(activity, night) },
            onClosed = { closed -> openSheets.remove(activity, closed) },
        )
        openSheets[activity] = sheet
        sheet.show()
    }

    private fun field(type: Class<*>, name: String): Field? =
        runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()

    private fun findActivity(context: Context?): Activity? {
        var current = context
        var depth = 0
        while (current != null && depth++ < 10) {
            if (current is Activity) return current
            current = (current as? android.content.ContextWrapper)?.baseContext
        }
        return null
    }
}
