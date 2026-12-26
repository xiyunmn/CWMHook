package com.xiyunmn.cwmhook.core.compose

import android.annotation.TargetApi
import android.graphics.Rect
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowInsets
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import kotlin.math.abs
import kotlin.math.roundToInt

/** 旧宿主窗口可能只收到按键。仅在模块可预览的页面保留两侧拇指区域，其他位置走系统返回。 */
@TargetApi(34)
internal class ModuleEdgeBack(
    private val frame: ModuleSystemBarFrame,
    private val input: DirectNavigationEventInput,
    private val canPreview: () -> Boolean,
) : ViewTreeObserver.OnPreDrawListener, AutoCloseable {
    private val density = frame.resources.displayMetrics.density
    private val tree = frame.viewTreeObserver
    private val slop = ViewConfiguration.get(frame.context).scaledTouchSlop
    private val left = Rect()
    private val right = Rect()
    private var direction = 0
    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    init {
        frame.backGesture = ::touch
        tree.addOnPreDrawListener(this)
        updateEdges()
    }

    override fun onPreDraw(): Boolean {
        updateEdges()
        return true
    }

    private fun updateEdges() {
        val insets = frame.rootWindowInsets ?: return
        val allowed = frame.hasWindowFocus() && !insets.isVisible(WindowInsets.Type.ime()) && canPreview()
        if (!allowed) {
            cancel()
            clearEdges()
            return
        }
        if (dragging) return
        val system = insets.getInsets(WindowInsets.Type.systemGestures())
        val width = frame.width
        val height = frame.height
        val reach = (24 * density).roundToInt()
        val band = minOf(height, (200 * density).toInt())
        val top = ((height - band) * .62f).roundToInt()
        val leftWidth = minOf(system.left, reach)
        val rightWidth = minOf(system.right, reach)
        if (left.width() != leftWidth || right.width() != rightWidth || right.right != width ||
            left.top != top || left.height() != band
        ) {
            left.set(0, top, leftWidth, top + band)
            right.set(width - rightWidth, top, width, top + band)
            frame.systemGestureExclusionRects = listOf(Rect(left), Rect(right)).filterNot { it.isEmpty }
        }
    }

    private fun touch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancel()
            val x = event.x.toInt()
            val y = event.y.toInt()
            direction = when {
                left.contains(x, y) -> 1
                right.contains(x, y) -> -1
                else -> 0
            }
            downX = event.rawX
            downY = event.rawY
            return false
        }
        if (direction == 0) return false
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.pointerCount != 1 || !canPreview()) {
            val consumed = dragging
            cancel()
            return consumed
        }
        val distance = direction * (event.rawX - downX)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val consumed = dragging
            if (dragging && distance >= minOf(72f * density, frame.width * .2f)) {
                direction = 0
                dragging = false
                input.backCompleted()
            } else cancel()
            return consumed
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE) return dragging
        val edge = if (direction > 0) NavigationEvent.EDGE_LEFT else NavigationEvent.EDGE_RIGHT
        if (!dragging) {
            val vertical = abs(event.rawY - downY)
            if (maxOf(abs(distance), vertical) < slop) return false
            if (distance <= vertical * 1.35f) {
                direction = 0
                return false
            }
            dragging = true
            input.backStarted(NavigationEvent(edge, 0f, downX, downY, event.downTime))
        }
        val progress = (distance / frame.width.coerceAtLeast(1)).coerceIn(0f, 1f)
        input.backProgressed(NavigationEvent(edge, progress, event.rawX, event.rawY, event.eventTime))
        return true
    }

    fun cancel() {
        direction = 0
        if (dragging) {
            dragging = false
            input.backCancelled()
        }
    }

    private fun clearEdges() {
        if (left.isEmpty && right.isEmpty) return
        left.setEmpty()
        right.setEmpty()
        frame.systemGestureExclusionRects = emptyList()
    }

    override fun close() {
        cancel()
        frame.backGesture = null
        if (tree.isAlive) tree.removeOnPreDrawListener(this)
        clearEdges()
    }
}
