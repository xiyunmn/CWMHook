package com.xiyunmn.cwmhook.core.hostui

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import kotlin.math.min

/** 轻量矢量图标与圆角胶囊样式，供功能层在不依赖 ui/ 的前提下绘制原生一致控件。 */
internal object HostActionUi {

    fun pillDrawable(
        fillColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthPx: Int = 0,
        radiusPx: Float,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fillColor)
        cornerRadius = radiusPx
        if (strokeWidthPx > 0 && Color.alpha(strokeColor) > 0) {
            setStroke(strokeWidthPx, strokeColor)
        }
    }

    fun ripplePillDrawable(
        fillColor: Int,
        rippleColor: Int,
        radiusPx: Float,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthPx: Int = 0,
    ): Drawable {
        val content = if (Color.alpha(fillColor) > 0 || strokeWidthPx > 0) {
            pillDrawable(fillColor, strokeColor, strokeWidthPx, radiusPx)
        } else {
            null
        }
        val mask = pillDrawable(Color.WHITE, radiusPx = radiusPx)
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    /** 主题色用于小字和细线时，保持色相并按实际底色补足对比度。 */
    fun accentInk(accent: Int, surface: Int): Int {
        val background = Color.luminance(surface) + .05f
        val darken = background > .23f
        val target = if (darken) 0 else 255
        val red = Color.red(accent)
        val green = Color.green(accent)
        val blue = Color.blue(accent)
        for (step in 0..9) {
            fun mix(channel: Int) = channel + (target - channel) * step / 10
            val ink = Color.rgb(mix(red), mix(green), mix(blue))
            val luminance = Color.luminance(ink) + .05f
            val ratio = if (darken) background / luminance else luminance / background
            if (ratio >= 4.5f) return ink
        }
        return Color.rgb(target, target, target)
    }

    fun searchDrawable(color: Int, sizePx: Int): TintableGlyphDrawable =
        SearchGlyphDrawable(color, sizePx)

    fun filtersDrawable(color: Int, sizePx: Int): TintableGlyphDrawable =
        object : TintableGlyphDrawable(color, sizePx) {
            override fun draw(canvas: Canvas) {
                canvas.save()
                canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
                canvas.scale(bounds.width() / 20f, bounds.height() / 20f)
                paint.strokeWidth = 1.7f
                for (row in 0..1) {
                    val y = if (row == 0) 6f else 14f
                    val x = if (row == 0) 7f else 13f
                    canvas.drawLine(1.5f, y, x - 2.3f, y, paint)
                    canvas.drawCircle(x, y, 2.3f, paint)
                    canvas.drawLine(x + 2.3f, y, 18.5f, y, paint)
                }
                canvas.restore()
            }
        }

    fun closeDrawable(color: Int, sizePx: Int): TintableGlyphDrawable =
        CloseGlyphDrawable(color, sizePx)

    fun refreshDrawable(color: Int, sizePx: Int): TintableGlyphDrawable =
        RefreshGlyphDrawable(color, sizePx)

    abstract class TintableGlyphDrawable(
        initialColor: Int,
        private val sizePx: Int,
    ) : Drawable() {
        protected val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = initialColor
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        var glyphColor: Int
            get() = paint.color
            set(value) {
                if (paint.color != value) {
                    paint.color = value
                    invalidateSelf()
                }
            }

        override fun getIntrinsicWidth(): Int = sizePx
        override fun getIntrinsicHeight(): Int = sizePx

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Android Drawable")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class SearchGlyphDrawable(color: Int, sizePx: Int) : TintableGlyphDrawable(color, sizePx) {
        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = min(b.width(), b.height()).toFloat()
            if (s <= 0f) return
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val stroke = (s * 0.105f).coerceAtLeast(2.2f)
            paint.strokeWidth = stroke
            val r = s * 0.28f
            val circleX = cx - s * 0.08f
            val circleY = cy - s * 0.08f
            canvas.drawCircle(circleX, circleY, r, paint)
            val offset = r * 0.72f
            val startX = circleX + offset
            val startY = circleY + offset
            val endX = cx + s * 0.34f
            val endY = cy + s * 0.34f
            canvas.drawLine(startX, startY, endX, endY, paint)
        }
    }

    private class CloseGlyphDrawable(color: Int, sizePx: Int) : TintableGlyphDrawable(color, sizePx) {
        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = min(b.width(), b.height()).toFloat()
            if (s <= 0f) return
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val half = s * 0.24f
            paint.strokeWidth = (s * 0.11f).coerceAtLeast(2.2f)
            canvas.drawLine(cx - half, cy - half, cx + half, cy + half, paint)
            canvas.drawLine(cx + half, cy - half, cx - half, cy + half, paint)
        }
    }

    private class RefreshGlyphDrawable(color: Int, sizePx: Int) : TintableGlyphDrawable(color, sizePx) {
        private val oval = RectF()
        private val arrow = Path()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = min(b.width(), b.height()).toFloat()
            if (s <= 0f) return
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val r = s * 0.30f
            paint.strokeWidth = (s * 0.10f).coerceAtLeast(2.2f)
            oval.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(oval, -55f, 290f, false, paint)
            val tipX = cx + r * 0.62f
            val tipY = cy - r * 0.78f
            val wing = s * 0.16f
            arrow.reset()
            arrow.moveTo(tipX - wing, tipY + wing * 0.12f)
            arrow.lineTo(tipX + wing * 0.08f, tipY + wing * 0.28f)
            arrow.lineTo(tipX + wing * 0.22f, tipY - wing * 0.85f)
            canvas.drawPath(arrow, paint)
        }
    }
}
