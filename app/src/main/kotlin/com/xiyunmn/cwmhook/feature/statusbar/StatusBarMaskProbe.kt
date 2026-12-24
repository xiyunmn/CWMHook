package com.xiyunmn.cwmhook.feature.statusbar

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup

/** Inspect only the popup subtree once; subsequent frames read a small set of known mask nodes. */
internal class StatusBarMaskProbe(
    private val content: View,
    private val background: () -> Drawable? = { null },
    private val nameOf: (View) -> String = StatusBarSceneResolver::resourceName,
) {
    private data class Node(val view: View, val mask: Boolean, val children: List<Node>)
    private var nodes: Node? = null
    private var discovered = false
    private val bounds = Rect()
    private val status = Rect()
    private val location = IntArray(2)

    fun invalidateLayout() { discovered = false; nodes = null }

    /** Only a real window traversal establishes the geometry of its visible masking pixels. */
    fun readWhenReady(page: Rect, statusBand: Rect): Int? {
        if (page.isEmpty) return null
        // PopupWindow reuses its content across shows but creates a fresh PopupDecorView.
        // Retained child dimensions do not make the new window's clipping/location valid.
        val windowRoot = content.rootView
        if (content.isLaidOut && windowRoot.isLaidOut && content.width > 0 && content.height > 0 &&
            windowRoot.width > 0 && windowRoot.height > 0) return read(page, statusBand)
        return null
    }

    fun read(page: Rect, statusBand: Rect): Int {
        if (!content.isShown || page.isEmpty) return Color.TRANSPARENT
        if (!discovered && content.width > 0 && content.height > 0) {
            var remaining = 96
            fun discover(view: View, root: Boolean = false): Node? {
                if (--remaining < 0 || StatusBarSceneResolver.moduleView(view)) return null
                val selected = root || nameOf(view) in MASK_NAMES
                val children = if (view is ViewGroup) (0 until view.childCount).mapNotNull { discover(view.getChildAt(it)) } else emptyList()
                return if (selected || children.isNotEmpty()) Node(view, selected, children) else null
            }
            nodes = discover(content, true)
            discovered = true
        }
        status.set(statusBand)
        fun readNode(node: Node): Int {
            val view = node.view
            if (view.visibility != View.VISIBLE || view.alpha <= 0f) return Color.TRANSPARENT
            var color = if (node.mask && needsExtension(view, page)) translucentColor(view.background, view.drawableState) else Color.TRANSPARENT
            node.children.forEach { color = StatusBarComposition.over(readNode(it), color) }
            return StatusBarComposition.opacity(color, view.alpha)
        }
        var result = nodes?.let(::readNode) ?: Color.TRANSPARENT
        if (needsExtension(content, page)) result = StatusBarComposition.over(result, translucentColor(background(), content.drawableState))
        return ancestorOpacity(result)
    }

    private fun ancestorOpacity(color: Int): Int {
        var result = color
        var ancestor = content.parent as? View
        while (ancestor != null) {
            if (ancestor.visibility != View.VISIBLE) return Color.TRANSPARENT
            result = StatusBarComposition.opacity(result, ancestor.alpha)
            ancestor = ancestor.parent as? View
        }
        return result
    }

    private fun needsExtension(view: View, page: Rect): Boolean {
        if (!view.getGlobalVisibleRect(bounds)) return false
        view.rootView.getLocationOnScreen(location)
        // getGlobalVisibleRect uses the root's coordinate space, not screen coordinates.
        bounds.offset(location[0], location[1])
        val tolerance = (2f * view.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val coversPageTop = bounds.left <= page.left + tolerance && bounds.right >= page.right - tolerance &&
            bounds.top <= page.top + tolerance && bounds.bottom > page.top + tolerance
        val alreadyCoversStatus = !status.isEmpty && bounds.contains(status)
        return coversPageTop && !alreadyCoversStatus
    }

    companion object {
        private val MASK_NAMES = setOf("cover", "coverV", "coverView", "backV", "backImg", "viewBackGround", "rootLay")
        private fun translucentColor(drawable: Drawable?, state: IntArray): Int {
            val color = when (drawable) {
                is ColorDrawable -> drawable.color
                is GradientDrawable -> drawable.color?.let { it.getColorForState(state, it.defaultColor) }
                else -> null
            } ?: return Color.TRANSPARENT
            return if (Color.alpha(color) in 1..254) color else Color.TRANSPARENT
        }
    }
}
