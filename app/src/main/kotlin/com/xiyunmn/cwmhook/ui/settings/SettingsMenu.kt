package com.xiyunmn.cwmhook.ui.settings

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.common.dp
import com.xiyunmn.cwmhook.ui.common.roundRect

internal class SettingsMenu(private val theme: PanelTheme) {
    private var active: PopupWindow? = null

    fun dismiss() {
        active?.dismiss()
        active = null
    }

    fun show(anchor: View, actions: List<Pair<String, () -> Unit>>) {
        dismiss()
        val context = anchor.context
        val inset = dp(context, 6)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(inset, inset, inset, inset)
        }
        for ((label, action) in actions) {
            val item = TextView(context).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(theme.text)
                minimumHeight = dp(context, 44)
                setPadding(dp(context, 14), inset, dp(context, 14), inset)
                setOnClickListener {
                    dismiss()
                    action()
                }
            }
            column.addView(item, MATCH_PARENT, WRAP_CONTENT)
        }
        val scroll = ScrollView(context).apply {
            background = roundRect(theme.rowBackground, dp(context, 14).toFloat(), theme.separator)
            clipToOutline = true
            addView(column, MATCH_PARENT, WRAP_CONTENT)
        }
        val width = minOf(dp(context, 176), anchor.rootView.width - 4 * inset)
        val popup = PopupWindow(scroll, width, WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(context, 8).toFloat()
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
        val available = popup.getMaxAvailableHeight(anchor) - 2 * inset
        if (available > 0) {
            column.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            popup.height = minOf(column.measuredHeight, available)
        }
        active = popup
        popup.setOnDismissListener { if (active === popup) active = null }
        popup.showAsDropDown(anchor, -inset, -inset, Gravity.END)
    }
}
