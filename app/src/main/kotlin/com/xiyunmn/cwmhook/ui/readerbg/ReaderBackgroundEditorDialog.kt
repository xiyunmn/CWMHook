package com.xiyunmn.cwmhook.ui.readerbg

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgScaleMode
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundRenderer
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.common.blendColor
import com.xiyunmn.cwmhook.ui.common.dp
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 新建 / 编辑阅读背景工坊弹窗：
 * - 支持创建时命名与重命名；
 * - 纯色模式：实时阅读预览 + WCAG 对比度提示 + 日/夜护眼色盘 + HSL 滑条 + HEX 输入 + 一键高可读文字色；
 * - 图片模式：实时阅读预览 + 等比填满/纸纹平铺 + 遮罩柔化度 + 背景柔焦模糊度 + 浅/深文字切换。
 */
internal class ReaderBackgroundEditorDialog(
    private val activity: Activity,
    private val theme: PanelTheme,
) {
    private val daySwatches = listOf(
        0xFFF4ECD8.toInt() to 0xFF3A2E1F.toInt(),
        0xFFE3EFE4.toInt() to 0xFF233528.toInt(),
        0xFFFBF5EA.toInt() to 0xFF332B23.toInt(),
        0xFFECEFF3.toInt() to 0xFF262C36.toInt(),
    )
    private val nightSwatches = listOf(
        0xFF1A212B.toInt() to 0xFFC9D3DF.toInt(),
        0xFF0F1114.toInt() to 0xFFBDC4CE.toInt(),
        0xFF211E1B.toInt() to 0xFFCFC6BA.toInt(),
        0xFF141F1A.toInt() to 0xFFBED0C5.toInt(),
    )

    fun show(
        initial: ReaderBgPreset?,
        forNightSlot: Boolean = false,
        titleOverride: String? = null,
        onSaved: (ReaderBgPreset) -> Unit,
    ) {
        val editing = initial ?: if (forNightSlot) {
            ReaderBgPreset(
                id = "custom_color_${System.currentTimeMillis()}",
                name = "我的夜间配色",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFF1A212B.toInt(),
                textColor = 0xFFC9D3DF.toInt(),
                secondaryTextColor = 0xFF7D8B9C.toInt(),
                builtIn = false,
                nightPreset = true,
            )
        } else {
            ReaderBgPreset(
                id = "custom_color_${System.currentTimeMillis()}",
                name = "我的日间配色",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFFF4ECD8.toInt(),
                textColor = 0xFF3A2E1F.toInt(),
                secondaryTextColor = 0xFF7C6D58.toInt(),
                builtIn = false,
                nightPreset = false,
            )
        }

        var name = editing.name
        var bgColor = editing.backgroundColor
        var textColor = editing.textColor
        var subColor = editing.secondaryTextColor
        var scaleMode = editing.scaleMode
        var overlayColor = editing.overlayColor
        var overlayAlpha = editing.overlayAlpha
        var blurRadius = editing.blurRadius
        var syncingInputs = false

        val dialog = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(true)
        }

        val previewCard = FrameLayout(activity).apply { clipToOutline = true }
        val previewImage = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val previewOverlay = View(activity)
        val previewChapter = TextView(activity).apply {
            text = "第 242 章 · 实时预览"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        val previewContrast = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(activity, 8), dp(activity, 2), dp(activity, 8), dp(activity, 2))
        }
        val previewBody = TextView(activity).apply {
            text = "　　风雪敲打着窗棂，书页上的字迹柔和清晰，翻页与连续滚动均保持同样观感。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.SERIF
            setLineSpacing(0f, 1.5f)
        }

        if (editing.type == ReaderBgType.IMAGE) {
            previewCard.addView(previewImage, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            previewCard.addView(previewOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        previewCard.addView(
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 14))
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(previewChapter, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(previewContrast, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                })
                addView(previewBody, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = dp(activity, 8)
                })
            },
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
        )

        var lastPreviewBlur = -1
        fun refreshPreview() {
            val repBg = if (editing.type == ReaderBgType.IMAGE) {
                if (lastPreviewBlur != blurRadius) {
                    lastPreviewBlur = blurRadius
                    ReaderBackgroundRenderer.decodeThumbnail(editing.imagePath, dp(activity, 280), blurRadius)?.let {
                        previewImage.setImageDrawable(BitmapDrawable(activity.resources, it))
                    }
                }
                val a = overlayAlpha / 255f
                Color.rgb(
                    ((1f - a) * Color.red(bgColor) + a * Color.red(overlayColor)).roundToInt().coerceIn(0, 255),
                    ((1f - a) * Color.green(bgColor) + a * Color.green(overlayColor)).roundToInt().coerceIn(0, 255),
                    ((1f - a) * Color.blue(bgColor) + a * Color.blue(overlayColor)).roundToInt().coerceIn(0, 255),
                )
            } else {
                bgColor
            }
            previewCard.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(activity, 14).toFloat()
                setColor(bgColor)
                setStroke(dp(activity, 1).coerceAtLeast(1), theme.separator)
            }
            if (editing.type == ReaderBgType.IMAGE) {
                previewOverlay.setBackgroundColor(
                    Color.argb(overlayAlpha, Color.red(overlayColor), Color.green(overlayColor), Color.blue(overlayColor)),
                )
            }
            previewChapter.setTextColor(subColor)
            previewBody.setTextColor(textColor)
            val ratio = contrastRatio(repBg, textColor)
            val comfortable = ratio >= 4.5
            previewContrast.text = String.format(Locale.US, "对比度 %.1f:1 · %s", ratio, if (comfortable) "舒适" else "偏低")
            previewContrast.setTextColor(if (comfortable) theme.accent else 0xFFE08A3C.toInt())
            previewContrast.background = GradientDrawable().apply {
                cornerRadius = dp(activity, 10).toFloat()
                setColor(blendColor(if (comfortable) theme.accent else 0xFFE08A3C.toInt(), repBg, 0.2f))
            }
        }

        val nameInput = EditText(activity).apply {
            setText(name)
            hint = "输入背景名称"
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(18))
            setTextColor(theme.text)
            setHintTextColor(theme.subText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 10).toFloat()
                setColor(theme.panelBackground)
                setStroke(dp(activity, 1).coerceAtLeast(1), theme.separator)
            }
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    name = s?.toString()?.trim().orEmpty()
                }
            })
        }

        val controls = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionLabel("方案名称（支持重命名）"))
            addView(nameInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(activity, 12) })
        }

        if (editing.type == ReaderBgType.COLOR) {
            val hsv = FloatArray(3)
            Color.colorToHSV(bgColor, hsv)

            lateinit var bgHexInput: EditText
            lateinit var textHexInput: EditText
            lateinit var hueSeek: SeekBar
            lateinit var satSeek: SeekBar
            lateinit var valSeek: SeekBar

            fun syncControlsFromBg() {
                syncingInputs = true
                try {
                    Color.colorToHSV(bgColor, hsv)
                    hueSeek.progress = hsv[0].roundToInt().coerceIn(0, 360)
                    satSeek.progress = (hsv[1] * 100f).roundToInt().coerceIn(0, 100)
                    valSeek.progress = (hsv[2] * 100f).roundToInt().coerceIn(0, 100)
                    bgHexInput.setText(toHex(bgColor))
                    textHexInput.setText(toHex(textColor))
                } finally {
                    syncingInputs = false
                }
                refreshPreview()
            }

            bgHexInput = hexField(bgColor) { parsed ->
                if (!syncingInputs) {
                    bgColor = parsed
                    syncControlsFromBg()
                }
            }
            textHexInput = hexField(textColor) { parsed ->
                if (!syncingInputs) {
                    textColor = parsed
                    subColor = blendColor(parsed, bgColor, 0.65f)
                    refreshPreview()
                }
            }

            fun applyHsvFromSliders() {
                if (syncingInputs) return
                hsv[0] = hueSeek.progress.toFloat()
                hsv[1] = satSeek.progress / 100f
                hsv[2] = valSeek.progress / 100f
                bgColor = Color.HSVToColor(hsv)
                syncingInputs = true
                try {
                    bgHexInput.setText(toHex(bgColor))
                } finally {
                    syncingInputs = false
                }
                refreshPreview()
            }

            fun hsvSeek(maxVal: Int, initialVal: Int): SeekBar = SeekBar(activity).apply {
                max = maxVal
                progress = initialVal.coerceIn(0, maxVal)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                        if (fromUser) applyHsvFromSliders()
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                    override fun onStopTrackingTouch(sb: SeekBar?) = Unit
                })
            }
            hueSeek = hsvSeek(360, hsv[0].roundToInt())
            satSeek = hsvSeek(100, (hsv[1] * 100f).roundToInt())
            valSeek = hsvSeek(100, (hsv[2] * 100f).roundToInt())

            controls.addView(sectionLabel("日间 / 夜间精选色盘"))
            fun swatchStrip(list: List<Pair<Int, Int>>): LinearLayout = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                list.forEachIndexed { idx, (swBg, swTxt) ->
                    addView(TextView(activity).apply {
                        text = "Aa"
                        gravity = Gravity.CENTER
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(swTxt)
                        background = GradientDrawable().apply {
                            cornerRadius = dp(activity, 10).toFloat()
                            setColor(swBg)
                            setStroke(dp(activity, 1).coerceAtLeast(1), theme.separator)
                        }
                        setOnClickListener {
                            bgColor = swBg
                            textColor = swTxt
                            subColor = blendColor(swTxt, swBg, 0.65f)
                            syncControlsFromBg()
                        }
                    }, LinearLayout.LayoutParams(0, dp(activity, 36), 1f).apply {
                        if (idx < list.lastIndex) marginEnd = dp(activity, 6)
                    })
                }
            }
            controls.addView(swatchStrip(daySwatches), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(activity, 6) })
            controls.addView(swatchStrip(nightSwatches), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(activity, 12) })

            controls.addView(sectionLabel("直观调色（色相 / 饱和度 / 亮度）"))
            fun sliderRow(label: String, seek: SeekBar) = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(activity).apply {
                    text = label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(theme.subText)
                }, LinearLayout.LayoutParams(dp(activity, 46), WRAP_CONTENT))
                addView(seek, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            controls.addView(sliderRow("色相", hueSeek), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            controls.addView(sliderRow("饱和", satSeek), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            controls.addView(sliderRow("亮度", valSeek), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(activity, 10) })

            controls.addView(sectionLabel("精确色值（#RRGGBB）"))
            controls.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(labeledBox("背景色", bgHexInput), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(activity, 8) })
                addView(labeledBox("正文色", textHexInput), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(activity, 10) })

            controls.addView(TextView(activity).apply {
                text = "一键匹配高可读文字色"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(theme.accent)
                setPadding(0, dp(activity, 10), 0, dp(activity, 10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(activity, 10).toFloat()
                    setColor(blendColor(theme.accent, theme.rowBackground, 0.14f))
                }
                setOnClickListener {
                    val (t, s) = ReaderBackgroundConfigStore.recommendedTextColors(bgColor)
                    textColor = t
                    subColor = s
                    syncControlsFromBg()
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        } else {
            // 图片背景参数：缩放模式 + 遮罩柔化 + 柔焦模糊 + 文字色调
            controls.addView(sectionLabel("图片缩放模式"))
            val scaleRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val scaleButtons = mutableMapOf<ReaderBgScaleMode, TextView>()
            fun refreshScaleButtons() {
                scaleButtons.forEach { (m, tv) ->
                    val on = scaleMode == m
                    tv.setTextColor(if (on) theme.accent else theme.subText)
                    tv.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 9).toFloat()
                        setColor(if (on) blendColor(theme.accent, theme.rowBackground, 0.14f) else theme.panelBackground)
                        setStroke(dp(activity, 1).coerceAtLeast(1), if (on) theme.accent else theme.separator)
                    }
                }
            }
            ReaderBgScaleMode.entries.forEach { mode ->
                val btn = TextView(activity).apply {
                    text = mode.label
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(0, dp(activity, 9), 0, dp(activity, 9))
                    setOnClickListener {
                        scaleMode = mode
                        refreshScaleButtons()
                    }
                }
                scaleButtons[mode] = btn
                scaleRow.addView(btn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (mode == ReaderBgScaleMode.CROP) marginEnd = dp(activity, 8)
                })
            }
            refreshScaleButtons()
            controls.addView(scaleRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(activity, 12) })

            val pctText = TextView(activity).apply {
                text = "${(overlayAlpha * 100 / 255f).roundToInt()}%"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(theme.accent)
            }
            controls.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(sectionLabel("遮罩柔化透明度"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(pctText)
            })
            controls.addView(SeekBar(activity).apply {
                max = 215
                progress = overlayAlpha.coerceIn(0, 215)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                        overlayAlpha = value
                        pctText.text = "${(value * 100 / 255f).roundToInt()}%"
                        refreshPreview()
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                    override fun onStopTrackingTouch(sb: SeekBar?) = Unit
                })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(activity, 10) })

            val blurText = TextView(activity).apply {
                text = if (blurRadius == 0) "原图" else "$blurRadius"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(theme.accent)
            }
            controls.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(sectionLabel("背景柔焦模糊"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(blurText)
            })
            controls.addView(SeekBar(activity).apply {
                max = 18
                progress = blurRadius.coerceIn(0, 18)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                        blurRadius = value
                        blurText.text = if (value == 0) "原图" else "$value"
                        refreshPreview()
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                    override fun onStopTrackingTouch(sb: SeekBar?) = Unit
                })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(activity, 12) })

            controls.addView(sectionLabel("文字与遮罩色调"))
            val toneRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val lightBtn = TextView(activity)
            val darkBtn = TextView(activity)
            fun refreshTones() {
                val isLight = Color.luminance(textColor) > 0.5f
                fun style(tv: TextView, on: Boolean) {
                    tv.setTextColor(if (on) theme.accent else theme.subText)
                    tv.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 9).toFloat()
                        setColor(if (on) blendColor(theme.accent, theme.rowBackground, 0.14f) else theme.panelBackground)
                        setStroke(dp(activity, 1).coerceAtLeast(1), if (on) theme.accent else theme.separator)
                    }
                }
                style(lightBtn, isLight)
                style(darkBtn, !isLight)
            }
            lightBtn.apply {
                text = "浅字 + 暗罩"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(activity, 9), 0, dp(activity, 9))
                setOnClickListener {
                    textColor = 0xFFF2F5F8.toInt()
                    subColor = 0xFFB8C2CE.toInt()
                    overlayColor = 0xFF0E151C.toInt()
                    refreshTones()
                    refreshPreview()
                }
            }
            darkBtn.apply {
                text = "深字 + 亮罩"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(activity, 9), 0, dp(activity, 9))
                setOnClickListener {
                    textColor = 0xFF22252A.toInt()
                    subColor = 0xFF5D6470.toInt()
                    overlayColor = 0xFFFFFFFF.toInt()
                    refreshTones()
                    refreshPreview()
                }
            }
            refreshTones()
            toneRow.addView(lightBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(activity, 8) })
            toneRow.addView(darkBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            controls.addView(toneRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        refreshPreview()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 18), dp(activity, 16), dp(activity, 18), dp(activity, 14))
            addView(TextView(activity).apply {
                text = titleOverride ?: if (initial == null) "新建阅读背景" else "编辑阅读背景"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(theme.text)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(activity, 12) })
            addView(previewCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(activity, 12) })
            addView(ScrollView(activity).apply {
                addView(controls, MATCH_PARENT, WRAP_CONTENT)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                addView(TextView(activity).apply {
                    text = "取消"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    setTextColor(theme.subText)
                    setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10))
                    setOnClickListener { dialog.dismiss() }
                })
                addView(TextView(activity).apply {
                    text = "保存"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(theme.buttonText)
                    setPadding(dp(activity, 22), dp(activity, 10), dp(activity, 22), dp(activity, 10))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 10).toFloat()
                        setColor(theme.accent)
                    }
                    setOnClickListener {
                        val finalName = name.ifBlank { if (editing.type == ReaderBgType.IMAGE) "自定义图片" else "我的配色" }
                        onSaved(
                            editing.copy(
                                name = finalName,
                                backgroundColor = bgColor,
                                textColor = textColor,
                                secondaryTextColor = subColor,
                                scaleMode = scaleMode,
                                overlayColor = overlayColor,
                                overlayAlpha = overlayAlpha,
                                blurRadius = blurRadius,
                                builtIn = false,
                            ),
                        )
                        dialog.dismiss()
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(activity, 8) })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(activity, 14) })
        }

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(theme.rowBackground)
                cornerRadius = dp(activity, 18).toFloat()
            })
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
        val width = (activity.window.decorView.width * 0.92f).roundToInt().coerceAtLeast(dp(activity, 310))
        val maxH = (activity.window.decorView.height * 0.86f).roundToInt()
        dialog.window?.setLayout(width, WRAP_CONTENT)
        root.post {
            if (root.height > maxH && maxH > 0) {
                dialog.window?.setLayout(width, maxH)
            }
        }
    }

    private fun sectionLabel(text: String): TextView = TextView(activity).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(theme.subText)
        setPadding(0, 0, 0, dp(activity, 5))
    }

    private fun hexField(initialColor: Int, onParsed: (Int) -> Unit): EditText = EditText(activity).apply {
        setText(toHex(initialColor))
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        filters = arrayOf(InputFilter.LengthFilter(7))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typeface = Typeface.MONOSPACE
        setTextColor(theme.text)
        background = GradientDrawable().apply {
            cornerRadius = dp(activity, 8).toFloat()
            setColor(theme.panelBackground)
            setStroke(dp(activity, 1).coerceAtLeast(1), theme.separator)
        }
        setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8))
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val raw = s?.toString()?.trim().orEmpty()
                if (raw.matches(Regex("^#[0-9a-fA-F]{6}$"))) {
                    runCatching { Color.parseColor(raw) }.getOrNull()?.let(onParsed)
                }
            }
        })
    }

    private fun labeledBox(label: String, field: EditText): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(activity).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(theme.subText)
            setPadding(0, 0, 0, dp(activity, 3))
        })
        addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun toHex(color: Int): String = String.format(Locale.US, "#%06X", 0xFFFFFF and color)

    private fun contrastRatio(c1: Int, c2: Int): Double {
        val l1 = Color.luminance(c1).toDouble()
        val l2 = Color.luminance(c2).toDouble()
        val hi = max(l1, l2) + 0.05
        val lo = min(l1, l2) + 0.05
        return hi / lo
    }
}
