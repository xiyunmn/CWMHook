package com.xiyunmn.cwmhook.feature.library

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.hostui.followTitleColor
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost as Host
import kotlin.math.roundToInt

/**
 * 标签内搜索交互：
 * - TagDetailActivity：在标题栏内原位展开圆角搜索栏，直接写入 key 并刷新当前标签列表（保留 tag_and=1 与全部筛选）。
 * - TagBookActivity1 / SearchBLActivity：使用统一样式的圆角卡片弹窗，提交至已修复标签锁定的 SearchResultActivity。
 */
internal class TagSearchAction private constructor(
    private val activity: Activity,
    private val tagName: String,
    private val triggerButton: View,
    private val titleAnchor: TextView,
    private val originalInput: EditText?,
    private val inPageBridge: Host.TagDetailInPageBridge?,
    private val titleContainer: RelativeLayout?,
    private val backView: View?,
) {
    private var dialog: Dialog? = null
    private var inlineContainer: LinearLayout? = null
    private var inlineInput: EditText? = null
    private var inlineClear: View? = null
    private var inlineAction: TextView? = null
    private var activeKeyword: String = inPageBridge?.currentKeyword(activity).orEmpty()
    private var expanded = false

    fun matches(tag: String): Boolean = tag == tagName && triggerButton.parent != null

    fun onHostFilterCancelled() {
        if (inPageBridge == null) return
        val hadKeyword = activeKeyword.isNotEmpty() || inPageBridge.currentKeyword(activity).isNotEmpty()
        activeKeyword = ""
        inlineInput?.setText("")
        if (hadKeyword) {
            inPageBridge.applyKeyword(activity, "", scrollToList = false)
        }
        if (expanded) collapseInline(resetIfDirty = false)
    }

    fun handleBack(): Boolean {
        if (inPageBridge == null || !expanded) return false
        collapseInline(resetIfDirty = true)
        return true
    }

    fun close() {
        hideKeyboard(inlineInput)
        triggerButton.setOnClickListener(null)
        (triggerButton.parent as? ViewGroup)?.removeView(triggerButton)
        inlineContainer?.let { (it.parent as? ViewGroup)?.removeView(it) }
        inlineContainer = null
        inlineInput = null
        inlineClear = null
        inlineAction = null
        if (expanded) {
            titleAnchor.visibility = View.VISIBLE
            expanded = false
        }
        if (activeKeyword.isNotEmpty() && !activity.isFinishing && !activity.isDestroyed) {
            inPageBridge?.applyKeyword(activity, "", scrollToList = false)
            activeKeyword = ""
        }
        dialog?.setOnDismissListener(null)
        if (dialog?.isShowing == true) {
            runCatching { dialog?.dismiss() }
        }
        dialog = null
    }

    private fun canOperate(): Boolean = !XposedCompat.isRetiring() && !activity.isFinishing &&
        !activity.isDestroyed && triggerButton.isAttachedToWindow

    private fun onTriggerClicked() {
        if (!canOperate()) return
        if (inPageBridge != null && titleContainer != null) {
            expandInline()
        } else {
            showFallbackDialog()
        }
    }

    private fun expandInline() {
        val parent = titleContainer ?: return
        if (expanded) {
            inlineInput?.requestFocus()
            showKeyboard(inlineInput)
            return
        }
        val palette = HostSkinPalette.from(activity)
        val container = buildInlineBar(palette)
        val params = RelativeLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
            val backId = backView?.id ?: View.NO_ID
            if (backId != View.NO_ID) {
                addRule(RelativeLayout.END_OF, backId)
            } else {
                marginStart = dp(44)
            }
            addRule(RelativeLayout.ALIGN_PARENT_END)
            marginEnd = dp(10)
        }
        parent.addView(container, params)
        inlineContainer = container
        titleAnchor.visibility = View.INVISIBLE
        triggerButton.visibility = View.GONE
        expanded = true
        inlineInput?.apply {
            setText(activeKeyword)
            setSelection(text.length)
            requestFocus()
            post { showKeyboard(this) }
        }
        updateInlineActionText()
    }

    private fun buildInlineBar(palette: HostSkinPalette): LinearLayout {
        val fill = if (palette.night) 0xFF2B2B2B.toInt() else 0xFFF2F3F5.toInt()
        val stroke = if (palette.night) 0xFF3E3E3E.toInt() else 0xFFE3E5E8.toInt()
        val ripple = HostActionUi.withAlpha(palette.primaryText, 0x22)
        val pillRadius = dp(16).toFloat()

        val searchIcon = ImageView(activity).apply {
            setImageDrawable(HostActionUi.searchDrawable(palette.secondaryText, dp(15)))
            scaleType = ImageView.ScaleType.CENTER
        }
        val input = EditText(activity).apply {
            background = null
            hint = "在「$tagName」中搜索"
            setTextColor(palette.primaryText)
            setHintTextColor(palette.tertiaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(4), 0, dp(4), 0)
            includeFontPadding = false
        }
        val clearBtn = ImageView(activity).apply {
            setImageDrawable(HostActionUi.closeDrawable(palette.secondaryText, dp(14)))
            scaleType = ImageView.ScaleType.CENTER
            background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, ripple, dp(14).toFloat())
            contentDescription = "清空关键词"
            visibility = View.GONE
            setOnClickListener {
                input.setText("")
                if (activeKeyword.isNotEmpty()) {
                    submitInlineKeyword("", dismissKeyboard = false)
                }
                input.requestFocus()
                showKeyboard(input)
            }
        }
        val pill = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = HostActionUi.pillDrawable(fill, stroke, dp(1).coerceAtLeast(1), pillRadius)
            setPaddingRelative(dp(10), 0, dp(4), 0)
            addView(searchIcon, LinearLayout.LayoutParams(dp(18), dp(18)))
            addView(input, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(clearBtn, LinearLayout.LayoutParams(dp(28), dp(28)))
        }
        val actionBtn = TextView(activity).apply {
            text = "取消"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.accentText)
            gravity = Gravity.CENTER
            background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, ripple, dp(14).toFloat())
            setPaddingRelative(dp(10), 0, dp(8), 0)
            setOnClickListener {
                val typed = input.text.toString().trim()
                if (typed.isNotEmpty() && typed != activeKeyword) {
                    submitInlineKeyword(typed, dismissKeyboard = true)
                } else {
                    collapseInline(resetIfDirty = true)
                }
            }
        }

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                clearBtn.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                updateInlineActionText()
            }
        })
        input.setOnEditorActionListener { _, action, event ->
            val trigger = action == EditorInfo.IME_ACTION_SEARCH ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP)
            if (trigger) {
                submitInlineKeyword(input.text.toString().trim(), dismissKeyboard = true)
                true
            } else {
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            }
        }

        inlineInput = input
        inlineClear = clearBtn
        inlineAction = actionBtn

        return LinearLayout(activity).apply {
            tag = "cwmhook_tag_search_inline"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(pill, LinearLayout.LayoutParams(0, dp(32), 1f))
            addView(actionBtn, LinearLayout.LayoutParams(WRAP_CONTENT, dp(32)).apply {
                marginStart = dp(4)
            })
        }
    }

    private fun updateInlineActionText() {
        val typed = inlineInput?.text?.toString()?.trim().orEmpty()
        val action = inlineAction ?: return
        action.text = if (typed.isNotEmpty() && typed != activeKeyword) "搜索" else "取消"
    }

    private fun submitInlineKeyword(keyword: String, dismissKeyboard: Boolean) {
        if (!canOperate()) return
        val bridge = inPageBridge ?: return
        val ok = bridge.applyKeyword(activity, keyword, scrollToList = keyword.isNotEmpty())
        if (!ok) {
            ModuleFileLogger.w("CWMHook.TagSearch", "In-page tag search invoke failed, falling back")
            if (keyword.isNotEmpty()) openSearchResult(keyword)
            return
        }
        activeKeyword = keyword
        if (dismissKeyboard) {
            hideKeyboard(inlineInput)
            inlineInput?.clearFocus()
        }
        updateInlineActionText()
    }

    private fun collapseInline(resetIfDirty: Boolean) {
        hideKeyboard(inlineInput)
        inlineContainer?.let { (it.parent as? ViewGroup)?.removeView(it) }
        inlineContainer = null
        inlineInput = null
        inlineClear = null
        inlineAction = null
        titleAnchor.visibility = View.VISIBLE
        triggerButton.visibility = View.VISIBLE
        expanded = false
        if (resetIfDirty && activeKeyword.isNotEmpty()) {
            activeKeyword = ""
            inPageBridge?.applyKeyword(activity, "", scrollToList = false)
        }
    }

    private fun showFallbackDialog() {
        if (!canOperate() || dialog?.isShowing == true) return
        val palette = HostSkinPalette.from(activity)
        val fill = if (palette.night) 0xFF2B2B2B.toInt() else 0xFFF2F3F5.toInt()
        val stroke = if (palette.night) 0xFF424242.toInt() else 0xFFE2E4E8.toInt()
        val ripple = HostActionUi.withAlpha(palette.primaryText, 0x20)
        val badgeFill = HostActionUi.withAlpha(palette.accent, if (palette.night) 0x30 else 0x1A)

        val prompt = Dialog(activity)
        prompt.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val input = EditText(activity).apply {
            background = null
            hint = "输入书名或关键词"
            setTextColor(palette.primaryText)
            setHintTextColor(palette.tertiaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            originalInput?.let { setText(it.text.toString()) }
            selectAll()
        }
        val clearBtn = ImageView(activity).apply {
            setImageDrawable(HostActionUi.closeDrawable(palette.secondaryText, dp(15)))
            scaleType = ImageView.ScaleType.CENTER
            background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, ripple, dp(16).toFloat())
            visibility = if (input.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            setOnClickListener { input.setText("") }
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                clearBtn.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
        })

        val errorLabel = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFFE5534B.toInt())
            visibility = View.GONE
            setPadding(dp(4), dp(6), dp(4), 0)
        }

        fun submit() {
            if (!canOperate() || !prompt.isShowing) return
            val keyword = input.text.toString().trim()
            if (keyword.isEmpty()) {
                errorLabel.text = "请输入搜索关键词"
                errorLabel.visibility = View.VISIBLE
                return
            }
            if (openSearchResult(keyword)) {
                prompt.dismiss()
            }
        }

        input.setOnEditorActionListener { _, action, event ->
            val trigger = action == EditorInfo.IME_ACTION_SEARCH ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP)
            if (trigger) {
                submit()
                true
            } else {
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            }
        }

        val inputBox = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = HostActionUi.pillDrawable(fill, stroke, dp(1).coerceAtLeast(1), dp(12).toFloat())
            setPaddingRelative(dp(12), 0, dp(6), 0)
            addView(ImageView(activity).apply {
                setImageDrawable(HostActionUi.searchDrawable(palette.secondaryText, dp(16)))
                scaleType = ImageView.ScaleType.CENTER
            }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
            addView(input, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(clearBtn, LinearLayout.LayoutParams(dp(30), dp(30)))
        }

        val tagBadge = TextView(activity).apply {
            text = "# $tagName"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(palette.accentText)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = HostActionUi.pillDrawable(badgeFill, radiusPx = dp(10).toFloat())
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }

        val cancelBtn = TextView(activity).apply {
            text = "取消"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.secondaryText)
            gravity = Gravity.CENTER
            background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, ripple, dp(10).toFloat())
            setPadding(dp(16), dp(9), dp(16), dp(9))
            setOnClickListener { prompt.dismiss() }
        }
        val confirmBtn = TextView(activity).apply {
            text = "搜索"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.buttonText)
            gravity = Gravity.CENTER
            background = HostActionUi.ripplePillDrawable(
                fillColor = palette.accent,
                rippleColor = HostActionUi.withAlpha(palette.buttonText, 0x33),
                radiusPx = dp(10).toFloat(),
            )
            setPadding(dp(20), dp(9), dp(20), dp(9))
            setOnClickListener { submit() }
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(activity).apply {
                    text = "标签内搜索"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(palette.primaryText)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(tagBadge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }, MATCH_PARENT, WRAP_CONTENT)
            addView(inputBox, LinearLayout.LayoutParams(MATCH_PARENT, dp(42)).apply {
                topMargin = dp(14)
            })
            addView(errorLabel, MATCH_PARENT, WRAP_CONTENT)
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                addView(cancelBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(confirmBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginStart = dp(8)
                })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(16)
            })
        }

        prompt.setContentView(root)
        prompt.setOnDismissListener { if (dialog === prompt) dialog = null }
        prompt.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(palette.rowBackground)
                cornerRadius = dp(18).toFloat()
            })
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        prompt.show()
        val width = (activity.window.decorView.width * 0.88f).roundToInt().coerceAtLeast(dp(280))
        prompt.window?.setLayout(width, WRAP_CONTENT)
        dialog = prompt
        input.requestFocus()
    }

    private fun openSearchResult(keyword: String): Boolean =
        runCatching {
            activity.startActivity(Host.searchIntent(activity, tagName, keyword))
            true
        }.getOrElse {
            ModuleFileLogger.w("CWMHook.TagSearch", "Cannot open search results", it)
            Toast.makeText(activity, "无法打开搜索结果", Toast.LENGTH_SHORT).show()
            false
        }

    private fun showKeyboard(target: View?) {
        val view = target ?: return
        activity.getSystemService(InputMethodManager::class.java)
            ?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard(target: View?) {
        val token = target?.windowToken ?: activity.currentFocus?.windowToken ?: return
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).roundToInt()

    companion object {
        fun attach(
            activity: Activity,
            tag: String,
            inPageBridge: Host.TagDetailInPageBridge?,
        ): TagSearchAction? {
            return if (activity.javaClass.name == Host.SEARCH_BL) {
                attachSearchBl(activity, tag)
            } else {
                attachTitleBarIcon(activity, tag, inPageBridge)
            }
        }

        private fun attachTitleBarIcon(
            activity: Activity,
            tag: String,
            inPageBridge: Host.TagDetailInPageBridge?,
        ): TagSearchAction? {
            val anchor = activity.findViewById<View>(Host.id(activity, Host.TITLE)) as? TextView ?: return null
            val parent = anchor.parent as? RelativeLayout ?: return null
            val backView = activity.findViewById<View>(Host.id(activity, Host.BACK))
            val iconDrawable = HostActionUi.searchDrawable(anchor.currentTextColor, activity.dp(20))
            val button = FrameLayout(activity).apply {
                this.tag = "cwmhook_tag_search"
                contentDescription = "在「$tag」中搜索"
                isClickable = true
                isFocusable = true
                val icon = ImageView(activity).apply {
                    setImageDrawable(iconDrawable)
                    scaleType = ImageView.ScaleType.CENTER
                }
                addView(icon, FrameLayout.LayoutParams(activity.dp(22), activity.dp(22), Gravity.CENTER))
                followTitleColor(anchor) { color ->
                    iconDrawable.glyphColor = color
                    background = HostActionUi.ripplePillDrawable(
                        fillColor = Color.TRANSPARENT,
                        rippleColor = HostActionUi.withAlpha(color, 0x26),
                        radiusPx = activity.dp(18).toFloat(),
                    )
                }
            }
            val size = activity.dp(40)
            val params = RelativeLayout.LayoutParams(size, size).apply {
                addRule(RelativeLayout.ALIGN_PARENT_END)
                addRule(RelativeLayout.CENTER_VERTICAL)
                marginEnd = activity.dp(6)
            }
            val action = TagSearchAction(
                activity = activity,
                tagName = tag,
                triggerButton = button,
                titleAnchor = anchor,
                originalInput = null,
                inPageBridge = inPageBridge,
                titleContainer = parent,
                backView = backView,
            )
            button.setOnClickListener {
                runCatching { action.onTriggerClicked() }
                    .onFailure { ModuleFileLogger.w("CWMHook.TagSearch", "Cannot open tag search", it) }
            }
            parent.addView(button, params)
            return action
        }

        private fun attachSearchBl(activity: Activity, tag: String): TagSearchAction? {
            val parent = activity.findViewById<View>(Host.id(activity, Host.SEARCH_BAR)) as? LinearLayout ?: return null
            val anchor = parent.findViewById<View>(Host.id(activity, Host.SEARCH_INPUT)) as? EditText ?: return null
            val iconDrawable = HostActionUi.searchDrawable(anchor.currentTextColor, activity.dp(14))
            val label = TextView(activity).apply {
                text = "搜标签"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setSingleLine()
                includeFontPadding = false
            }
            val button = LinearLayout(activity).apply {
                this.tag = "cwmhook_tag_search"
                contentDescription = "在「$tag」中搜索"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPaddingRelative(activity.dp(8), 0, activity.dp(9), 0)
                addView(ImageView(activity).apply {
                    setImageDrawable(iconDrawable)
                    scaleType = ImageView.ScaleType.CENTER
                }, LinearLayout.LayoutParams(activity.dp(15), activity.dp(15)).apply {
                    marginEnd = activity.dp(3)
                })
                addView(label, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                followTitleColor(anchor) { color ->
                    iconDrawable.glyphColor = color
                    label.setTextColor(color)
                    background = HostActionUi.ripplePillDrawable(
                        fillColor = HostActionUi.withAlpha(color, 0x12),
                        rippleColor = HostActionUi.withAlpha(color, 0x26),
                        radiusPx = activity.dp(13).toFloat(),
                        strokeColor = HostActionUi.withAlpha(color, 0x20),
                        strokeWidthPx = activity.dp(1).coerceAtLeast(1),
                    )
                }
            }
            val params = LinearLayout.LayoutParams(WRAP_CONTENT, activity.dp(26)).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = activity.dp(4)
                marginEnd = activity.dp(8)
            }
            val action = TagSearchAction(
                activity = activity,
                tagName = tag,
                triggerButton = button,
                titleAnchor = anchor,
                originalInput = anchor,
                inPageBridge = null,
                titleContainer = null,
                backView = null,
            )
            button.setOnClickListener {
                runCatching { action.onTriggerClicked() }
                    .onFailure { ModuleFileLogger.w("CWMHook.TagSearch", "Cannot open tag search", it) }
            }
            parent.addView(button, params)
            return action
        }

        private fun Activity.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
    }
}
