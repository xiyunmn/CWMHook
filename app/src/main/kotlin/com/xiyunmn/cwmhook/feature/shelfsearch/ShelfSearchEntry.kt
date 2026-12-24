package com.xiyunmn.cwmhook.feature.shelfsearch

import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.followTitleColor
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.bookshelf.ShelfTitle
import kotlin.math.roundToInt

internal class ShelfSearchEntry(
    val title: ShelfTitle,
    private val open: (ShelfTitle) -> Unit,
) : View.OnAttachStateChangeListener {
    private var button: View? = null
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
        val density = title.bar.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()

        val iconDrawable = HostActionUi.searchDrawable(title.groupName.currentTextColor, dp(13))
        val label = TextView(title.activity).apply {
            text = "搜书架"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setSingleLine()
            includeFontPadding = false
        }
        val control = LinearLayout(title.activity).apply {
            id = View.generateViewId()
            tag = "cwmhook_shelf_search"
            contentDescription = "搜索本机书架"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPaddingRelative(dp(9), 0, dp(10), 0)
            addView(ImageView(title.activity).apply {
                setImageDrawable(iconDrawable)
                scaleType = ImageView.ScaleType.CENTER
            }, LinearLayout.LayoutParams(dp(14), dp(14)).apply {
                marginEnd = dp(4)
            })
            addView(label, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            followTitleColor(title.groupName) { color ->
                iconDrawable.glyphColor = color
                label.setTextColor(color)
                background = HostActionUi.ripplePillDrawable(
                    fillColor = HostActionUi.withAlpha(color, 0x10),
                    rippleColor = HostActionUi.withAlpha(color, 0x24),
                    radiusPx = dp(14).toFloat(),
                    strokeColor = HostActionUi.withAlpha(color, 0x1E),
                    strokeWidthPx = dp(1).coerceAtLeast(1),
                )
            }
            setOnClickListener { open(title) }
        }
        title.bar.addView(control, RelativeLayout.LayoutParams(WRAP_CONTENT, dp(28)).apply {
            addRule(RelativeLayout.LEFT_OF, title.globalSearch.id)
            addRule(RelativeLayout.CENTER_VERTICAL)
            marginEnd = dp(10)
        })
        button = control
        previousLeftOf = menu.getRule(RelativeLayout.LEFT_OF)
        menu.addRule(RelativeLayout.LEFT_OF, control.id)
        title.groupMenu.layoutParams = menu
    }
}
