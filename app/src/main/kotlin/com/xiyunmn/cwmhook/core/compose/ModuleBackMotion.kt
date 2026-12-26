package com.xiyunmn.cwmhook.core.compose

import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewOutlineProvider
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.navigationevent.NavigationEvent
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import kotlin.math.abs

/** 只变换模块自己的页面或 Dialog 内容。前页和背页共享同一个弹簧位置。 */
internal class ModuleBackMotion(private val frame: ModuleSystemBarFrame) : Choreographer.FrameCallback {
    private val choreographer = Choreographer.getInstance()
    private val tracker = VelocityTracker()
    private val screenPosition = IntArray(2)
    private val scrim = ColorDrawable(Color.BLACK)
    private val content get() = frame.parent as View
    private var windowClipped = false
    private var originalOutline: ViewOutlineProvider? = null
    private var originalClip = false
    private var originalBackground: Drawable? = null
    private var page: PageBackPreview? = null
    private var width = 0f
    private var corner = 0f
    private var position = 0f
    private var velocity = 0f
    private var goal = 0f
    private var lastFrame = 0L
    private var scheduled = false
    private var spring = FOLLOW
    private var completion: (() -> Unit)? = null

    fun start(target: PageBackPreview?, event: NavigationEvent) {
        if (page !== target) reset()
        measureWindow()
        if (width <= 0f) return
        page = target
        tracker.resetTracking()
        spring = FOLLOW
        update(event)
    }

    private fun measureWindow() {
        width = frame.width.toFloat()
        frame.rootView.getLocationOnScreen(screenPosition)
        val insets = frame.rootWindowInsets
        corner = if (Build.VERSION.SDK_INT >= 31 && insets != null) {
            (0..3).maxOf { insets.getRoundedCorner(it)?.radius ?: 0 }.toFloat()
        } else 0f
    }

    fun exitWindow(onComplete: () -> Unit) {
        if (page != null) reset()
        measureWindow()
        spring = BUTTON_EXIT
        goal = width
        velocity = 0f
        completion = onComplete
        frame.backFinishing = true
        schedule()
    }

    fun update(event: NavigationEvent) {
        if (width <= 0f || spring !== FOLLOW || event.swipeEdge == NavigationEvent.EDGE_NONE) return
        // 两侧手势均向右揭开上一页。右侧起手取触点到右边缘的距离。
        val x = event.touchX - screenPosition[0]
        val distance = if (event.swipeEdge == NavigationEvent.EDGE_RIGHT) width - x else x
        goal = if (x > 0f && x <= width) distance else event.progress.coerceIn(0f, 1f) * width
        val time = event.frameTimeMillis.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
        tracker.addPosition(time, Offset(goal, 0f))
        schedule()
    }

    fun cancel() {
        if (completion != null || width <= 0f) return
        spring = CANCEL
        goal = 0f
        velocity = 0f
        schedule()
    }

    fun finish(onComplete: () -> Unit) {
        if (width <= 0f || spring !== FOLLOW || (position <= 0f && goal <= 0f)) {
            reset()
            onComplete()
            return
        }
        spring = COMMIT
        goal = width
        velocity = tracker.calculateVelocity().x.coerceIn(120f, 10_000f)
        completion = onComplete
        frame.backFinishing = true
        schedule()
    }

    private fun schedule() {
        if (scheduled) return
        scheduled = true
        choreographer.postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        scheduled = false
        val elapsed = if (lastFrame == 0L) 0L else (frameTimeNanos - lastFrame).coerceAtLeast(0L)
        lastFrame = frameTimeNanos
        val next = spring.getValueFromNanos(elapsed, position, goal, velocity)
        velocity = spring.getVelocityFromNanos(elapsed, position, goal, velocity)
        val tolerance = if (spring === FOLLOW) .5f else width * .004f
        val done = !ValueAnimator.areAnimatorsEnabled() || abs(next - goal) <= tolerance ||
            (spring === COMMIT && next >= width)
        position = if (done) goal else next.coerceIn(0f, width)
        val target = page
        if (target != null) target.move(position / width, corner) else moveWindow()
        if (!done) {
            schedule()
            return
        }
        lastFrame = 0L
        velocity = 0f
        if (spring === CANCEL) return reset()
        val complete = completion ?: return
        completion = null
        target?.committed = true
        page = null
        try {
            complete()
        } finally {
            // 已退出的子页保留最后一帧直至 Compose 移除它。
            if (target?.canStart() == true) target.reset()
            reset()
        }
    }

    private fun moveWindow() {
        if (!windowClipped) {
            if (position <= 0f) return
            originalBackground = content.background
            originalOutline = frame.outlineProvider
            originalClip = frame.clipToOutline
            content.background = scrim
            frame.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, corner)
                }
            }
            frame.clipToOutline = true
            windowClipped = true
        }
        scrim.alpha = (127.5f * (1f - position / width)).toInt()
        val slideDown = frame.verticalBack
        if (slideDown != null) slideDown(position / width) else frame.translationX = position
    }

    fun reset() {
        if (scheduled) choreographer.removeFrameCallback(this)
        scheduled = false
        completion = null
        frame.backFinishing = false
        page?.reset()
        page = null
        if (windowClipped) {
            frame.translationX = 0f
            frame.verticalBack?.invoke(0f)
            frame.clipToOutline = originalClip
            frame.outlineProvider = originalOutline
            if (frame.parent != null && content.background === scrim) content.background = originalBackground
            originalBackground = null
            windowClipped = false
        }
        width = 0f
        lastFrame = 0L
        position = 0f
        velocity = 0f
        goal = 0f
    }

    private companion object {
        // PJZ110 的 CrossBackAnimationExt 对跟手、取消和提交分别采用临界阻尼弹簧。
        val FOLLOW = FloatSpringSpec(dampingRatio = 1f, stiffness = 5000f)
        val CANCEL = FloatSpringSpec(dampingRatio = 1f, stiffness = 450f)
        val COMMIT = FloatSpringSpec(dampingRatio = 1f, stiffness = 400f)
        val BUTTON_EXIT = FloatSpringSpec(dampingRatio = 1f, stiffness = 1100f)
    }
}
