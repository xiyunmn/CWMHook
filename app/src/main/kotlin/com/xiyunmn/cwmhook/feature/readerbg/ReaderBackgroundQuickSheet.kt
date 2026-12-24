package com.xiyunmn.cwmhook.feature.readerbg

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgNightPolicy
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.hostui.ScrollingSeekBar
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * 阅读页内轻量背景速选抽屉：
 * - 自动匹配当前日/夜模式并支持一键切换日/夜槽位；
 * - 顶部提供「管理与新建 →」一键直达全屏背景管理页；
 * - 图片背景支持实时拖动遮罩柔化度、背景轻模糊度与浅/深文字切换。
 */
internal class ReaderBackgroundQuickSheet(
    private val activity: Activity,
    private val onChanged: () -> Unit,
    private val onOpenFullManager: (Boolean) -> Unit,
) {
    private var dialog: Dialog? = null
    private var rootContainer: LinearLayout? = null
    private var editingNightSlot = false
    private lateinit var config: ReaderBackgroundConfig
    private var pendingImage: ReaderBgPreset? = null
    private var selectedPreview: ImageView? = null
    private var pendingWrites = 0
    private var afterSave: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private val saveSliders = Runnable { flushSliders() }

    private fun ownerAlive() = !XposedCompat.isRetiring() && !activity.isFinishing && !activity.isDestroyed

    fun show() {
        if (!ownerAlive() || dialog != null) return
        val d = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(true)
        }
        dialog = d
        // 与上一次关闭时的保存共用串行队列，快速重开也能读到最新值。
        configTask({ ReaderBackgroundConfigStore.readLocal(activity.applicationContext) }) { loaded ->
            if (dialog !== d || !ownerAlive()) return@configTask
            if (loaded == null) {
                dialog = null
                Toast.makeText(activity, "读取阅读背景失败", Toast.LENGTH_SHORT).show()
                return@configTask
            }
            config = loaded
            showContent(d)
        }
    }

    private fun showContent(d: Dialog) {
        val palette = HostSkinPalette.from(activity)
        editingNightSlot = palette.night
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(18))
        }
        rootContainer = container
        rebuildContent(container, palette)
        val scroll = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // 内容较高时仍留出抽屉外的点击区域，随横竖屏和分屏重新测量。
                val heightSpec = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) {
                    MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightMeasureSpec) * 9 / 10, MeasureSpec.AT_MOST)
                } else heightMeasureSpec
                super.onMeasure(widthMeasureSpec, heightSpec)
            }
        }
        scroll.addView(container, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        d.setContentView(scroll)
        d.setOnDismissListener { if (dialog === d) release() }
        d.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(palette.rowBackground)
                val r = dp(20).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            })
            setGravity(Gravity.BOTTOM)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setLayout(MATCH_PARENT, WRAP_CONTENT)
        }
        runCatching { d.show() }.onFailure {
            release()
            ModuleFileLogger.w(TAG, "Cannot show reader background sheet", it)
        }
    }

    fun dismiss() {
        val d = dialog ?: return
        d.setOnDismissListener(null)
        release()
        if (d.isShowing) runCatching { d.dismiss() }
    }

    private fun release() {
        dialog = null
        rootContainer = null
        selectedPreview = null
        afterSave = null
        flushSliders()
    }

    private fun rebuildContent(container: LinearLayout, palette: HostSkinPalette) {
        selectedPreview = null
        container.removeAllViews()
        val nativeNight = editingNightSlot && config.nightPolicy == ReaderBgNightPolicy.AUTO_PAUSE
        val active = if (editingNightSlot) config.nightPreset() else config.dayPreset()
        val surfaceFill = if (palette.night) 0xFF2B2B2B.toInt() else 0xFFF2F3F5.toInt()
        val accentSoft = HostActionUi.withAlpha(palette.accent, if (palette.night) 0x30 else 0x1A)
        val accentStroke = HostActionUi.withAlpha(palette.accent, 0x66)
        val ripple = HostActionUi.withAlpha(palette.primaryText, 0x1E)

        // 拖手条
        container.addView(View(activity).apply {
            background = HostActionUi.pillDrawable(HostActionUi.withAlpha(palette.secondaryText, 0x40), radiusPx = dp(2).toFloat())
        }, LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(10)
        })

        // 标题行：阅读背景 + 启用状态 + 直达全屏管理页
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(activity).apply {
                text = "阅读背景"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.primaryText)
                includeFontPadding = false
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

            addView(TextView(activity).apply {
                text = if (config.enabled) "已启用" else "已关闭"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (config.enabled) palette.accentText else palette.secondaryText)
                setPadding(dp(11), dp(6), dp(11), dp(6))
                background = HostActionUi.ripplePillDrawable(
                    fillColor = if (config.enabled) accentSoft else surfaceFill,
                    rippleColor = ripple,
                    radiusPx = dp(13).toFloat(),
                    strokeColor = if (config.enabled) accentStroke else palette.divider,
                    strokeWidthPx = dp(1).coerceAtLeast(1),
                )
                setOnClickListener { updateConfig(config.copy(enabled = !config.enabled)) }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })

            addView(TextView(activity).apply {
                text = "管理背景"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.buttonText)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = HostActionUi.ripplePillDrawable(
                    fillColor = palette.accent,
                    rippleColor = HostActionUi.withAlpha(palette.buttonText, 0x33),
                    radiusPx = dp(13).toFloat(),
                )
                setOnClickListener { whenSaved { onOpenFullManager(editingNightSlot) } }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        container.addView(scrollableRow(header), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })

        // 日间/夜间槽位切换 + 导入图片按钮
        val slotRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            fun slotChip(label: String, night: Boolean) = TextView(activity).apply {
                val on = editingNightSlot == night
                text = label
                isSelected = on
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (on) palette.accentText else palette.secondaryText)
                setPadding(dp(11), dp(5), dp(11), dp(5))
                background = HostActionUi.ripplePillDrawable(
                    fillColor = if (on) accentSoft else surfaceFill,
                    rippleColor = ripple,
                    radiusPx = dp(11).toFloat(),
                    strokeColor = if (on) accentStroke else palette.divider,
                    strokeWidthPx = dp(1).coerceAtLeast(1),
                )
                setOnClickListener {
                    if (editingNightSlot == night) return@setOnClickListener
                    updateConfig(config, nextNight = night)
                }
            }
            addView(slotChip("日间", false), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(slotChip("夜间", true), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
            addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
            addView(TextView(activity).apply {
                text = "＋ 导入图片"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.accentText)
                setPadding(dp(11), dp(5), dp(11), dp(5))
                background = HostActionUi.ripplePillDrawable(accentSoft, ripple, dp(11).toFloat())
                setOnClickListener {
                    val night = editingNightSlot
                    whenSaved { importPhoto(night) }
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        container.addView(scrollableRow(slotRow), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })

        if (nativeNight) {
            container.addView(TextView(activity).apply {
                text = "夜间使用刺猬猫默认背景，选择下方背景可更换"
                textSize = 12f
                setTextColor(palette.secondaryText)
                setPadding(0, 0, 0, dp(8))
            })
        }
        val orderedPresets = buildList {
            config.customItems.mapTo(this) { config.presetFor(it, editingNightSlot) }
            addAll(ReaderBackgroundConfig.orderedColors(editingNightSlot))
        }
        val strip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        var selectedThumb: View? = null
        for (preset in orderedPresets) {
            val selected = config.enabled && !nativeNight && preset.id == active.id
            val thumb = buildPresetThumb(preset, selected, palette) {
                updateConfig(config.select(preset, editingNightSlot))
            }
            if (selected) selectedThumb = thumb
            strip.addView(thumb)
        }
        val scroll = scrollableRow(strip)
        selectedThumb?.let { thumb ->
            scroll.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left != oldRight - oldLeft) {
                    scroll.scrollTo(thumb.left - (scroll.width - thumb.width) / 2, 0)
                }
            }
        }
        container.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })

        // 图片背景实时微调（遮罩柔化度 + 柔焦模糊度 + 文字色调）
        if (config.enabled && !nativeNight && active.type == ReaderBgType.IMAGE && !active.builtIn) {
            val sliderCard = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = HostActionUi.pillDrawable(surfaceFill, palette.divider, dp(1).coerceAtLeast(1), dp(12).toFloat())
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            // 两个滑块和色调共享这一份图片草稿，保存回调不回填旧的控件值。
            var image = active
            fun addSlider(
                label: String,
                initial: Int,
                limit: Int,
                format: (Int) -> String,
                adjust: ReaderBgPreset.(Int) -> ReaderBgPreset,
            ) {
                val valueLabel = TextView(activity).apply {
                    text = format(initial)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(palette.accentText)
                }
                sliderCard.addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(TextView(activity).apply {
                        text = label
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        setTextColor(palette.primaryText)
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(valueLabel)
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (sliderCard.childCount > 0) topMargin = dp(4)
                })
                sliderCard.addView(ScrollingSeekBar(activity).apply {
                    contentDescription = label
                    val accent = android.content.res.ColorStateList.valueOf(palette.accent)
                    thumbTintList = accent
                    progressTintList = accent
                    progressBackgroundTintList = android.content.res.ColorStateList.valueOf(palette.divider)
                    max = limit
                    progress = initial
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        private var tracking = false

                        override fun onStartTrackingTouch(sb: SeekBar) {
                            tracking = true
                            main.removeCallbacks(saveSliders)
                        }

                        override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                            if (!fromUser || !sb.isAttachedToWindow || !ownerAlive()) return
                            image = image.adjust(value)
                            if (pendingImage == null && !ModuleLifetime.beginTask()) return
                            pendingImage = image
                            valueLabel.text = format(value)
                            selectedPreview?.let { ReaderBackgroundRenderer.bindPreview(it, image) }
                            // 按键与无障碍调整没有触摸结束事件。
                            if (!tracking) {
                                main.removeCallbacks(saveSliders)
                                if (!main.postDelayed(saveSliders, 250L)) flushSliders()
                            }
                        }

                        override fun onStopTrackingTouch(sb: SeekBar) {
                            tracking = false
                            flushSliders()
                        }
                    })
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(2) })
            }
            addSlider("遮罩不透明度", image.overlayAlpha, 225, { "${(it * 100 / 255f).roundToInt()}%" }) {
                copy(overlayAlpha = it)
            }
            addSlider("模糊", image.blurRadius, 18, { if (it == 0) "原图" else it.toString() }) {
                copy(blurRadius = it)
            }

            val isLightText = Color.luminance(active.textColor) > 0.5f
            val toneRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(activity).apply {
                    text = "文字颜色"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(palette.secondaryText)
                })
                fun toneBtn(label: String, light: Boolean) = TextView(activity).apply {
                    val on = isLightText == light
                    text = label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (on) palette.accentText else palette.secondaryText)
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    background = HostActionUi.ripplePillDrawable(
                        fillColor = if (on) accentSoft else palette.rowBackground,
                        rippleColor = ripple,
                        radiusPx = dp(8).toFloat(),
                    )
                    setOnClickListener {
                        val updated = if (light) {
                            image.copy(
                                textColor = 0xFFF2F5F8.toInt(),
                                secondaryTextColor = 0xFFB8C2CE.toInt(),
                                overlayColor = 0xFF0E151C.toInt(),
                            )
                        } else {
                            image.copy(
                                textColor = 0xFF22252A.toInt(),
                                secondaryTextColor = 0xFF5D6470.toInt(),
                                overlayColor = 0xFFFFFFFF.toInt(),
                            )
                        }
                        updateConfig(config, updated)
                    }
                }
                addView(toneBtn("浅字深底", true), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) })
                addView(toneBtn("深字浅底", false), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) })
            }
            sliderCard.addView(scrollableRow(toneRow), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
            container.addView(sliderCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun scrollableRow(row: LinearLayout) = HorizontalScrollView(activity).apply {
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(row, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun buildPresetThumb(
        preset: ReaderBgPreset,
        selected: Boolean,
        palette: HostSkinPalette,
        onClick: () -> Unit,
    ): LinearLayout {
        val box = FrameLayout(activity).apply {
            clipToOutline = true
            background = HostActionUi.pillDrawable(preset.backgroundColor, radiusPx = dp(12).toFloat())
            foreground = HostActionUi.pillDrawable(
                Color.TRANSPARENT,
                if (selected) palette.accent else palette.divider,
                dp(if (selected) 2 else 1).coerceAtLeast(1),
                dp(12).toFloat(),
            )
        }
        if (preset.type == ReaderBgType.IMAGE) {
            val preview = ImageView(activity).apply { scaleType = ImageView.ScaleType.FIT_XY }
            box.addView(preview, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            if (selected) selectedPreview = preview
            ReaderBackgroundRenderer.bindPreview(preview, preset)
        }
        box.addView(TextView(activity).apply {
            text = "Aa"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.SERIF
            setTextColor(preset.textColor)
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            isSelected = selected
            setOnClickListener { onClick() }
            addView(box, LinearLayout.LayoutParams(dp(66), dp(76)))
            addView(TextView(activity).apply {
                text = preset.name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (selected) palette.accentText else palette.secondaryText)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(dp(68), WRAP_CONTENT).apply { topMargin = dp(4) })
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(10) }
        }
    }

    private fun importPhoto(night: Boolean) {
        val ownerDialog = dialog ?: return
        ReaderBackgroundImporter.launch(activity, targetNightSlot = night) { owner, _ ->
            if (!ownerAlive()) return@launch
            onChanged()
            if (dialog !== ownerDialog || !ownerDialog.isShowing) return@launch
            // 快捷导入已经提交并启用新图片，直接接收导入器的版本。
            config = ReaderBackgroundConfigStore.readLocal(owner)
            flushSliders()
            rootContainer?.let { rebuildContent(it, HostSkinPalette.from(activity)) }
        }
    }

    private fun whenSaved(action: () -> Unit) {
        if (!ownerAlive() || dialog?.isShowing != true || afterSave != null) return
        afterSave = action
        openIfReady()
    }

    private fun openIfReady() {
        if (afterSave == null || dialog?.isShowing != true) return
        flushSliders()
        if (pendingWrites != 0) return
        val action = afterSave ?: return
        afterSave = null
        action()
    }

    private fun flushSliders() {
        if (pendingImage != null) updateConfig(config, rebuild = false)
    }

    private fun endSliderEdit() {
        if (pendingImage == null) return
        main.removeCallbacks(saveSliders)
        pendingImage = null
        ModuleLifetime.finishTask()
    }

    private fun updateConfig(
        next: ReaderBackgroundConfig,
        image: ReaderBgPreset? = pendingImage,
        rebuild: Boolean = true,
        nextNight: Boolean = editingNightSlot,
    ) {
        try {
            // 切换时仍按拖动开始的槽位合并，避免把待保存的日间参数带进夜间。
            val merged = if (image == null) next else next.withPreset(image, editingNightSlot)
            editingNightSlot = nextNight
            if (merged != config) save(merged)
        } finally {
            endSliderEdit()
        }
        if (rebuild) rootContainer?.let { rebuildContent(it, HostSkinPalette.from(activity)) }
    }

    private fun save(next: ReaderBackgroundConfig) {
        val previous = config
        val target = next.copy(version = if (previous.version == Int.MAX_VALUE) 1 else previous.version + 1)
        // 下次点击以最新提交的内容为基础，较早的成功回调只刷新阅读器。
        config = target
        pendingWrites++
        val context = activity.applicationContext
        configTask({
            synchronized(ReaderBackgroundConfigStore) {
                val current = ReaderBackgroundConfigStore.readLocal(context)
                if (current == previous && ReaderBackgroundConfigStore.writeLocal(context, target)) target else current
            }
        }) { saved ->
            pendingWrites--
            if (!ownerAlive()) return@configTask
            if (saved == target) {
                onChanged()
                openIfReady()
            } else if (pendingWrites == 0) {
                endSliderEdit()
                afterSave = null
                Toast.makeText(activity, "阅读背景保存失败，请重试", Toast.LENGTH_SHORT).show()
                if (dialog?.isShowing != true) return@configTask
                config = saved ?: ReaderBackgroundConfigStore.readLocal(context)
                rootContainer?.let { rebuildContent(it, HostSkinPalette.from(activity)) }
            }
        }
    }

    private fun configTask(work: () -> ReaderBackgroundConfig, deliver: (ReaderBackgroundConfig?) -> Unit) {
        if (!ModuleLifetime.beginTask()) return
        fun complete(result: ReaderBackgroundConfig?) {
            try {
                deliver(result)
            } finally {
                ModuleLifetime.finishTask()
            }
        }
        try {
            worker.execute {
                var posted = false
                try {
                    val result = runCatching(work).onFailure {
                        ModuleFileLogger.w(TAG, "Background settings task failed", it)
                    }.getOrNull()
                    posted = main.post { complete(result) }
                } finally {
                    if (!posted) ModuleLifetime.finishTask()
                }
            }
        } catch (failure: Throwable) {
            ModuleFileLogger.w(TAG, "Cannot schedule background settings task", failure)
            complete(null)
        }
    }

    private companion object {
        const val TAG = "CWMHook.ReaderBg"
        val worker = ThreadPoolExecutor(
            0, 1, 5L, TimeUnit.SECONDS, LinkedBlockingQueue(),
        ) { task -> Thread(task, "CWMHook-QuickBackground") }
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).roundToInt()
}
