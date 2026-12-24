package com.xiyunmn.cwmhook.core.glass

import android.annotation.TargetApi
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import kotlin.math.roundToInt

/**
 * 书籍详情页顶部导航栏与状态栏一体化实时模糊背景视图。
 * 仅在启用「书籍详情模糊顶栏」时工作：
 * - Android 12+（API 31+）直接录制 ScrollView 内部未裁剪内容容器（getChildAt(0)），
 *   对 [statusBarHeight + titleHeight] 整块区域执行一次统一的高斯模糊：
 *   顶部 [0..statusBarHeight] 通过 drawStatusBarSlice() 交给状态栏叠加层，
 *   下方 [statusBarHeight..total] 由本视图绘制在 titleLayout 下层，实现与起点读书一致的零断层连续穿过效果；
 * - Android 11 及以下自动降级为同进度的平滑主题色渐显。
 */
class GlassTopBarBackdrop(
    context: android.content.Context,
    private val scrollView: View,
    private val onFailure: (Throwable) -> Unit,
) : View(context), AutoCloseable {

    var onBackdropUpdated: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val renderer = if (Build.VERSION.SDK_INT >= 31) FrostedNodeRenderer(onFailure) else null
    private val washPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var observer: ViewTreeObserver? = null
    private var statusBarHeight = 0
    private var heroFillColor = Color.TRANSPARENT
    private var heroDrawable: Drawable? = null
    private var progress = 0f
    private var surfaceColor = Color.WHITE
    private var dividerColor = 0xFFE6E6E6.toInt()
    private var night = false
    private var closed = false
    private var hasBackdrop = false
    private var capturing = false

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        if (!closed && progress > 0.005f && isShown && windowVisibility == VISIBLE &&
            scrollView.isShown && isHardwareAccelerated && !capturing
        ) {
            capturing = true
            try {
                val ready = renderer?.prepare(
                    scrollView = scrollView,
                    width = width,
                    titleHeight = height,
                    statusBarHeight = statusBarHeight,
                    heroFillColor = heroFillColor,
                    heroDrawable = heroDrawable,
                    progress = progress,
                    density = density,
                ) == true
                hasBackdrop = ready
                invalidate()
                onBackdropUpdated?.invoke()
            } finally {
                capturing = false
            }
        }
        true
    }

    init {
        isClickable = false
        isLongClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        setWillNotDraw(false)
    }

    fun setStatusBarExtension(heightPx: Int, heroAtmosphereColor: Int, heroBackdrop: Drawable?) {
        val clamped = heightPx.coerceAtLeast(0)
        if (statusBarHeight == clamped && heroFillColor == heroAtmosphereColor && heroDrawable === heroBackdrop) return
        statusBarHeight = clamped
        heroFillColor = heroAtmosphereColor
        heroDrawable = heroBackdrop
        invalidate()
        onBackdropUpdated?.invoke()
    }

    fun setPalette(surfaceColor: Int, dividerColor: Int, night: Boolean) {
        if (this.surfaceColor == surfaceColor && this.dividerColor == dividerColor && this.night == night) return
        this.surfaceColor = surfaceColor
        this.dividerColor = dividerColor
        this.night = night
        invalidate()
        onBackdropUpdated?.invoke()
    }

    fun setProgress(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        if (progress == clamped) return
        progress = clamped
        if (clamped <= 0.005f) hasBackdrop = false
        invalidate()
        onBackdropUpdated?.invoke()
    }

    /** 供状态栏叠加层调用，直接绘制统一模糊 RenderNode 的上半段 [0..targetHeight] + 完全一致的半透底色。 */
    fun drawStatusBarSlice(canvas: Canvas, targetWidth: Int, targetHeight: Int) {
        if (closed || targetWidth <= 0 || targetHeight <= 0 || progress <= 0.005f) return
        val useLiveBlur = renderer != null && hasBackdrop && canvas.isHardwareAccelerated
        if (useLiveBlur) {
            val save = canvas.save()
            canvas.clipRect(0, 0, targetWidth, targetHeight)
            renderer.draw(canvas)
            canvas.restoreToCount(save)
        }
        paintWash(canvas, targetWidth.toFloat(), targetHeight.toFloat(), useLiveBlur)
    }

    private fun paintWash(canvas: Canvas, w: Float, h: Float, useLiveBlur: Boolean) {
        val maxWashAlpha = when {
            useLiveBlur && night -> 0.86f
            useLiveBlur -> 0.82f
            else -> 1.0f
        }
        val washAlpha = (progress * maxWashAlpha * 255f).roundToInt().coerceIn(0, 255)
        washPaint.color = Color.argb(
            washAlpha,
            Color.red(surfaceColor),
            Color.green(surfaceColor),
            Color.blue(surfaceColor),
        )
        canvas.drawRect(0f, 0f, w, h, washPaint)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        val vto = viewTreeObserver
        observer = vto
        vto.addOnPreDrawListener(preDraw)
    }

    override fun onDetachedFromWindow() {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        if (viewTreeObserver.isAlive) viewTreeObserver.removeOnPreDrawListener(preDraw)
        observer = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (closed || width <= 0 || height <= 0 || progress <= 0.005f) return
        val useLiveBlur = renderer != null && hasBackdrop && canvas.isHardwareAccelerated
        if (useLiveBlur) {
            val save = canvas.save()
            canvas.clipRect(0, 0, width, height)
            // 下半段 [statusBarHeight..statusBarHeight+height] 与状态栏上半段像素级无缝拼接
            canvas.translate(0f, -statusBarHeight.toFloat())
            renderer.draw(canvas)
            canvas.restoreToCount(save)
        }
        paintWash(canvas, width.toFloat(), height.toFloat(), useLiveBlur)

        val dividerAlpha = ((progress - 0.55f) / 0.45f).coerceIn(0f, 1f)
        if (dividerAlpha > 0.01f) {
            val lineAlpha = (Color.alpha(dividerColor) * dividerAlpha).roundToInt().coerceIn(0, 255)
            dividerPaint.color = Color.argb(
                lineAlpha,
                Color.red(dividerColor),
                Color.green(dividerColor),
                Color.blue(dividerColor),
            )
            val lineHeight = (0.5f * density).coerceAtLeast(1f)
            canvas.drawRect(0f, height - lineHeight, width.toFloat(), height.toFloat(), dividerPaint)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        onBackdropUpdated = null
        heroDrawable = null
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        if (viewTreeObserver.isAlive) viewTreeObserver.removeOnPreDrawListener(preDraw)
        observer = null
        renderer?.close()
    }

    @TargetApi(31)
    private class FrostedNodeRenderer(private val onFailure: (Throwable) -> Unit) {
        private val pageNode = RenderNode("CWMHook.TopBarGlass.Page")
        private val frostedNode = RenderNode("CWMHook.TopBarGlass.Frosted")
        private var capture: GlassSourceCapture? = null
        private var lastRadius = -1f
        private var broken = false

        fun prepare(
            scrollView: View,
            width: Int,
            titleHeight: Int,
            statusBarHeight: Int,
            heroFillColor: Int,
            heroDrawable: Drawable?,
            progress: Float,
            density: Float,
        ): Boolean {
            if (broken || width <= 0 || titleHeight <= 0 || scrollView.width <= 0 || scrollView.height <= 0) return false
            val totalHeight = titleHeight + statusBarHeight.coerceAtLeast(0)
            return runCatching {
                val radius = (22f * density * progress).coerceAtLeast(0.5f)
                val pad = (radius * 1.5f).roundToInt().coerceAtLeast(14)
                val capW = width + pad * 2
                val capH = totalHeight + pad * 2
                val scrollY = scrollView.scrollY.coerceAtLeast(0)
                val contentChild = (scrollView as? ViewGroup)?.takeIf { it.childCount > 0 }?.getChildAt(0)

                pageNode.setPosition(0, 0, capW, capH)
                val pageCanvas = pageNode.beginRecording(capW, capH)
                try {
                    val contentTopInPage = pad + statusBarHeight - scrollY
                    // 仅对 contentChild 顶边以上（scrollY < statusBarHeight + pad）的负坐标带用头图补齐，避免与正文重复叠加
                    if (contentTopInPage > 0) {
                        val saveTop = pageCanvas.save()
                        pageCanvas.clipRect(0, 0, capW, contentTopInPage)
                        if (Color.alpha(heroFillColor) > 0) {
                            pageCanvas.drawColor(heroFillColor)
                        }
                        if (heroDrawable != null) {
                            val heroH = (250f * density).roundToInt() + statusBarHeight
                            pageCanvas.translate(pad.toFloat(), (pad - scrollY).toFloat())
                            heroDrawable.setBounds(0, 0, width, heroH)
                            heroDrawable.draw(pageCanvas)
                        }
                        pageCanvas.restoreToCount(saveTop)
                    }

                    val helper = capture ?: GlassSourceCapture(scrollView.context).also { capture = it }
                    if (contentChild != null) {
                        // 直接录制未裁剪的 ScrollView 子内容：
                        // contentY = scrollY - statusBarHeight 落在 pageY = pad（状态栏顶）
                        // contentY = scrollY 落在 pageY = pad + statusBarHeight（顶栏顶）
                        pageCanvas.translate(pad.toFloat(), contentTopInPage.toFloat())
                        helper.record(pageCanvas, contentChild)
                    } else {
                        pageCanvas.translate(pad.toFloat(), (pad + statusBarHeight).toFloat())
                        helper.record(pageCanvas, scrollView)
                    }
                } finally {
                    pageNode.endRecording()
                }

                if (kotlin.math.abs(lastRadius - radius) > 0.35f) {
                    frostedNode.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
                    lastRadius = radius
                }
                frostedNode.setPosition(0, 0, width, totalHeight)
                // 必须保持不透明覆盖下方清晰原图，仅通过模糊半径与顶层 wash 渐变，杜绝「清晰+模糊」二次叠加重影
                frostedNode.alpha = 1f
                val blurCanvas = frostedNode.beginRecording(width, totalHeight)
                try {
                    blurCanvas.translate(-pad.toFloat(), -pad.toFloat())
                    blurCanvas.drawRenderNode(pageNode)
                } finally {
                    frostedNode.endRecording()
                }
                true
            }.getOrElse {
                broken = true
                onFailure(it)
                false
            }
        }

        fun draw(canvas: Canvas) {
            if (!broken && frostedNode.hasDisplayList()) {
                canvas.drawRenderNode(frostedNode)
            }
        }

        fun close() {
            runCatching {
                frostedNode.setRenderEffect(null)
                frostedNode.discardDisplayList()
                pageNode.discardDisplayList()
            }
            capture = null
        }
    }
}
