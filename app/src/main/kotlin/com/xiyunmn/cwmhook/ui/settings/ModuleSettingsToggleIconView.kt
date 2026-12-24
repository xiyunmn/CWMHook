package com.xiyunmn.cwmhook.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.common.blendColor
import kotlin.math.min

internal class ModuleSettingsToggleIconView(
    context: Context,
    private val theme: PanelTheme,
    checked: Boolean,
) : View(context) {
    var checked = checked
        set(value) {
            if (value == field) return
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val switchWidth = min(width * 0.88f, 44f * density)
        val switchHeight = min(height * 0.50f, 24f * density)
        val left = (width - switchWidth) / 2f
        val top = (height - switchHeight) / 2f
        val right = left + switchWidth
        val bottom = top + switchHeight
        val radius = switchHeight / 2f
        val fill = if (checked) {
            blendColor(theme.accent, theme.rowBackground, 0.16f)
        } else {
            blendColor(theme.subText, theme.rowBackground, 0.10f)
        }
        val stroke = if (checked) theme.accent else theme.disabledIcon
        rect.set(left, top, right, bottom)
        paint.style = Paint.Style.FILL
        paint.color = fill
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1.2f * density, switchHeight * 0.075f)
        paint.color = stroke
        canvas.drawRoundRect(rect, radius, radius, paint)

        val knobRadius = switchHeight * 0.33f
        val knobCx = if (checked) right - radius else left + radius
        paint.style = Paint.Style.FILL
        paint.color = if (checked) theme.accent else theme.disabledIcon
        canvas.drawCircle(knobCx, (top + bottom) / 2f, knobRadius, paint)
    }
}
