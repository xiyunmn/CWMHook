package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Outline
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import com.xiyunmn.cwmhook.config.glassbar.GlassBarsConfig
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsGlassBarRows.Scene

/**
 * 每个场景保留自己的控件、采样源、玻璃节点和选中状态。待切换场景先参与
 * 布局及预绘制，交接前只绘制当前场景，避免把两套背景和控件叠在一起。
 */
internal class GlassBarPreviewHost(
    private val activity: Activity,
    private val theme: PanelTheme,
    private val draft: ModuleSettingsDraft,
) : FrameLayout(activity) {
    init {
        val radius = 20f * resources.displayMetrics.density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        clipToOutline = true
    }

    private val scenes = mutableMapOf<Scene, GlassBarPreview>()
    private var displayed: GlassBarPreview? = null
    private var pending: GlassBarPreview? = null
    private var observer: ViewTreeObserver? = null
    private var touching = false

    private val commit = ViewTreeObserver.OnPreDrawListener {
        val next = pending
        if (next != null && !touching && next.readyForDisplay()) {
            val previous = displayed
            displayed = next
            pending = null
            previous?.setDisplayed(false)
            invalidate()
            stopWaiting()
        }
        true
    }

    fun show(scene: Scene, config: GlassBarsConfig) {
        val next = scenes.getOrPut(scene) {
            GlassBarPreview(activity, theme, scene, draft).also {
                addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            }
        }
        next.update(config)
        if (next === pending) return
        pending?.setDisplayed(false)
        if (next === displayed) {
            pending = null
            stopWaiting()
            return
        }
        pending = next
        next.setDisplayed(true)
        if (displayed == null) {
            displayed = next
            pending = null
        } else {
            waitForLayout()
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (pending != null) waitForLayout()
    }

    override fun onDetachedFromWindow() {
        stopWaiting()
        touching = false
        super.onDetachedFromWindow()
    }

    private fun waitForLayout() {
        if (!isAttachedToWindow) return
        // 重新登记在目标场景的布局监听之后，避免复用旧场景的预绘制时序。
        stopWaiting()
        observer = viewTreeObserver.also { it.addOnPreDrawListener(commit) }
    }

    private fun stopWaiting() {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(commit)
        observer = null
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        return child === displayed && super.drawChild(canvas, child, drawingTime)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val current = displayed ?: return false
        val handled = current.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> touching = handled
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                if (pending != null) invalidate()
            }
        }
        return handled
    }

    fun release() {
        stopWaiting()
        touching = false
        pending = null
        displayed = null
        scenes.values.forEach { it.release() }
        removeAllViews()
        scenes.clear()
    }
}
