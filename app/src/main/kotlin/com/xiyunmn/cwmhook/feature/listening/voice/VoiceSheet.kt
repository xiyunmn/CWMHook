package com.xiyunmn.cwmhook.feature.listening.voice

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.text.InputFilter
import android.text.InputType
import android.text.method.TransformationMethod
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
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
import com.xiyunmn.cwmhook.feature.listening.ListeningIcon
import com.xiyunmn.cwmhook.feature.listening.ListeningTheme
import com.xiyunmn.cwmhook.feature.listening.PlayerIcon
import com.xiyunmn.cwmhook.feature.listening.listenDp

internal fun Activity.voiceReady() = !isDestroyed && !isFinishing && !XposedCompat.isRetiring()

internal fun Activity.notice(message: String) {
    if (voiceReady()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

internal fun Throwable.displayProblem() = (this as? VoiceProblem)?.message ?: "语音操作失败，请检查配置"

/** 只改变显示内容。保留普通文本的输入类型、粘贴操作和原有换行。 */
private object ConcealedText : TransformationMethod {
    override fun getTransformation(source: CharSequence, view: View) = object : CharSequence {
        override val length get() = source.length
        override fun get(index: Int) = if (source[index] == '\n') '\n' else '•'
        override fun subSequence(startIndex: Int, endIndex: Int) = buildString(endIndex - startIndex) {
            for (i in startIndex until endIndex) append(if (source[i] == '\n') '\n' else '•')
        }
        override fun toString() = subSequence(0, length)
    }

    override fun onFocusChanged(view: View, text: CharSequence, focused: Boolean, direction: Int, rect: Rect?) = Unit
}

internal fun EditText.showContents(visible: Boolean) {
    val start = selectionStart
    val end = selectionEnd
    transformationMethod = if (visible) null else ConcealedText
    if (start >= 0 && end >= 0) setSelection(start, end)
}

internal data class SheetTile(
    val title: String,
    val icon: PlayerIcon,
    val detail: String = "",
    val selected: Boolean = false,
    val click: () -> Unit,
)

internal class VoiceSheet(
    val activity: Activity,
    title: String,
    private val parent: VoiceSheet? = null,
    private val fullScreen: Boolean = false,
) : View.OnAttachStateChangeListener {
    val colors: ListeningTheme = if (fullScreen) ListeningTheme(activity) else parent?.colors ?: ListeningTheme(activity)
    private val actionColor = colors.link
    private val dialog = Dialog(activity, when {
        fullScreen && colors.night -> android.R.style.Theme_Material_NoActionBar
        fullScreen -> android.R.style.Theme_Material_Light_NoActionBar
        colors.night -> android.R.style.Theme_Material_Dialog_NoActionBar
        else -> android.R.style.Theme_Material_Light_Dialog_NoActionBar
    })
    private val screen = if (fullScreen) ModuleSystemBarFrame(activity) else null
    private val header = line()
    private val children = mutableSetOf<VoiceSheet>()
    private val root = object : LinearLayout(activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                resources.displayMetrics.heightPixels
            } else MeasureSpec.getSize(heightMeasureSpec)
            if (fullScreen) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val limit = if (available > dp(450)) available * 85 / 100 else available
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }
    }.apply { orientation = LinearLayout.VERTICAL }
    val body = column()
    private val scroll = ScrollView(activity)
    private var closed = false
    private var renderList: (VoiceSheet.() -> Unit)? = null
    var onClose: () -> Unit = {}
    val alive get() = !closed && activity.voiceReady()
    val hasChildren get() = children.isNotEmpty()

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener { close() }
        if (screen != null) {
            ModuleSystemBarWindows.mark(dialog.window)
            dialog.setContentView(screen)
        } else prepareSheet(title)
    }

    private fun prepareSheet(title: String) {
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            setDimAmount(.38f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        root.background = HostActionUi.pillDrawable(colors.surface, radiusPx = dp(24).toFloat())
        root.setPadding(dp(16), dp(9), dp(16), dp(14))
        root.addView(View(activity).apply {
            background = HostActionUi.pillDrawable(HostActionUi.withAlpha(colors.text, 42), radiusPx = dp(2).toFloat())
        }, LinearLayout.LayoutParams(dp(32), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        root.addView(header.apply {
            addView(label(title, 18).apply {
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, weight())
            addView(ListeningIcon(activity, PlayerIcon.EXIT, colors.sub, 21).apply {
                contentDescription = "关闭"
                action { close() }
            }, dp(44), dp(44))
        }, MATCH_PARENT, WRAP_CONTENT)
        scroll.addView(body, MATCH_PARENT, WRAP_CONTENT)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        dialog.setContentView(column().apply {
            setPadding(dp(10), 0, dp(10), dp(12))
            addView(root, MATCH_PARENT, WRAP_CONTENT)
        })
    }

    fun headerAction(text: String, click: () -> Unit) {
        header.addView(button(text, click), if (fullScreen) header.childCount else 1)
    }

    fun content(view: View) {
        checkNotNull(screen).addView(view, MATCH_PARENT, MATCH_PARENT)
    }

    fun open(): Boolean {
        if (!alive || parent?.alive == false) {
            close()
            return false
        }
        parent?.children?.add(this)
        parent?.syncChildren()
        windows.add(this)
        activity.window.decorView.addOnAttachStateChangeListener(this)
        return try {
            dialog.show()
            if (screen != null) {
                screen.configure(checkNotNull(dialog.window), colors.page, colors.surface)
            } else {
                val width = minOf(activity.resources.displayMetrics.widthPixels, dp(540))
                dialog.window?.setLayout(width, WRAP_CONTENT)
            }
            true
        } catch (_: Exception) {
            close()
            false
        }
    }

    private fun syncChildren() {
        if (closed || fullScreen) return
        root.visibility = if (children.isEmpty()) View.VISIBLE else View.INVISIBLE
        dialog.window?.setDimAmount(if (children.isEmpty()) .38f else 0f)
    }

    fun useList(view: View, height: Int) {
        root.removeView(scroll)
        if (view.parent === root) {
            view.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, height, 1f)
        } else root.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, height, 1f))
    }

    fun close() {
        if (closed) return
        closed = true
        children.toList().forEach { it.close() }
        windows.remove(this)
        parent?.children?.remove(this)
        parent?.syncChildren()
        activity.window.decorView.removeOnAttachStateChangeListener(this)
        dialog.setOnDismissListener(null)
        runCatching { dialog.dismiss() }
        onClose()
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = close()

    fun child(title: String) = VoiceSheet(activity, title, this)

    /** 只更新数据列表。编辑页保留自己的输入、焦点和滚动位置。 */
    fun bindList(render: VoiceSheet.() -> Unit) {
        renderList = render
        render()
    }

    fun refreshLists() {
        if (!alive) return
        renderList?.let { render ->
            val offset = scroll.scrollY
            body.removeAllViews()
            render()
            scroll.post { if (alive) scroll.scrollTo(0, offset) }
        }
        children.toList().forEach { it.refreshLists() }
    }

    fun page(title: String): VoiceSheet = VoiceSheet(activity, title, this, true).apply {
        root.setBackgroundColor(colors.page)
        root.setPadding(dp(16), 0, dp(16), dp(10))
        root.isFocusableInTouchMode = true
        header.addView(ListeningIcon(activity, PlayerIcon.ARROW_BACK, colors.text, 22).apply {
            contentDescription = "返回"
            action { close() }
        }, dp(44), dp(50))
        header.addView(label(title, 19).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, weight())
        root.addView(header, MATCH_PARENT, WRAP_CONTENT)
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(body, MATCH_PARENT, WRAP_CONTENT)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        content(root)
        root.requestFocus()
    }

    fun footerNote() = label("", 14, colors.link).apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        root.addView(this, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun dp(n: Int) = activity.listenDp(n)
    private fun weight() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun line() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }

    fun label(value: String, size: Int = 14, color: Int = colors.text) = TextView(activity).apply {
        text = value
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
        setTextColor(color)
        setPadding(dp(5), dp(5), dp(5), dp(5))
    }

    fun note(value: String) {
        body.addView(label(value, 14, colors.sub).apply { setLineSpacing(dp(3).toFloat(), 1f) })
    }

    fun section(value: String) {
        body.addView(label(value, 13, colors.sub).apply {
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(5), dp(12), dp(5), dp(4))
        })
    }

    private fun View.action(block: () -> Unit) {
        minimumHeight = dp(44)
        isFocusable = true
        background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, colors.ripple, dp(12).toFloat())
        setOnClickListener { if (alive) block() }
    }

    private fun button(title: String, click: () -> Unit) = label(title, 14, actionColor).apply {
        gravity = Gravity.CENTER
        setPadding(dp(9), dp(4), dp(9), dp(4))
        action(click)
    }

    private fun TextView.emphasize() {
        typeface = Typeface.DEFAULT_BOLD
        textSize = 16f
        minHeight = dp(48)
        setTextColor(colors.onAccent)
        background = HostActionUi.ripplePillDrawable(colors.accent, colors.ripple, dp(24).toFloat())
    }

    fun primary(title: String, footer: Boolean = false, click: () -> Unit): TextView {
        val control = button(title, click).apply { emphasize() }
        (if (footer) root else body).addView(control, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(9)
        })
        return control
    }

    fun outline(title: String, click: () -> Unit) {
        body.addView(button(title, click).apply {
            typeface = Typeface.DEFAULT_BOLD
            background = HostActionUi.ripplePillDrawable(colors.quiet, colors.ripple, dp(14).toFloat())
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(7) })
    }

    fun actions(vararg options: Pair<String, () -> Unit>, footer: Boolean = false) {
        val target = if (footer) root else body
        target.addView(line().apply {
            options.forEachIndexed { index, (name, block) ->
                val control = button(name, block)
                if (footer && index == options.lastIndex) control.emphasize()
                addView(control, weight())
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
    }

    fun tabs(first: String, second: String, firstSelected: Boolean, switch: (Boolean) -> Unit) {
        val bar = line().apply {
            background = HostActionUi.pillDrawable(colors.quiet, radiusPx = dp(13).toFloat())
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        for (left in listOf(true, false)) {
            val tab = button(if (left) first else second) { if (left != firstSelected) switch(left) }
            tab.isSelected = left == firstSelected
            tab.minimumHeight = dp(38)
            if (tab.isSelected) {
                tab.typeface = Typeface.DEFAULT_BOLD
                tab.background = HostActionUi.ripplePillDrawable(colors.surface, colors.ripple, dp(10).toFloat())
                tab.elevation = dp(1).toFloat()
            } else tab.setTextColor(colors.sub)
            bar.addView(tab, weight())
        }
        body.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(0, dp(5), 0, dp(5))
        })
    }

    fun choices(options: List<String>, selected: Int, change: (Int) -> Unit) {
        val strip = line().apply {
            background = HostActionUi.pillDrawable(colors.quiet, radiusPx = dp(14).toFloat())
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        fun show(index: Int) {
            for (i in options.indices) {
                val tab = strip.getChildAt(i) as TextView
                tab.isSelected = index == i
                tab.setTextColor(if (tab.isSelected) colors.link else colors.sub)
                tab.typeface = if (tab.isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                tab.background = HostActionUi.ripplePillDrawable(
                    if (tab.isSelected) colors.surface else Color.TRANSPARENT, colors.ripple, dp(11).toFloat(),
                )
            }
        }
        options.forEachIndexed { index, option ->
            strip.addView(button(option) {
                show(index)
                change(index)
            }, weight())
        }
        show(selected)
        body.addView(strip, MATCH_PARENT, WRAP_CONTENT)
    }

    fun tiles(items: List<SheetTile>) {
        for (pair in items.chunked(2)) {
            body.addView(line().apply {
                for (item in pair) {
                    val ink = if (item.selected) colors.link else colors.text
                    val tile = column().apply {
                        action(item.click)
                        gravity = Gravity.CENTER
                        minimumHeight = dp(82)
                        setPadding(dp(4), dp(10), dp(4), dp(9))
                        isSelected = item.selected
                        contentDescription = listOf(item.title, item.detail).filter(String::isNotBlank).joinToString("，")
                        background = HostActionUi.ripplePillDrawable(
                            if (item.selected) colors.soft else colors.quiet, colors.ripple, dp(15).toFloat(),
                            if (item.selected) colors.accent else Color.TRANSPARENT, dp(1),
                        )
                        val glyph = if (item.selected) PlayerIcon.CHECK else item.icon
                        addView(ListeningIcon(activity, glyph, ink, 22), dp(24), dp(24))
                        addView(label(item.title, 15, ink).apply {
                            gravity = Gravity.CENTER
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            if (item.selected) typeface = Typeface.DEFAULT_BOLD
                        })
                        if (item.detail.isNotBlank()) addView(label(item.detail, 12, colors.sub).apply {
                            gravity = Gravity.CENTER
                            setSingleLine()
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(dp(2), 0, dp(2), 0)
                        }, MATCH_PARENT, WRAP_CONTENT)
                    }
                    addView(tile, weight().apply { if (childCount != 0) marginStart = dp(9) })
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        }
    }

    fun item(icon: PlayerIcon, title: String, value: String = "", selected: Boolean = false, click: () -> Unit) {
        body.addView(line().apply {
            action(click)
            minimumHeight = dp(54)
            isSelected = selected
            val ink = if (selected) actionColor else colors.text
            val leading = ListeningIcon(activity, if (selected) PlayerIcon.CHECK else icon, actionColor, 20)
            if (fullScreen) {
                minimumHeight = dp(62)
                leading.background = HostActionUi.pillDrawable(colors.soft, radiusPx = dp(12).toFloat())
                addView(leading, dp(38), dp(38))
                addView(column().apply {
                    setPadding(dp(8), dp(6), dp(6), dp(6))
                    addView(label(title, 16, ink).apply {
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(dp(4), 0, 0, 0)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    if (value.isNotEmpty()) addView(label(value, 13, colors.sub).apply {
                        setPadding(dp(4), dp(3), 0, 0)
                    })
                }, weight())
            } else {
                addView(leading, dp(32), dp(36))
                addView(label(title, 15, ink), weight())
                if (value.isNotEmpty()) addView(label(value, 13, colors.sub).apply {
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    maxWidth = dp(136)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            addView(ListeningIcon(activity, PlayerIcon.CHEVRON, colors.sub, 16), dp(18), dp(32))
        }, MATCH_PARENT, WRAP_CONTENT)
    }

    fun sectionAction(title: String, action: String, click: () -> Unit): TextView {
        val control = button(action, click)
        body.addView(line().apply {
            addView(label(title, 14, colors.sub).apply { typeface = Typeface.DEFAULT_BOLD }, weight())
            addView(control)
        })
        return control
    }

    fun row(value: String, vararg actions: Pair<String, () -> Unit>, selected: Boolean = false, select: (() -> Unit)? = null) {
        body.addView(line().apply {
            if (selected) {
                background = HostActionUi.pillDrawable(HostActionUi.withAlpha(colors.accent, 29), radiusPx = dp(12).toFloat())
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
        setTextColor(colors.text)
        setHintTextColor(colors.sub)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            if (multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        isSaveEnabled = false
        filters = arrayOf(InputFilter.LengthFilter(if (multi) 65536 else 64))
        background = HostActionUi.pillDrawable(colors.quiet, radiusPx = dp(12).toFloat())
        setPadding(dp(12), dp(12), dp(12), dp(12))
        minHeight = dp(46)
        setText(value)
        body.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(5) })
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
