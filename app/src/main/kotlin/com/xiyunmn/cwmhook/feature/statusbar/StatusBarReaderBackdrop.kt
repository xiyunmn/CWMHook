package com.xiyunmn.cwmhook.feature.statusbar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View

/** The bar and page consume disjoint rows of the same window-sized render. */
internal class StatusBarReaderBackdrop(
    val color: Int,
    private val image: Bitmap?,
    private val page: Rect,
    statusHeight: Int,
) : Drawable() {
    val gap = page.top
    val hasImage: Boolean get() = image != null && !image.isRecycled
    val iconBackground = sampleTop(if (gap > 0) gap else statusHeight)
    private val header = Rect(0, 0, image?.width ?: 0, gap)
    private val body = Rect(0, 0, page.width(), page.height())

    fun reposition(area: Rect, statusHeight: Int) = StatusBarReaderBackdrop(color, image, area, statusHeight)

    // Sample the rendered crop (including tint and blur) once, near both groups of icons.
    private fun sampleTop(height: Int): Int {
        val bitmap = image?.takeUnless { it.isRecycled } ?: return color
        val rows = height.coerceIn(1, bitmap.height)
        var red = 0
        var green = 0
        var blue = 0
        var count = 0
        for (column in 0 until 12) {
            if (column in 4..7) continue
            val x = (column * 2 + 1) * bitmap.width / 24
            for (row in 0 until 3) {
                val pixel = StatusBarComposition.over(bitmap.getPixel(x, (row * 2 + 1) * rows / 6), color)
                red += Color.red(pixel)
                green += Color.green(pixel)
                blue += Color.blue(pixel)
                count++
            }
        }
        return Color.rgb(red / count, green / count, blue / count)
    }

    override fun draw(canvas: Canvas) {
        if (gap == 0) return
        val save = canvas.save()
        canvas.clipRect(0, 0, bounds.right, gap)
        canvas.drawColor(color)
        if (image != null && !image.isRecycled) canvas.drawBitmap(image, header, header, null)
        canvas.restoreToCount(save)
    }

    fun drawPage(canvas: Canvas, clip: Rect = body) {
        // PageView's animation providers draw buffers at (0, 0) without rescaling.
        val save = canvas.save()
        canvas.clipRect(clip)
        canvas.drawColor(color)
        if (image != null && !image.isRecycled) canvas.drawBitmap(image, page, body, null)
        canvas.restoreToCount(save)
    }

    /** 固定订阅层覆盖正文，必须从同一张窗口图中取回该区域，直接透明会透出底下的文字。 */
    inner class PanelBackground : Drawable() {
        private val fill = Paint().apply { color = this@StatusBarReaderBackdrop.color }
        private val position = IntArray(2)
        private val crop = Rect()

        override fun draw(canvas: Canvas) {
            canvas.drawRect(bounds, fill)
            val bitmap = image?.takeUnless { it.isRecycled } ?: return
            val panel = callback as? View ?: return
            panel.getLocationInWindow(position)
            crop.set(bounds)
            crop.offset(position[0], position[1])
            canvas.drawBitmap(bitmap, crop, bounds, null)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Android") override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    class ScrollBackground(private var source: StatusBarReaderBackdrop) : Drawable() {
        fun update(next: StatusBarReaderBackdrop) {
            if (source === next) return
            source = next
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) = source.drawPage(canvas, bounds)
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Android") override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Android") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
