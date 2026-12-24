package com.xiyunmn.cwmhook.ui.readerbg

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundRenderer
import com.xiyunmn.cwmhook.feature.readerbg.ReaderImageTransform
import com.xiyunmn.cwmhook.feature.readerbg.readerWindowSize
import kotlin.math.min
import kotlin.math.roundToInt

/** 蒙层外的图像可供拖动，框内为设备实际显示范围。所有变换只写编辑草稿。 */
internal class ReaderCropView(
    private val activity: Activity,
    initial: ReaderBgPreset,
    private val onTransform: (ReaderBgPreset) -> Unit,
) : View(activity) {
    private val transform = ReaderImageTransform()
    private val windowSize = Point()
    private val frame = RectF()
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density
    }
    private var bitmap: Bitmap? = null
    private var activeId = MotionEvent.INVALID_POINTER_ID
    private var lastX = 0f
    private var lastY = 0f
    private var panX = 0f
    private var panY = 0f
    private var zoom = 100f
    private var preset = initial
    private val pinch = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val factor = (zoom * detector.scaleFactor).coerceIn(100f, 300f) / zoom
            panX = anchoredOffset(panX, transform.overflowX, frame.width(), detector.focusX - frame.left, factor)
            panY = anchoredOffset(panY, transform.overflowY, frame.height(), detector.focusY - frame.top, factor)
            zoom *= factor
            publish()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    init {
        contentDescription = "按屏幕比例裁剪，单指拖动，双指缩放"
        initial.imagePath?.let { path ->
            ReaderBackgroundRenderer.loadSource(path) {
                bitmap = it
                invalidate()
            }
        }
    }

    fun show(value: ReaderBgPreset) {
        preset = value
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        readerWindowSize(activity, windowSize)
        if (windowSize.x <= 0 || windowSize.y <= 0) return
        val fit = min(w.toFloat() / windowSize.x, h.toFloat() / windowSize.y) * 0.95f
        val dx = (w - windowSize.x * fit) / 2f
        val dy = (h - windowSize.y * fit) / 2f
        frame.set(dx, dy, w - dx, h - dy)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xFF222528.toInt())
        val source = bitmap ?: return
        if (frame.isEmpty) return
        transform.draw(canvas, source, frame, preset.zoom, preset.offsetX, preset.offsetY,
            preset.rotationDegrees, preset.mirrored)
        val save = canvas.save()
        canvas.clipOutRect(frame)
        canvas.drawColor(0x93000000.toInt())
        canvas.restoreToCount(save)
        border.alpha = 215
        canvas.drawRect(frame, border)
        if (activeId != MotionEvent.INVALID_POINTER_ID) {
            border.alpha = 90
            for (i in 1..2) {
                val x = frame.left + frame.width() * i / 3
                val y = frame.top + frame.height() * i / 3
                canvas.drawLine(x, frame.top, x, frame.bottom, border)
                canvas.drawLine(frame.left, y, frame.right, y, border)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bitmap == null || frame.isEmpty) return false
        pinch.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                anchor(event, 0)
                panX = preset.offsetX.toFloat()
                panY = preset.offsetY.toFloat()
                zoom = preset.zoom.toFloat()
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> anchor(event, if (event.actionIndex == 0) 1 else 0)
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(activeId)
                if (index < 0) return true
                if (event.pointerCount == 1 && !pinch.isInProgress) {
                    if (transform.overflowX > 1f) {
                        panX = (panX - (event.getX(index) - lastX) * 100f / transform.overflowX).coerceIn(0f, 100f)
                    }
                    if (transform.overflowY > 1f) {
                        panY = (panY - (event.getY(index) - lastY) * 100f / transform.overflowY).coerceIn(0f, 100f)
                    }
                    publish()
                }
                anchor(event, index)
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                activeId = MotionEvent.INVALID_POINTER_ID
                invalidate()
            }
        }
        return true
    }

    private fun anchor(event: MotionEvent, index: Int) {
        activeId = event.getPointerId(index)
        lastX = event.getX(index)
        lastY = event.getY(index)
    }

    private fun anchoredOffset(value: Float, overflow: Float, length: Float, focus: Float, factor: Float): Float {
        val updated = (length + overflow) * factor - length
        if (updated <= 1f) return value
        return ((overflow * value * factor + focus * (factor - 1f) * 100f) / updated).coerceIn(0f, 100f)
    }

    private fun publish() {
        val next = preset.copy(zoom = zoom.roundToInt(), offsetX = panX.roundToInt(), offsetY = panY.roundToInt())
        if (next == preset) return
        show(next)
        onTransform(next)
    }
}
