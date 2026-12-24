package com.xiyunmn.cwmhook.ui.readerbg

import android.app.Activity
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams as RowParams
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.core.hostui.ScrollingSeekBar
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundRenderer
import com.xiyunmn.cwmhook.feature.readerbg.readerWindowSize
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.common.SettingsScrollView
import com.xiyunmn.cwmhook.ui.common.blendColor
import com.xiyunmn.cwmhook.ui.common.dp
import com.xiyunmn.cwmhook.ui.common.roundRect
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class BackgroundEdit(val original: ReaderBgPreset) {
    var value = original
    var tab = 0
    var secondary = false
    var scrollY = 0
    var cropDraft: ReaderBgPreset? = null
}

/** Runs inside the settings window so the preview, keyboard and controls share its insets. */
internal class ReaderBackgroundEditor(
    private val activity: Activity,
    private val theme: PanelTheme,
    private val edit: BackgroundEdit,
    private val night: Boolean,
    private val finish: (ReaderBgPreset?) -> Unit,
) : FrameLayout(activity) {
    private val preset get() = edit.value
    private val imageMode = preset.type == ReaderBgType.IMAGE
    private val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private val sample = ReadingSample()
    private val viewer = FrameLayout(activity)
    private val defaults = if (night) ReaderBackgroundConfig.BUILT_IN_NIGHT_PRESETS.first()
        else ReaderBackgroundConfig.BUILT_IN_DAY_PRESETS.first()
    private var cropPanel: View? = null
    private val contrast = label("", 12f, theme.subText)
    private val tabs = LinearLayout(activity)
    private val controls = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = SettingsScrollView(activity)
    private val name = input(preset.name, "背景名称", 32) { edit.value = preset.copy(name = it) }
    private val nameRow = LinearLayout(activity)
    private var enlarged: ReadingSample? = null
    private var invalidInput: EditText? = null

    init {
        isFocusableInTouchMode = true
        setBackgroundColor(theme.panelBackground)
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        addView(column, MATCH_PARENT, MATCH_PARENT)
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(button("取消") { handleBack() }.apply { background = null }, px(66), WRAP_CONTENT)
            val title = if (night) "编辑夜间背景" else "编辑日间背景"
            addView(label(title, 17f, theme.text).apply { typeface = Typeface.DEFAULT_BOLD }, weight())
            addView(button("还原") {
                edit.value = edit.original
                name.setText(preset.name)
                showControls()
            }.apply { background = null }, px(66), WRAP_CONTENT)
        }
        column.addView(header, MATCH_PARENT, px(46))
        val body = LinearLayout(activity).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            isBaselineAligned = false
            setPadding(px(12), 0, px(12), 0)
        }
        column.addView(body, RowParams(MATCH_PARENT, 0, 1f))
        sample.contentDescription = "放大阅读预览"
        sample.setOnClickListener { expandPreview() }
        viewer.background = roundRect(theme.rowBackground, px(15).toFloat())
        viewer.clipToOutline = true
        viewer.addView(sample, MATCH_PARENT, MATCH_PARENT)
        body.addView(viewer, if (landscape) RowParams(0, MATCH_PARENT, 0.44f) else RowParams(MATCH_PARENT, 0, 0.25f))
        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            if (landscape) setPadding(px(10), 0, 0, 0)
            addView(contrast, MATCH_PARENT, px(27))
            tabs.setPadding(px(3), px(3), px(3), px(3))
            tabs.background = roundRect(theme.rowBackground, px(13).toFloat(), theme.separator)
            addView(tabs, MATCH_PARENT, WRAP_CONTENT)
            addView(scroll, RowParams(MATCH_PARENT, 0, 1f))
        }
        body.addView(form, if (landscape) RowParams(0, MATCH_PARENT, 0.58f) else RowParams(MATCH_PARENT, 0, 0.75f))
        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(6), 0, px(4))
            nameRow.gravity = Gravity.CENTER_VERTICAL
            nameRow.addView(label("名称", 13f, theme.subText), px(58), WRAP_CONTENT)
            nameRow.addView(name, weight())
            if (imageMode) {
                val adjust = button("调整图片") { openCrop() }.apply {
                    background = roundRect(blendColor(theme.accent, theme.rowBackground, 0.12f), px(11).toFloat())
                    typeface = Typeface.DEFAULT_BOLD
                }
                nameRow.addView(adjust, RowParams(px(92), WRAP_CONTENT).apply {
                    marginStart = px(8)
                })
            }
            addView(nameRow, RowParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(6) })
            addView(controls, MATCH_PARENT, WRAP_CONTENT)
        }
        scroll.addView(fields, MATCH_PARENT, WRAP_CONTENT)
        val footer = LinearLayout(activity).apply {
            setBackgroundColor(theme.rowBackground)
            setPadding(px(12), px(5), px(12), px(5))
            addView(button("预览") { expandPreview() }, weight().apply { marginEnd = px(10) })
            addView(button("完成编辑", true) { complete() }, RowParams(0, WRAP_CONTENT, 1.45f))
        }
        column.addView(footer, MATCH_PARENT, WRAP_CONTENT)
        showControls()
        scroll.restorePosition(edit.scrollY)
        requestFocus()
        if (edit.cropDraft != null) openCrop()
    }

    fun rememberScroll() {
        edit.scrollY = scroll.savedPosition
    }

    fun handleBack() {
        hideKeyboard()
        if (cropPanel != null) {
            closeCrop(confirm = false)
            return
        }
        val expanded = enlarged
        if (expanded != null) {
            removeView(expanded)
            getChildAt(0).visibility = VISIBLE
            enlarged = null
        } else {
            finish(null)
        }
    }

    private fun complete() {
        if (invalidInput != null) {
            invalidInput?.requestFocus()
            toast("请填写六位色值，例如 #F4ECD8")
            return
        }
        val title = preset.name.trim()
        if (title.isEmpty()) {
            nameRow.visibility = VISIBLE
            name.requestFocus()
            toast("请填写背景名称")
            return
        }
        hideKeyboard()
        finish(preset.copy(name = title))
    }

    private fun hideKeyboard() {
        requestFocus()
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
    }

    private fun expandPreview() {
        if (enlarged != null) return
        hideKeyboard()
        val preview = ReadingSample().apply {
            contentDescription = "收起阅读预览"
            setOnClickListener { handleBack() }
            render()
        }
        enlarged = preview
        getChildAt(0).visibility = INVISIBLE
        addView(preview, MATCH_PARENT, MATCH_PARENT)
    }

    private fun showControls() {
        invalidInput = null
        controls.removeAllViews()
        nameRow.visibility = if (edit.tab == 0) VISIBLE else GONE
        tabs.removeAllViews()
        val labels = listOf(if (imageMode) "图片" else "底色", "文字")
        populateButtons(tabs, labels, edit.tab) { index ->
            if (index == edit.tab) return@populateButtons
            hideKeyboard()
            edit.tab = index
            showControls()
        }
        when {
            edit.tab == labels.lastIndex -> textControls()
            !imageMode -> colorControls(preset.backgroundColor, defaults.backgroundColor, "背景颜色") {
                update(preset.copy(backgroundColor = it))
            }
            else -> overlayControls()
        }
        scroll.restorePosition(0)
        update(preset)
    }

    private fun openCrop() {
        if (cropPanel != null || !imageMode) return
        hideKeyboard()
        val initial = edit.cropDraft ?: preset
        edit.cropDraft = initial
        val window = FrameLayout(activity).apply {
            isClickable = true
            setBackgroundColor(theme.dim)
            setOnClickListener { closeCrop(confirm = false) }
        }
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = roundRect(theme.rowBackground, px(20).toFloat())
            setPadding(px(12), px(10), px(12), px(12))
        }
        val caption = label("", 13f, theme.subText)
        val crop = ReaderCropView(activity, initial) { value ->
            edit.cropDraft = value
            caption.text = "拖动图片，双指缩放  ·  " + value.zoom + "%"
        }
        crop.clipToOutline = true
        crop.background = roundRect(theme.panelBackground, px(12).toFloat())
        val tools = LinearLayout(activity).apply { isBaselineAligned = false }
        val flip = label("镜像", 14f, theme.text).apply { minimumHeight = px(42) }
        fun show(value: ReaderBgPreset) {
            edit.cropDraft = value
            crop.show(value)
            caption.text = "拖动图片，双指缩放  ·  " + value.zoom + "%"
            flip.isSelected = value.mirrored
            flip.setTextColor(if (value.mirrored) theme.buttonText else theme.text)
            flip.background = roundRect(if (value.mirrored) theme.accent else theme.panelBackground, px(11).toFloat())
        }
        tools.addView(button("重置") {
            show(preset.copy(zoom = 100, offsetX = 50, offsetY = 50, rotationDegrees = 0, mirrored = false))
        }, weight())
        tools.addView(button("旋转 90°") {
            val value = edit.cropDraft ?: return@button
            val angle = if (value.mirrored) 270 else 90
            show(value.copy(
                rotationDegrees = (value.rotationDegrees + angle) % 360,
                offsetX = 100 - value.offsetY,
                offsetY = value.offsetX,
            ))
        }, weight().apply { marginStart = px(6) })
        flip.setOnClickListener {
            val value = edit.cropDraft ?: return@setOnClickListener
            show(value.copy(mirrored = !value.mirrored, offsetX = 100 - value.offsetX))
        }
        tools.addView(flip, weight().apply { marginStart = px(6) })
        val buttons = LinearLayout(activity).apply {
            isBaselineAligned = false
            addView(button("取消") { closeCrop(confirm = false) }, weight())
            addView(button("确定", true) { closeCrop(confirm = true) }, weight().apply { marginStart = px(8) })
        }
        val title = label("调整图片", 16f, theme.text).apply { typeface = Typeface.DEFAULT_BOLD }
        val pad = px(if (landscape) 8 else 14)
        panel.addView(title, MATCH_PARENT, px(36))
        panel.addView(crop, RowParams(MATCH_PARENT, 0, 1f))
        panel.addView(caption, MATCH_PARENT, px(34))
        panel.addView(tools, MATCH_PARENT, WRAP_CONTENT)
        panel.addView(buttons, RowParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(10) })
        window.addView(panel, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER).apply {
            setMargins(pad, pad, pad, pad)
        })
        show(initial)
        cropPanel = window
        getChildAt(0).importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(window, MATCH_PARENT, MATCH_PARENT)
    }

    private fun closeCrop(confirm: Boolean) {
        val pending = edit.cropDraft
        removeView(cropPanel)
        getChildAt(0).importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        cropPanel = null
        edit.cropDraft = null
        if (confirm && pending != null) update(pending)
    }

    private fun overlayControls() {
        slider("不透明度", (preset.overlayAlpha * 100f / 255).roundToInt(), 0..88, "%") {
            update(preset.copy(overlayAlpha = (it * 2.55f).roundToInt()))
        }
        slider("模糊", preset.blurRadius, 0..18) { update(preset.copy(blurRadius = it)) }
        colorControls(preset.overlayColor, 0xFF0E151C.toInt(), "遮罩颜色") { update(preset.copy(overlayColor = it)) }
    }

    private fun textControls() {
        choices(listOf("正文", "章节与页码"), if (edit.secondary) 1 else 0) {
            edit.secondary = it == 1
            showControls()
        }
        action("自动匹配文字颜色") {
            val (body, secondary) = ReaderBackgroundConfigStore.recommendedTextColors(renderedColor())
            edit.value = preset.copy(textColor = body, secondaryTextColor = secondary)
            showControls()
        }
        val defaultColor = when {
            imageMode && edit.secondary -> 0xFFB8C2CE.toInt()
            imageMode -> 0xFFF2F5F8.toInt()
            edit.secondary -> defaults.secondaryTextColor
            else -> defaults.textColor
        }
        val field = if (edit.secondary) "辅助文字" else "正文颜色"
        colorControls(if (edit.secondary) preset.secondaryTextColor else preset.textColor, defaultColor, field) { color ->
            update(if (edit.secondary) preset.copy(secondaryTextColor = color) else preset.copy(textColor = color))
        }
    }

    private fun colorControls(initial: Int, default: Int, field: String, applyColor: (Int) -> Unit) {
        val hsv = FloatArray(3)
        Color.colorToHSV(initial, hsv)
        val sliders = mutableListOf<SeekBar>()
        val swatches = linkedMapOf<Int, TextView>()
        var syncing = false
        val chip = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        fun emptyRing() = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
        }
        val chipBorder = emptyRing()

        fun highlight(color: Int) {
            for ((candidate, button) in swatches) {
                val selected = candidate == color
                button.isSelected = selected
                val ring = button.foreground as GradientDrawable
                ring.setStroke(px(2), if (selected) theme.accent else Color.TRANSPARENT)
            }
            chip.setColor(color)
            chip.setStroke(1, theme.separator)
            chipBorder.setStroke(px(2), if (color in swatches) Color.TRANSPARENT else theme.accent)
        }
        fun setSliders(color: Int) {
            Color.colorToHSV(color, hsv)
            sliders[0].progress = hsv[0].roundToInt()
            sliders[1].progress = (hsv[1] * 100).roundToInt()
            sliders[2].progress = (hsv[2] * 100).roundToInt()
        }
        val hex = input(toHex(initial), field + "色值", 7) { value ->
            if (!syncing) {
                val digits = value.trim().removePrefix("#")
                val rgb = digits.takeIf { it.length == 6 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }
                    ?.toIntOrNull(16)
                if (rgb == null) {
                    invalidInput = this
                    error = "请输入六位色值，例如 #F4ECD8"
                } else {
                    invalidInput = null
                    error = null
                    val color = rgb or Color.BLACK
                    setSliders(color)
                    highlight(color)
                    applyColor(color)
                }
            }
        }
        fun syncHex(color: Int) {
            syncing = true
            invalidInput = null
            hex.error = null
            hex.setText(toHex(color))
            syncing = false
            highlight(color)
            applyColor(color)
        }
        // 第一格是当前项目的默认色。后五列为中性、暖棕、绿、蓝和紫，上浅下深。
        val colors = listOf(
            default, Color.WHITE, 0xFFF8E9D1.toInt(), 0xFFDFEEE2.toInt(), 0xFFE1ECF8.toInt(), 0xFFEEE5F6.toInt(),
            Color.BLACK, 0xFF42454A.toInt(), 0xFF594231.toInt(), 0xFF254738.toInt(), 0xFF223B55.toInt(), 0xFF483458.toInt(),
        )
        val palette = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(2), px(4), px(2), px(4))
        }
        colors.chunked(6).forEach { group ->
            val row = LinearLayout(activity)
            group.forEach { color ->
                val isDefault = color == default
                val fill = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    setStroke(1, theme.separator)
                }
                val button = label(if (isDefault) "默认" else "", 10.5f,
                    if (Color.luminance(color) > 0.18f) Color.BLACK else Color.WHITE).apply {
                    background = InsetDrawable(fill, px(4))
                    foreground = emptyRing()
                    contentDescription = (if (isDefault) "默认颜色 " else "颜色 ") + toHex(color)
                }
                val cell = FrameLayout(activity).apply {
                    addView(button, LayoutParams(px(39), px(39), Gravity.CENTER))
                    setOnClickListener {
                        hideKeyboard()
                        setSliders(color)
                        syncHex(color)
                    }
                }
                button.setOnClickListener { cell.performClick() }
                swatches[color] = button
                row.addView(cell, RowParams(0, px(40), 1f))
            }
            palette.addView(row, MATCH_PARENT, WRAP_CONTENT)
        }
        highlight(initial)
        controls.addView(palette, MATCH_PARENT, WRAP_CONTENT)
        val custom = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(field, 13f, theme.text), px(66), WRAP_CONTENT)
            addView(View(activity).apply {
                background = InsetDrawable(chip, px(4))
                foreground = chipBorder
            }, RowParams(px(36), px(36)).apply { marginEnd = px(10) })
            addView(hex, weight())
        }
        controls.addView(custom, RowParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(4) })
        listOf("色相", "饱和度", "明度").forEachIndexed { index, title ->
            val scale = if (index == 0) 1f else 100f
            val max = if (index == 0) 360 else 100
            sliders += slider(title, (hsv[index] * scale).roundToInt(), 0..max, if (index == 0) "°" else "%") {
                hsv[index] = it / scale
                syncHex(Color.HSVToColor(hsv))
            }
        }
    }

    private fun renderedColor() = ReaderBackgroundRenderer.representativeColor(preset)

    private fun update(next: ReaderBgPreset) {
        edit.value = next
        sample.render()
        val bg = Color.luminance(renderedColor())
        val auxiliary = edit.secondary && edit.tab == tabs.childCount - 1
        val fg = Color.luminance(if (auxiliary) preset.secondaryTextColor else preset.textColor)
        val ratio = (max(bg, fg) + 0.05f) / (min(bg, fg) + 0.05f)
        val field = if (auxiliary) "辅助文字" else "正文"
        val prefix = field + if (imageMode) "对比度约 " else "对比度 "
        val hint = if (ratio < 4.5f) "  ·  建议提高对比度" else ""
        contrast.text = prefix + String.format(Locale.ROOT, "%.1f ∶ 1", ratio) + hint
    }
    private inner class ReadingSample : FrameLayout(activity) {
        private val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val size = Point().also { readerWindowSize(activity, it) }
        private val chapter = label("第一章　风起", 13f, preset.secondaryTextColor)
        private val body = label("　　风穿过竹林，几片叶子落在窗前。远处的山还笼着一层薄雾。", 17f, preset.textColor)

        init {
            clipToOutline = true
            addView(image, MATCH_PARENT, MATCH_PARENT)
            val text = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16), px(6), px(16), px(6))
            }
            chapter.gravity = Gravity.START
            body.gravity = Gravity.START
            body.setLineSpacing(0f, 1.33f)
            body.setPadding(0, px(10), 0, 0)
            text.addView(chapter, MATCH_PARENT, WRAP_CONTENT)
            text.addView(body, MATCH_PARENT, WRAP_CONTENT)
            addView(text, MATCH_PARENT, MATCH_PARENT)
        }

        fun render() {
            background = roundRect(preset.backgroundColor, if (this === sample) px(14).toFloat() else 0f)
            if (imageMode) ReaderBackgroundRenderer.bindPreview(image, preset, size)
            chapter.setTextColor(preset.secondaryTextColor)
            body.setTextColor(preset.textColor)
        }
    }

    private fun choices(labels: List<String>, selected: Int, choose: (Int) -> Unit) {
        val row = LinearLayout(activity)
        populateButtons(row, labels, selected, choose)
        controls.addView(row, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun populateButtons(row: LinearLayout, labels: List<String>, selected: Int, choose: (Int) -> Unit) {
        row.isBaselineAligned = false
        labels.forEachIndexed { index, label ->
            val button = button(label, selected == index) { choose(index) }
            button.isSelected = selected == index
            row.addView(button, weight().apply { if (index > 0) marginStart = px(6) })
        }
    }

    private fun action(title: String, click: () -> Unit) {
        controls.addView(button(title, click = click), MATCH_PARENT, WRAP_CONTENT)
    }

    private fun slider(
        title: String,
        initial: Int,
        range: IntRange,
        suffix: String = "",
        onChange: (Int) -> Unit,
    ): SeekBar {
        val row = LinearLayout(activity).apply {
            isBaselineAligned = false
            gravity = Gravity.CENTER_VERTICAL
        }
        val amount = label(initial.toString() + suffix, 12f, theme.subText)
        val seek = ScrollingSeekBar(activity).apply {
            progressBackgroundTintList = ColorStateList.valueOf(blendColor(theme.subText, theme.rowBackground, 0.28f))
            contentDescription = title
            max = range.last - range.first
            progress = initial - range.first
            progressTintList = ColorStateList.valueOf(theme.accent)
            thumbTintList = ColorStateList.valueOf(theme.accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(view: SeekBar, progress: Int, fromUser: Boolean) {
                    val value = progress + range.first
                    amount.text = value.toString() + suffix
                    if (fromUser) onChange(value)
                }
                override fun onStartTrackingTouch(view: SeekBar) = Unit
                override fun onStopTrackingTouch(view: SeekBar) = Unit
            })
        }
        row.addView(label(title, 13f, theme.text), px(66), WRAP_CONTENT)
        row.addView(seek, RowParams(0, px(38), 1f))
        row.addView(amount, px(52), WRAP_CONTENT)
        controls.addView(row, MATCH_PARENT, WRAP_CONTENT)
        return seek
    }

    private fun input(value: String, description: String, limit: Int, changed: EditText.(String) -> Unit): EditText {
        return EditText(activity).apply {
            hint = description
            contentDescription = description
            textSize = 14f
            setTextColor(theme.text)
            setHintTextColor(theme.subText)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setPadding(px(14), px(10), px(14), px(10))
            minimumHeight = px(44)
            background = roundRect(theme.rowBackground, px(10).toFloat(), theme.separator)
            setText(value)
            filters = arrayOf(InputFilter.LengthFilter(limit))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = changed(s.toString())
            })
        }
    }

    private fun button(title: String, active: Boolean = false, click: () -> Unit): TextView {
        return label(title, 14f, if (active) theme.buttonText else theme.text).apply {
            val surface = if (active) theme.accent else theme.panelBackground
            background = roundRect(surface, px(11).toFloat())
            minimumHeight = px(40)
            setOnClickListener { click() }
        }
    }

    private fun label(title: String, size: Float, color: Int): TextView = TextView(activity).apply {
        text = title
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(color)
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
    private fun toHex(color: Int) = String.format(Locale.ROOT, "#%06X", color and 0xFFFFFF)
    private fun px(value: Int) = dp(activity, value)
    private fun weight() = RowParams(0, WRAP_CONTENT, 1f)
}
