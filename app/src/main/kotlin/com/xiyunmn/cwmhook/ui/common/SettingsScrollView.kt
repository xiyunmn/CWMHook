package com.xiyunmn.cwmhook.ui.common

import android.content.Context
import android.widget.ScrollView

/** 等内容和视口都有尺寸后再恢复。期间再次换肤或重建时，继续保存原来的位置。 */
internal class SettingsScrollView(context: Context) : ScrollView(context) {
    private var pendingY: Int? = null
    private var hiddenY: Int? = null
    val savedPosition: Int get() = pendingY ?: hiddenY ?: scrollY

    fun restorePosition(y: Int) {
        pendingY = y
        if (hiddenY != null) hiddenY = y
        requestLayout()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        if (visibility != VISIBLE && isLaidOut) hiddenY = savedPosition
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            val position = hiddenY ?: return
            hiddenY = null
            restorePosition(position)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val target = pendingY ?: return
        if (height <= 0 || (getChildAt(0)?.height ?: 0) <= 0) return
        pendingY = null
        // ScrollView 按当前内容范围限制偏移，避免在尺寸变化时滚过底部。
        scrollTo(0, target)
    }
}
