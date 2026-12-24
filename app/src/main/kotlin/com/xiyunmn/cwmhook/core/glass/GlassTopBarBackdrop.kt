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
    onFailure: (Throwable) -> Unit,
) : View(context), AutoCloseable {

    private companion object {
        const val MIN_PROGRESS = 0.005f
    }

    var onBackdropUpdated: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val renderer = if (Build.VERSION.SDK_INT >= 31) FrostedNodeRenderer(density, onFailure) else null
    private val washPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var observer: ViewTreeObserver? = null
    private var statusBarHeight = 0
    private var heroFillColor = Color.TRANSPARENT
    private var heroSource: Drawable? = null
    private var heroDrawable: Drawable? = null
    private var progress = 0f
    private var surfaceColor = Color.WHITE
    private var dividerColor = 0xFFE6E6E6.toInt()
    private var night = false
    private var closed = false
    private var hasBackdrop = false
    private var capturing = false

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        if (!closed && !capturing && renderer != null && progress > MIN_PROGRESS &&
            windowVisibility == VISIBLE && isShown && scrollView.isShown
        ) {
            capturing = true
            try {
                val ready = renderer.prepare(
                    scrollView = scrollView,
                    width = width,
                    titleHeight = height,
                    statusBarHeight = statusBarHeight,
                    heroFillColor = heroFillColor,
                    heroDrawable = heroDrawable,
                    progress = progress,
                )
                // 两个切片都引用同一个 RenderNode。宿主帧会提交节点变化，只有绘制路径切换才需重画切片。
                if (hasBackdrop != ready) {
                    if (ready) hasBackdrop = true else releaseBackdrop()
                    invalidateSlices()
                }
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
        if (statusBarHeight == clamped && heroFillColor == heroAtmosphereColor && heroSource === heroBackdrop) return
        statusBarHeight = clamped
        heroFillColor = heroAtmosphereColor
        heroSource = heroBackdrop
        // 共享位图，独立管理录制所需的 bounds，避免改写宿主背景并触发 invalidateSelf。
        heroDrawable = heroBackdrop?.constantState?.newDrawable(resources) ?: heroBackdrop
        renderer?.invalidateSource()
        if (progress > MIN_PROGRESS) invalidateSlices()
    }

    fun setPalette(surfaceColor: Int, dividerColor: Int, night: Boolean) {
        if (this.surfaceColor == surfaceColor && this.dividerColor == dividerColor && this.night == night) return
        this.surfaceColor = surfaceColor
        this.dividerColor = dividerColor
        this.night = night
        renderer?.invalidateSource()
        if (progress > MIN_PROGRESS) invalidateSlices()
    }

    fun setProgress(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        if (progress == clamped || (progress <= MIN_PROGRESS && clamped <= MIN_PROGRESS)) return
        progress = clamped
        if (clamped <= MIN_PROGRESS) releaseBackdrop()
        invalidateSlices()
    }

    private fun invalidateSlices() {
        invalidate()
        if (statusBarHeight > 0) onBackdropUpdated?.invoke()
    }

    /** 供状态栏叠加层调用，直接绘制统一模糊 RenderNode 的上半段 [0..targetHeight] + 完全一致的半透底色。 */
    fun drawStatusBarSlice(canvas: Canvas, targetWidth: Int, targetHeight: Int) {
        if (closed || targetWidth <= 0 || targetHeight <= 0 || progress <= MIN_PROGRESS) return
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
        if (closed || renderer == null || !isHardwareAccelerated) return
        val vto = viewTreeObserver
        observer = vto
        vto.addOnPreDrawListener(preDraw)
    }

    override fun onDetachedFromWindow() {
        removeObserver()
        releaseBackdrop()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) releaseBackdrop()
    }

    private fun removeObserver() {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        observer = null
    }

    private fun releaseBackdrop() {
        if (!hasBackdrop) return
        hasBackdrop = false
        renderer?.release()
    }

    override fun onDraw(canvas: Canvas) {
        if (closed || width <= 0 || height <= 0 || progress <= MIN_PROGRESS) return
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
        heroSource = null
        heroDrawable = null
        removeObserver()
        releaseBackdrop()
    }

    @TargetApi(31)
    private class FrostedNodeRenderer(private val density: Float, private val onFailure: (Throwable) -> Unit) {
        private val pageNode = RenderNode("CWMHook.TopBarGlass.Page")
        private val frostedNode = RenderNode("CWMHook.TopBarGlass.Frosted")
        private val maxRadius = 22f * density
        private val pad = (maxRadius * 1.5f).roundToInt().coerceAtLeast(14)
        private var capture: GlassSourceCapture? = null
        private var recordedChild: View? = null
        private var startY = 0
        private var lastScrollY = -1
        private var lastRadius = -1f
        private var broken = false

        fun invalidateSource() {
            recordedChild = null
        }

        fun prepare(
            scrollView: View,
            width: Int,
            titleHeight: Int,
            statusBarHeight: Int,
            heroFillColor: Int,
            heroDrawable: Drawable?,
            progress: Float,
        ): Boolean {
            if (broken || width <= 0 || titleHeight <= 0 || scrollView.width <= 0 || scrollView.height <= 0) return false
            // ObserveScrollView.computeScroll 会同步调用宿主 onScroll，不能将其作为采样源。
            val child = (scrollView as? ViewGroup)?.getChildAt(0) ?: return false
            if (child.width <= 0 || child.height <= 0) return false
            val totalHeight = titleHeight + statusBarHeight
            return runCatching {
                val scrollY = scrollView.scrollY.coerceAtLeast(0)
                val resized = frostedNode.setPosition(0, 0, width, totalHeight)
                // 多录制一栏高的内容引用，移动采样窗口时保留上下完整模糊边距。
                val record = resized || recordedChild !== child || child.isDirty || !pageNode.hasDisplayList() ||
                    scrollY < startY || scrollY - startY > totalHeight
                if (record) {
                    startY = (scrollY - totalHeight / 2).coerceAtLeast(0)
                    recordPage(child, width, totalHeight, statusBarHeight, heroFillColor, heroDrawable)
                    recordedChild = child
                }
                if (record || lastScrollY != scrollY) {
                    pageNode.setTranslationY((startY - scrollY).toFloat())
                    lastScrollY = scrollY
                }

                val radius = (maxRadius * progress).coerceAtLeast(0.5f)
                if (kotlin.math.abs(lastRadius - radius) > 0.35f) {
                    frostedNode.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
                    lastRadius = radius
                }
                // 保持整层不透明，只渐变模糊半径与 wash，避免清晰原图重影。
                if (resized || !frostedNode.hasDisplayList()) {
                    val canvas = frostedNode.beginRecording(width, totalHeight)
                    try {
                        canvas.drawRenderNode(pageNode)
                    } finally {
                        frostedNode.endRecording()
                    }
                }
                true
            }.getOrElse {
                broken = true
                release()
                onFailure(it)
                false
            }
        }

        private fun recordPage(
            child: View,
            width: Int,
            totalHeight: Int,
            statusBarHeight: Int,
            heroFillColor: Int,
            heroDrawable: Drawable?,
        ) {
            val capW = width + pad * 2
            val capH = totalHeight * 2 + pad * 2
            pageNode.setPosition(-pad, -pad, capW - pad, capH - pad)
            val canvas = pageNode.beginRecording(capW, capH)
            try {
                val contentTop = pad + statusBarHeight - startY
                // 头图只补齐正文上方的空带，正文在最终切片中的原点为 statusBarHeight - scrollY。
                if (contentTop > 0) {
                    val save = canvas.save()
                    canvas.clipRect(0, 0, capW, contentTop)
                    if (Color.alpha(heroFillColor) > 0) canvas.drawColor(heroFillColor)
                    if (heroDrawable != null) {
                        canvas.translate(pad.toFloat(), (pad - startY).toFloat())
                        heroDrawable.setBounds(0, 0, width, (250f * density).roundToInt() + statusBarHeight)
                        heroDrawable.draw(canvas)
                    }
                    canvas.restoreToCount(save)
                }
                canvas.translate(pad.toFloat(), contentTop.toFloat())
                val helper = capture ?: GlassSourceCapture(child.context).also { capture = it }
                helper.record(canvas, child)
            } finally {
                pageNode.endRecording()
            }
        }

        fun draw(canvas: Canvas) {
            if (!broken && frostedNode.hasDisplayList()) {
                canvas.drawRenderNode(frostedNode)
            }
        }

        fun release() {
            runCatching {
                frostedNode.setRenderEffect(null)
                frostedNode.discardDisplayList()
                pageNode.discardDisplayList()
            }
            capture = null
            recordedChild = null
            lastRadius = -1f
        }
    }
}
