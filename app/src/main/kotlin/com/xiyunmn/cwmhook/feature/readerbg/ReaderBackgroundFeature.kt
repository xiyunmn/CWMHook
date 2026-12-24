package com.xiyunmn.cwmhook.feature.readerbg

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsetsController
import android.widget.LinearLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import com.xiyunmn.cwmhook.feature.statusbar.ImmersiveStatusBarFeature
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 自定义阅读背景（2.9.371 全模式 + 日夜双独立槽位）：
 * - PageUtil.config / setColorStyle：覆写正文色、辅助色、分隔线与代表底色，并同步阅读页状态栏深浅图标；
 * - PageScrollView.setBg：连续滚动模式应用屏幕级缓存图片背景（含柔焦与遮罩）；
 * - PageView.drawView / drawInit：翻页模式预绘背景图并临时透明化清底色；
 * - ReaderTextSettingLayout.dgInit：在阅读设置栏背景行末尾注入「自定义」入口，呼出速选抽屉并可直达全屏管理页。
 */
object ReaderBackgroundFeature {
    private const val TAG = "CWMHook.ReaderBg"
    private const val PAGE_UTIL_CLASS = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.page.PageUtil"
    private const val PAGE_VIEW_CLASS = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.page2.views.PageView"
    private const val PAGE_SCROLL_CLASS = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.page2.views.PageScrollView"
    private const val PAGE_CLASS = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.page.Page"
    private const val CUSTOM_ENTRY_TAG = "cwmhook_reader_bg_entry"

    /** 由 app/ModuleSettingsFeature 注册，供阅读页速选抽屉直达全屏管理页而不违反 feature -> ui 架构隔离。 */
    @Volatile
    var onOpenFullManager: ((Activity) -> Unit)? = null

    private val pageViews = WeakHashMap<View, Boolean>()
    private val scrollViews = WeakHashMap<View, View.OnLayoutChangeListener?>()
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

    fun install(module: XposedModule, classLoader: ClassLoader) {
        ModuleFilePicker.install(module)

        val destroy = Activity::class.java.getDeclaredMethod("onDestroy")
        XposedCompat.hookAfter(module, destroy, "$TAG.destroy") { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            openSheets.remove(activity)?.dismiss()
        }

        val pageUtil = XposedCompat.findClassOrNull(PAGE_UTIL_CLASS, classLoader)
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
            runCatching { scrollClass.getDeclaredMethod("setBg") }.getOrNull()?.let { setBg ->
                HookDiagnostics.resolved("阅读背景·滚动模式")
                XposedCompat.hookAfter(module, setBg, "$TAG.PageScrollView.setBg") { chain ->
                    val view = chain.thisObject as? View ?: return@hookAfter
                    applyToScrollView(view)
                }
            }
        }

        val pvClass = XposedCompat.findClassOrNull(PAGE_VIEW_CLASS, classLoader)
        val pClass = XposedCompat.findClassOrNull(PAGE_CLASS, classLoader)
        if (pvClass != null) {
            if (pClass != null) {
                runCatching { pvClass.getDeclaredMethod("drawView", Bitmap::class.java, pClass) }.getOrNull()?.let { m ->
                    HookDiagnostics.resolved("阅读背景·翻页模式")
                    XposedCompat.interceptProtective(module, m, "$TAG.PageView.drawView") { chain ->
                        interceptPageBitmapDraw(chain.thisObject as? View, chain.args.getOrNull(0) as? Bitmap) {
                            chain.proceed()
                        }
                    }
                }
            }
            runCatching { pvClass.getDeclaredMethod("drawInit", Bitmap::class.java) }.getOrNull()?.let { m ->
                XposedCompat.interceptProtective(module, m, "$TAG.PageView.drawInit") { chain ->
                    interceptPageBitmapDraw(chain.thisObject as? View, chain.args.getOrNull(0) as? Bitmap) {
                        chain.proceed()
                    }
                }
            }
        }

        val settingClass = XposedCompat.findClassOrNull(CiweiMaoClasses.READER_TEXT_SETTING_LAYOUT, classLoader)
        if (settingClass != null) {
            runCatching { settingClass.getDeclaredMethod("dgInit") }.getOrNull()?.let { dgInit ->
                HookDiagnostics.resolved("阅读背景·阅读设置入口")
                XposedCompat.hookAfter(module, dgInit, "$TAG.ReaderTextSetting.dgInit") { chain ->
                    val layout = chain.thisObject as? ViewGroup ?: return@hookAfter
                    injectReaderSettingEntry(layout)
                }
            }
        }
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        install(module, classLoader)
    }

    fun startImageImport(
        activity: Activity,
        targetNightSlot: Boolean = false,
        onImported: ((Activity, ReaderBgPreset) -> Unit)? = null,
    ) {
        ReaderBackgroundImporter.launch(activity, targetNightSlot) { owner, preset ->
            applyRuntimeConfig(owner)
            onImported?.invoke(owner, preset)
        }
    }

    fun deleteCustomPreset(context: Context, presetId: String): Boolean {
        val current = ReaderBackgroundConfigStore.readLocal(context)
        val removed = current.customItems.firstOrNull { it.id == presetId } ?: return false
        val remaining = current.customItems.filterNot { it.id == presetId }
        val nextDay = if (current.dayActiveId == presetId) {
            remaining.firstOrNull { !it.nightPreset }?.id ?: ReaderBackgroundConfig.BUILT_IN_DAY_PRESETS.first().id
        } else current.dayActiveId
        val nextNight = if (current.nightActiveId == presetId) {
            remaining.firstOrNull { it.nightPreset }?.id ?: ReaderBackgroundConfig.BUILT_IN_NIGHT_PRESETS.first().id
        } else current.nightActiveId
        val next = current.copy(
            dayActiveId = nextDay,
            nightActiveId = nextNight,
            customItems = remaining,
            version = if (current.version == Int.MAX_VALUE) 1 else current.version + 1,
        )
        if (!ReaderBackgroundConfigStore.writeLocal(context, next)) return false
        ReaderBackgroundImporter.deleteImageFileIfManaged(context, removed.imagePath)
        ReaderBackgroundRenderer.clear()
        applyRuntimeConfig(context)
        return true
    }

    fun applyRuntimeConfig(context: Context) {
        ReaderBackgroundRenderer.clear()
        val act = findActivity(context)
        runCatching {
            val ins = pageUtilGetIns?.invoke(null)
            if (ins != null && act != null) {
                val style = runCatching { (pageUtilGetStyle?.invoke(ins, act) as? Int) ?: 0 }.getOrDefault(0)
                pageUtilSetStyle?.invoke(ins, act, style)
            } else if (ins != null) {
                applyColorsToPageUtil(context, ins)
            }
        }.onFailure { ModuleFileLogger.w(TAG, "Cannot refresh PageUtil colors", it) }

        scrollViews.keys.toList().forEach { sv ->
            runCatching {
                sv.javaClass.getDeclaredMethod("setBg").apply { isAccessible = true }.invoke(sv)
                refreshScrollRecycler(sv)
            }.onFailure { ModuleFileLogger.w(TAG, "Cannot refresh PageScrollView", it) }
        }

        pageViews.keys.toList().forEach { pv ->
            runCatching { redrawPageView(pv) }
                .onFailure { ModuleFileLogger.w(TAG, "Cannot redraw PageView", it) }
        }

        settingButtons.keys.toList().forEach { btn ->
            runCatching { updateEntryButtonStyle(btn) }
        }

        ImmersiveStatusBarFeature.reapplyForegroundWindow("readerbg")
    }

    fun prepareForHotReload() {
        openSheets.values.toList().forEach { runCatching { it.dismiss() } }
        openSheets.clear()
        settingButtons.keys.toList().forEach { btn ->
            runCatching { (btn.parent as? ViewGroup)?.removeView(btn) }
        }
        settingButtons.clear()
        scrollViews.entries.toList().forEach { (view, listener) ->
            if (listener != null) runCatching { view.removeOnLayoutChangeListener(listener) }
        }
        scrollViews.clear()
        pageViews.clear()
        onOpenFullManager = null
        ReaderBackgroundRenderer.clear()
    }

    private fun resolveActivePreset(context: Context): ReaderBgPreset? {
        if (XposedCompat.isRetiring()) return null
        val config = ReaderBackgroundConfigStore.readLocal(context)
        val isNight = HostSkinResolver.currentSkinKey(context) == "night"
        return config.activePresetFor(isNight)
    }

    @Suppress("DEPRECATION")
    private fun syncReaderStatusBar(activity: Activity, repBgColor: Int) {
        if (activity.javaClass.name != CiweiMaoClasses.READER_ACTIVITY &&
            activity.javaClass.name != CiweiMaoClasses.READER_LANDSCAPE
        ) return
        runCatching {
            val window = activity.window ?: return@runCatching
            window.statusBarColor = repBgColor
            val lightIcons = Color.luminance(repBgColor) > 0.50f
            if (Build.VERSION.SDK_INT >= 30) {
                window.insetsController?.setSystemBarsAppearance(
                    if (lightIcons) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                )
            } else {
                val decor = window.decorView
                val flags = decor.systemUiVisibility
                decor.systemUiVisibility = if (lightIcons) {
                    flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                } else {
                    flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
                }
            }
        }
    }

    private fun applyColorsToPageUtil(context: Context, pageUtilInstance: Any?) {
        val ins = pageUtilInstance ?: return
        val preset = resolveActivePreset(context) ?: return
        val repBg = ReaderBackgroundRenderer.representativeColor(preset)
        runCatching {
            bgColorField?.setInt(ins, repBg)
            textColorField?.setInt(ins, preset.textColor)
            textColorLightField?.setInt(ins, preset.secondaryTextColor)
            val line = HostActionUi.withAlpha(preset.secondaryTextColor, 0x45)
            lineColorField?.setInt(ins, line)
            smallBadgeColorField?.setInt(ins, HostActionUi.withAlpha(preset.secondaryTextColor, 0x26))
        }.onFailure { ModuleFileLogger.w(TAG, "Cannot write PageUtil colors", it) }
        findActivity(context)?.let { syncReaderStatusBar(it, repBg) }
    }

    private fun applyToScrollView(scrollView: View) {
        if (scrollView !in scrollViews) {
            val listener = View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
                if (!XposedCompat.isRetiring() && (r - l != or - ol || b - t != ob - ot)) {
                    applyScrollImageIfActive(v)
                }
            }
            scrollView.addOnLayoutChangeListener(listener)
            scrollViews[scrollView] = listener
        }
        applyScrollImageIfActive(scrollView)
    }

    private fun applyScrollImageIfActive(scrollView: View) {
        val preset = resolveActivePreset(scrollView.context) ?: return
        if (preset.type != ReaderBgType.IMAGE) return
        val w = scrollView.width.takeIf { it > 0 } ?: scrollView.resources.displayMetrics.widthPixels
        val h = scrollView.height.takeIf { it > 0 } ?: scrollView.resources.displayMetrics.heightPixels
        val bmp = ReaderBackgroundRenderer.resolveBitmap(preset, w, h) ?: return
        scrollView.background = BitmapDrawable(scrollView.resources, bmp)
    }

    private fun interceptPageBitmapDraw(
        pageView: View?,
        targetBitmap: Bitmap?,
        proceed: () -> Any?,
    ): Any? {
        if (pageView != null) pageViews[pageView] = true
        if (XposedCompat.isRetiring() || pageView == null || targetBitmap == null || targetBitmap.isRecycled) {
            return proceed()
        }
        val preset = resolveActivePreset(pageView.context)
        if (preset == null || preset.type != ReaderBgType.IMAGE) {
            return proceed()
        }
        val bgBmp = ReaderBackgroundRenderer.resolveBitmap(preset, targetBitmap.width, targetBitmap.height)
            ?: return proceed()
        val ins = runCatching { pageUtilGetIns?.invoke(null) }.getOrNull()
        val bgField = bgColorField
        if (ins == null || bgField == null) return proceed()

        val savedBg = runCatching { bgField.getInt(ins) }.getOrNull() ?: return proceed()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        Canvas(targetBitmap).drawBitmap(
            bgBmp,
            null,
            Rect(0, 0, targetBitmap.width, targetBitmap.height),
            paint,
        )
        return try {
            bgField.setInt(ins, Color.TRANSPARENT)
            proceed()
        } finally {
            runCatching { bgField.setInt(ins, savedBg) }
        }
    }

    private fun redrawPageView(pageView: View) {
        val pvClass = pageView.javaClass
        val drawView = pvClass.declaredMethods.firstOrNull {
            it.name == "drawView" && it.parameterCount == 2 && it.parameterTypes[0] == Bitmap::class.java
        }?.apply { isAccessible = true }
        if (drawView != null) {
            val curBmp = readField<Bitmap>(pageView, "mCurPageBitmap")
                ?: readField<Bitmap>(pageView, "curPageBitmap")
                ?: readField<Bitmap>(pageView, "bitmapCur")
            val curPage = readField<Any>(pageView, "curPage")
                ?: readField<Any>(pageView, "mCurPage")
            if (curBmp != null && !curBmp.isRecycled && curPage != null) {
                drawView.invoke(pageView, curBmp, curPage)
            }
            val nextBmp = readField<Bitmap>(pageView, "mNextPageBitmap")
                ?: readField<Bitmap>(pageView, "nextPageBitmap")
            val nextPage = readField<Any>(pageView, "nextPage")
                ?: readField<Any>(pageView, "mNextPage")
            if (nextBmp != null && !nextBmp.isRecycled && nextPage != null) {
                drawView.invoke(pageView, nextBmp, nextPage)
            }
        }
        pageView.postInvalidate()
    }

    private fun refreshScrollRecycler(scrollView: View) {
        runCatching {
            val rv = (0 until ((scrollView as? ViewGroup)?.childCount ?: 0)).firstNotNullOfOrNull { idx ->
                val child = (scrollView as ViewGroup).getChildAt(idx)
                if (child.javaClass.name.contains("RecyclerView")) child else null
            } ?: return@runCatching
            val adapter = rv.javaClass.getMethod("getAdapter").invoke(rv) ?: return@runCatching
            adapter.javaClass.getMethod("notifyDataSetChanged").invoke(adapter)
        }
    }

    private fun injectReaderSettingEntry(settingRoot: ViewGroup) {
        if (XposedCompat.isRetiring()) return
        val activity = findActivity(settingRoot.context) ?: return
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
            onOpenFullManager = {
                openSheets.remove(activity)?.dismiss()
                onOpenFullManager?.invoke(activity)
            },
        )
        openSheets[activity] = sheet
        sheet.show()
    }

    private fun field(type: Class<*>, name: String): Field? =
        runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()

    @Suppress("UNCHECKED_CAST")
    private fun <T> readField(target: Any, name: String): T? = runCatching {
        var c: Class<*>? = target.javaClass
        while (c != null) {
            val f = runCatching { c.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            if (f != null) return@runCatching f.get(target) as? T
            c = c.superclass
        }
        null
    }.getOrNull()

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
