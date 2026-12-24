package com.xiyunmn.cwmhook.feature.statusbar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.roundToInt

/** Preserves the verified shared coordinate system; window writes belong to the session renderer. */
internal class StatusBarBookDetailHeroController : AutoCloseable {
    private var view: View? = null
    private var original: Drawable? = null
    private var body: ExpandedHeroDrawable? = null
    private var header: ExpandedHeroDrawable? = null
    private var totalHeight = 0
    private var width = 0

    fun capture(target: View, decor: View, scrollY: Int): StatusBarSurface.Image? {
        val actual = target.background
        val source = (actual as? BitmapDrawable)?.bitmap
            ?: body?.takeIf { actual === it }?.bitmap ?: return null
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        val inset = StatusBarWindowController.statusBarHeight(decor)
        val nextWidth = decor.width.takeIf { it > 0 } ?: target.width
        val nextHeight = target.height + inset
        if (target.height <= 0 || inset <= 0 || nextWidth <= 0) return null
        if (target !== view || body?.bitmap !== source || totalHeight != nextHeight || width != nextWidth || actual !== body) {
            val hostBackground = if (actual === body) original else actual
            close()
            view = target
            original = hostBackground
            totalHeight = nextHeight
            width = nextWidth
            body = ExpandedHeroDrawable(source, nextHeight, inset)
            header = ExpandedHeroDrawable(source, nextHeight, scrollY, 0x99000000.toInt())
            target.background = body
        }
        return frame(decor, scrollY)
    }

    fun frame(decor: View, scrollY: Int): StatusBarSurface.Image? {
        if (scrollY >= (48f * decor.resources.displayMetrics.density).roundToInt()) return null
        val drawable = header ?: return null
        drawable.offset = scrollY.coerceAtLeast(0)
        return StatusBarSurface.Image(drawable)
    }

    override fun close() {
        view?.let { if (it.background === body) it.background = original }
        view = null
        original = null
        body = null
        header = null
    }

    internal class ExpandedHeroDrawable(
        val bitmap: Bitmap,
        private val totalHeight: Int,
        offset: Int,
        private val tint: Int? = null,
    ) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        var offset = offset
            set(value) { if (field != value) { field = value; invalidateSelf() } }
        override fun draw(canvas: Canvas) {
            if (bitmap.isRecycled || bounds.isEmpty) return
            val save = canvas.save()
            canvas.clipRect(bounds)
            canvas.translate(bounds.left.toFloat(), bounds.top - offset.toFloat())
            canvas.scale(bounds.width().toFloat() / bitmap.width, totalHeight.toFloat() / bitmap.height)
            canvas.drawBitmap(bitmap, 0f, 0f, paint)
            canvas.restoreToCount(save)
            tint?.let {
                val clip = canvas.save()
                canvas.clipRect(bounds)
                canvas.drawColor(it)
                canvas.restoreToCount(clip)
            }
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
        @Suppress("DEPRECATION") @Deprecated("Deprecated in Android") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
