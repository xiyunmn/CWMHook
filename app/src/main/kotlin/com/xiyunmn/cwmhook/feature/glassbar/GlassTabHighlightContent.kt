package com.xiyunmn.cwmhook.feature.glassbar

import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.RadioButton
import android.widget.RadioGroup
import com.xiyunmn.cwmhook.core.glass.GlassTabContent
import com.xiyunmn.cwmhook.core.glass.GlassTabIconPreview
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger

/** 371 uses a checked color selector and a top compound drawable on each RadioButton. */
@android.annotation.TargetApi(33)
internal class GlassTabHighlightContent(private val bar: RadioGroup) : AutoCloseable {
    private class Preview(val source: Drawable, val node: RenderNode)
    private val previews = mutableMapOf<RadioButton, Preview>()
    private var previewUnavailable = false

    fun read(selected: RadioButton?): GlassTabContent? {
        if (selected == null || !bar.isShown || bar.width <= 0 || bar.height <= 0) return null
        val tabs = mutableListOf<RectF>()
        val labels = mutableListOf<RectF>()
        val icons = mutableListOf<RectF>()
        val artwork = mutableListOf<GlassTabIconPreview>()
        var selectedBounds: RectF? = null
        for (index in 0 until bar.childCount) {
            val child = bar.getChildAt(index)
            if (child.visibility != View.VISIBLE) continue
            val tab = child as? RadioButton ?: return null
            if (tab.width <= 0 || tab.height <= 0) return null
            val icon = tab.compoundDrawables[1] ?: return null
            val bounds = icon.bounds
            if (bounds.isEmpty) return null

            // Include the group's top padding in the scale clip so raised icons fit.
            val left = tab.x - bar.scrollX
            val top = tab.y - bar.scrollY
            val slot = RectF(left, 0f, left + tab.width, bar.height.toFloat())
            tabs += slot
            if (tab === selected) selectedBounds = slot
            val text = RectF(left + tab.compoundPaddingLeft, top + tab.compoundPaddingTop,
                slot.right - tab.compoundPaddingRight, top + tab.height - tab.compoundPaddingBottom)
            if (text.isEmpty) return null
            labels += text

            // Match TextView.onDraw's integer centering, including asymmetric compound padding.
            val space = tab.width - tab.compoundPaddingLeft - tab.compoundPaddingRight
            val area = RectF(bounds).apply {
                offset(text.left + (space - bounds.width()) / 2, top + tab.paddingTop)
            }
            icons += area
            if (tab !== selected && tab.isEnabled && icon.isStateful) {
                selectedPreview(tab, icon)?.let { artwork += GlassTabIconPreview(area, it) }
            }
        }
        previews.entries.removeAll { (tab, preview) ->
            val stale = tab.parent !== bar || tab.visibility != View.VISIBLE || tab.compoundDrawables[1] !== preview.source
            if (stale) preview.node.discardDisplayList()
            stale
        }
        val colors = selected.textColors
        val night = HostSkinResolver.currentSkinKey(bar.context) == "night"
        return GlassTabContent(
            tabs = tabs, tintAreas = labels, protectedAreas = emptyList(),
            neutralColor = if (night) 0xFFE5E5E8.toInt() else 0xFF202124.toInt(),
            accentColor = colors.getColorForState(CHECKED, selected.currentTextColor),
            iconAreas = icons, selectedTab = selectedBounds ?: return null,
            night = night,
            selectedPreviews = artwork,
        )
    }

    // Only the accent layer substitutes these nodes. The selected button stays live, and
    // the previous button's checked artwork remains available as the lens moves away.
    private fun selectedPreview(tab: RadioButton, icon: Drawable): RenderNode? {
        if (previewUnavailable) return null
        val width = icon.bounds.width()
        val height = icon.bounds.height()
        val cached = previews[tab]
        if (cached?.source === icon && cached.node.width == width && cached.node.height == height &&
            cached.node.hasDisplayList()) return cached.node
        return try {
            val copy = icon.constantState?.newDrawable(tab.resources, tab.context.theme)?.mutate() ?: return null
            copy.layoutDirection = tab.layoutDirection
            copy.level = icon.level
            copy.state = CHECKED
            copy.jumpToCurrentState()
            copy.setBounds(0, 0, width, height)
            val node = RenderNode("CWMHook.Glass.CheckedTab")
            node.setPosition(0, 0, width, height)
            val canvas = node.beginRecording(width, height)
            try { copy.draw(canvas) } finally { node.endRecording() }
            cached?.node?.discardDisplayList()
            previews[tab] = Preview(icon, node)
            node
        } catch (error: Exception) {
            previewUnavailable = true
            ModuleFileLogger.w("CWMHook.GlassBars", "Checked tab artwork unavailable", error)
            null
        }
    }

    override fun close() {
        previews.values.forEach { it.node.discardDisplayList() }
        previews.clear()
    }

    private companion object {
        val CHECKED = intArrayOf(android.R.attr.state_enabled, android.R.attr.state_checked)
    }
}
