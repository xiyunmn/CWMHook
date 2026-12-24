package com.xiyunmn.cwmhook.core.hostui

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.SeekBar
import kotlin.math.abs

/** 纵向列表中的滑条。确认轻点或横拖后才交给原生 SeekBar。 */
internal class ScrollingSeekBar(context: Context) :
    SeekBar(ContextThemeWrapper(context, android.R.style.Theme_Material)) {
    private enum class Gesture { PENDING, DRAGGING, IGNORED }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var gesture = Gesture.IGNORED
    private var downX = 0f
    private var downY = 0f

    init {
        // ViewGroup 会把空白区域的按压状态和波纹热点分发给不可点击的子控件。
        isClickable = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            if (!isEnabled) return false
            downX = event.x
            downY = event.y
            gesture = Gesture.PENDING
            return true
        }
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (gesture == Gesture.DRAGGING) {
                sendTouch(event, MotionEvent.ACTION_CANCEL)
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            gesture = Gesture.IGNORED
            return true
        }
        if (gesture == Gesture.IGNORED) return true
        if (gesture == Gesture.PENDING) {
            val dx = abs(event.x - downX)
            val dy = abs(event.y - downY)
            if (dy > slop * 0.5f && dx <= dy * 1.4f) {
                // 内容不足一屏时 ScrollView 不会拦截，仍须屏蔽本次抬手产生的点按。
                gesture = Gesture.IGNORED
                return true
            }
            if (dx <= slop && action != MotionEvent.ACTION_UP) return true
            gesture = Gesture.DRAGGING
            sendTouch(event, MotionEvent.ACTION_DOWN)
        }
        if (action == MotionEvent.ACTION_UP) gesture = Gesture.IGNORED
        return super.onTouchEvent(event)
    }

    private fun sendTouch(event: MotionEvent, action: Int) {
        val copy = MotionEvent.obtainNoHistory(event)
        try {
            copy.action = action
            if (action == MotionEvent.ACTION_DOWN) copy.setLocation(downX, downY)
            super.onTouchEvent(copy)
        } finally {
            copy.recycle()
        }
    }
}
