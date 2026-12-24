package com.xiyunmn.cwmhook.feature.glassbar

import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import com.xiyunmn.cwmhook.config.glassbar.GlassBarDimensions

/** Window and parent coordinates are in screen pixels. The session owns both margin overrides. */
internal class GlassBarSafeArea(binding: GlassBarBinding, ownership: GlassViewOwnership) {
    private val bar = binding.bar
    private val parent = binding.parent
    private val main = binding.kind == GlassBarKind.MAIN
    private val sides = ownership.horizontalMargins(bar)
    private val bottom = ownership.bottomMargin(bar)
    private val location = IntArray(2)
    private val rootBounds = Rect()
    private val windowBounds = Rect()
    private val visibleFrame = Rect()
    var viewportBottom = 0
        private set
    var navigationInset = 0
        private set

    @Suppress("DEPRECATION")
    fun update(dimensions: GlassBarDimensions, minimumWidth: Int) {
        val root = parent.rootView
        updateWindowBounds(root)
        parent.getLocationOnScreen(location)
        val parentBottom = location[1] + parent.height - parent.paddingBottom
        val insets = parent.rootWindowInsets
        val leftInset: Int
        val rightInset: Int
        var visibleBottom = rootBounds.bottom
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val safe = insets?.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout())
            navigationInset = safe?.bottom ?: 0
            leftInset = safe?.left ?: 0
            rightInset = safe?.right ?: 0
            val ime = insets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0
            if (ime > 0) visibleBottom = minOf(visibleBottom, windowBounds.bottom - ime)
        } else {
            val cutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) insets?.displayCutout else null
            navigationInset = maxOf(insets?.stableInsetBottom ?: 0, cutout?.safeInsetBottom ?: 0)
            leftInset = maxOf(insets?.stableInsetLeft ?: 0, cutout?.safeInsetLeft ?: 0)
            rightInset = maxOf(insets?.stableInsetRight ?: 0, cutout?.safeInsetRight ?: 0)
            root.getWindowVisibleDisplayFrame(visibleFrame)
            if (visibleFrame.bottom > rootBounds.top) visibleBottom = minOf(visibleBottom, visibleFrame.bottom)
        }
        viewportBottom = GlassGeometry.viewportBottom(parentBottom, visibleBottom)
        val consumed = GlassGeometry.consumedBottom(windowBounds.bottom, rootBounds.bottom, viewportBottom)
        val gap = bar.dp(GlassGeometry.bottomGapDp(dimensions.bottomGapDp, navigationInset))
        bottom.update { original ->
            GlassGeometry.bottomMargin(original, navigationInset, consumed, gap, parentBottom - viewportBottom)
        }

        val left = location[0] + parent.paddingLeft
        val right = location[0] + parent.width - parent.paddingRight
        if (right <= left) return
        val safeLeft = GlassGeometry.remainingInset(leftInset, left - windowBounds.left)
        val safeRight = GlassGeometry.remainingInset(rightInset, windowBounds.right - right)
        val available = (right - left - safeLeft - safeRight).coerceAtLeast(0)
        val automatic = if (main) minimumWidth else available - bar.dp(32)
        val side = GlassGeometry.widthSideMargin(available, minimumWidth, dimensions.widthPercent, automatic)
        val relative = (bar.layoutParams as ViewGroup.MarginLayoutParams).isMarginRelative
        val reversed = relative && bar.layoutDirection == View.LAYOUT_DIRECTION_RTL
        sides.first.update { maxOf(it, side + if (reversed) safeRight else safeLeft) }
        sides.second.update { maxOf(it, side + if (reversed) safeLeft else safeRight) }
    }

    private fun updateWindowBounds(root: View) {
        root.getLocationOnScreen(location)
        val left = location[0]
        val top = location[1]
        val right = left + root.width
        val bottom = top + root.height
        if (rootBounds.left == left && rootBounds.top == top && rootBounds.right == right && rootBounds.bottom == bottom) return
        rootBounds.set(left, top, right, bottom)
        // Window metrics can involve IPC. Requery only on a window move or resize.
        val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { root.context.getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds }.getOrNull()
        } else null
        windowBounds.set(bounds ?: rootBounds)
    }
}
