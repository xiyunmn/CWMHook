package com.xiyunmn.cwmhook.core.compose

import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.findViewTreeLifecycleOwner

/** 当前页按触点平移，只有模块内相邻的上一页参与联动。 */
internal class PageBackPreview(val canStart: () -> Boolean) {
    private var progress by mutableFloatStateOf(0f)
    private var shape = RoundedCornerShape(0f)
    var committed = false
    val moving by derivedStateOf { progress > 0f }
    val exit: ExitTransition
        get() = if (committed) ExitTransition.None else
            slideOutHorizontally(tween(145)) { it / 5 } + fadeOut(tween(115))

    fun move(fraction: Float, radius: Float) {
        if (!moving && fraction > 0f) shape = RoundedCornerShape(radius)
        progress = fraction
    }

    fun reset() {
        progress = 0f
        committed = false
    }

    fun behind(): Modifier = Modifier.graphicsLayer {
        translationX = if (moving) -size.width * (1f - progress) / 4f else 0f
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
            onDispose { reset() }
        }
        return Modifier.drawWithContent {
            if (moving) drawRect(Color.Black, alpha = .5f * (1f - progress))
            drawContent()
        }.graphicsLayer {
            translationX = size.width * progress
            clip = moving
            if (clip) shape = this@PageBackPreview.shape
        }
    }
}
