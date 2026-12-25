package com.xiyunmn.cwmhook.feature.listening

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.widget.ImageView
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.host.bookshelf.ShelfCoverLoader
import kotlin.math.min
import kotlin.math.roundToInt

internal fun Context.listenDp(dp: Int): Int = (resources.displayMetrics.density * dp).roundToInt()

/** 宿主夜间资源只有一套，强调色仍取用户白天选择的皮肤。 */
internal class ListeningTheme(context: Context) {
    val host = HostSkinPalette.from(context)
    val night = host.night
    val skin = if (night) context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        .getString("skinType", "yellow") else host.skinKey
    val surface = if (night) 0xff242726.toInt() else host.rowBackground
    val page = if (night) 0xff181b1a.toInt() else host.rowBackground
    val text = if (night) 0xffedf0ee.toInt() else host.primaryText
    val sub = if (night) 0xffb2bbb6.toInt() else host.secondaryText
    val accent = if (!night) host.accent else when (skin) {
        "green" -> 0xff99d47c.toInt()
        "pink" -> 0xfff398b9.toInt()
        else -> 0xffffcf74.toInt()
    }
    val link = when {
        night -> accent
        skin == "green" -> 0xff34721e.toInt()
        skin == "pink" -> 0xffaa315a.toInt()
        else -> 0xff885405.toInt()
    }
    val onAccent = if (!night && skin in listOf("green", "pink")) Color.WHITE else HostSkinPalette.readableTextOn(accent)
    val quiet = HostActionUi.withAlpha(text, if (night) 22 else 13)
    val ripple = HostActionUi.withAlpha(text, 26)
    val soft = HostActionUi.withAlpha(accent, if (night) 38 else 32)
    val top = Color.rgb(
        (Color.red(page) * 7 + Color.red(accent)) / 8,
        (Color.green(page) * 7 + Color.green(accent)) / 8,
        (Color.blue(page) * 7 + Color.blue(accent)) / 8,
    )
}

internal class ListeningCover(context: Context, title: String, radius: Int) : ImageView(context) {
    private val loader = ShelfCoverLoader(context.classLoader)
    private val initials = title.trim().take(2)
    private val fallback = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffeadbb7.toInt()
        textAlign = Paint.Align.CENTER
    }

    init {
        scaleType = ScaleType.CENTER_CROP
        clipToOutline = true
        background = HostActionUi.pillDrawable(0xff3b4548.toInt(), radiusPx = context.listenDp(radius).toFloat())
    }

    fun load(url: String?) = loader.bind(this, url)

    fun release() {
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
    BOOK, HISTORY, FILE, CLIPBOARD, ADD, CHECK, AUDIO, HEADPHONES,
    HEART, FAVORITE, OPTIONS, MANAGE, ARROW_BACK,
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
            PlayerIcon.HEART, PlayerIcon.FAVORITE -> {
                path.rewind()
                path.moveTo(12f, 20.5f)
                path.cubicTo(-6f, 9f, 6f, -1f, 12f, 6.5f)
                path.cubicTo(18f, -1f, 30f, 9f, 12f, 20.5f)
                if (icon == PlayerIcon.FAVORITE) ink.style = Paint.Style.FILL_AND_STROKE
                canvas.drawPath(path, ink)
            }
            PlayerIcon.OPTIONS -> {
                ink.style = Paint.Style.FILL
                for (x in 5..19 step 7) canvas.drawCircle(x.toFloat(), 12f, 1.5f, ink)
            }
            PlayerIcon.MANAGE -> {
                for (i in 0..1) {
                    val y = 7f + i * 10f
                    val x = if (i == 0) 15f else 9f
                    canvas.drawLine(3f, y, x - 2.5f, y, ink)
                    canvas.drawCircle(x, y, 2.5f, ink)
                    canvas.drawLine(x + 2.5f, y, 21f, y, ink)
                }
            }
            PlayerIcon.ARROW_BACK -> {
                canvas.drawLine(14f, 4f, 6f, 12f, ink)
                canvas.drawLine(6f, 12f, 14f, 20f, ink)
            }
            PlayerIcon.BOOK -> {
                path.rewind()
                path.moveTo(12f, 6f)
                path.quadTo(7f, 3f, 2f, 5f)
                path.lineTo(2f, 19f)
                path.quadTo(7f, 17f, 12f, 20f)
                path.quadTo(17f, 17f, 22f, 19f)
                path.lineTo(22f, 5f)
                path.quadTo(17f, 3f, 12f, 6f)
                path.lineTo(12f, 20f)
                canvas.drawPath(path, ink)
            }
            PlayerIcon.HISTORY -> {
                rect.set(3f, 3f, 21f, 21f)
                canvas.drawArc(rect, 200f, 310f, false, ink)
                canvas.drawLine(3f, 4f, 3f, 10f, ink)
                canvas.drawLine(3f, 10f, 8f, 10f, ink)
                canvas.drawLine(12f, 7f, 12f, 12f, ink)
                canvas.drawLine(12f, 12f, 15f, 14f, ink)
            }
            PlayerIcon.FILE, PlayerIcon.CLIPBOARD -> {
                rect.set(4f, 4f, 20f, 22f)
                canvas.drawRoundRect(rect, 2f, 2f, ink)
                if (icon == PlayerIcon.CLIPBOARD) {
                    rect.set(9f, 2f, 15f, 6f)
                    canvas.drawRoundRect(rect, 1f, 1f, ink)
                }
                canvas.drawLine(8f, 11f, 16f, 11f, ink)
                canvas.drawLine(8f, 16f, 13f, 16f, ink)
            }
            PlayerIcon.ADD -> {
                canvas.drawLine(4f, 12f, 20f, 12f, ink)
                canvas.drawLine(12f, 4f, 12f, 20f, ink)
            }
            PlayerIcon.CHECK -> {
                canvas.drawCircle(12f, 12f, 9f, ink)
                canvas.drawLine(8f, 12f, 11f, 15f, ink)
                canvas.drawLine(11f, 15f, 16f, 9f, ink)
            }
            PlayerIcon.AUDIO -> {
                for (i in -2..2) {
                    val x = 12f + i * 4.5f
                    val h = 9f - kotlin.math.abs(i) * 3f
                    canvas.drawLine(x, 12f - h, x, 12f + h, ink)
                }
            }
            PlayerIcon.HEADPHONES -> {
                rect.set(3f, 3f, 21f, 21f)
                canvas.drawArc(rect, 180f, 180f, false, ink)
                for (x in listOf(3f, 16f)) {
                    rect.set(x, 12f, x + 5f, 21f)
                    canvas.drawRoundRect(rect, 2f, 2f, ink)
                }
            }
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
