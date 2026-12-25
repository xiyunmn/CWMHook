package com.xiyunmn.cwmhook.feature.statusbar

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

/** Inspect only the popup subtree once; subsequent frames read a small set of known mask nodes. */
internal class StatusBarMaskProbe(
    private val content: View,
    private val background: () -> Drawable? = { null },
    private val nameOf: (View) -> String = StatusBarSceneResolver::resourceName,
) {
    private class Node(val view: View, val mask: Boolean, val children: List<Node>) {
        var visibleMask = Color.TRANSPARENT
    }
    private var nodes: Node? = null
    private var discovered = false
    private val bounds = Rect()
    private val status = Rect()
    private val location = IntArray(2)
    private var tolerance = 1
    var fullWindow = false
        private set
    var visibleMask = Color.TRANSPARENT
        private set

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
        visibleMask = Color.TRANSPARENT
        fullWindow = false
        if (!content.isShown || page.isEmpty) return Color.TRANSPARENT
        val root = content.rootView
        root.getLocationOnScreen(location)
        status.set(statusBand)
        tolerance = (2f * content.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val top = maxOf(page.top, status.bottom)
        fullWindow = location[0] <= page.left + tolerance && location[0] + root.width >= page.right - tolerance &&
            location[1] <= top + tolerance && location[1] + root.height >= page.bottom - tolerance
        if (!discovered) {
            var remaining = 96
            fun discover(view: View, explicit: Boolean = false): Node? {
                if (--remaining < 0 || StatusBarSceneResolver.moduleView(view)) return null
                val mask = explicit || nameOf(view) in MASK_NAMES
                val children = if (view is ViewGroup) {
                    (0 until minOf(view.childCount, remaining)).mapNotNull {
                        discover(view.getChildAt(it), view.id == android.R.id.content)
                    }
                } else emptyList()
                if (!mask && children.isEmpty() && view.background == null &&
                    view.foreground == null && view !is ImageView
                ) return null
                return Node(view, mask, children)
            }
            nodes = discover(content, true)
            discovered = true
        }
        var ancestorAlpha = 1f
        var parent = content.parent as? View
        while (parent != null) {
            if (parent.visibility != View.VISIBLE) return Color.TRANSPARENT
            ancestorAlpha *= parent.alpha
            parent = parent.parent as? View
        }
        val tree = nodes ?: return Color.TRANSPARENT
        val missing = readNode(tree, page, top, ancestorAlpha)
        visibleMask = StatusBarComposition.opacity(tree.visibleMask, ancestorAlpha)
        if (fullWindow && content.id == android.R.id.content && root !== content) {
            // Decor 的窗口底色本身已经铺到屏幕边缘，只参与图标明暗计算。
            val backdrop = translucentColor(root.background, root.drawableState, root.alpha)
            visibleMask = StatusBarComposition.over(visibleMask, StatusBarComposition.opacity(backdrop, root.alpha))
        }
        return StatusBarComposition.opacity(missing, ancestorAlpha)
    }

    /** 实际覆盖状态栏的颜色只用于图标对比度，缺少顶部区域的遮罩才补绘到底层页面。 */
    private fun readNode(node: Node, page: Rect, top: Int, parentAlpha: Float): Int {
        val view = node.view
        node.visibleMask = Color.TRANSPARENT
        if (view.visibility != View.VISIBLE || view.alpha <= 0f) return Color.TRANSPARENT
        val alpha = parentAlpha * view.alpha
        val state = view.drawableState
        var base = translucentColor(view.background, state, alpha)
        if (view === content) base = StatusBarComposition.over(base, translucentColor(background(), state, alpha))
        if (view is ImageView) base = StatusBarComposition.over(translucentColor(view.drawable, state, alpha), base)
        var front = translucentColor(view.foreground, state, alpha)
        var extend = false
        if (base != Color.TRANSPARENT || front != Color.TRANSPARENT) {
            val visible = view.getGlobalVisibleRect(bounds)
            bounds.offset(location[0], location[1])
            val coversTop = visible && bounds.left <= page.left + tolerance && bounds.right >= page.right - tolerance &&
                bounds.top <= top + tolerance && bounds.bottom > top + tolerance
            // 未命名的背景必须覆盖大部分页面，以免把顶部的小控件当作遮罩。
            if (!coversTop || !node.mask && (!fullWindow || bounds.height() < page.height() / 2)) {
                base = Color.TRANSPARENT
                front = Color.TRANSPARENT
            } else {
                extend = status.isEmpty || !bounds.contains(status)
            }
        }
        var gap = if (extend) base else Color.TRANSPARENT
        var actual = base
        for (child in node.children) {
            gap = StatusBarComposition.over(readNode(child, page, top, alpha), gap)
            actual = StatusBarComposition.over(child.visibleMask, actual)
        }
        node.visibleMask = StatusBarComposition.opacity(StatusBarComposition.over(front, actual), view.alpha)
        if (extend) gap = StatusBarComposition.over(front, gap)
        return StatusBarComposition.opacity(gap, view.alpha)
    }

    companion object {
        private val MASK_NAMES = setOf("cover", "coverV", "coverView", "backV", "backImg", "viewBackGround", "rootLay")
        private fun translucentColor(drawable: Drawable?, state: IntArray, opacity: Float): Int {
            val color = when (val current = drawable?.current) {
                is ColorDrawable -> current.color
                is GradientDrawable -> current.color?.let {
                    StatusBarComposition.opacity(it.getColorForState(state, it.defaultColor), current.alpha / 255f)
                }
                else -> null
            } ?: return Color.TRANSPARENT
            val alpha = Color.alpha(color)
            return if (alpha in 1..254 || alpha == 255 && opacity < 1f) color else Color.TRANSPARENT
        }
    }
}
