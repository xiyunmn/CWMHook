package com.xiyunmn.cwmhook.feature.listening.voice

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.feature.listening.PLAYER_GOLD
import com.xiyunmn.cwmhook.feature.listening.PLAYER_PANEL
import com.xiyunmn.cwmhook.feature.listening.PLAYER_TEXT
import kotlin.math.roundToInt

internal fun Activity.voiceReady() = !isDestroyed && !isFinishing && !XposedCompat.isRetiring()

internal fun Activity.notice(message: String) {
    if (voiceReady()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

internal fun Throwable.displayProblem() = (this as? VoiceProblem)?.message ?: "语音操作失败，请检查配置"

internal class VoiceSheet(
    val activity: Activity,
    title: String,
    private val parent: VoiceSheet? = null,
    private val inPlayer: Boolean = parent?.inPlayer == true,
) : View.OnAttachStateChangeListener {
    val palette: HostSkinPalette = parent?.palette ?: HostSkinPalette.from(activity).let { colors ->
        if (inPlayer) colors.copy(
            night = true, rowBackground = PLAYER_PANEL, primaryText = PLAYER_TEXT,
            secondaryText = 0xffb7c4c8.toInt(), accent = PLAYER_GOLD,
        ) else colors
    }
    private val actionColor = when {
        palette.night -> PLAYER_GOLD
        palette.skinKey == "pink" -> 0xffa2335e.toInt()
        palette.skinKey == "green" -> 0xff36771e.toInt()
        else -> 0xff885508.toInt()
    }
    private val dialog = if (inPlayer) Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar) else Dialog(activity)
    private val children = mutableSetOf<VoiceSheet>()
    private val root = column()
    val body = column()
    private val scroll = ScrollView(activity)
    private var closed = false
    var onClose: () -> Unit = {}
    val alive get() = !closed && activity.voiceReady()

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener { close() }
        dialog.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(palette.rowBackground)
                val radius = dp(20).toFloat()
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            })
            setGravity(Gravity.BOTTOM)
            if (inPlayer) setDimAmount(.38f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        root.setPadding(dp(16), dp(8), dp(16), dp(12))
        root.addView(View(activity).apply {
            background = HostActionUi.pillDrawable(HostActionUi.withAlpha(palette.primaryText, 43), radiusPx = dp(2).toFloat())
        }, LinearLayout.LayoutParams(dp(30), dp(3)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        root.addView(line().apply {
            addView(label(title, 17).apply { setTypeface(null, Typeface.BOLD) }, weight())
            addView(button("关闭") { close() })
        })
        scroll.addView(body, MATCH_PARENT, WRAP_CONTENT)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        dialog.setContentView(root)
    }

    fun open(): Boolean {
        if (!alive || parent?.alive == false) {
            close()
            return false
        }
        parent?.children?.add(this)
        windows.add(this)
        activity.window.decorView.addOnAttachStateChangeListener(this)
        return try {
            dialog.show()
            dialog.window?.setLayout(MATCH_PARENT, WRAP_CONTENT)
            true
        } catch (_: Exception) {
            close()
            false
        }
    }

    fun close() {
        if (closed) return
        closed = true
        children.toList().forEach { it.close() }
        windows.remove(this)
        parent?.children?.remove(this)
        activity.window.decorView.removeOnAttachStateChangeListener(this)
        dialog.setOnDismissListener(null)
        runCatching { dialog.dismiss() }
        onClose()
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = close()

    fun child(title: String) = VoiceSheet(activity, title, this)

    private fun dp(n: Int) = (n * activity.resources.displayMetrics.density).roundToInt()
    private fun weight() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun line() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }

    fun label(value: String, size: Int = 14, color: Int = palette.primaryText) = TextView(activity).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
        setTextColor(color)
        setPadding(dp(5), dp(5), dp(5), dp(5))
    }

    fun note(value: String) {
        body.addView(label(value, 13, palette.secondaryText))
    }

    fun section(value: String) {
        body.addView(label(value, 13, palette.secondaryText).apply {
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(5), dp(12), dp(5), dp(4))
        })
    }

    private fun TextView.action(block: () -> Unit) {
        minimumHeight = dp(44)
        isFocusable = true
        background = RippleDrawable(
            ColorStateList.valueOf((palette.accent and 0xffffff) or 0x24000000),
            null,
            GradientDrawable().apply { setColor(-1); cornerRadius = dp(10).toFloat() },
        )
        setOnClickListener { if (alive) block() }
    }

    private fun button(title: String, click: () -> Unit) = label(title, 14, actionColor).apply {
        gravity = Gravity.CENTER
        setPadding(dp(9), dp(4), dp(9), dp(4))
        action(click)
    }

    fun primary(title: String, click: () -> Unit) {
        val accent = palette.accent
        val control = button(title, click).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(HostSkinPalette.readableTextOn(accent))
            background = HostActionUi.ripplePillDrawable(accent, 0x26000000, dp(14).toFloat())
        }
        body.addView(control, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(6)
            bottomMargin = dp(6)
        })
    }

    fun actions(vararg options: Pair<String, () -> Unit>, footer: Boolean = false) {
        val target = if (footer) root else body
        target.addView(line().apply {
            for ((name, block) in options) addView(button(name, block), weight())
        })
    }

    fun voiceScope(forBook: Boolean, switch: (Boolean) -> Unit) {
        val bar = line().apply {
            background = HostActionUi.pillDrawable(HostActionUi.withAlpha(palette.primaryText, 17), radiusPx = dp(14).toFloat())
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        for (local in listOf(true, false)) {
            val tab = button(if (local) "仅本书" else "全局默认") { switch(local) }
            tab.isSelected = local == forBook
            if (tab.isSelected) {
                tab.typeface = Typeface.DEFAULT_BOLD
                tab.background = HostActionUi.ripplePillDrawable(
                    HostActionUi.withAlpha(palette.accent, 44), HostActionUi.withAlpha(palette.accent, 60),
                    dp(11).toFloat(), HostActionUi.withAlpha(palette.accent, 188), dp(1),
                )
            } else tab.setTextColor(palette.secondaryText)
            bar.addView(tab, LinearLayout.LayoutParams(0, dp(38), 1f))
        }
        body.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(dp(3), dp(5), dp(3), dp(6))
        })
    }

    fun row(value: String, vararg actions: Pair<String, () -> Unit>, selected: Boolean = false, select: (() -> Unit)? = null) {
        body.addView(line().apply {
            if (selected) {
                background = HostActionUi.pillDrawable(HostActionUi.withAlpha(palette.accent, 29), radiusPx = dp(12).toFloat())
            }
            addView(label(if (selected) "✓  $value" else value).apply {
                isSelected = selected
                if (selected) setTextColor(actionColor)
                gravity = Gravity.CENTER_VERTICAL
                if (select != null) action(select)
            }, weight())
            for ((name, block) in actions) addView(button(name, block))
        })
    }

    fun field(value: String, hintText: String, multi: Boolean = false) = EditText(dialog.context).apply {
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        hint = hintText
        setTextColor(palette.primaryText)
        setHintTextColor(palette.secondaryText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            if (multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        isSaveEnabled = false
        filters = arrayOf(InputFilter.LengthFilter(if (multi) 65536 else 64))
        setText(value)
        body.addView(this, MATCH_PARENT, WRAP_CONTENT)
    }

    fun confirm(title: String, message: String, positive: String, accept: () -> Unit) {
        val prompt = child(title)
        prompt.note(message)
        prompt.actions("取消" to { prompt.close() }, positive to {
            prompt.close()
            accept()
        })
        prompt.open()
    }

    companion object {
        private val windows = mutableSetOf<VoiceSheet>()
        fun releaseAll() = windows.toList().forEach { it.close() }
    }
}
