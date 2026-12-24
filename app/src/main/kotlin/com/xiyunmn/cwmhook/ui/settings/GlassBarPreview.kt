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
    private val source = PreviewLandscape(activity, skin == "night")
    private var config = draft.glassBars
    private var session: GlassBarSession? = null
    private val binding: GlassBarBinding
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private var decidingDirection = false
    private var downX = 0f
    private var downY = 0f
    private val stopAfterFailure = Runnable {
        session?.close()
        session = null
        source.text = "底栏预览暂不可用"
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

    // 调节时视口高度固定，最大高度和底距同时生效也留出按压回弹的空间。
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = resolveSize(px(GlassBarDimensions.MAX_HEIGHT + GlassBarDimensions.MAX_GAP + 8), heightMeasureSpec)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        source.captionSpace = binding.bar.top
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // A disabled scene can still be tried before the user decides to enable it.
        try {
            val current = GlassBarSession(binding, ::onFailure)
            session = current
            current.attach(config, active = true, previewLayout = ::placeBar)
        } catch (error: Exception) {
            onFailure(error)
        }
    }

    private fun onFailure(error: Throwable) {
        ModuleFileLogger.w("CWMHook.GlassBars", "Preview layout failed: ${binding.kind}", error)
        post(stopAfterFailure)
    }

    override fun onDetachedFromWindow() {
        if (session?.glass?.motion?.selectionDragActive == true) parent?.requestDisallowInterceptTouchEvent(false)
        decidingDirection = false
        removeCallbacks(stopAfterFailure)
        session?.close()
        session = null
        super.onDetachedFromWindow()
    }

    fun update(value: GlassBarsConfig) {
        if (config == value) return
        config = value
        session?.update(value)
    }

    private fun placeBar(dimensions: GlassBarDimensions, minimumWidth: Int) {
        if (width <= 0) return
        val automatic = if (binding.tabs != null) minimumWidth else width - px(32)
        val side = GlassGeometry.widthSideMargin(width, minimumWidth, dimensions.widthPercent, automatic)
        @Suppress("DEPRECATION")
        val navigation = if (Build.VERSION.SDK_INT >= 30) {
            rootWindowInsets?.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout())?.bottom
        } else rootWindowInsets?.stableInsetBottom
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
        val iconFactory = ModuleSettingsTabIconFactory(activity, theme)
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
        group.setOnCheckedChangeListener { _, id ->
            group.findViewById<RadioButton>(id)?.let { showResult(it.text) }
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
        showResult("书籍详情")
        val row = actionRow()
        val read = FrameLayout(activity).apply {
            val title = caption("立即阅读", 15).apply { typeface = Typeface.DEFAULT_BOLD }
            addView(title, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            setOnClickListener {
                title.text = "继续阅读"
                showResult("阅读正文")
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
                showResult(title.text)
            }
        }
    }

    private fun catalogBar(export: Boolean): GlassBarBinding {
        showResult("目录")
        val row = actionRow()
        fun addAction(label: String, icon: View, result: String) {
            if (row.childCount > 0) {
                row.addView(View(activity).apply { setBackgroundColor(theme.separator) }, 1, px(40))
            }
            val action = actionRow().apply {
                gravity = Gravity.CENTER
                addView(icon, px(24), px(24))
                addView(caption(label, 14), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginStart = px(10)
                })
                setOnClickListener { showResult(result) }
            }
            row.addView(action, column())
        }
        addAction("刷新目录", ImageView(activity).apply { setImageDrawable(drawable("contents_refresh")) }, "已刷新目录")
        if (export) addAction("章节导出", InlineIconView(activity, IconType.CHAPTER_EXPORT, theme.accent), "选择导出章节")
        addAction("章节下载", ImageView(activity).apply { setImageDrawable(drawable("contents_download")) }, "选择下载章节")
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

    private fun showResult(title: CharSequence) {
        source.text = "预览 · $title"
    }

    private fun px(value: Int) = dp(activity, value)
}

/** The ridges and short reflections cross the sampling band even with the largest bottom gap. */
private class PreviewLandscape(activity: Activity, private val night: Boolean) : TextView(activity) {
    var captionSpace = 0
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sky = LinearGradient(
        0f, 0f, 0f, 108f,
        if (night) 0xFF17233E.toInt() else 0xFFB3DAF5.toInt(),
        if (night) 0xFF886D9E.toInt() else 0xFFFFDCAC.toInt(), Shader.TileMode.CLAMP,
    )
    private val water = LinearGradient(
        80f, 98f, 110f, 168f,
        if (night) 0xFF475984.toInt() else 0xFF94D9DB.toInt(),
        if (night) 0xFF112C48.toInt() else 0xFF377B99.toInt(), Shader.TileMode.CLAMP,
    )
    private val horizon = Path().apply {
        moveTo(0f, 62f)
        lineTo(48f, 43f)
        lineTo(119f, 79f)
        lineTo(175f, 54f)
        lineTo(245f, 91f)
        lineTo(305f, 70f)
        lineTo(360f, 82f)
        lineTo(360f, 104f)
        lineTo(0f, 104f)
        close()
    }
    private val shore = Path().apply {
        moveTo(0f, 73f)
        quadTo(54f, 74f, 91f, 102f)
        lineTo(160f, 115f)
        lineTo(0f, 121f)
        close()
        moveTo(360f, 62f)
        lineTo(284f, 94f)
        lineTo(210f, 107f)
        lineTo(360f, 113f)
        close()
    }

    init {
        setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), 0)
        setTextColor(if (night) 0xFFF2F5FF.toInt() else 0xFF183552.toInt())
        textSize = 12f
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.TOP or Gravity.START
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    override fun onDraw(canvas: Canvas) {
        val save = canvas.save()
        canvas.scale(width / 360f, height / 168f)
        brush.alpha = 255
        brush.shader = sky
        canvas.drawRect(0f, 0f, 360f, 100f, brush)
        brush.shader = null
        brush.color = if (night) 0xFFFFF6DF.toInt() else 0xFFFFAD6E.toInt()
        val radiusX = 25f * (height / 168f) / (width / 360f)
        canvas.drawOval(258f - radiusX, 31f, 258f + radiusX, 81f, brush)
        brush.color = if (night) 0xFF49547D.toInt() else 0xFF88ABC6.toInt()
        canvas.drawPath(horizon, brush)
        brush.shader = water
        canvas.drawRect(0f, 100f, 360f, 168f, brush)
        brush.shader = null
        brush.color = if (night) 0xFF233956.toInt() else 0xFF42768B.toInt()
        canvas.drawPath(shore, brush)
        brush.strokeWidth = 1.6f
        brush.strokeCap = Paint.Cap.ROUND
        brush.color = if (night) 0x8DE4E3FF.toInt() else 0xD9FFEAC2.toInt()
        for (i in 0..12) {
            val y = 110f + 4.5f * i
            val x = 237f + (i * 11 % 23)
            canvas.drawLine(x, y, x + 34f - i * 2f, y, brush)
        }
        brush.color = 0x66DBFCFF
        for (i in 0..20) {
            val y = 120f + (i * 17 % 48)
            val x = (i * 79 % 350).toFloat()
            canvas.drawLine(x, y, x + 8f + i % 5 * 4f, y, brush)
        }
        canvas.restoreToCount(save)
        if (captionSpace >= paddingTop * 2 + lineHeight) super.onDraw(canvas)
    }
}
