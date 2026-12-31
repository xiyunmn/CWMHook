package com.xiyunmn.cwmhook.core.compose

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun rememberRowDrag(items: List<*>, scroll: ScrollState): RowDrag {
    val drag = remember(items, scroll) { RowDrag(items.size, scroll) }
    val view = LocalView.current
    val edge = with(LocalDensity.current) { 56.dp.toPx() }
    val speed = with(LocalDensity.current) { 4.dp.toPx() }
    LaunchedEffect(drag, drag.source) {
        while (drag.active) {
            withFrameNanos { }
            drag.autoScroll(edge, speed)
        }
    }
    LaunchedEffect(drag.target) {
        if (drag.active && drag.target != drag.source) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }
    return drag
}

@Composable
internal fun Modifier.sortableRow(drag: RowDrag, index: Int, move: (Int, Int) -> Unit): Modifier {
    val view = LocalView.current
    val onMove by rememberUpdatedState(move)
    return onSizeChanged { drag.heights[index] = it.height }
        .graphicsLayer {
            translationY = drag.translation(index)
            alpha = if (drag.source == index) .82f else 1f
        }
        .semantics {
            customActions = buildList {
                if (index > 0) add(CustomAccessibilityAction("上移") {
                    onMove(index, index - 1)
                    true
                })
                if (index < drag.heights.lastIndex) add(CustomAccessibilityAction("下移") {
                    onMove(index, index + 1)
                    true
                })
            }
        }
        .pointerInput(drag, index) {
            detectDragGesturesAfterLongPress(
                onDragStart = {
                    drag.start(index)
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                },
                onDrag = { change, amount ->
                    change.consume()
                    drag.move(amount.y)
                },
                onDragCancel = { drag.cancel() },
                onDragEnd = {
                    val target = drag.target
                    drag.cancel()
                    onMove(index, target)
                },
            )
        }
}

/** 拖动时只改变行的位置，松手后一次性提交。用实测行高兼容字体缩放及首尾行额外留白。 */
internal class RowDrag(count: Int, private val scroll: ScrollState) {
    val heights = IntArray(count)
    var source by mutableIntStateOf(-1)
        private set
    var target by mutableIntStateOf(-1)
        private set
    val active get() = source >= 0
    private var delta by mutableFloatStateOf(0f)
    private var startScroll = 0
    private var startTop = 0

    fun start(index: Int) {
        source = index
        target = index
        startScroll = scroll.value
        startTop = (0 until index).sumOf { heights[it] }
        delta = 0f
    }

    fun cancel() {
        source = -1
        target = -1
        delta = 0f
    }

    fun move(amount: Float) {
        if (!active) return
        delta += amount
        updateTarget()
    }

    private fun updateTarget() {
        val center = startTop + translation(source) + heights[source] / 2f
        var top = 0
        var destination = 0
        for (index in heights.indices) {
            if (index != source && center >= top + heights[index] / 2f) destination++
            top += heights[index]
        }
        target = destination
    }

    fun translation(index: Int): Float {
        if (!active) return 0f
        return when {
            index == source -> delta + scroll.value - startScroll
            index in (source + 1)..target -> -heights[source].toFloat()
            index in target until source -> heights[source].toFloat()
            else -> 0f
        }
    }

    fun autoScroll(edge: Float, speed: Float) {
        if (!active) return
        val top = startTop + delta - startScroll
        val margin = minOf(edge, scroll.viewportSize / 2f)
        val amount = when {
            top < margin -> -speed
            top + heights[source] > scroll.viewportSize - margin -> speed
            else -> return
        }
        if (scroll.dispatchRawDelta(amount) != 0f) updateTarget()
    }
}
