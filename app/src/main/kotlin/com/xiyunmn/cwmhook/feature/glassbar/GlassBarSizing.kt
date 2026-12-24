package com.xiyunmn.cwmhook.feature.glassbar

import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.config.glassbar.GlassBarDimensions

/** Keep the host's equal-weight columns, click targets and layout params, including late catalog actions. */
internal class GlassBarSizing(private val binding: GlassBarBinding) : AutoCloseable {
    private val bar = binding.bar
    private val ownership = GlassViewOwnership()
    private val height = ownership.height(bar)
    private val readWidth = binding.primaryAction?.let(ownership::width)
    private val tabTop = binding.tabs?.let(ownership::topPadding)
    private val detailStacks = findDetailStacks()

    fun update(dimensions: GlassBarDimensions) {
        val requested = bar.dp(dimensions.heightDp)
        val target = if (tabTop != null) tabHeight(requested) else actionHeight(requested)
        height.set(target)
        fitReadAction()
    }

    private fun tabHeight(requested: Int): Int {
        var content = 0
        for (index in 0 until bar.childCount) {
            content = maxOf(content, minimumControlHeight(bar.getChildAt(index)))
        }
        val target = maxOf(requested, bar.minimumHeight, content + bar.dp(8))
        // A top compound drawable follows padding, while vertical gravity only moves the label.
        // Center both together, keeping the native gap and the available touch height.
        val centered = (target - content - bar.paddingBottom) / 2
        tabTop?.update { original -> maxOf(original, minOf(centered, target - bar.dp(48))) }
        return target
    }

    private fun actionHeight(requested: Int): Int {
        val clearance = bar.dp(8)
        var minimum = minimumControlHeight(bar) + clearance
        val dividerHeight = binding.decorations.sumOf { view ->
            if (view.parent === bar && view.visibility != View.GONE) view.layoutParams.height.coerceAtLeast(0) else 0
        }
        for (stack in detailStacks) {
            if (stack.visible) minimum = maxOf(minimum, stack.contentHeight + dividerHeight + clearance)
        }
        val target = maxOf(requested, minimum)
        for (stack in detailStacks) {
            if (stack.visible) stack.top.set(((target - dividerHeight - stack.contentHeight) / 2).coerceAtLeast(0))
            else stack.top.close()
        }
        return target
    }

    fun minimumWidth(): Int {
        val tabs = binding.tabs
        if (tabs != null) {
            var count = 0
            var column = bar.dp(48)
            val spacing = bar.dp(18)
            for (index in 0 until tabs.childCount) {
                val tab = tabs.getChildAt(index)
                if (tab.visibility == View.GONE) continue
                count++
                column = maxOf(column, minimumControlWidth(tab) + spacing)
            }
            return count * column + bar.paddingLeft + bar.paddingRight + bar.dp(12)
        }
        val row = binding.actionRow ?: return minimumControlWidth(bar)
        val outside = if (row === bar) 0 else bar.paddingLeft + bar.paddingRight + row.layoutParams.horizontalMargins
        return maxOf(bar.minimumWidth, outside + rowMinimumWidth(row, includeRead = true))
    }

    private fun rowMinimumWidth(row: LinearLayout, includeRead: Boolean): Int {
        var fixed = row.paddingLeft + row.paddingRight
        var count = 0
        var column = 0
        for (index in 0 until row.childCount) {
            val child = row.getChildAt(index)
            if (child.visibility == View.GONE) continue
            val params = child.layoutParams as LinearLayout.LayoutParams
            fixed += params.horizontalMargins
            val reading = child === binding.primaryAction
            val base = if (reading) 0 else params.width.coerceAtLeast(0)
            val required = when {
                !reading -> minimumControlWidth(child)
                includeRead -> maxOf(minimumControlWidth(child), bar.dp(100))
                else -> 0
            }
            if (params.weight > 0f) {
                // 371 uses equal weights with 0dp in detail and match_parent in both catalogs.
                // A positive read width still participates in the remaining weight distribution.
                count++
                fixed += base
                column = maxOf(column, required - base)
            } else {
                fixed += maxOf(base, required)
            }
        }
        return fixed + count * column
    }

    private fun fitReadAction() {
        val width = readWidth ?: return
        val action = binding.primaryAction ?: return
        val row = binding.actionRow ?: return
        if (action.parent !== row || action.visibility == View.GONE || row.width <= 0) {
            width.close()
            return
        }
        width.update { original ->
            // Preserve the native 0dp + weight layout. Limit only a positive host allocation.
            if (original <= 0) original
            else minOf(original, (row.width - rowMinimumWidth(row, includeRead = false)).coerceAtLeast(0))
        }
    }

    // The subscription and shelf captions are BELOW an icon in separate RelativeLayouts.
    // Center the full stack as the bar height changes. The discount badge is an overlay.
    private class DetailStack(val icon: ImageView, val label: TextView, val top: OwnedProperty<Int>) {
        val visible: Boolean get() {
            val action = icon.parent as? RelativeLayout ?: return false
            return label.parent === action && action.parent != null && action.visibility != View.GONE &&
                icon.visibility != View.GONE && label.visibility != View.GONE
        }
        val contentHeight: Int get() = minimumControlHeight(icon) + minimumControlHeight(label) +
            (label.layoutParams as RelativeLayout.LayoutParams).topMargin
    }

    private fun findDetailStacks(): List<DetailStack> {
        if (binding.kind != GlassBarKind.DETAIL) return emptyList()
        val row = binding.actionRow ?: return emptyList()
        val stacks = mutableListOf<DetailStack>()
        for (index in 0 until row.childCount) {
            val action = row.getChildAt(index) as? RelativeLayout ?: continue
            for (child in 0 until action.childCount) {
                val label = action.getChildAt(child) as? TextView ?: continue
                val below = (label.layoutParams as RelativeLayout.LayoutParams).getRule(RelativeLayout.BELOW)
                if (below == 0) continue
                val icon = action.findViewById<View>(below) as? ImageView ?: continue
                if (icon.parent === action) stacks += DetailStack(icon, label, ownership.topMargin(icon))
            }
        }
        return stacks
    }

    override fun close() = ownership.close()
}
