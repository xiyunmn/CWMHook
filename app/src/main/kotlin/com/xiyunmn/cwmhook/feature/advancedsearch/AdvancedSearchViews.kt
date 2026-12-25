package com.xiyunmn.cwmhook.feature.advancedsearch

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import kotlin.math.roundToInt

internal class AdvancedSearchViews(val activity: Activity, val colors: HostSkinPalette) {
    private val density = activity.resources.displayMetrics.density
    private val imeFlags = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
    val warm = when {
        colors.night -> 0xFFFFCB69.toInt()
        colors.skinKey == "green" -> 0xff36771e.toInt()
        colors.skinKey == "pink" -> 0xffa2335e.toInt()
        else -> 0xFF905700.toInt()
    }
    val tint = when {
        colors.night -> 0xFF473A22.toInt()
        colors.skinKey == "green" -> 0xffe7f4e2.toInt()
        colors.skinKey == "pink" -> 0xffffe9ef.toInt()
        else -> 0xFFFFF3D4.toInt()
    }
    val negative = if (colors.night) 0xFFFFA499.toInt() else 0xFFB2413C.toInt()
    private val negativeBg = if (colors.night) 0xFF512E2D.toInt() else 0xFFFFEFEE.toInt()
    private val preferred = if (colors.night) 0xFFA8CAFF.toInt() else 0xFF245EAA.toInt()
    private val preferredBg = if (colors.night) 0xFF233B59.toInt() else 0xFFEAF3FF.toInt()
    private val accent = if (colors.skinKey in listOf("green", "pink")) colors.accent else 0xFFFFC13D.toInt()
    val searchFill = if (colors.skinKey == "yellow") accent else warm
    private val ripple = HostActionUi.withAlpha(colors.primaryText, 0x1A)

    fun dp(value: Int) = (value * density).roundToInt()
    fun flex(height: Int = WRAP_CONTENT) = LayoutParams(0, height, 1f)
    fun remaining() = LayoutParams(MATCH_PARENT, 0, 1f)
    fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    fun View.pad(x: Int, y: Int = 0) = setPadding(dp(x), dp(y), dp(x), dp(y))
    fun View.showIf(visible: Boolean) {
        visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun label(value: String, size: Int = 13, ink: Int = colors.primaryText, bold: Boolean = false) =
        TextView(activity).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(ink)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
        }

    fun action(value: String, ink: Int = warm, click: () -> Unit) = label(value, 14, ink, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(38)
        pad(9, 4)
        background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, ripple, dp(20).toFloat())
        isFocusable = true
        setOnClickListener { click() }
    }

    fun primary(value: String, click: () -> Unit) = action(value, HostSkinPalette.readableTextOn(accent), click).apply {
        background = HostActionUi.ripplePillDrawable(accent, ripple, dp(22).toFloat())
        minHeight = dp(40)
    }

    fun chip(value: String, selected: Boolean = false, mode: TagMode = TagMode.INCLUDE, click: () -> Unit) =
        label(value).apply {
            maxLines = 1
            gravity = Gravity.CENTER
            minHeight = dp(33)
            pad(11, 5)
            isFocusable = true
            mark(selected, mode)
            setOnClickListener { click() }
        }

    private fun ink(mode: TagMode) = when (mode) {
        TagMode.INCLUDE -> warm
        TagMode.PREFER -> preferred
        TagMode.EXCLUDE -> negative
    }

    fun TextView.mark(selected: Boolean, mode: TagMode = TagMode.INCLUDE) {
        isSelected = selected
        val fill = when (mode) {
            TagMode.INCLUDE -> tint
            TagMode.PREFER -> preferredBg
            TagMode.EXCLUDE -> negativeBg
        }
        val border = if (mode == TagMode.INCLUDE) accent else ink(mode)
        setTextColor(if (selected) ink(mode) else colors.primaryText)
        background = HostActionUi.ripplePillDrawable(
            if (selected) fill else colors.rowBackground, ripple, dp(20).toFloat(),
            if (selected) border else colors.divider, dp(1).coerceAtLeast(1),
        )
    }

    fun segmentBar() = row().apply {
        pad(3, 3)
        background = HostActionUi.pillDrawable(
            HostActionUi.withAlpha(colors.primaryText, 0x12), radiusPx = dp(12).toFloat(),
        )
    }

    fun TextView.selectSegment(selected: Boolean, mode: TagMode = TagMode.INCLUDE) {
        isSelected = selected
        val fill = ink(mode)
        setTextColor(if (selected) HostSkinPalette.readableTextOn(fill) else colors.primaryText)
        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        textSize = 13f
        pad(2, 5)
        background = HostActionUi.ripplePillDrawable(if (selected) fill else Color.TRANSPARENT, ripple, dp(9).toFloat())
    }

    fun TextView.metricField(selected: Boolean) {
        isSelected = selected
        setTextColor(if (selected) warm else colors.primaryText)
        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        background = HostActionUi.ripplePillDrawable(
            if (selected) tint else colors.rowBackground, ripple, dp(10).toFloat(),
            if (selected) warm else colors.divider, dp(1),
        )
    }

    fun TextView.selectTab(active: Boolean) {
        isSelected = active
        setTextColor(if (active) warm else colors.secondaryText)
        typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val indicator = if (active) GradientDrawable().apply {
            setColor(accent)
            setSize(dp(22), dp(3))
            cornerRadius = dp(2).toFloat()
        } else null
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, indicator)
        compoundDrawablePadding = dp(5)
        setPaddingRelative(paddingStart, dp(8), paddingEnd, if (active) 0 else dp(8))
    }

    fun strip(content: LinearLayout) = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(content, WRAP_CONTENT, WRAP_CONTENT)
    }

    fun LinearLayout.append(view: View) {
        addView(view, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) })
    }

    fun input(
        value: String,
        placeholder: String,
        kind: Int = InputType.TYPE_CLASS_TEXT,
        changed: (String) -> Unit,
    ) = EditText(activity).apply {
        inputType = kind
        setSingleLine()
        textSize = 14f
        hint = placeholder
        contentDescription = placeholder
        imeOptions = EditorInfo.IME_ACTION_DONE or imeFlags
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
        minWidth = 0
        minHeight = dp(38)
        pad(10, 5)
        setTextColor(colors.primaryText)
        setHintTextColor(colors.secondaryText)
        background = HostActionUi.pillDrawable(colors.rowBackground, radiusPx = dp(10).toFloat())
        setText(value)
        setSelection(length())
        watchText(changed)
    }

    private fun EditText.watchText(changed: (String) -> Unit) {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = changed(s.toString())
        })
    }

    fun backButton(click: () -> Unit) = ImageButton(activity).apply {
        contentDescription = "返回"
        pad(0)
        background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, ripple, dp(20).toFloat())
        setImageDrawable(object : HostActionUi.TintableGlyphDrawable(colors.primaryText, dp(22)) {
            override fun draw(canvas: Canvas) {
                val unit = bounds.width() / 22f
                paint.strokeWidth = 2.1f * unit
                canvas.drawLine(14 * unit, 4 * unit, 7 * unit, 11 * unit, paint)
                canvas.drawLine(7 * unit, 11 * unit, 14 * unit, 18 * unit, paint)
            }
        })
        setOnClickListener { click() }
    }

    fun searchBox(edit: EditText, submit: () -> Unit) = row().apply {
        background = HostActionUi.pillDrawable(tint, radiusPx = dp(22).toFloat())
        edit.background = null
        edit.imeOptions = EditorInfo.IME_ACTION_SEARCH or imeFlags
        edit.setCompoundDrawablesRelativeWithIntrinsicBounds(
            HostActionUi.searchDrawable(colors.secondaryText, dp(16)), null, null, null,
        )
        edit.compoundDrawablePadding = dp(6)
        edit.submitOnEnterRelease()
        edit.setOnEditorActionListener { _, actionId, event ->
            if (event != null || actionId != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            submit()
            true
        }
        addView(edit, flex())
        val clear = ImageButton(activity).apply {
            pad(0)
            background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, ripple, dp(18).toFloat())
            setImageDrawable(HostActionUi.closeDrawable(colors.secondaryText, dp(17)))
            contentDescription = "清空" + edit.hint
            showIf(edit.length() > 0)
            setOnClickListener {
                edit.text.clear()
                edit.requestFocus()
                activity.getSystemService(InputMethodManager::class.java)?.showSoftInput(edit, 0)
            }
        }
        addView(clear, dp(34), dp(38))
        edit.watchText { clear.showIf(it.isNotEmpty()) }
    }

    @Suppress("DEPRECATION")
    fun keyboardVisible(view: View): Boolean {
        val insets = view.rootWindowInsets ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.isVisible(WindowInsets.Type.ime())
        } else {
            insets.systemWindowInsetBottom > insets.stableInsetBottom
        }
    }

    fun hideKeyboard(view: View) {
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
        view.findFocus()?.clearFocus()
    }

    fun flow() = SearchFlow(activity, dp(7))
}

/** 371 的原生 EditorAction 同时接受搜索动作和回车键。消费整次按键，只交付一次搜索动作。 */
internal fun EditText.submitOnEnterRelease() {
    var pressedKey = KeyEvent.KEYCODE_UNKNOWN
    var pressedAt = 0L
    setOnKeyListener { _, code, event ->
        if (code != KeyEvent.KEYCODE_ENTER && code != KeyEvent.KEYCODE_NUMPAD_ENTER) {
            return@setOnKeyListener false
        }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                pressedKey = code
                pressedAt = event.downTime
            }
            KeyEvent.ACTION_UP -> {
                val matched = pressedKey == code && pressedAt == event.downTime
                pressedKey = KeyEvent.KEYCODE_UNKNOWN
                if (matched && !event.isCanceled && hasWindowFocus()) onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            }
        }
        true
    }
}

internal class SearchFlow(activity: Activity, private val gap: Int) : ViewGroup(activity) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        var x = 0
        var y = 0
        var line = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            child.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
            if (x > 0 && x + child.measuredWidth > width) {
                x = 0
                y += line + gap
                line = 0
            }
            x += child.measuredWidth + gap
            line = maxOf(line, child.measuredHeight)
        }
        setMeasuredDimension(width, resolveSize(y + line, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        var x = 0
        var y = 0
        var line = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            if (x > 0 && x + child.measuredWidth > width) {
                x = 0
                y += line + gap
                line = 0
            }
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            x += child.measuredWidth + gap
            line = maxOf(line, child.measuredHeight)
        }
    }
}
