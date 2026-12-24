package com.xiyunmn.cwmhook.core.hostui

import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView

/** Follow the host label after in-place skin changes, including a stateful ColorStateList. */
internal fun TextView.followTitleColor(anchor: TextView) {
    setTextColor(anchor.currentTextColor)
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        override fun onViewAttachedToWindow(view: View) {
            view.viewTreeObserver.addOnPreDrawListener(this)
        }

        override fun onPreDraw(): Boolean {
            val color = anchor.currentTextColor
            if (currentTextColor != color) setTextColor(color)
            return true
        }

        override fun onViewDetachedFromWindow(view: View) {
            view.viewTreeObserver.removeOnPreDrawListener(this)
        }
    })
}
