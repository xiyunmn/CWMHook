package com.xiyunmn.cwmhook.ui.bottomtab

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ReorderHandle
import com.xiyunmn.cwmhook.core.compose.previewOrder
import io.github.suqi8.coui.kmp.basic.CardListGroup

/** 底栏和字体使用同一套拖动规则。移动期间只平移行，松手后才提交顺序。 */
@Composable
internal fun SortableSettingsGroup(
    title: String,
    keys: List<String>,
    scroll: ScrollState,
    onMove: (Int, Int) -> Unit,
    preview: (@Composable (List<String>, String?) -> Unit)? = null,
    beforeRows: @Composable () -> Unit = {},
    afterRows: @Composable () -> Unit = {},
    row: @Composable (String, @Composable () -> Unit) -> Unit,
) {
    val drag = remember(keys, scroll) { ReorderState(keys.size, scroll) }
    val showPreview: @Composable () -> Unit = {
        preview?.invoke(keys.previewOrder(drag.source, drag.target), keys.getOrNull(drag.source))
    }
    BoxWithConstraints {
        // 竖屏拖动长列表时保留预览，紧凑窗口让预览随表单一起滚动。
        val pin = maxHeight >= 320.dp
        Column {
            if (pin) showPreview()
            Column(
                Modifier.fillMaxWidth().weight(1f)
                    .onGloballyPositioned { drag.viewportTop = it.positionInRoot().y }
                    .verticalScroll(scroll),
            ) {
                if (!pin) showPreview()
                beforeRows()
                if (keys.isNotEmpty()) SortableRows(title, keys, drag, onMove, row)
                afterRows()
            }
        }
    }
}

@Composable
private fun SortableRows(
    title: String,
    keys: List<String>,
    drag: ReorderState,
    onMove: (Int, Int) -> Unit,
    row: @Composable (String, @Composable () -> Unit) -> Unit,
) {
    val onDrop by rememberUpdatedState(onMove)
    val view = LocalView.current
    val moveUp = stringResource(R.string.settings_move_up)
    val moveDown = stringResource(R.string.settings_move_down)
    val edge = with(LocalDensity.current) { 60.dp.toPx() }
    val speed = with(LocalDensity.current) { 8.dp.toPx() }

    LaunchedEffect(drag.active) {
        if (!drag.active) return@LaunchedEffect
        while (drag.active) {
            withFrameNanos { drag.autoScroll(edge, speed) }
        }
    }
    LaunchedEffect(drag.target) {
        if (drag.active && drag.target != drag.source) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    ModuleGroup(title) {
        CardListGroup {
            keys.forEachIndexed { index, key ->
                item(key = key) {
                    val raised = drag.source == index
                    Box(
                        Modifier.fillMaxWidth()
                            .onGloballyPositioned { coordinates ->
                                if (!drag.active) {
                                    drag.record(index, coordinates.positionInRoot().y, coordinates.size.height)
                                }
                            }
                            .zIndex(if (raised) 1f else 0f)
                            .graphicsLayer {
                                translationY = drag.translation(index)
                                alpha = if (raised) 0.94f else 1f
                            },
                    ) {
                        row(key) {
                            ReorderHandle(
                                raised = raised,
                                modifier = Modifier
                                    .semantics {
                                        customActions = buildList {
                                            if (index > 0) add(CustomAccessibilityAction(moveUp) {
                                                onDrop(index, index - 1)
                                                true
                                            })
                                            if (index < keys.lastIndex) add(CustomAccessibilityAction(moveDown) {
                                                onDrop(index, index + 1)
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
                                                if (target != index && target in keys.indices) onDrop(index, target)
                                            },
                                        )
                                    },
                            )
                        }
                    }
                }
            }
        }
    }
}

private class ReorderState(count: Int, private val scroll: ScrollState) {
    private val heights = IntArray(count)
    // 使用内容坐标，自动滚动后即使手指不再移动也能计算目标行。
    private val tops = FloatArray(count)
    var viewportTop = 0f
    private var startScroll = 0
    private var delta by mutableFloatStateOf(0f)
    var source by mutableIntStateOf(-1)
        private set
    var target by mutableIntStateOf(-1)
        private set
    val active get() = source >= 0

    fun record(index: Int, top: Float, height: Int) {
        tops[index] = top + scroll.value
        heights[index] = height
    }

    fun start(index: Int) {
        startScroll = scroll.value
        delta = 0f
        source = index
        target = index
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
        val center = tops[source] + heights[source] / 2f + translation(source)
        target = heights.indices.count { index ->
            index != source && center >= tops[index] + heights[index] / 2f
        }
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
        val top = tops[source] - viewportTop - startScroll + delta
        val bottom = top + heights[source]
        val margin = minOf(edge, scroll.viewportSize / 2f)
        val amount = when {
            top < margin -> -speed
            bottom > scroll.viewportSize - margin -> speed
            else -> return
        }
        if (scroll.dispatchRawDelta(amount) != 0f) updateTarget()
    }
}
