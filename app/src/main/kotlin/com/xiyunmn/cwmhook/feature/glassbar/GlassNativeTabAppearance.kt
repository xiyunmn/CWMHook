package com.xiyunmn.cwmhook.feature.glassbar

import android.content.res.ColorStateList
import android.widget.RadioButton

/** Only used when the native RadioButtons themselves supply the visible row. */
internal class GlassNativeTabAppearance : AutoCloseable {
    private val preview = GlassViewOwnership()
    private var scaled: RadioButton? = null
    private var scaleX: OwnedProperty<Float>? = null
    private var scaleY: OwnedProperty<Float>? = null

    fun preview(selected: RadioButton, target: RadioButton) {
        clearPreview()
        if (selected === target) return
        showChecked(selected, false)
        showChecked(target, true)
    }

    private fun showChecked(tab: RadioButton, checked: Boolean) {
        // CompoundButton reserves a trailing zero, which terminates the drawable state set.
        val states = tab.drawableState.filter { it != 0 && it != android.R.attr.state_checked }.toMutableList()
        if (checked) states += android.R.attr.state_checked
        val desired = states.toIntArray()
        val color = tab.textColors.getColorForState(desired, tab.currentTextColor)
        preview.own({ tab.textColors }, { tab.setTextColor(it) }).set(ColorStateList.valueOf(color))
        tab.compoundDrawables[1]?.let { icon ->
            preview.own({ icon.state }, { icon.state = it }).set(desired)
        }
    }

    fun clearPreview() = preview.close()

    fun scale(target: RadioButton?, progress: Float) {
        if (target !== scaled || progress <= 0f) {
            scaleX?.close()
            scaleY?.close()
            scaled = null
            scaleX = null
            scaleY = null
        }
        if (progress <= 0f || target == null) return
        if (scaled == null) {
            scaled = target
            scaleX = OwnedProperty({ target.scaleX }, { target.scaleX = it })
            scaleY = OwnedProperty({ target.scaleY }, { target.scaleY = it })
        }
        val factor = 1f + 0.2f * progress
        scaleX?.update { it * factor }
        scaleY?.update { it * factor }
    }

    override fun close() {
        clearPreview()
        scale(null, 0f)
    }
}
