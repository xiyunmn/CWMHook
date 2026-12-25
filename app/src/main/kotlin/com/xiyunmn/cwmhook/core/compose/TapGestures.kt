package com.xiyunmn.cwmhook.core.compose

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs

/** Only cancel taps. Let scroll and reorder handlers claim the drag before consuming any movement. */
internal fun Modifier.cancelMovedTaps(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val slop = viewConfiguration.touchSlop
        var cancelled = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            val delta = change.position - down.position
            if (delta.getDistance() >= slop || event.changes.any { it.id != down.id && it.pressed }) {
                cancelled = true
            }
            if (!change.pressed) {
                if (cancelled) change.consume()
                break
            }
            val final = awaitPointerEvent(PointerEventPass.Final)
            val current = final.changes.firstOrNull { it.id == down.id } ?: break
            if (current.isConsumed) break
            // A short diagonal move must not terminate the parent's pending vertical scroll.
            if (abs(delta.x) > slop && abs(delta.x) > abs(delta.y)) current.consume()
        }
    }
}
