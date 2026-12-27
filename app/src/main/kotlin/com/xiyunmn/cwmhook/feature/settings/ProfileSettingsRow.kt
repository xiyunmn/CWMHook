package com.xiyunmn.cwmhook.feature.settings

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleComposeEnvironment

/** 与宿主「设置」共享布局规格和皮肤，单独持有点击事件，不复用宿主 ID 或红点。 */
internal class ProfileSettingsRow private constructor(
    private val title: TextView,
    private val nativeRow: RelativeLayout,
    private val arrow: ImageView,
    private val divider: View,
    open: (View) -> Unit,
) : LinearLayout(title.context) {
    private val item = RelativeLayout(context)
    private val label = TextView(context)
    private val chevron = ImageView(context)
    private val line = View(context)
    private val icon: Drawable

    init {
        val module = ModuleComposeEnvironment.resources(context)
        icon = checkNotNull(module.getDrawable(Lucide.drawable.lucide_ic_puzzle, null)).mutate()
        orientation = VERTICAL
        label.text = module.getString(R.string.settings_title)
        label.gravity = title.gravity
        label.typeface = title.typeface
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, title.textSize)
        label.compoundDrawablePadding = title.compoundDrawablePadding
        val original = title.compoundDrawables[0]
        val size = original?.intrinsicWidth?.takeIf { it > 0 } ?: icon.intrinsicWidth
        icon.setBounds(0, 0, size, size)
        label.setCompoundDrawables(icon, null, null, null)
        item.addView(label, RelativeLayout.LayoutParams(title.layoutParams as RelativeLayout.LayoutParams))
        item.addView(chevron, RelativeLayout.LayoutParams(arrow.layoutParams as RelativeLayout.LayoutParams))
        item.setOnClickListener { open(it) }
        item.isFocusable = true
        addView(item, LayoutParams(nativeRow.layoutParams as LayoutParams))
        addView(line, LayoutParams(divider.layoutParams as LayoutParams))
        refresh()
    }

    fun refresh() {
        label.setTextColor(title.textColors)
        icon.setTint((title.currentTextColor and 0x00ffffff) or (Color.alpha(title.currentTextColor) / 5 shl 24))
        item.background = nativeRow.background?.duplicate()
        chevron.setImageDrawable(arrow.drawable?.duplicate())
        line.background = divider.background?.duplicate()
    }

    private fun Drawable.duplicate() = constantState?.newDrawable(resources, context.theme)?.mutate()

    fun remove() {
        item.setOnClickListener(null)
        (parent as? ViewGroup)?.removeView(this)
    }

    companion object {
        fun attach(title: TextView, open: (View) -> Unit): ProfileSettingsRow? {
            val settings = title.parent as? RelativeLayout ?: return null
            val parent = settings.parent as? LinearLayout ?: return null
            val index = parent.indexOfChild(settings)
            if (index < 0) return null
            val existing = parent.getChildAt(index - 1) as? ProfileSettingsRow
            if (existing != null) {
                existing.refresh()
                return existing
            }
            val arrow = (0 until settings.childCount).mapNotNull { settings.getChildAt(it) as? ImageView }
                .singleOrNull { it.id == View.NO_ID } ?: return null
            val divider = parent.getChildAt(index + 1) ?: return null
            if (divider is ViewGroup || divider.layoutParams.height <= 0) return null
            val row = ProfileSettingsRow(title, settings, arrow, divider, open)
            parent.addView(row, index, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            return row
        }
    }
}
