package com.xiyunmn.cwmhook.feature.shelfsearch

import android.text.Layout
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.RelativeLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.followTitleColor
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.bookshelf.ShelfTitle
import kotlin.math.ceil
import kotlin.math.roundToInt

internal const val SHELF_SEARCH_BUTTON_TAG = "cwmhook_shelf_search"

internal class ShelfSearchEntry(
    val title: ShelfTitle,
    private val open: (ShelfTitle) -> Unit,
) : View.OnAttachStateChangeListener {
    private var placement: FilterPlacement? = null

    fun bind() {
        // The feature registry holds only a weak entry. Let the fragment root own this listener.
        // Its detach callback runs after all children, so dismissing the overlay can safely
        // remove a sibling of the title bar without mutating ViewGroup's detach traversal.
        title.contentParent.addOnAttachStateChangeListener(this)
        if (title.contentParent.isAttachedToWindow) onViewAttachedToWindow(title.contentParent)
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
        title.contentParent.removeOnAttachStateChangeListener(this)
        render(false)
    }

    fun render(enabled: Boolean) {
        if (!enabled) {
            val old = placement
            placement = null
            try {
                ShelfSearchFeature.dismiss(title)
            } finally {
                old?.close()
            }
            return
        }
        if (placement != null || !title.contentParent.isAttachedToWindow || XposedCompat.isRetiring()) return
        val next = FilterPlacement(title)
        try {
            next.attach { open(title) }
            placement = next
        } catch (error: Throwable) {
            next.close()
            throw error
        }
    }
}

/** The host swaps the right-hand control and updates the selected count after synchronization. */
private class FilterPlacement(private val title: ShelfTitle) : ViewTreeObserver.OnPreDrawListener, AutoCloseable {
    private val row = title.filterRow
    private val chapters = title.unreadChapters
    private val originalLeftOf = (chapters.layoutParams as RelativeLayout.LayoutParams).getRule(RelativeLayout.LEFT_OF)
    private val originalMargin = (chapters.layoutParams as RelativeLayout.LayoutParams).leftMargin
    private var appliedMargin = originalMargin
    private val icon = HostActionUi.searchDrawable(title.groupName.currentTextColor, dp(14))
    private val button = TextView(row.context).apply {
        id = View.generateViewId()
        tag = SHELF_SEARCH_BUTTON_TAG
        contentDescription = "搜索本机书架"
        gravity = Gravity.CENTER
        isFocusable = true
        setSingleLine()
        includeFontPadding = false
        compoundDrawablePadding = dp(4)
        followTitleColor(title.groupName) { color ->
            icon.glyphColor = color
            setTextColor(color)
            background = HostActionUi.ripplePillDrawable(
                fillColor = HostActionUi.withAlpha(color, 0x10),
                rippleColor = HostActionUi.withAlpha(color, 0x24),
                radiusPx = dp(20).toFloat(),
                strokeColor = HostActionUi.withAlpha(color, 0x1E),
                strokeWidthPx = dp(1).coerceAtLeast(1),
            )
        }
    }
    private var observer: ViewTreeObserver? = null
    private var lastEnd = View.NO_ID
    private var lastSpace = -1
    private var lastFontScale = 0f

    fun attach(open: () -> Unit) {
        button.setOnClickListener { open() }
        row.addView(button, RelativeLayout.LayoutParams(dp(28), dp(28)).apply {
            addRule(RelativeLayout.LEFT_OF, endControl().id)
            addRule(RelativeLayout.CENTER_VERTICAL)
        })
        observer = title.contentParent.viewTreeObserver.also { it.addOnPreDrawListener(this) }
    }

    private fun endControl(): View =
        if (title.appliedFilters.visibility == View.VISIBLE) title.appliedFilters else title.moreFilters

    override fun onPreDraw(): Boolean {
        if (observer == null || button.parent !== row) return true
        val end = endControl()
        // Take measurements from the two host edges, independent of the previous button width
        // and any gap borrowed from the second shortcut when the count was longer.
        val space = end.left - title.unread.right - originalMargin
        val scale = row.resources.configuration.fontScale
        if (end.id == lastEnd && space == lastSpace && scale == lastFontScale) return true
        if (end.width <= 0 || !row.isShown) return true
        lastEnd = end.id
        lastSpace = space
        lastFontScale = scale

        val hostPadding = chapters.compoundPaddingLeft + chapters.compoundPaddingRight
        val native = ceil(Layout.getDesiredWidth(chapters.text, chapters.paint)).toInt() + hostPadding
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        val label = ceil(button.paint.measureText(LABEL)).toInt()
        val full = label + icon.intrinsicWidth + button.compoundDrawablePadding + 2 * dp(9)
        val compact = label + 2 * dp(5)
        val available = space - native - 2 * dp(4)
        val showLabel = available >= compact && button.paint.fontSpacing <= row.height - dp(4)
        val showIcon = !showLabel || available >= full
        val width = when {
            !showLabel -> dp(28)
            showIcon -> full
            else -> compact
        }
        val padding = when {
            !showLabel -> (width - icon.intrinsicWidth) / 2
            showIcon -> dp(9)
            else -> dp(5)
        }
        val room = space - native - width
        var gap = (room / 2).coerceIn(dp(if (showLabel) 4 else 2), dp(12))
        if (room < 2 * gap) {
            // 371 gives this seven-character shortcut a 40dp row. Allow it two lines and
            // borrow from its 16dp leading margin only if the selected count needs the room.
            val half = (chapters.length() + 1) / 2
            val twoLines = ceil(Layout.getDesiredWidth(chapters.text, 0, half, chapters.paint)).toInt() + hostPadding
            val remaining = (space + originalMargin - width - twoLines).coerceAtLeast(0)
            gap = minOf(gap, remaining / 2)
            updateShortcut(button.id, minOf(originalMargin, remaining - 2 * gap))
        } else {
            updateShortcut(originalLeftOf, originalMargin)
        }

        val params = button.layoutParams as RelativeLayout.LayoutParams
        val height = if (showLabel) maxOf(dp(28), ceil(button.paint.fontSpacing).toInt() + dp(4)) else dp(28)
        if (params.getRule(RelativeLayout.LEFT_OF) == end.id && params.rightMargin == gap &&
            params.width == width && params.height == height && button.text.isNotEmpty() == showLabel &&
            (button.compoundDrawablesRelative[0] != null) == showIcon
        ) return !chapters.isLayoutRequested
        button.text = if (showLabel) LABEL else ""
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(if (showIcon) icon else null, null, null, null)
        button.setPaddingRelative(padding, 0, padding, 0)
        params.addRule(RelativeLayout.LEFT_OF, end.id)
        params.leftMargin = gap
        params.rightMargin = gap
        params.width = width
        params.height = height
        button.layoutParams = params
        return false
    }

    private fun updateShortcut(leftOf: Int, margin: Int) {
        val params = chapters.layoutParams as? RelativeLayout.LayoutParams ?: return
        val rule = params.getRule(RelativeLayout.LEFT_OF)
        val changeRule = rule != leftOf && (rule == originalLeftOf || rule == button.id)
        val changeMargin = margin != appliedMargin && params.leftMargin == appliedMargin
        if (!changeRule && !changeMargin) return
        if (changeRule) {
            if (leftOf == 0) params.removeRule(RelativeLayout.LEFT_OF)
            else params.addRule(RelativeLayout.LEFT_OF, leftOf)
        }
        if (changeMargin) {
            params.leftMargin = margin
            appliedMargin = margin
        }
        chapters.layoutParams = params
    }

    override fun close() {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        observer = null
        button.setOnClickListener(null)
        updateShortcut(originalLeftOf, originalMargin)
        if (button.parent === row) row.removeView(button)
    }

    private fun dp(value: Int): Int = (value * row.resources.displayMetrics.density).roundToInt()

    private companion object { const val LABEL = "搜书架" }
}
