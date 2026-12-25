package com.xiyunmn.cwmhook.feature.listening

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageView
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.host.bookshelf.ShelfCoverLoader
import kotlin.math.min
import kotlin.math.roundToInt

internal fun Context.listenDp(dp: Int): Int = (resources.displayMetrics.density * dp).roundToInt()

internal const val PLAYER_PANEL = 0xff243035.toInt()
internal const val PLAYER_TEXT = 0xffe3e8e9.toInt()
internal const val PLAYER_GOLD = 0xffffd181.toInt()

internal class ListeningCover(context: Context, title: String, radius: Int) : ImageView(context) {
    private val loader = ShelfCoverLoader(context.classLoader)
    private val initials = title.trim().take(2)
    private val fallback = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffeadbb7.toInt()
        textAlign = Paint.Align.CENTER
    }
    var onLoaded: ((Drawable) -> Unit)? = null

    init {
        scaleType = ScaleType.CENTER_CROP
        clipToOutline = true
        background = HostActionUi.pillDrawable(0xff3b4548.toInt(), radiusPx = context.listenDp(radius).toFloat())
    }

    fun load(url: String?) = loader.bind(this, url)

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        if (drawable != null) onLoaded?.invoke(drawable)
    }

    fun release() {
        onLoaded = null
        loader.clear(this)
    }

    override fun onDraw(canvas: Canvas) {
        if (drawable == null) {
            fallback.textSize = width * .32f
            canvas.drawText(initials, width * .5f, (height - fallback.ascent() - fallback.descent()) / 2, fallback)
        } else super.onDraw(canvas)
    }
}

internal enum class PlayerIcon {
    PLAY, PAUSE, EXIT, DOWN, PREVIOUS, NEXT, BACK, FORWARD, CLOCK, SPEED, LIST, TEXT, VOICE, CHEVRON, RETRY,
}

/** 宿主 View 由宿主 Resources 加载，使用同一组矢量笔画供胶囊和全屏页绘制。 */
internal class ListeningIcon(context: Context, icon: PlayerIcon, color: Int, sizeDp: Int) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.9f
    }
    private val path = Path()
    private val rect = RectF()
    private val size = context.listenDp(sizeDp).toFloat()
    var color = color
        set(value) {
            if (field != value) { field = value; invalidate() }
        }
    var icon = icon
        set(value) {
            if (field != value) { field = value; invalidate() }
        }
    var progress: Float? = null
        set(value) {
            if (field != value) { field = value; invalidate() }
        }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        val scale = min(size, min(width, height).toFloat()) / 24f
        canvas.scale(scale, scale)
        canvas.translate(-12f, -12f)
        ink.color = color
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 1.9f
        progress?.let {
            ink.color = HostActionUi.withAlpha(color, 47)
            ink.strokeWidth = 1.45f
            canvas.drawCircle(12f, 12f, 10.5f, ink)
            ink.color = color
            rect.set(1.5f, 1.5f, 22.5f, 22.5f)
            canvas.drawArc(rect, -90f, it.coerceIn(0f, 1f) * 360f, false, ink)
            canvas.scale(.57f, .57f, 12f, 12f)
        }
        when (icon) {
            PlayerIcon.PLAY -> triangle(canvas, 6.5f, 19.5f)
            PlayerIcon.PAUSE -> {
                ink.strokeWidth = 4.2f
                canvas.drawLine(8f, 5.6f, 8f, 18.4f, ink)
                canvas.drawLine(16f, 5.6f, 16f, 18.4f, ink)
            }
            PlayerIcon.EXIT -> {
                canvas.drawLine(6f, 6f, 18f, 18f, ink)
                canvas.drawLine(18f, 6f, 6f, 18f, ink)
            }
            PlayerIcon.DOWN -> {
                canvas.drawLine(4f, 9f, 12f, 16f, ink)
                canvas.drawLine(12f, 16f, 20f, 9f, ink)
            }
            PlayerIcon.PREVIOUS, PlayerIcon.NEXT -> {
                if (icon == PlayerIcon.PREVIOUS) canvas.scale(-1f, 1f, 12f, 12f)
                triangle(canvas, 4.5f, 16f)
                ink.strokeWidth = 3f
                canvas.drawLine(20f, 5f, 20f, 19f, ink)
            }
            PlayerIcon.BACK, PlayerIcon.FORWARD, PlayerIcon.CHEVRON -> {
                if (icon == PlayerIcon.BACK) canvas.scale(-1f, 1f, 12f, 12f)
                if (icon == PlayerIcon.CHEVRON) chevron(canvas, 9f) else {
                    chevron(canvas, 4f)
                    chevron(canvas, 13f)
                }
            }
            PlayerIcon.CLOCK -> {
                canvas.drawCircle(12f, 13.5f, 8f, ink)
                canvas.drawLine(12f, 13.5f, 12f, 9f, ink)
                canvas.drawLine(10f, 2f, 14f, 2f, ink)
                canvas.drawLine(18f, 8f, 20f, 6f, ink)
            }
            PlayerIcon.SPEED -> {
                rect.set(2.5f, 4f, 21.5f, 23f)
                canvas.drawArc(rect, 145f, 250f, false, ink)
                canvas.drawLine(12f, 14f, 16.5f, 8.5f, ink)
                canvas.drawCircle(12f, 14f, 1f, ink)
            }
            PlayerIcon.LIST -> {
                for (y in 5..19 step 7) {
                    canvas.drawPoint(4f, y.toFloat(), ink)
                    canvas.drawLine(9f, y.toFloat(), 21f, y.toFloat(), ink)
                }
            }
            PlayerIcon.TEXT -> {
                rect.set(4f, 3f, 20f, 21f)
                canvas.drawRoundRect(rect, 3f, 3f, ink)
                canvas.drawLine(8f, 9f, 16f, 9f, ink)
                canvas.drawLine(8f, 14f, 14f, 14f, ink)
            }
            PlayerIcon.VOICE -> {
                rect.set(9f, 2f, 15f, 15f)
                canvas.drawRoundRect(rect, 3f, 3f, ink)
                rect.set(5f, 5f, 19f, 19f)
                canvas.drawArc(rect, 0f, 180f, false, ink)
                canvas.drawLine(12f, 19f, 12f, 22f, ink)
            }
            PlayerIcon.RETRY -> {
                rect.set(4f, 4f, 20f, 20f)
                canvas.drawArc(rect, -150f, 290f, false, ink)
                canvas.drawLine(4f, 3f, 4f, 9f, ink)
                canvas.drawLine(4f, 9f, 10f, 9f, ink)
            }
        }
        canvas.restore()
    }

    private fun chevron(canvas: Canvas, x: Float) {
        canvas.drawLine(x, 6f, x + 6f, 12f, ink)
        canvas.drawLine(x + 6f, 12f, x, 18f, ink)
    }

    private fun triangle(canvas: Canvas, start: Float, tip: Float) {
        ink.style = Paint.Style.FILL_AND_STROKE
        path.rewind()
        path.moveTo(start, 5f)
        path.lineTo(tip, 12f)
        path.lineTo(start, 19f)
        path.close()
        canvas.drawPath(path, ink)
        ink.style = Paint.Style.STROKE
    }
}
