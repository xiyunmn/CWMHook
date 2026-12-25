package com.xiyunmn.cwmhook.core.compose

import android.animation.ValueAnimator
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.navigationevent.NavigationEvent
import kotlin.math.abs

/** 只移动当前页。取消时回到原位，提交时由页面原有的退场动画接手。 */
internal class PageBackPreview(val canStart: () -> Boolean) {
    private var progress by mutableFloatStateOf(0f)
    private var restore: ValueAnimator? = null
    val moving get() = progress != 0f

    fun update(event: NavigationEvent) {
        restore?.cancel()
        val direction = if (event.swipeEdge == NavigationEvent.EDGE_RIGHT) -1f else 1f
        progress = direction * event.progress.coerceIn(0f, 1f)
    }

    fun exitOffset(width: Int): Int = if (progress < 0f) -width / 5 else width / 5

    fun settle() {
        if (!moving) return
        restore?.cancel()
        restore = ValueAnimator.ofFloat(progress, 0f).apply {
            duration = 170L
            addUpdateListener { progress = it.animatedValue as Float }
            start()
        }
    }

    @Composable
    fun layer(enabled: Boolean): Modifier {
        val owner = LocalView.current.findViewTreeLifecycleOwner() as? ModuleCompositionOwner
        DisposableEffect(owner, enabled) {
            if (enabled && owner != null) owner.pagePreview = this@PageBackPreview
            onDispose {
                if (owner?.pagePreview === this@PageBackPreview) owner.pagePreview = null
            }
        }
        DisposableEffect(Unit) {
            onDispose {
                restore?.cancel()
                restore = null
                progress = 0f
            }
        }
        return Modifier.graphicsLayer {
            val distance = abs(progress)
            translationX = size.width * .32f * progress
            scaleX = 1f - .07f * distance
            scaleY = scaleX
            clip = distance > 0f
            if (clip) shape = RoundedCornerShape(24.dp * distance)
        }
    }
}
