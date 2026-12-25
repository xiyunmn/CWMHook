package com.xiyunmn.cwmhook.host.library

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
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
        if (activity.javaClass.name == LibraryActionsHost.TAG_DETAIL || activity.javaClass.name == LibraryActionsHost.TAG_RANK) {
            val title = activity.findViewById<View>(id(LibraryActionsHost.TITLE)) as? TextView ?: return null
            val parent = title.parent as? RelativeLayout ?: return null
            val params = RelativeLayout.LayoutParams(WRAP_CONTENT, px(30)).apply {
                addRule(RelativeLayout.ALIGN_PARENT_END)
                addRule(RelativeLayout.CENTER_VERTICAL)
                marginEnd = if (parent.findViewWithTag<View>("cwmhook_tag_search") != null) px(48) else px(10)
            }
            val originalMax = title.maxWidth
            val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                // 原位搜索会隐藏原标题。两项开关独立，按现有入口留出右侧空间。
                val visible = if (title.visibility == View.VISIBLE) View.VISIBLE else View.GONE
                if (button.visibility != visible) button.visibility = visible
                val margin = if (parent.findViewWithTag<View>("cwmhook_tag_search") != null) px(48) else px(10)
                if (params.marginEnd != margin) {
                    params.marginEnd = margin
                    button.layoutParams = params
                }
                val available = (parent.width - 2 * (margin + button.measuredWidth + px(4))).coerceAtLeast(px(52))
                val max = if (originalMax > 0) minOf(originalMax, available) else available
                if (button.measuredWidth > 0 && title.maxWidth != max) title.maxWidth = max
            }
            parent.addOnLayoutChangeListener(listener)
            parent.addView(button, params)
            return Entry(title, button) {
                parent.removeOnLayoutChangeListener(listener)
                title.maxWidth = if (originalMax >= 0) originalMax else Int.MAX_VALUE
            }
        }
        val bar = activity.findViewById<View>(id(LibraryActionsHost.SEARCH_BAR)) as? ViewGroup ?: return null
        val input = bar.findViewById<View>(id(LibraryActionsHost.SEARCH_INPUT)) as? EditText ?: return null
        val box = input.parent as? RelativeLayout ?: return null
        if (box.parent !== bar) return null
        when (bar) {
            is RelativeLayout -> {
                val search = bar.findViewById<View>(id("searchTv")) as? TextView ?: return null
                if (search.parent !== bar) return null
                val original = box.layoutParams as? RelativeLayout.LayoutParams ?: return null
                button.id = View.generateViewId()
                val adjusted = RelativeLayout.LayoutParams(original).apply {
                    leftMargin = px(42)
                    rightMargin = px(6)
                    addRule(RelativeLayout.LEFT_OF, button.id)
                }
                bar.addView(button, RelativeLayout.LayoutParams(WRAP_CONTENT, px(28)).apply {
                    addRule(RelativeLayout.LEFT_OF, search.id)
                    addRule(RelativeLayout.CENTER_VERTICAL)
                    rightMargin = px(8)
                })
                box.layoutParams = adjusted
                return Entry(input, button) {
                    if (box.layoutParams === adjusted) box.layoutParams = original
                }
            }
            is LinearLayout -> {
                val original = box.layoutParams as? LinearLayout.LayoutParams ?: return null
                if (bar.orientation != LinearLayout.HORIZONTAL || original.weight <= 0f) return null
                // 保留输入框权重和原有“搜标签”兄弟节点，收窄两侧空白。
                val adjusted = LinearLayout.LayoutParams(original).apply {
                    leftMargin = px(6)
                    rightMargin = px(6)
                }
                bar.addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, px(28)).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    marginEnd = px(8)
                })
                box.layoutParams = adjusted
                return Entry(input, button) {
                    if (box.layoutParams === adjusted) box.layoutParams = original
                }
            }
            else -> return null
        }
    }
}
