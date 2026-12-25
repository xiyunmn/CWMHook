package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.RelativeLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfig
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfigStore
import com.xiyunmn.cwmhook.config.glassbar.GlassBarDimensions
import com.xiyunmn.cwmhook.config.glassbar.GlassBarsConfig
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.feature.bottomtab.BottomTabHostResolver
import com.xiyunmn.cwmhook.feature.bottomtab.DesiredBottomTabState
import com.xiyunmn.cwmhook.feature.glassbar.GlassBarBinding
import com.xiyunmn.cwmhook.feature.glassbar.GlassBarKind
import com.xiyunmn.cwmhook.feature.glassbar.GlassBarSession
import com.xiyunmn.cwmhook.feature.glassbar.GlassGeometry
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.common.dp
import com.xiyunmn.cwmhook.ui.icons.IconType
import com.xiyunmn.cwmhook.ui.icons.InlineIconView
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsGlassBarRows.Scene
import kotlin.math.abs

/** A private native hierarchy in the settings dialog. Only drawable copies come from the host. */
internal class GlassBarPreview(
    private val activity: Activity,
    private val theme: PanelTheme,
    scene: Scene,
    draft: ModuleSettingsDraft,
) : RelativeLayout(activity) {
    private val skin = HostSkinResolver.currentSkinKey(activity)
    private val source = PreviewWaves(activity, skin == "night")
    private var config = draft.glassBars
    private var session: GlassBarSession? = null
    private var observer: ViewTreeObserver? = null
    private var deferredConfig: GlassBarsConfig? = null
    private var touching = false
    private val binding: GlassBarBinding
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private var decidingDirection = false
    private var downX = 0f
    private var downY = 0f
    private var failed = false
    private val stopAfterFailure = Runnable {
        failed = true
        session?.close()
        session = null
        source.text = "底栏预览暂不可用"
        invalidate()
    }

    init {
        addView(source, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        binding = when (scene) {
            Scene.MAIN -> mainBar(draft.bottomTab)
            Scene.DETAIL -> detailBar()
            Scene.CATALOG -> catalogBar(draft.chapterBackup.enabled)
        }
        addView(binding.bar, LayoutParams(MATCH_PARENT, px(GlassBarDimensions.DEFAULT_HEIGHT)).apply {
            addRule(ALIGN_PARENT_BOTTOM)
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        failed = false
        // A disabled scene can still be tried before the user decides to enable it.
        try {
            val current = GlassBarSession(binding, ::onFailure)
            session = current
            current.attach(config, active = visibility == VISIBLE, previewLayout = ::placeBar)
            observer = viewTreeObserver.also { it.addOnPreDrawListener(alignLayers) }
        } catch (error: Exception) {
            onFailure(error)
        }
    }

    private fun onFailure(error: Throwable) {
        ModuleFileLogger.w("CWMHook.GlassBars", "Preview layout failed: ${binding.kind}", error)
        post(stopAfterFailure)
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    fun release() {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(alignLayers)
        observer = null
        if (session?.glass?.motion?.selectionDragActive == true) parent?.requestDisallowInterceptTouchEvent(false)
        decidingDirection = false
        removeCallbacks(stopAfterFailure)
        session?.close()
        session = null
        touching = false
        deferredConfig = null
    }

    fun setDisplayed(value: Boolean) {
        if (value) {
            visibility = VISIBLE
            session?.setActive(true)
        } else {
            session?.setActive(false)
            visibility = INVISIBLE
        }
    }

    fun update(value: GlassBarsConfig) {
        if (touching) {
            deferredConfig = value
            return
        }
        if (config == value) return
        config = value
        session?.update(value)
    }

    // GlassBarSession 在全局布局和预绘制阶段更新外扩尺寸。当前帧就让两个
    // 绘制层使用同一组边界，以免尺寸变化后一帧仍沿用旧裁剪范围。
    private val alignLayers = ViewTreeObserver.OnPreDrawListener {
        val glass = session?.glass
        if (visibility == VISIBLE && glass != null && binding.bar.width > 0 && binding.bar.height > 0) {
            alignLayer(glass)
            glass.foreground?.let(::alignLayer)
        }
        true
    }

    private fun alignLayer(layer: View) {
        val params = layer.layoutParams
        if (params.width <= 0 || params.height <= 0 ||
            (layer.width == params.width && layer.height == params.height)
        ) return
        layer.measure(
            MeasureSpec.makeMeasureSpec(params.width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(params.height, MeasureSpec.EXACTLY),
        )
        layer.layout(layer.left, layer.top, layer.left + params.width, layer.top + params.height)
    }

    fun readyForDisplay(): Boolean {
        if (!isAttachedToWindow || !isShown || width <= 0 || height <= 0) return false
        if (failed) return true
        val glass = session?.glass ?: return false
        val bar = binding.bar
        if (bar.width <= 0 || bar.height <= 0 || bar.isLayoutRequested || source.isLayoutRequested) return false
        val expectedWidth = bar.width + glass.halo * 2
        val expectedHeight = bar.height + glass.halo * 2
        if (glass.width != expectedWidth || glass.height != expectedHeight) return false
        val front = glass.foreground
        return front == null || (front.width == expectedWidth && front.height == expectedHeight)
    }

    private fun placeBar(dimensions: GlassBarDimensions, minimumWidth: Int) {
        if (width <= 0) return
        val automatic = if (binding.tabs != null) minimumWidth else width - px(32)
        val side = GlassGeometry.widthSideMargin(width, minimumWidth, dimensions.widthPercent, automatic)
        @Suppress("DEPRECATION")
        val navigation = rootWindowInsets?.let { insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout()).bottom
            } else {
                maxOf(insets.stableInsetBottom, insets.displayCutout?.safeInsetBottom ?: 0)
            }
        }
        val gap = px(GlassGeometry.bottomGapDp(dimensions.bottomGapDp, navigation ?: 0))
        val bar = binding.bar
        val params = bar.layoutParams as LayoutParams
        if (params.leftMargin == side && params.rightMargin == side && params.bottomMargin == gap) return
        params.setMargins(side, 0, side, gap)
        bar.layoutParams = params
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val current = session ?: return super.dispatchTouchEvent(event)
        val action = event.actionMasked
        val bar = binding.bar
        if (action == MotionEvent.ACTION_DOWN) {
            if (event.x < bar.x || event.x >= bar.x + bar.width || event.y < bar.y || event.y >= bar.y + bar.height) {
                return false
            }
            touching = true
            downX = event.x
            downY = event.y
        } else if (action == MotionEvent.ACTION_MOVE && decidingDirection) {
            val dx = abs(event.x - downX)
            val dy = abs(event.y - downY)
            if (maxOf(dx, dy) > slop) {
                decidingDirection = false
                if (dy > dx) {
                    // Cancel the picked-up radio button before handing vertical travel back
                    // to ScrollView, even if UP arrives before its next interception pass.
                    parent?.requestDisallowInterceptTouchEvent(false)
                    val cancel = MotionEvent.obtain(event)
                    try {
                        cancel.action = MotionEvent.ACTION_CANCEL
                        current.dispatchTouch(cancel, ::dispatchNative)
                    } finally {
                        cancel.recycle()
                    }
                    return true
                }
            }
        }
        current.dispatchTouch(event, ::dispatchNative)
        if (action == MotionEvent.ACTION_DOWN) {
            decidingDirection = current.glass.motion.selectionDragActive
            if (decidingDirection) parent?.requestDisallowInterceptTouchEvent(true)
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL ||
            action == MotionEvent.ACTION_POINTER_DOWN
        ) {
            decidingDirection = false
            parent?.requestDisallowInterceptTouchEvent(false)
            touching = false
            deferredConfig?.let { value ->
                deferredConfig = null
                update(value)
            }
        }
        // Keep presses on empty pill space in the stream through UP or CANCEL.
        return true
    }

    private fun dispatchNative(event: MotionEvent): Boolean = super.dispatchTouchEvent(event)

    private fun mainBar(config: BottomTabConfig): GlassBarBinding {
        val desired = DesiredBottomTabState.from(config)
        val host = BottomTabHostResolver.resolveButtons(activity).orEmpty()
        val initialKey = host.entries.firstOrNull { it.key in desired.visibleKeys && it.value.isChecked }?.key ?: "shelf"
        val group = RadioGroup(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            setPadding(0, px(5), 0, 0)
        }
        val colors = tabColors()
        val iconFactory = ModuleSettingsTabIconFactory(activity)
        var initial: RadioButton? = null
        for (key in desired.order) {
            if (key !in desired.visibleKeys) continue
            val spec = BottomTabConfigStore.tabByKey(key) ?: continue
            val original = host[key]
            val nativeIcon = original?.compoundDrawables?.get(1)
            val icon = nativeIcon?.constantState
                ?.newDrawable(resources, activity.theme)?.mutate()
                ?: drawable(if (spec.index == 0) "dg_tab_btn_recommend" else "dg_tab_btn_top" + (spec.index + 1))
                ?: iconFactory.previewFallback(spec, colors)
            val iconWidth = nativeIcon?.bounds?.width()?.takeIf { it > 0 } ?: icon.intrinsicWidth.takeIf { it > 0 } ?: px(24)
            val iconHeight = nativeIcon?.bounds?.height()?.takeIf { it > 0 } ?: icon.intrinsicHeight.takeIf { it > 0 } ?: px(24)
            icon.setBounds(0, 0, iconWidth, iconHeight)
            val tab = RadioButton(activity).apply {
                id = View.generateViewId()
                buttonDrawable = null
                background = null
                minimumWidth = 0
                minimumHeight = 0
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                setPadding(0, 0, 0, px(2))
                text = spec.label
                textSize = 10f
                isSingleLine = true
                setTextColor(original?.textColors ?: colors)
                compoundDrawablePadding = px(3)
                setCompoundDrawables(null, icon, null, null)
            }
            group.addView(tab, RadioGroup.LayoutParams(0, MATCH_PARENT, 1f))
            if (initial == null || key == initialKey) initial = tab
        }
        initial?.let { group.check(it.id) }
        return GlassBarBinding(GlassBarKind.MAIN, this, group, source, tabs = group)
    }

    private fun tabColors(): ColorStateList {
        val names = HostSkinResolver.skinnedNames("tabframe_mcall_btn_text_color", skin)
        for (name in names) {
            val id = resources.getIdentifier(name, "color", activity.packageName)
            if (id != 0) return activity.getColorStateList(id)
        }
        return ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(theme.accent, theme.text),
        )
    }

    private fun detailBar(): GlassBarBinding {
        val row = actionRow()
        val read = FrameLayout(activity).apply {
            val title = caption("立即阅读", 15).apply { typeface = Typeface.DEFAULT_BOLD }
            addView(title, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            setOnClickListener {
                title.text = "继续阅读"
            }
        }
        row.addView(detailAction("订阅", "已订阅", "bookdetail_buy"), column())
        row.addView(read, column())
        row.addView(detailAction("放入书架", "已在书架", "bookdetail_add", "bookdetail_added"), column())
        return GlassBarBinding(GlassBarKind.DETAIL, this, row, source, primaryAction = read)
    }

    private fun detailAction(label: String, selected: String, icon: String, checkedIcon: String = icon): View {
        val image = ImageView(activity).apply {
            id = View.generateViewId()
            setImageDrawable(drawable(icon))
        }
        val title = caption(label, 11)
        return RelativeLayout(activity).apply {
            addView(image, LayoutParams(px(24), px(24)).apply { addRule(CENTER_HORIZONTAL) })
            addView(title, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                addRule(BELOW, image.id)
                addRule(CENTER_HORIZONTAL)
                topMargin = px(5)
            })
            setOnClickListener {
                isSelected = !isSelected
                title.text = if (isSelected) selected else label
                if (checkedIcon != icon) image.setImageDrawable(drawable(if (isSelected) checkedIcon else icon))
            }
        }
    }

    private fun catalogBar(export: Boolean): GlassBarBinding {
        val row = actionRow()
        fun addAction(label: String, icon: View) {
            if (row.childCount > 0) {
                row.addView(View(activity).apply { setBackgroundColor(theme.separator) }, 1, px(40))
            }
            val action = actionRow().apply {
                gravity = Gravity.CENTER
                addView(icon, px(24), px(24))
                addView(caption(label, 14), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginStart = px(10)
                })
                isClickable = true
            }
            row.addView(action, column())
        }
        addAction("刷新目录", ImageView(activity).apply { setImageDrawable(drawable("contents_refresh")) })
        if (export) addAction("章节导出", InlineIconView(activity, IconType.CHAPTER_EXPORT, theme.accent))
        addAction("章节下载", ImageView(activity).apply { setImageDrawable(drawable("contents_download")) })
        return GlassBarBinding(GlassBarKind.CATALOG, this, row, source)
    }

    private fun actionRow() = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun column() = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)

    private fun caption(label: String, size: Int) = TextView(activity).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size.toFloat())
        setTextColor(theme.text)
        gravity = Gravity.CENTER
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private fun drawable(name: String): Drawable? {
        val id = HostSkinResolver.skinnedDrawableId(activity, name, skin)
        return if (id == 0) null else activity.getDrawable(id)?.mutate()
    }

    private fun px(value: Int) = dp(activity, value)
}

/** 预览专用色带。曲线穿过底栏边缘，便于观察模糊、折射和选中胶囊的移动。 */
private class PreviewWaves(activity: Activity, night: Boolean) : TextView(activity) {
    private val paintLayer = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val gradient = LinearGradient(
        0f, 0f, 360f, 90f,
        if (night) intArrayOf(
            0xFF0E284B.toInt(), 0xFF0A8589.toInt(), 0xFF3268AE.toInt(),
            0xFF372475.toInt(), 0xFFAF486D.toInt(), 0xFFE18B49.toInt(),
        ) else intArrayOf(
            0xFF124B73.toInt(), 0xFF1BC3BF.toInt(), 0xFF63A3EC.toInt(),
            0xFF4644AF.toInt(), 0xFFF67479.toInt(), 0xFFFFCA65.toInt(),
        ),
        null, Shader.TileMode.CLAMP,
    )
    private val ribbon = Path().apply {
        moveTo(-10f, 89f)
        cubicTo(96f, 145f, 110f, -31f, 218f, 40f)
        cubicTo(312f, 108f, 310f, 26f, 370f, 8f)
    }
    private val lines = intArrayOf(-34, -20, -13, 13, 20, 34)

    init {
        gravity = Gravity.CENTER
        setTextColor(0xFFFFFFFF.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.scale(width / 360f, height / 112f)
        paintLayer.style = Paint.Style.FILL
        paintLayer.shader = gradient
        canvas.drawRect(0f, 0f, 360f, 112f, paintLayer)
        paintLayer.shader = null
        paintLayer.style = Paint.Style.STROKE
        paintLayer.color = 0x99102960.toInt()
        paintLayer.strokeWidth = 24f
        canvas.drawPath(ribbon, paintLayer)
        paintLayer.color = 0xCFFFFFFF.toInt()
        for (offset in lines) {
            paintLayer.strokeWidth = if (abs(offset) == 13) 2f else .9f
            canvas.translate(0f, offset.toFloat())
            canvas.drawPath(ribbon, paintLayer)
            canvas.translate(0f, -offset.toFloat())
        }
        canvas.restoreToCount(saved)
        if (text.isNotEmpty()) super.onDraw(canvas)
    }
}
