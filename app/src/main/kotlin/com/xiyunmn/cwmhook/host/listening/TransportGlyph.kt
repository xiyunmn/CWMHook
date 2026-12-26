package com.xiyunmn.cwmhook.host.listening

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/** 播放页与通知共用 24 × 24 坐标系，尺寸和前景色由所在表面决定。 */
internal enum class TransportGlyph {
    PREVIOUS, PLAY, PAUSE, NEXT;

    fun draw(canvas: Canvas, ink: Paint, path: Path) {
        ink.strokeCap = Paint.Cap.ROUND
        ink.strokeJoin = Paint.Join.ROUND
        ink.style = Paint.Style.STROKE
        if (this == PAUSE) {
            ink.strokeWidth = 4.2f
            canvas.drawLine(8f, 5.6f, 8f, 18.4f, ink)
            canvas.drawLine(16f, 5.6f, 16f, 18.4f, ink)
            return
        }
        val save = canvas.save()
        if (this == PREVIOUS) canvas.scale(-1f, 1f, 12f, 12f)
        val left = if (this == PLAY) 6.5f else 4.5f
        path.rewind()
        path.moveTo(left, 5f)
        path.lineTo(if (this == PLAY) 19.5f else 16f, 12f)
        path.lineTo(left, 19f)
        path.close()
        ink.strokeWidth = 1.9f
        ink.style = Paint.Style.FILL_AND_STROKE
        canvas.drawPath(path, ink)
        ink.style = Paint.Style.STROKE
        if (this != PLAY) {
            ink.strokeWidth = 3f
            canvas.drawLine(20f, 5f, 20f, 19f, ink)
        }
        canvas.restoreToCount(save)
    }
}
