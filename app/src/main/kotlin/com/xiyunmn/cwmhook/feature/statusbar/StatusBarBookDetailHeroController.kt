package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.glass.GlassTopBarBackdrop
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.feature.bookdetail.BookDetailEnhanceFeature
import com.xiyunmn.cwmhook.feature.bookdetail.BookDetailHeroBlur
import com.xiyunmn.cwmhook.feature.bookdetail.BookDetailScrollProgress
import kotlin.math.roundToInt

/** Preserves the verified shared coordinate system; window writes belong to the session renderer. */
internal class StatusBarBookDetailHeroController : AutoCloseable {
    private var view: View? = null
    private var original: Drawable? = null
    private var body: ExpandedHeroDrawable? = null
    private var header: ExpandedHeroDrawable? = null
    private var blurMode = false
    private var titleColor = Color.TRANSPARENT
    private var darkTitleIcons = false
    private var totalHeight = 0
    private var width = 0

    fun capture(activity: Activity, target: View, decor: View, scrollY: Int): StatusBarSurface.Image? {
        val actual = target.background
        val isBlurMode = LibraryToolsConfigStore.readLocal(activity).bookDetailBlur
        val source = (actual as? BitmapDrawable)?.bitmap
            ?: body?.takeIf { actual === it }?.bitmap ?: return null
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        val inset = StatusBarWindowController.statusBarHeight(decor)
        val nextWidth = decor.width.takeIf { it > 0 } ?: target.width
        val nextHeight = target.height + inset
        if (target.height <= 0 || inset <= 0 || nextWidth <= 0) return null
        if (target !== view || body?.bitmap !== source || totalHeight != nextHeight ||
            width != nextWidth || actual !== body || blurMode != isBlurMode
        ) {
            val hostBackground = if (actual === body) original else actual
            close()
            view = target
            original = hostBackground
            blurMode = isBlurMode
            totalHeight = nextHeight
            width = nextWidth
            // 仅当启用「书籍详情模糊顶栏」特例时，才与 GlassTopBarBackdrop 协同共享一体化模糊
            val backdropProvider: (() -> GlassTopBarBackdrop?)? = if (isBlurMode) {
                { BookDetailEnhanceFeature.topBarBackdropFor(activity) }
            } else null
            val enhancedSource = actual is BookDetailHeroBlur.EnhancedHeroDrawable || isBlurMode
            body = ExpandedHeroDrawable(source, nextHeight, inset)
            header = ExpandedHeroDrawable(
                bitmap = source,
                totalHeight = nextHeight,
                offset = scrollY,
                tint = if (enhancedSource) null else 0x99000000.toInt(),
                topBarBackdropProvider = backdropProvider,
            )
            target.background = body
        }
        // 重新绑定和换肤都会经过 capture，滚动期间只复用已解析的颜色。
        if (isBlurMode) {
            val palette = HostSkinPalette.from(activity)
            titleColor = palette.titleBackground
            darkTitleIcons = !palette.night && Color.luminance(titleColor) > 0.55f
        }
        return frame(activity, decor, scrollY)
    }

    fun frame(activity: Activity, decor: View, scrollY: Int): StatusBarSurface.Image? {
        val drawable = header ?: return null
        if (blurMode) {
            val progress = BookDetailScrollProgress.compute(activity, scrollY)
            val fallbackAlpha = (progress * 255f).roundToInt().coerceIn(0, 255)
            val fallbackWash = Color.argb(
                fallbackAlpha,
                Color.red(titleColor),
                Color.green(titleColor),
                Color.blue(titleColor),
            )
            drawable.offset = scrollY.coerceAtLeast(0)
            drawable.setTopWash(fallbackWash)
            val lightIcons = progress >= 0.45f && darkTitleIcons
            return StatusBarSurface.Image(drawable, lightIcons = lightIcons)
        }
        if (scrollY >= (48f * decor.resources.displayMetrics.density).roundToInt()) return null
        drawable.setTopWash(Color.TRANSPARENT)
        drawable.offset = scrollY.coerceAtLeast(0)
        return StatusBarSurface.Image(drawable)
    }

    fun invalidateHeader() {
        header?.invalidateSelf()
    }

    override fun close() {
        view?.let { if (it.background === body) it.background = original }
        view = null
        original = null
        body = null
        header = null
        blurMode = false
    }

    internal class ExpandedHeroDrawable(
        val bitmap: Bitmap,
        private val totalHeight: Int,
        offset: Int,
        private val tint: Int? = null,
        private val topBarBackdropProvider: (() -> GlassTopBarBackdrop?)? = null,
    ) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private var topWash: Int = Color.TRANSPARENT
        var offset = offset
            set(value) { if (field != value) { field = value; invalidateSelf() } }

        fun setTopWash(color: Int) {
            if (topWash != color) {
                topWash = color
                invalidateSelf()
            }
        }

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
            val liveBackdrop = topBarBackdropProvider?.invoke()
            if (liveBackdrop != null) {
                val clip = canvas.save()
                canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
                liveBackdrop.drawStatusBarSlice(canvas, bounds.width(), bounds.height())
                canvas.restoreToCount(clip)
            } else if (Color.alpha(topWash) > 0) {
                val clip = canvas.save()
                canvas.clipRect(bounds)
                canvas.drawColor(topWash)
                canvas.restoreToCount(clip)
            }
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
        @Suppress("DEPRECATION") @Deprecated("Deprecated in Android") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
