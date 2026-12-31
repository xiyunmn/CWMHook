package com.xiyunmn.cwmhook.feature.shelfsearch

import android.animation.ValueAnimator
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.RelativeLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.xiyunmn.cwmhook.feature.bottomtab.BottomTabHostResolver
import com.xiyunmn.cwmhook.host.bookshelf.ShelfTitle
import kotlin.math.roundToInt

/** 搜索只覆盖原筛选行和列表。原生列表保留其适配器、分组和滚动状态。 */
internal class ShelfSearchOverlay(
    private val title: ShelfTitle,
    private val panel: ShelfSearchPanel,
    private val cancel: () -> Unit,
) : ViewTreeObserver.OnGlobalLayoutListener, AutoCloseable {
    private val parent = title.contentParent
    private val window = title.activity.window
    private val decor = window.decorView
    private val root = panel.root
    private val frame = Rect()
    private val position = IntArray(2)
    private val previousFocus = window.currentFocus
    private val tabs = title.activity.takeIf(BottomTabHostResolver::isMainFrame)
        ?.let(BottomTabHostResolver::findMainTabGroup)
    private var tabsHiddenBySearch = false
    private val hidden = listOf(title.filterRow, title.listView).associateWith { it.importantForAccessibility }
    private var observer: ViewTreeObserver? = null
    private var back: AutoCloseable? = null
    private var closed = false
    private var revealed = false
    private var targetOffset = -1
    private var imeShown = false
    private val startInput = Runnable { if (!closed && root.isShown) panel.focus() }
    private val closeHidden = Runnable { if (!closed && !root.isShown) cancel() }
    private val inputMode = window.attributes.softInputMode
    private var appliedInputMode: Int? = null

    fun attach() {
        check(parent.isAttachedToWindow && title.filterRow.parent === parent)
        hidden.keys.forEach { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        // 371 的底栏和搜索都以原书架为内容源，保留外层 Frame 及 Tab 的布局关系。
        val params = RelativeLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        root.elevation = maxOf(title.listView.z, title.filterRow.z, 0f) + 1f
        parent.addView(root, params)
        observer = parent.viewTreeObserver.also { it.addOnGlobalLayoutListener(this) }
        if (Build.VERSION.SDK_INT >= 33) back = registerBack()
        if (Build.VERSION.SDK_INT < 30) {
            @Suppress("DEPRECATION")
            val resize = inputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv() or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            if (inputMode != resize) {
                window.setSoftInputMode(resize)
                appliedInputMode = resize
            }
        }
        onGlobalLayout()
        root.post(startInput)
    }

    @android.annotation.TargetApi(33)
    private fun registerBack(): AutoCloseable {
        val dispatcher = title.activity.onBackInvokedDispatcher
        val callback = OnBackInvokedCallback { if (root.isShown && !closed) cancel() }
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        return AutoCloseable { dispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    override fun onGlobalLayout() {
        if (closed) return
        if (!root.isShown) {
            updateImeBackground(null)
            root.removeCallbacks(closeHidden)
            root.post(closeHidden)
            return
        }
        // adjustResize 可能已经缩小了父布局。只减去键盘仍然覆盖的部分。
        parent.getLocationOnScreen(position)
        parent.getWindowVisibleDisplayFrame(frame)
        val bottom = position[1] + parent.height - parent.paddingBottom
        val insets = parent.rootWindowInsets
        val keyboard: Boolean
        var visibleBottom = frame.bottom.takeIf { it > position[1] } ?: bottom
        if (Build.VERSION.SDK_INT >= 30 && insets != null) {
            val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
            keyboard = insets.isVisible(WindowInsets.Type.ime()) && ime > 0
            if (keyboard) {
                // 边到边窗口的可见矩形有时仍是全屏，用实际 IME 顶边限制结果区域。
                val bounds = title.activity.windowManager.currentWindowMetrics.bounds
                visibleBottom = minOf(visibleBottom, bounds.bottom - ime)
            }
        } else {
            val height = parent.resources.displayMetrics.heightPixels
            keyboard = frame.height() in 1 until (height * 0.75f).toInt()
        }
        if (imeShown && !keyboard) panel.finishEditing()
        imeShown = keyboard
        updateImeBackground(if (keyboard) visibleBottom else null)
        updateTabs(keyboard)
        // 标题栏下沿始终是布局原点。键盘开合时只移动绘制位置，避免逐帧重排列表。
        val topMargin = (title.bar.bottom - parent.paddingTop).coerceAtLeast(0)
        val offset = if (keyboard) 0 else (title.filterRow.top - parent.paddingTop - topMargin).coerceAtLeast(0)
        if (offset != targetOffset) moveTo(offset)
        val bottomMargin = when {
            keyboard -> (bottom - visibleBottom).coerceAtLeast(0)
            root.translationY.roundToInt() == offset -> offset
            else -> 0 // 下移时暂留完整高度，防止底部露出原书架。
        }
        val params = root.layoutParams as RelativeLayout.LayoutParams
        if (params.topMargin != topMargin || params.bottomMargin != bottomMargin) {
            params.topMargin = topMargin
            params.bottomMargin = bottomMargin
            root.layoutParams = params
        }
        if (!revealed && root.isLaidOut) {
            revealed = true
            panel.revealFrom(title.filterRow.findViewWithTag(SHELF_SEARCH_BUTTON_TAG))
        }
    }

    // adjustResize 会裁短书架容器。在窗口层延续列表底色，填满输入法圆角和半透明区域。
    private fun updateImeBackground(topOnScreen: Int?) {
        val fill = panel.imeBackground
        if (topOnScreen != null) {
            decor.getLocationOnScreen(position)
            val top = topOnScreen - position[1]
            if (top in 0 until decor.height) {
                fill.setBounds(0, top, decor.width, decor.height)
                if (fill.callback == null) decor.overlay.add(fill)
                return
            }
        }
        if (fill.callback != null) decor.overlay.remove(fill)
    }

    // 主窗口会随输入法缩短。隐藏原 Tab 组，玻璃背景和前景会同步跟随其可见性。
    private fun updateTabs(keyboard: Boolean) {
        val bar = tabs ?: return
        if (keyboard && bar.visibility == View.VISIBLE) {
            tabsHiddenBySearch = true
            bar.visibility = View.GONE
        } else if (!keyboard && tabsHiddenBySearch) {
            tabsHiddenBySearch = false
            if (bar.visibility == View.GONE) bar.visibility = View.VISIBLE
        }
    }

    private fun moveTo(offset: Int) {
        val firstLayout = targetOffset < 0
        targetOffset = offset
        root.animate().cancel()
        if (firstLayout || !root.isLaidOut || !ValueAnimator.areAnimatorsEnabled()) {
            root.translationY = offset.toFloat()
        } else {
            root.animate().translationY(offset.toFloat())
                .setInterpolator(PathInterpolator(0.22f, 0f, 0.18f, 1f))
                .setDuration(if (offset == 0) 260L else 220L)
                .withEndAction { if (offset > 0) onGlobalLayout() }
                .start()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        root.animate().cancel()
        root.removeCallbacks(startInput)
        root.removeCallbacks(closeHidden)
        observer?.let {
            val tree = if (it.isAlive) it else parent.viewTreeObserver
            tree.removeOnGlobalLayoutListener(this)
        }
        observer = null
        updateImeBackground(null)
        updateTabs(keyboard = false)
        back?.close()
        back = null
        panel.dispose()
        if (window.attributes.softInputMode == appliedInputMode) window.setSoftInputMode(inputMode)
        hidden.forEach { (view, value) ->
            if (view.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
                view.importantForAccessibility = value
            }
        }
        if (root.parent === parent) parent.removeView(root)
        if (window.currentFocus == null && previousFocus?.isShown == true) previousFocus.requestFocus()
    }
}
