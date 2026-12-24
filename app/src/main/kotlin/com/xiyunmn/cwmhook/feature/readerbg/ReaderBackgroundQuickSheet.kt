package com.xiyunmn.cwmhook.feature.readerbg

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgNightPolicy
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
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
    private val onOpenFullManager: () -> Unit,
) {
    private var dialog: Dialog? = null
    private var rootContainer: LinearLayout? = null
    private var editingNightSlot: Boolean = HostSkinResolver.currentSkinKey(activity) == "night"

    fun show() {
        if (XposedCompat.isRetiring() || activity.isFinishing || activity.isDestroyed) return
        if (dialog?.isShowing == true) return
        editingNightSlot = HostSkinResolver.currentSkinKey(activity) == "night"
        val d = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(true)
        }
        val palette = HostSkinPalette.from(activity)
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(18))
        }
        rootContainer = container
        rebuildContent(container, palette)
        d.setContentView(container)
        d.setOnDismissListener {
            dialog = null
            rootContainer = null
        }
        d.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(palette.rowBackground)
                val r = dp(20).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            })
            setGravity(Gravity.BOTTOM)
            setDimAmount(0.16f)
            setLayout(MATCH_PARENT, WRAP_CONTENT)
        }
        d.show()
        dialog = d
    }

    fun dismiss() {
        dialog?.let { if (it.isShowing) runCatching { it.dismiss() } }
        dialog = null
        rootContainer = null
    }

    private fun rebuildContent(container: LinearLayout, palette: HostSkinPalette) {
        container.removeAllViews()
        val config = ReaderBackgroundConfigStore.readLocal(activity)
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
                text = "管理与新建 →"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.buttonText)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = HostActionUi.ripplePillDrawable(
                    fillColor = palette.accent,
                    rippleColor = HostActionUi.withAlpha(palette.buttonText, 0x33),
                    radiusPx = dp(13).toFloat(),
                )
                setOnClickListener { onOpenFullManager() }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        container.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })

        // 日间/夜间槽位切换 + 导入图片按钮
        val slotRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            fun slotChip(label: String, night: Boolean) = TextView(activity).apply {
                val on = editingNightSlot == night
                text = label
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
                    if (editingNightSlot != night) {
                        editingNightSlot = night
                        rootContainer?.let { rebuildContent(it, HostSkinPalette.from(activity)) }
                    }
                }
            }
            addView(slotChip("日间背景", false), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(slotChip("夜间背景", true), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
            addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
            addView(TextView(activity).apply {
                text = "+ 导入照片"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.accentText)
                setPadding(dp(11), dp(5), dp(11), dp(5))
                background = HostActionUi.ripplePillDrawable(accentSoft, ripple, dp(11).toFloat())
                setOnClickListener {
                    ReaderBackgroundImporter.launch(activity, targetNightSlot = editingNightSlot) { _, _ ->
                        onChanged()
                        rootContainer?.let { rebuildContent(it, HostSkinPalette.from(activity)) }
                    }
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        container.addView(slotRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })

        // 夜间策略一行
        val policyRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            ReaderBgNightPolicy.entries.forEachIndexed { idx, policy ->
                val selected = config.nightPolicy == policy
                addView(TextView(activity).apply {
                    text = policy.label
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (selected) palette.accentText else palette.secondaryText)
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    background = HostActionUi.ripplePillDrawable(
                        fillColor = if (selected) accentSoft else surfaceFill,
                        rippleColor = ripple,
                        radiusPx = dp(9).toFloat(),
                    )
                    setOnClickListener {
                        if (config.nightPolicy != policy) updateConfig(config.copy(nightPolicy = policy))
                    }
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                })
            }
        }
        container.addView(policyRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })

        // 横向缩略方案卡（优先展示自定义项 + 当前槽位对应预设 + 另一套预设）
        val orderedPresets = buildList {
            addAll(config.customItems)
            if (editingNightSlot) {
                addAll(ReaderBackgroundConfig.BUILT_IN_NIGHT_PRESETS)
                addAll(ReaderBackgroundConfig.BUILT_IN_DAY_PRESETS)
            } else {
                addAll(ReaderBackgroundConfig.BUILT_IN_DAY_PRESETS)
                addAll(ReaderBackgroundConfig.BUILT_IN_NIGHT_PRESETS)
            }
        }
        val strip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (preset in orderedPresets) {
            strip.addView(buildPresetThumb(preset, selected = config.enabled && preset.id == active.id, palette) {
                val next = if (editingNightSlot) {
                    config.copy(enabled = true, nightActiveId = preset.id)
                } else {
                    config.copy(enabled = true, dayActiveId = preset.id)
                }
                updateConfig(next)
            })
        }
        val scroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(strip, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        container.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })

        // 图片背景实时微调（遮罩柔化度 + 柔焦模糊度 + 文字色调）
        if (config.enabled && active.type == ReaderBgType.IMAGE && !active.builtIn) {
            val sliderCard = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = HostActionUi.pillDrawable(surfaceFill, palette.divider, dp(1).coerceAtLeast(1), dp(12).toFloat())
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            val pctLabel = TextView(activity).apply {
                text = "${(active.overlayAlpha * 100 / 255f).roundToInt()}%"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.accentText)
            }
            sliderCard.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(TextView(activity).apply {
                    text = "图片遮罩柔化"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(palette.primaryText)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(pctLabel)
            })
            sliderCard.addView(SeekBar(activity).apply {
                max = 215
                progress = active.overlayAlpha.coerceIn(0, 215)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                        pctLabel.text = "${(value * 100 / 255f).roundToInt()}%"
                        if (fromUser) {
                            val latest = ReaderBackgroundConfigStore.readLocal(activity)
                            val cur = latest.customItems.firstOrNull { it.id == active.id } ?: active
                            updateCustomPreset(latest, cur.copy(overlayAlpha = value), rebuild = false)
                        }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                    override fun onStopTrackingTouch(sb: SeekBar?) = Unit
                })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(2) })

            val blurLabel = TextView(activity).apply {
                text = if (active.blurRadius == 0) "原图" else "${active.blurRadius}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.accentText)
            }
            sliderCard.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(TextView(activity).apply {
                    text = "背景柔焦模糊"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(palette.primaryText)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(blurLabel)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
            sliderCard.addView(SeekBar(activity).apply {
                max = 18
                progress = active.blurRadius.coerceIn(0, 18)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                        blurLabel.text = if (value == 0) "原图" else "$value"
                        if (fromUser) {
                            val latest = ReaderBackgroundConfigStore.readLocal(activity)
                            val cur = latest.customItems.firstOrNull { it.id == active.id } ?: active
                            updateCustomPreset(latest, cur.copy(blurRadius = value), rebuild = false)
                        }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                    override fun onStopTrackingTouch(sb: SeekBar?) = Unit
                })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(2) })

            val isLightText = Color.luminance(active.textColor) > 0.5f
            val toneRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(activity).apply {
                    text = "文字色调："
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
                        val latest = ReaderBackgroundConfigStore.readLocal(activity)
                        val cur = latest.customItems.firstOrNull { it.id == active.id } ?: active
                        val updated = if (light) {
                            cur.copy(
                                textColor = 0xFFF2F5F8.toInt(),
                                secondaryTextColor = 0xFFB8C2CE.toInt(),
                                overlayColor = 0xFF0E151C.toInt(),
                            )
                        } else {
                            cur.copy(
                                textColor = 0xFF22252A.toInt(),
                                secondaryTextColor = 0xFF5D6470.toInt(),
                                overlayColor = 0xFFFFFFFF.toInt(),
                            )
                        }
                        updateCustomPreset(latest, updated, rebuild = true)
                    }
                }
                addView(toneBtn("浅字 + 暗罩", true), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) })
                addView(toneBtn("深字 + 亮罩", false), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) })
            }
            sliderCard.addView(toneRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
            container.addView(sliderCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun buildPresetThumb(
        preset: ReaderBgPreset,
        selected: Boolean,
        palette: HostSkinPalette,
        onClick: () -> Unit,
    ): LinearLayout {
        val box = FrameLayout(activity).apply {
            clipToOutline = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(preset.backgroundColor)
                setStroke(
                    dp(if (selected) 2 else 1).coerceAtLeast(1),
                    if (selected) palette.accent else palette.divider,
                )
            }
        }
        if (preset.type == ReaderBgType.IMAGE) {
            ReaderBackgroundRenderer.decodeThumbnail(preset.imagePath, dp(88), preset.blurRadius)?.let { thumb ->
                box.addView(ImageView(activity).apply {
                    setImageDrawable(BitmapDrawable(activity.resources, thumb))
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            box.addView(View(activity).apply {
                setBackgroundColor(HostActionUi.withAlpha(preset.overlayColor, preset.overlayAlpha))
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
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

    private fun updateConfig(next: ReaderBackgroundConfig) {
        val bumped = next.copy(version = if (next.version == Int.MAX_VALUE) 1 else next.version + 1)
        if (ReaderBackgroundConfigStore.writeLocal(activity, bumped)) {
            onChanged()
            rootContainer?.let { rebuildContent(it, HostSkinPalette.from(activity)) }
        }
    }

    private fun updateCustomPreset(config: ReaderBackgroundConfig, updated: ReaderBgPreset, rebuild: Boolean) {
        val replaced = config.customItems.map { if (it.id == updated.id) updated else it }
        val next = config.copy(
            customItems = replaced,
            version = if (config.version == Int.MAX_VALUE) 1 else config.version + 1,
        )
        if (ReaderBackgroundConfigStore.writeLocal(activity, next)) {
            onChanged()
            if (rebuild) rootContainer?.let { rebuildContent(it, HostSkinPalette.from(activity)) }
        }
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).roundToInt()
}
