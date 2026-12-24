package com.xiyunmn.cwmhook.feature.statusbar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.ViewGroup
import android.view.Window
import org.robolectric.util.ReflectionHelpers

/** Render the actual window overlay without invoking or changing the host page's drawing. */
@Suppress("DEPRECATION")
internal object StatusBarTestDrawing {
    private fun drawables(window: Window): List<Drawable> {
        // Android 15 names the backing field mOverlayViewGroup; the accessor is shared with
        // older Android versions and returns the actual framework overlay group in all of them.
        val group = ReflectionHelpers.callInstanceMethod<ViewGroup>(window.decorView.overlay, "getOverlayView")
        return ReflectionHelpers.getField<ArrayList<Drawable>?>(group, "mDrawables").orEmpty()
    }

    fun statusLayer(window: Window): StatusBarWindowController.SurfaceDrawable? =
        drawables(window).filterIsInstance<StatusBarWindowController.SurfaceDrawable>().singleOrNull()

    fun statusPixel(window: Window, x: Int = window.decorView.width / 2, y: Int = 2): Int {
        val width = window.decorView.width.coerceAtLeast(1)
        val height = StatusBarWindowController.statusBarHeight(window.decorView).coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(window.statusBarColor)
            val canvas = Canvas(bitmap)
            drawables(window).forEach { it.draw(canvas) }
            return bitmap.getPixel(x.coerceIn(0, width - 1), y.coerceIn(0, height - 1))
        } finally {
            bitmap.recycle()
        }
    }
}
