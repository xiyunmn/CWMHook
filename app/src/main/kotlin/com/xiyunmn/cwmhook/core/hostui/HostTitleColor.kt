package com.xiyunmn.cwmhook.core.hostui

import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView

/** Follow the host label after in-place skin changes, including a stateful ColorStateList. */
internal fun View.followTitleColor(anchor: TextView, onColor: (Int) -> Unit) {
    var lastColor = anchor.currentTextColor
    onColor(lastColor)
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        override fun onViewAttachedToWindow(view: View) {
            view.viewTreeObserver.addOnPreDrawListener(this)
            val color = anchor.currentTextColor
            if (lastColor != color) {
                lastColor = color
                onColor(color)
            }
        }

        override fun onPreDraw(): Boolean {
            val color = anchor.currentTextColor
            if (lastColor != color) {
                lastColor = color
                onColor(color)
            }
            return true
        }

        override fun onViewDetachedFromWindow(view: View) {
            view.viewTreeObserver.removeOnPreDrawListener(this)
        }
    })
}

internal fun TextView.followTitleColor(anchor: TextView) {
    followTitleColor(anchor) { color ->
        if (currentTextColor != color) setTextColor(color)
    }
}
