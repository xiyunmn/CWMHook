package com.xiyunmn.cwmhook.feature.readerbg

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.os.Build
import kotlin.math.max

/** 取景框和阅读器使用同一窗口比例，避免导航栏或键盘出现时重新裁剪。 */
@Suppress("DEPRECATION")
internal fun readerWindowSize(activity: Activity, size: Point) {
    when {
        Build.VERSION.SDK_INT >= 30 -> {
            val bounds = activity.windowManager.currentWindowMetrics.bounds
            size.set(bounds.width(), bounds.height())
        }
        activity.isInMultiWindowMode -> {
            val decor = activity.window.decorView
            size.set(decor.width, decor.height)
        }
        else -> activity.windowManager.defaultDisplay.getRealSize(size)
    }
}

/** 先旋转，再沿当前画面水平镜像。位移按可裁掉的宽、高百分比保存。 */
internal class ReaderImageTransform {
    private val matrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    var overflowX = 0f
        private set
    var overflowY = 0f
        private set

    fun draw(
        canvas: Canvas,
        source: Bitmap,
        frame: RectF,
        zoom: Int,
        offsetX: Int,
        offsetY: Int,
        rotationDegrees: Int,
        mirrored: Boolean,
    ) {
        val rotated = rotationDegrees % 180 != 0
        val width = if (rotated) source.height.toFloat() else source.width.toFloat()
        val height = if (rotated) source.width.toFloat() else source.height.toFloat()
        val base = max(frame.width() / width, frame.height() / height)
        val scale = base * zoom.coerceIn(100, 300) / 100f
        overflowX = (width * scale - frame.width()).coerceAtLeast(0f)
        overflowY = (height * scale - frame.height()).coerceAtLeast(0f)
        val left = frame.left - overflowX * offsetX.coerceIn(0, 100) / 100f
        val top = frame.top - overflowY * offsetY.coerceIn(0, 100) / 100f
        matrix.setTranslate(-source.width / 2f, -source.height / 2f)
        matrix.postRotate(rotationDegrees.toFloat())
        matrix.postScale(if (mirrored) -scale else scale, scale)
        matrix.postTranslate(left + width * scale / 2f, top + height * scale / 2f)
        canvas.drawBitmap(source, matrix, paint)
    }
}
