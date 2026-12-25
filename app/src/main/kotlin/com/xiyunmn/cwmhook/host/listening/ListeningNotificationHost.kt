package com.xiyunmn.cwmhook.host.listening

import android.annotation.TargetApi
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.DisplayMetrics
import android.util.TypedValue.COMPLEX_UNIT_DIP
import android.view.View
import android.widget.RemoteViews
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import kotlin.math.roundToInt

/** 371 的小模板按权重分配文字宽度，大模板的 media_actions 横跨封面和文字两列。 */
@TargetApi(Build.VERSION_CODES.S)
internal class ListeningNotificationHost(
    private val app: Context,
    private val accent: Int,
    private val colorOs: Boolean,
) {
    private val dayInk = HostActionUi.accentInk(accent, Color.WHITE)
    private val nightInk = HostActionUi.accentInk(accent, Color.rgb(38, 42, 48))

    private fun ink(night: Boolean) = if (night) nightInk else dayInk

    private fun resource(type: String, name: String): Int =
        app.resources.getIdentifier(name, type, app.packageName).also { require(it != 0) { "缺少通知资源" } }

    private fun id(name: String) = resource("id", name)
    private val compactLayout = resource("layout", "notification_template_media")
    private val bigLayout = resource("layout", "notification_template_big_media")
    private val imageLayout = resource("layout", "notification_template_icon_group")
    private val controlLayout = resource("layout", "notification_media_action")
    private val textLayout = resource("layout", "notification_action")
    private val root = id("status_bar_latest_event_content")
    private val art = id("icon")
    private val artFrame = id("icon_group")
    private val firstRow = id("line1")
    private val extraText = id("text2")
    private val secondRow = id("line3")
    private val controls = id("media_actions")
    private val cancel = id("cancel_action")
    private val pad = id("end_padder")
    private val divider = id("action_divider")
    private val control = id("action0")
    private val actionContainer = id("action_container")
    private val actionText = id("action_text")
    private val actionImage = id("action_image")

    class Views(val compact: RemoteViews, val expanded: RemoteViews)

    fun content(
        book: String,
        chapter: String,
        artwork: Bitmap?,
        playing: Boolean,
        percent: Int?,
        back: PendingIntent,
        pauseOrPlay: PendingIntent,
        forward: PendingIntent,
        close: PendingIntent,
        original: PendingIntent?,
    ): Views {
        val cover = coverBitmap(artwork)
        val toggle = if (playing) Button.PAUSE else Button.PLAY
        val compact = header(false, book, chapter, cover).apply {
            setViewVisibility(pad, View.GONE)
            setViewVisibility(controls, View.GONE)
            bindButton(cancel, toggle, pauseOrPlay)
        }
        val expanded = header(true, book, chapter, cover).apply {
            bindButton(cancel, Button.CLOSE, close)
            // 371 的 action_divider 是控制栏上方的全宽 ImageView，利用它避免新增一层通知布局。
            setViewVisibility(divider, if (percent == null) View.GONE else View.VISIBLE)
            if (percent != null) {
                setViewLayoutHeight(root, 128f, COMPLEX_UNIT_DIP)
                setViewLayoutHeight(divider, 18f, COMPLEX_UNIT_DIP)
                setInt(divider, "setBackgroundColor", Color.TRANSPARENT)
                setIcons(divider) { night -> progressBitmap(percent, night) }
                setContentDescription(divider, "本章已播 $percent%")
            }
            setViewLayoutHeight(controls, 44f, COMPLEX_UNIT_DIP)
            setViewLayoutMargin(controls, RemoteViews.MARGIN_LEFT, 0f, COMPLEX_UNIT_DIP)
            setViewLayoutMargin(controls, RemoteViews.MARGIN_RIGHT, 0f, COMPLEX_UNIT_DIP)
            addView(controls, mediaButton(Button.PREVIOUS, back))
            addView(controls, mediaButton(toggle, pauseOrPlay))
            addView(controls, mediaButton(Button.NEXT, forward))
            if (original != null) {
                // ColorOS 的应用图标和左右边距占用部分宽度。三个播放键共享剩余空间。
                addView(controls, originalButton(original, contentWidth() < 238))
            }
        }
        compact.setOnClickPendingIntent(root, original)
        expanded.setOnClickPendingIntent(root, original)
        return Views(compact, expanded)
    }

    // PJZ110 的窄通知内容区比屏幕约少 108dp。位图还会由 ImageView 按实际可用宽度等比缩放。
    private fun contentWidth(): Int {
        val decor = if (colorOs) 108 else 72
        return (app.resources.configuration.screenWidthDp - decor).coerceIn(190, 288)
    }

    private fun header(expanded: Boolean, book: String, chapter: String, cover: Bitmap) =
        RemoteViews(app.packageName, if (expanded) bigLayout else compactLayout).apply {
            setViewLayoutHeight(root, if (expanded) 112f else 48f, COMPLEX_UNIT_DIP)
            // 大模板文字列从 64dp 起，封面在 60dp 方框内居中。小模板由封面实际宽度占位。
            setViewLayoutWidth(artFrame, if (expanded) 60f else 33f, COMPLEX_UNIT_DIP)
            setViewLayoutHeight(artFrame, if (expanded) 60f else 48f, COMPLEX_UNIT_DIP)
            if (!expanded) setViewLayoutMargin(artFrame, RemoteViews.MARGIN_END, 10f, COMPLEX_UNIT_DIP)
            clearIconMargins()
            setImageViewBitmap(art, cover)
            setContentDescription(art, "书籍封面")
            setViewVisibility(cancel, View.VISIBLE)
            setViewLayoutWidth(cancel, 44f, COMPLEX_UNIT_DIP)
            setViewLayoutHeight(cancel, if (expanded) 60f else 48f, COMPLEX_UNIT_DIP)
            setViewLayoutMargin(cancel, RemoteViews.MARGIN_START, 0f, COMPLEX_UNIT_DIP)
            setViewLayoutMargin(cancel, RemoteViews.MARGIN_END, 0f, COMPLEX_UNIT_DIP)
            // 原始文字使用 marquee。换成宿主自带 ellipsize=end 的行，每次重绑先清空。
            setViewVisibility(extraText, View.GONE)
            setViewPadding(firstRow, 0, 0, 0, 0)
            removeAllViews(firstRow)
            removeAllViews(secondRow)
            removeAllViews(controls)
            addView(firstRow, textRow(book, title = true, expanded = expanded))
            addView(secondRow, textRow(chapter.ifBlank { "正在读取章节" }, title = false, expanded = expanded))
        }

    private fun textRow(value: String, title: Boolean, expanded: Boolean) =
        RemoteViews(app.packageName, textLayout).apply {
            val height = when {
                title -> if (expanded) 24f else 23f
                expanded -> 38f
                else -> 21f
            }
            val size = when {
                !title -> 12f
                expanded -> 15f
                else -> 14f
            }
            setViewLayoutHeight(actionContainer, height, COMPLEX_UNIT_DIP)
            setViewVisibility(actionImage, View.GONE)
            setViewPadding(actionContainer, 0, 0, 0, 0)
            setViewPadding(actionText, 0, 0, 0, 0)
            setBoolean(actionText, "setAllCaps", false)
            if (!title && expanded) {
                setBoolean(actionText, "setSingleLine", false)
                setInt(actionText, "setMaxLines", 2)
            }
            val text = value.take(256).trimEnd { it.isHighSurrogate() }.replace('\n', ' ').replace('\r', ' ')
            setTextViewText(actionText, if (title && text.isNotEmpty()) SpannableString(text).apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else text)
            val scale = app.resources.configuration.fontScale.coerceIn(0.9f, 1.1f)
            setTextViewTextSize(actionText, COMPLEX_UNIT_DIP, size * scale)
            if (title) setColorInt(actionText, "setTextColor", 0xff182326.toInt(), 0xfff3f6fb.toInt())
            else setColorInt(actionText, "setTextColor", 0xff49565e.toInt(), 0xffcbd3de.toInt())
        }

    private fun RemoteViews.clearIconMargins() {
        setViewLayoutMargin(art, RemoteViews.MARGIN_START, 0f, COMPLEX_UNIT_DIP)
        setViewLayoutMargin(art, RemoteViews.MARGIN_END, 0f, COMPLEX_UNIT_DIP)
        setViewLayoutMargin(art, RemoteViews.MARGIN_TOP, 0f, COMPLEX_UNIT_DIP)
        setViewLayoutMargin(art, RemoteViews.MARGIN_BOTTOM, 0f, COMPLEX_UNIT_DIP)
    }

    private enum class Button(val label: String, val size: Int) {
        PREVIOUS("上一章", 16), PLAY("继续", 36), PAUSE("暂停", 36), NEXT("下一章", 16), CLOSE("结束朗读", 12)
    }

    private fun mediaButton(button: Button, pending: PendingIntent) =
        RemoteViews(app.packageName, controlLayout).apply {
            setViewLayoutWidth(control, 0f, COMPLEX_UNIT_DIP)
            bindButton(control, button, pending)
        }

    private fun RemoteViews.bindButton(target: Int, button: Button, pending: PendingIntent) {
        val height = when {
            button == Button.CLOSE -> 60
            target == cancel -> 48
            else -> 44
        }
        val inset = ((height - button.size) * app.resources.displayMetrics.density / 2).roundToInt()
        setViewPadding(target, 0, inset, 0, inset)
        setIcons(target) { night -> buttonBitmap(button, night) }
        setContentDescription(target, button.label)
        setOnClickPendingIntent(target, pending)
    }

    private fun originalButton(pending: PendingIntent, narrow: Boolean) =
        RemoteViews(app.packageName, imageLayout).apply {
            val width = if (narrow) 62 else 82
            setViewLayoutWidth(artFrame, width.toFloat(), COMPLEX_UNIT_DIP)
            setViewLayoutHeight(artFrame, 44f, COMPLEX_UNIT_DIP)
            clearIconMargins()
            setIcons(art) { night -> originalBitmap(width, night) }
            setContentDescription(artFrame, "查看原文")
            setOnClickPendingIntent(artFrame, pending)
        }

    private fun RemoteViews.setIcons(target: Int, render: (Boolean) -> Bitmap) {
        setIcon(target, "setImageIcon", Icon.createWithBitmap(render(false)), Icon.createWithBitmap(render(true)))
    }

    private fun bitmap(width: Int, height: Int, draw: Canvas.(Paint) -> Unit): Bitmap {
        val density = app.resources.displayMetrics.density.coerceIn(1f, 3f)
        val image = Bitmap.createBitmap((width * density).roundToInt(), (height * density).roundToInt(),
            Bitmap.Config.ARGB_8888)
        image.density = (DisplayMetrics.DENSITY_DEFAULT * density).roundToInt()
        val canvas = Canvas(image)
        canvas.scale(density, density)
        canvas.draw(Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return image
    }

    private fun coverBitmap(artwork: Bitmap?) = bitmap(45, 60) { paint ->
        if (artwork != null && !artwork.isRecycled) {
            val scale = maxOf(45f / artwork.width, 60f / artwork.height)
            paint.shader = BitmapShader(artwork, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply {
                    setScale(scale, scale)
                    postTranslate((45f - artwork.width * scale) / 2, (60f - artwork.height * scale) / 2)
                })
            }
            drawRoundRect(0f, 0f, 45f, 60f, 5f, 5f, paint)
        } else {
            paint.color = accent
            translate(22.5f, 30f)
            scale(1.6f, 1.6f)
            drawBook(paint)
        }
    }

    private fun buttonBitmap(button: Button, night: Boolean) = bitmap(button.size, button.size) { paint ->
        translate(button.size / 2f, button.size / 2f)
        paint.color = if (night) 0xfff3f6fb.toInt() else 0xff202c30.toInt()
        when (button) {
            Button.PREVIOUS, Button.NEXT -> {
                if (button == Button.PREVIOUS) scale(-1f, 1f)
                drawRoundRect(4.5f, -6.5f, 7f, 6.5f, 1f, 1f, paint)
                drawTriangle(-6.5f, 3.5f, paint)
            }
            Button.PLAY, Button.PAUSE -> {
                paint.color = ink(night)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.6f
                drawCircle(0f, 0f, 15.5f, paint)
                paint.style = Paint.Style.FILL
                if (button == Button.PLAY) {
                    drawTriangle(-4f, 6.5f, paint)
                } else {
                    drawRoundRect(-4.3f, -5.2f, -1.3f, 5.2f, .7f, .7f, paint)
                    drawRoundRect(1.3f, -5.2f, 4.3f, 5.2f, .7f, .7f, paint)
                }
            }
            Button.CLOSE -> {
                paint.strokeWidth = 1.4f
                paint.strokeCap = Paint.Cap.ROUND
                drawLine(-4f, -4f, 4f, 4f, paint)
                drawLine(-4f, 4f, 4f, -4f, paint)
            }
        }
    }

    private fun Canvas.drawTriangle(left: Float, right: Float, paint: Paint) {
        drawPath(Path().apply {
            moveTo(left, -6f)
            lineTo(right, 0f)
            lineTo(left, 6f)
            close()
        }, paint)
    }

    private fun progressBitmap(percent: Int, night: Boolean): Bitmap {
        val width = contentWidth()
        return bitmap(width, 18) { paint ->
            val end = width - 40f
            paint.color = if (night) 0x38ffffff else 0x26000000
            drawRoundRect(1f, 8f, end, 10.5f, 1.25f, 1.25f, paint)
            paint.color = accent
            if (percent > 0) {
                drawRoundRect(1f, 8f, 1f + (end - 1f) * percent / 100f, 10.5f, 1.25f, 1.25f, paint)
            }
            paint.color = if (night) 0xffdce0e5.toInt() else 0xff414951.toInt()
            paint.textAlign = Paint.Align.RIGHT
            paint.textSize = 11f
            drawText("$percent%", width - 1f, 9f - (paint.ascent() + paint.descent()) / 2, paint)
        }
    }

    private fun originalBitmap(width: Int, night: Boolean) = bitmap(width, 32) { paint ->
        paint.color = ink(night)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 13f
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val center = width / 2f + 9f
        drawText(if (width > 70) "查看原文" else "原文", center, 16f - (paint.ascent() + paint.descent()) / 2, paint)
        translate(if (width > 70) 8f else 13f, 16f)
        drawBook(paint)
    }

    private fun Canvas.drawBook(paint: Paint) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.1f
        paint.strokeJoin = Paint.Join.ROUND
        drawPath(Path().apply {
            moveTo(0f, -4f)
            quadTo(-3f, -5.5f, -6f, -4.5f)
            lineTo(-6f, 4.5f)
            quadTo(-3f, 3.5f, 0f, 5f)
            quadTo(3f, 3.5f, 6f, 4.5f)
            lineTo(6f, -4.5f)
            quadTo(3f, -5.5f, 0f, -4f)
            lineTo(0f, 5f)
        }, paint)
    }
}
