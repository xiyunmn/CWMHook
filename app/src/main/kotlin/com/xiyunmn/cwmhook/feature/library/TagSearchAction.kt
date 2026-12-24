package com.xiyunmn.cwmhook.feature.library

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.core.hostui.followTitleColor
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost as Host
import kotlin.math.roundToInt

internal class TagSearchAction private constructor(
    private val activity: Activity,
    private val tagName: String,
    private val button: TextView,
    private val originalInput: EditText?,
) {
    private var dialog: AlertDialog? = null

    fun matches(tag: String) = tag == tagName && button.parent != null

    fun close() {
        button.setOnClickListener(null)
        (button.parent as? ViewGroup)?.removeView(button)
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        dialog = null
    }

    private fun canSearch() = !XposedCompat.isRetiring() && !activity.isFinishing &&
        !activity.isDestroyed && button.isAttachedToWindow

    private fun showSearch() {
        if (!canSearch() || dialog?.isShowing == true) return
        val theme = if (HostSkinResolver.currentSkinKey(activity) == "night") {
            android.R.style.Theme_Material_Dialog_Alert
        } else {
            android.R.style.Theme_Material_Light_Dialog_Alert
        }
        val builder = AlertDialog.Builder(activity, theme)
        val input = EditText(builder.context).apply {
            hint = "输入关键词"
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            originalInput?.let { setText(it.text.toString()) }
            selectAll()
        }
        val content = FrameLayout(builder.context).apply {
            val inset = activity.dp(22)
            setPadding(inset, activity.dp(8), inset, 0)
            addView(input, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val prompt = builder.setTitle("在「$tagName」中搜索")
            .setView(content)
            .setNegativeButton("取消", null)
            .setPositiveButton("搜索", null)
            .create()

        fun submit() {
            if (!canSearch() || !prompt.isShowing) return
            val keyword = input.text.toString().trim()
            if (keyword.isEmpty()) {
                input.error = "请输入关键词"
                return
            }
            runCatching { activity.startActivity(Host.searchIntent(activity, tagName, keyword)) }
                .onSuccess { prompt.dismiss() }
                .onFailure {
                    ModuleFileLogger.w("CWMHook.TagSearch", "Cannot open search results", it)
                    Toast.makeText(activity, "无法打开搜索结果", Toast.LENGTH_SHORT).show()
                }
        }

        input.setOnEditorActionListener { _, action, event ->
            when {
                action == EditorInfo.IME_ACTION_SEARCH -> {
                    submit()
                    true
                }
                event?.keyCode == KeyEvent.KEYCODE_ENTER -> {
                    if (event.action == KeyEvent.ACTION_UP) submit()
                    true
                }
                else -> false
            }
        }
        prompt.setOnDismissListener { if (dialog === prompt) dialog = null }
        prompt.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        prompt.show()
        dialog = prompt
        prompt.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener { submit() }
        input.requestFocus()
    }

    companion object {
        fun attach(activity: Activity, tag: String): TagSearchAction? {
            val parent: ViewGroup
            val anchor: TextView
            val params: ViewGroup.LayoutParams
            val width = activity.dp(78)
            if (activity.javaClass.name == Host.SEARCH_BL) {
                parent = activity.findViewById<View>(Host.id(activity, Host.SEARCH_BAR)) as? LinearLayout ?: return null
                anchor = parent.findViewById<View>(Host.id(activity, Host.SEARCH_INPUT)) as? EditText ?: return null
                // Leave the weighted search field and both native search tabs intact.
                params = LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT)
            } else {
                anchor = activity.findViewById<View>(Host.id(activity, Host.TITLE)) as? TextView ?: return null
                parent = anchor.parent as? RelativeLayout ?: return null
                // Both rank headers reserve 80dp at the end of the centered title.
                params = RelativeLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    addRule(RelativeLayout.ALIGN_PARENT_END)
                }
            }
            val button = TextView(activity).apply {
                followTitleColor(anchor)
                this.tag = "cwmhook_tag_search"
                text = "标签内搜索"
                contentDescription = "在「$tag」中搜索"
                gravity = Gravity.CENTER
                maxLines = 1
                setPaddingRelative(0, 0, activity.dp(10), 0)
                setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_DIP)
                isFocusable = true
            }
            val action = TagSearchAction(activity, tag, button, anchor as? EditText)
            button.setOnClickListener {
                runCatching { action.showSearch() }
                    .onFailure { ModuleFileLogger.w("CWMHook.TagSearch", "Cannot show search dialog", it) }
            }
            parent.addView(button, params)
            return action
        }

        private fun Activity.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    }
}
