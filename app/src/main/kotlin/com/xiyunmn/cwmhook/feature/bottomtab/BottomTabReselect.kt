package com.xiyunmn.cwmhook.feature.bottomtab

import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.HorizontalScrollView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.host.MainFrameHost
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal object BottomTabReselect {
    private class Binding(content: ViewGroup, val recycler: MainFrameHost.Recycler?) {
        val root = WeakReference(content)
    }

    private val bindings = WeakHashMap<RadioGroup, Binding>()

    fun bind(activity: Activity, bar: RadioGroup, enabled: Boolean) {
        val content = if (enabled) BottomTabHostResolver.findTabContent(activity) else null
        if (content == null || content.parent !== bar.parent) {
            bindings.remove(bar)
        } else if (bindings[bar]?.root?.get() !== content) {
            bindings[bar] = Binding(content, runCatching { MainFrameHost.Recycler(activity.classLoader) }.getOrNull())
        }
    }

    fun onReselect(button: RadioButton) {
        val bar = button.parent as? RadioGroup ?: return
        val binding = bindings[bar] ?: return
        if (bar.checkedRadioButtonId != button.id || !button.isEnabled || !button.isShown) return
        // FragmentTabHost 异步替换页面。等已排队的切换执行后，再取当前可见内容。
        ModuleViewTaskRegistry.post(button) {
            val root = binding.root.get() ?: return@post
            if (bindings[bar] !== binding || button.parent !== bar || !button.isChecked ||
                !button.hasWindowFocus() || !button.isShown || !root.isShown) return@post
            val target = primaryScroll(root, binding.recycler) ?: return@post
            if (!target.canScrollVertically(-1)) return@post
            when (target) {
                is AbsListView -> {
                    // 深列表直接定位，避免途经数百行时触发封面加载和曝光回调。
                    if (target.firstVisiblePosition < target.childCount) {
                        target.smoothScrollToPositionFromTop(0, 0, 220)
                    } else target.setSelectionFromTop(0, 0)
                }
                is ScrollView -> target.smoothScrollTo(0, 0)
                else -> binding.recycler?.toTop(target)
            }
        }
    }

    // 书城和排行的 ViewPager 会保留相邻页，排行还带有侧栏。先选可见面积最大的容器，
    // 再判断它是否已到顶，不进入列表行内的横向推荐或轮播。
    private fun primaryScroll(root: ViewGroup, recycler: MainFrameHost.Recycler?): View? {
        val bounds = Rect()
        var best: View? = null
        var area = 0
        fun visit(group: ViewGroup) {
            if (group.visibility != View.VISIBLE || group.alpha == 0f || !group.getGlobalVisibleRect(bounds)) return
            if (group is HorizontalScrollView) return
            if (group is AbsListView || group is ScrollView || recycler?.matches(group) == true) {
                val visible = bounds.width() * bounds.height()
                if (visible > area) {
                    best = group
                    area = visible
                }
                return
            }
            for (index in 0 until group.childCount) {
                val child = group.getChildAt(index)
                if (child is ViewGroup) visit(child)
            }
        }
        visit(root)
        return best
    }
}
