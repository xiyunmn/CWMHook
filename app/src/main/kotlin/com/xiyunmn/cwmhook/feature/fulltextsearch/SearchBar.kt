package com.xiyunmn.cwmhook.feature.fulltextsearch

import android.animation.ArgbEvaluator
import android.annotation.TargetApi
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.host.reader.ReaderSearchHost
import kotlin.math.roundToInt

/** 搜索浮层只占正文这一层。两个工具条之间的触摸交给宿主翻页。 */
internal class SearchBar(
    private val activity: Activity,
    private val host: ReaderSearchHost,
    move: (Int) -> Unit,
    private val list: () -> Unit,
    restore: () -> Unit,
    close: () -> Unit,
) : ViewTreeObserver.OnGlobalLayoutListener {
    private val surface = host.surface(activity)
    private val panels = host.panels(activity)
    private val overlay = FrameLayout(activity)
    private val header = LinearLayout(activity)
    private val center = LinearLayout(activity)
    private val footer = LinearLayout(activity)
    private val visible = Rect()
    private val location = IntArray(2)
    private val density = activity.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private val paper = paperColor()
    private val dark = Color.luminance(paper) < .32
    private val ink = if (dark) 0xFFF2F2F2.toInt() else 0xFF242526.toInt()
    private val muted = HostActionUi.withAlpha(ink, 170)
    private val fill = ArgbEvaluator().evaluate(.67f, paper, if (dark) 0xFF28292A.toInt() else Color.WHITE) as Int
    private val ripple = HostActionUi.withAlpha(ink, 29)
    private val query = label(14f, ink)
    private val chapter = label(12f, muted)
    private val count = label(12f, muted)
    private val previous: View
    private val next: View
    private var back: AutoCloseable? = null
    private var drawerObserver: AutoCloseable? = null
    var drawerCovered = false
        private set
    val showing get() = overlay.parent != null

    private fun paperColor() = host.paperColor().takeIf { Color.alpha(it) == 255 }
        ?: HostSkinPalette.from(activity).rowBackground

    fun needsRefresh() = paper != paperColor() || surface !== host.surface(activity)

    init {
        fun panel(view: LinearLayout, gravity: Int) {
            view.gravity = Gravity.CENTER_VERTICAL
            view.isClickable = true
            view.background = HostActionUi.pillDrawable(HostActionUi.withAlpha(fill, 252),
                HostActionUi.withAlpha(ink, 19), 1, dp(12).toFloat())
            overlay.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, gravity))
        }
        panel(header, Gravity.TOP)
        panel(footer, Gravity.BOTTOM)
        header.addView(icon("返回搜索结果", Mark.BACK, list))
        header.setOnClickListener { list() }
        center.gravity = Gravity.CENTER_VERTICAL
        center.addView(query, WRAP_CONTENT, WRAP_CONTENT)
        center.addView(chapter, MATCH_PARENT, WRAP_CONTENT)
        header.addView(center, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        count.setPadding(dp(6), 0, 0, 0)
        header.addView(count)
        header.addView(icon("退出全文搜索", Mark.CLOSE, close))
        action("原进度", Mark.RETURN, restore)
        divider()
        previous = action("上一处", Mark.PREVIOUS) { move(-1) }
        divider()
        next = action("下一处", Mark.NEXT) { move(1) }
    }

    private fun label(size: Float, color: Int) = TextView(activity).apply {
        textSize = size
        setTextColor(color)
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private fun feedback() = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, ripple, dp(12).toFloat())

    private fun icon(description: String, mark: Mark, click: () -> Unit) = ImageButton(activity).apply {
        contentDescription = description
        background = feedback()
        setImageDrawable(glyph(mark))
        setOnClickListener { click() }
        setPadding(0, 0, 0, 0)
        minimumHeight = 0
        layoutParams = LinearLayout.LayoutParams(dp(40), MATCH_PARENT)
    }

    private fun action(title: String, mark: Mark, click: () -> Unit) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER
        contentDescription = title
        val arrow = ImageView(activity).apply { setImageDrawable(glyph(mark)) }
        addView(arrow)
        addView(label(14f, ink).apply {
            text = title
            setPadding(dp(4), 0, dp(4), 0)
        }, if (mark == Mark.NEXT) 0 else 1)
        background = feedback()
        setOnClickListener { click() }
        footer.addView(this, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
    }

    private fun divider() {
        footer.addView(View(activity).apply { setBackgroundColor(HostActionUi.withAlpha(ink, 32)) }, 1, dp(17))
    }

    private enum class Mark { BACK, CLOSE, RETURN, PREVIOUS, NEXT }

    private fun glyph(mark: Mark) = object : HostActionUi.TintableGlyphDrawable(muted, dp(19)) {
        override fun draw(canvas: Canvas) {
            canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(bounds.width() / 20f, bounds.height() / 20f)
            paint.strokeWidth = 1.75f
            if (mark == Mark.NEXT) canvas.scale(-1f, 1f, 10f, 10f)
            when (mark) {
                Mark.BACK -> {
                    canvas.drawLine(12f, 4f, 6f, 10f, paint)
                    canvas.drawLine(6f, 10f, 12f, 16f, paint)
                }
                Mark.CLOSE -> {
                    canvas.drawLine(5f, 5f, 15f, 15f, paint)
                    canvas.drawLine(5f, 15f, 15f, 5f, paint)
                }
                Mark.RETURN -> {
                    canvas.drawLine(7f, 2f, 3f, 6f, paint)
                    canvas.drawLine(3f, 6f, 7f, 10f, paint)
                    canvas.drawLine(3f, 6f, 12f, 6f, paint)
                    canvas.drawArc(7f, 6f, 17f, 16f, -90f, 180f, false, paint)
                    canvas.drawLine(6f, 16f, 12f, 16f, paint)
                }
                Mark.NEXT, Mark.PREVIOUS -> {
                    canvas.drawLine(8f, 5f, 3f, 10f, paint)
                    canvas.drawLine(3f, 10f, 8f, 15f, paint)
                    canvas.drawLine(3f, 10f, 17f, 10f, paint)
                }
            }
            canvas.restore()
        }
    }

    fun show(word: String, title: String, current: Int, total: Int, more: Boolean, between: Boolean = false) {
        query.text = "搜索「$word」"
        chapter.text = title
        val number = if (between) "共 $total 处" else "$current / $total"
        count.text = number + if (more) "+" else ""
        previous.isEnabled = if (between) current > 0 else current > 1
        previous.alpha = if (previous.isEnabled) 1f else .36f
        next.isEnabled = current < total
        next.alpha = if (next.isEnabled) 1f else .36f
        if (showing) return
        surface.addView(overlay, RelativeLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        overlay.viewTreeObserver.addOnGlobalLayoutListener(this)
        drawerObserver = host.observeDrawer(activity) {
            drawerCovered = it
            onGlobalLayout()
        }
    }

    override fun onGlobalLayout() {
        if (!showing) return
        val covered = drawerCovered || host.menuVisible(activity) || panels.any { it.isShown && it.getGlobalVisibleRect(visible) }
        overlay.visibility = if (covered) View.INVISIBLE else View.VISIBLE
        if (covered) {
            releaseBack()
            return
        }
        if (back == null && Build.VERSION.SDK_INT >= 33) back = registerBack()
        layoutBars()
    }

    // 两栏只参照窗口安全区和宿主排版边距，翻页动画和命中位置均不参与布局。
    private fun layoutBars() {
        surface.getWindowVisibleDisplayFrame(visible)
        surface.getLocationOnScreen(location)
        val insets = surface.rootWindowInsets
        val cutout = insets?.displayCutout
        val safeTop = (maxOf(visible.top, cutout?.safeInsetTop ?: 0) - location[1]).coerceAtLeast(0)
        val safeBottom = maxOf(0, location[1] + surface.height - visible.bottom)
        val side = maxOf(dp(14), (surface.width - dp(612)) / 2)
        val (bodyTop, bodyBottom) = host.pageMargins()
        val topRoom = bodyTop - safeTop
        val bottomRoom = bodyBottom - safeBottom
        // 正常阅读窗口始终分两行。全屏时向上借用少量留白，避免加高后压住更多正文。
        val compact = surface.height < dp(380)
        val height = if (compact) dp(40) else topRoom.coerceIn(dp(40), dp(44))
        val fullscreen = Build.VERSION.SDK_INT >= 30 && insets?.isVisible(WindowInsets.Type.statusBars()) == false
        val top = if (fullscreen) (safeTop - dp(6)).coerceAtLeast(0) else safeTop
        val orientation = if (compact) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if (center.orientation != orientation || header.minimumHeight != height) {
            center.orientation = orientation
            chapter.setPadding(if (compact) dp(6) else 0, 0, 0, 0)
            header.minimumHeight = height
            footer.minimumHeight = height
        }
        val queryWidth = if (compact) maxOf(dp(60), (surface.width - 2 * side) / 3) else Int.MAX_VALUE
        if (query.maxWidth != queryWidth) query.maxWidth = queryWidth
        overlay.setPadding(
            maxOf(side, (cutout?.safeInsetLeft ?: 0) - location[0]),
            top + ((topRoom - height) / 2).coerceIn(0, dp(2)),
            maxOf(side, cutout?.safeInsetRight ?: 0),
            safeBottom + ((bottomRoom - footer.minimumHeight) / 2).coerceIn(dp(20), dp(28)),
        )
    }

    @TargetApi(33)
    private fun registerBack(): AutoCloseable {
        val dispatcher = activity.onBackInvokedDispatcher
        val callback = OnBackInvokedCallback { if (overlay.isShown && !drawerCovered) list() }
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        return AutoCloseable { dispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    private fun releaseBack() {
        back?.close()
        back = null
    }

    fun hide() {
        drawerObserver?.close()
        drawerObserver = null
        if (!showing) return
        releaseBack()
        val observer = overlay.viewTreeObserver
        if (observer.isAlive) observer.removeOnGlobalLayoutListener(this)
        surface.removeView(overlay)
    }
}
