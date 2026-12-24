package com.xiyunmn.cwmhook.feature.shelfsearch

import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.RelativeLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.followTitleColor
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.bookshelf.ShelfTitle
import kotlin.math.roundToInt

internal class ShelfSearchEntry(
    val title: ShelfTitle,
    private val open: (ShelfTitle) -> Unit,
) : View.OnAttachStateChangeListener {
    private var button: TextView? = null
    private var previousLeftOf = 0

    fun bind() {
        title.bar.addOnAttachStateChangeListener(this)
        if (title.bar.isAttachedToWindow) onViewAttachedToWindow(title.bar)
    }

    override fun onViewAttachedToWindow(v: View) {
        if (XposedCompat.isRetiring()) return
        runCatching { render(LibraryToolsConfigStore.readLocal(v.context).shelfSearch) }
            .onFailure { ModuleFileLogger.w(ShelfSearchFeature.TAG, "Cannot show shelf button", it) }
    }

    override fun onViewDetachedFromWindow(v: View) {
        render(false)
    }

    fun release() {
        title.bar.removeOnAttachStateChangeListener(this)
        render(false)
    }

    fun render(enabled: Boolean) {
        if (!enabled) {
            ShelfSearchFeature.dismiss(title)
            val old = button ?: return
            button = null
            old.setOnClickListener(null)
            val params = title.groupMenu.layoutParams as? RelativeLayout.LayoutParams
            if (params?.getRule(RelativeLayout.LEFT_OF) == old.id) {
                params.addRule(RelativeLayout.LEFT_OF, previousLeftOf)
                title.groupMenu.layoutParams = params
            }
            title.bar.removeView(old)
            return
        }
        if (!title.bar.isAttachedToWindow || XposedCompat.isRetiring()) return
        if (button != null) return
        val menu = title.groupMenu.layoutParams as RelativeLayout.LayoutParams
        val control = TextView(title.activity).apply {
            followTitleColor(title.groupName)
            id = View.generateViewId()
            tag = "cwmhook_shelf_search"
            text = "搜书架"
            contentDescription = "搜索本机书架"
            gravity = Gravity.CENTER
            isFocusable = true
            setSingleLine()
            setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, TypedValue.COMPLEX_UNIT_SP)
            val backgroundAttr = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, backgroundAttr, true)) {
                setBackgroundResource(backgroundAttr.resourceId)
            }
            setOnClickListener { open(title) }
        }
        val width = (60 * title.bar.resources.displayMetrics.density).roundToInt()
        title.bar.addView(control, RelativeLayout.LayoutParams(width, MATCH_PARENT).apply {
            addRule(RelativeLayout.LEFT_OF, title.globalSearch.id)
        })
        button = control
        previousLeftOf = menu.getRule(RelativeLayout.LEFT_OF)
        menu.addRule(RelativeLayout.LEFT_OF, control.id)
        title.groupMenu.layoutParams = menu
    }
}
