package com.xiyunmn.cwmhook.host.library

import android.app.Activity
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import java.lang.reflect.Method
import kotlin.math.roundToInt

/** 371 的搜索首页为相对布局，作品及独立结果页均为横向权重布局。 */
internal object AdvancedSearchEntryHost {
    class FragmentBridge(type: Class<*>) {
        val create: Method = type.getDeclaredMethod(
            "onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java,
        )
        private val owner = type.getDeclaredField("act").apply { isAccessible = true }
        fun activity(fragment: Any): Activity? = owner.get(fragment) as? Activity
    }

    class Entry(
        val input: TextView,
        val button: TextView,
        private val restore: () -> Unit,
    ) {
        fun remove() {
            button.setOnClickListener(null)
            (button.parent as? ViewGroup)?.removeView(button)
            restore()
        }
    }

    fun attach(activity: Activity, button: TextView): Entry? {
        fun px(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
        fun id(name: String) = LibraryActionsHost.id(activity, name)
        val bar = activity.findViewById<View>(id(LibraryActionsHost.SEARCH_BAR)) as? ViewGroup ?: return null
        val input = bar.findViewById<View>(id(LibraryActionsHost.SEARCH_INPUT)) as? EditText ?: return null
        val box = input.parent as? RelativeLayout ?: return null
        if (box.parent !== bar) return null
        val clear = box.findViewById<View>(id("clearIv")) ?: return null
        if (clear.parent !== box) return null
        val clearLayout = clear.layoutParams as? RelativeLayout.LayoutParams ?: return null
        val original = box.layoutParams
        val adjusted = when (bar) {
            is RelativeLayout -> {
                val search = bar.findViewById<View>(id("searchTv")) ?: return null
                if (search.parent !== bar || original !is RelativeLayout.LayoutParams) return null
                RelativeLayout.LayoutParams(original).apply {
                    leftMargin = px(42)
                    rightMargin = px(8)
                    addRule(RelativeLayout.LEFT_OF, search.id)
                }
            }
            is LinearLayout -> {
                if (bar.orientation != LinearLayout.HORIZONTAL || original !is LinearLayout.LayoutParams ||
                    original.weight <= 0f
                ) return null
                LinearLayout.LayoutParams(original).apply {
                    leftMargin = px(6)
                    rightMargin = px(12)
                }
            }
            else -> return null
        }

        button.id = View.generateViewId()
        val movedClear = RelativeLayout.LayoutParams(clearLayout).apply {
            removeRule(RelativeLayout.ALIGN_PARENT_RIGHT)
            removeRule(RelativeLayout.ALIGN_PARENT_END)
            addRule(RelativeLayout.LEFT_OF, button.id)
            rightMargin = px(7)
        }
        val originalPadding = input.paddingRight
        // 371 的三个入口都由满宽输入框绘制胶囊。保留清空键原有的输入留白，另加按钮实宽。
        var reserved = originalPadding
        fun reserveWidth(width: Int) {
            reserved = originalPadding + width
            if (input.paddingRight != reserved) {
                input.setPadding(input.paddingLeft, input.paddingTop, reserved, input.paddingBottom)
            }
        }
        button.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        reserveWidth(button.measuredWidth)
        val reserve = View.OnLayoutChangeListener { _, left, _, right, _, _, _, _, _ -> reserveWidth(right - left) }
        button.addOnLayoutChangeListener(reserve)
        box.addView(button, RelativeLayout.LayoutParams(WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            addRule(RelativeLayout.ALIGN_PARENT_RIGHT)
            addRule(RelativeLayout.CENTER_VERTICAL)
        })
        clear.layoutParams = movedClear
        box.layoutParams = adjusted
        return Entry(input, button) {
            button.removeOnLayoutChangeListener(reserve)
            if (input.paddingRight == reserved) {
                input.setPadding(input.paddingLeft, input.paddingTop, originalPadding, input.paddingBottom)
            }
            if (clear.layoutParams === movedClear) clear.layoutParams = clearLayout
            if (box.layoutParams === adjusted) box.layoutParams = original
        }
    }
}
