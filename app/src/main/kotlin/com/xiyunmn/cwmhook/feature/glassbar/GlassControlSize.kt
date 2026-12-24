package com.xiyunmn.cwmhook.feature.glassbar

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.ceil

internal val ViewGroup.LayoutParams.horizontalMargins: Int
    get() = if (this is ViewGroup.MarginLayoutParams) leftMargin + rightMargin else 0

/** Only inspect the small native control subtree. Never feed a previous measured allocation back into sizing. */
internal fun minimumControlWidth(view: View): Int {
    if (view.visibility == View.GONE) return 0
    val padding = view.paddingLeft + view.paddingRight
    val intrinsic = when (view) {
        is TextView -> {
            val text = ceil(view.paint.measureText(view.text.toString())).toInt()
            val drawables = view.compoundDrawables
            val icon = maxOf(drawables[1]?.bounds?.width() ?: 0, drawables[3]?.bounds?.width() ?: 0)
            maxOf(text, icon) + view.compoundPaddingLeft + view.compoundPaddingRight
        }
        is ImageView -> (view.drawable?.intrinsicWidth ?: 0).coerceAtLeast(0) + padding
        is ViewGroup -> {
            val horizontal = view is LinearLayout && view.orientation == LinearLayout.HORIZONTAL
            var required = 0
            for (index in 0 until view.childCount) {
                val child = view.getChildAt(index)
                if (child.visibility == View.GONE) continue
                val params = child.layoutParams
                val width = maxOf(params.width, minimumControlWidth(child)) + params.horizontalMargins
                required = if (horizontal) required + width else maxOf(required, width)
            }
            required + padding
        }
        else -> padding
    }
    return maxOf(view.minimumWidth, intrinsic)
}

internal fun minimumControlHeight(view: View): Int {
    if (view.visibility == View.GONE) return 0
    val padding = view.paddingTop + view.paddingBottom
    val intrinsic = when (view) {
        is TextView -> ceil(view.paint.fontSpacing * maxOf(1, view.lineCount)).toInt() +
            view.compoundPaddingTop + view.compoundPaddingBottom
        is ViewGroup -> {
            val vertical = view is LinearLayout && view.orientation == LinearLayout.VERTICAL
            var required = 0
            for (index in 0 until view.childCount) {
                val child = view.getChildAt(index)
                if (child.visibility == View.GONE) continue
                val params = child.layoutParams as? ViewGroup.MarginLayoutParams
                val margins = if (params != null) params.topMargin + params.bottomMargin else 0
                val height = minimumControlHeight(child) + margins
                required = if (vertical) required + height else maxOf(required, height)
            }
            required + padding
        }
        is ImageView -> (view.drawable?.intrinsicHeight ?: 0).coerceAtLeast(0) + padding
        else -> padding
    }
    val fixed = view.layoutParams.height
    if (view !is ViewGroup && fixed > 0) return fixed
    return maxOf(view.minimumHeight, intrinsic)
}
