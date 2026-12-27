package com.xiyunmn.cwmhook.feature.bookshield

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import com.xiyunmn.cwmhook.host.bookshield.ShieldTargets as T
import kotlin.math.roundToInt

/** 对齐宿主 item_bookgrid 和 item_zhubian。占位只画在覆盖层，不创建可点击的假书。 */
internal class ShieldPlaceholder(
    private val owner: ViewGroup, private val path: T.Delivery, private val count: Int,
) : View(owner.context), View.OnLayoutChangeListener {
    private val density = resources.displayMetrics.density
    private val originalHeight = owner.minimumHeight
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY
        alpha = 36
    }

    private fun pixels(dp: Int) = (dp * density).roundToInt()

    init {
        val rows = (count + 2) / 3
        val height = when (path) {
            T.GRID_SWAP -> pixels(48 + 15 + rows * 203 + (rows - 1) * 15)
            T.EDITOR_SWAP -> pixels(48 + count * 126)
            else -> (resources.displayMetrics.widthPixels - pixels(80)) / 3 + pixels(44)
        }
        owner.minimumHeight = maxOf(originalHeight, height)
        owner.overlay.add(this)
        owner.addOnLayoutChangeListener(this)
        layout(0, 0, owner.width, owner.minimumHeight)
    }

    override fun onLayoutChange(
        v: View, left: Int, top: Int, right: Int, bottom: Int,
        oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
    ) {
        layout(0, 0, right - left, bottom - top)
    }

    override fun onDraw(canvas: Canvas) {
        val gap = 16 * density
        val cell = (width - gap * 2) / 3f
        val radius = 3 * density
        for (index in 0 until count) {
            val x: Float
            val y: Float
            val w: Float
            when (path) {
                T.GRID_SWAP -> {
                    w = 90 * density
                    x = gap + (index % 3 + 0.5f) * cell - w / 2
                    y = (53 + index / 3 * 218) * density
                }
                T.EDITOR_SWAP -> {
                    w = 75 * density
                    x = gap
                    y = (56 + index * 126) * density
                }
                else -> {
                    w = (width - 5 * gap) / 4f
                    x = gap + index * (w + gap)
                    y = 0f
                }
            }
            canvas.drawRoundRect(x, y, x + w, y + w * 4 / 3, radius, radius, paint)
        }
    }

    fun release() {
        owner.removeOnLayoutChangeListener(this)
        owner.overlay.remove(this)
        owner.minimumHeight = originalHeight
    }
}
