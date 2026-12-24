package com.xiyunmn.cwmhook.feature.glassbar

import android.graphics.RectF
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.RadioButton
import android.widget.RadioGroup
import com.xiyunmn.cwmhook.core.glass.GlassBackdropView
import kotlin.math.abs

/** Activity dispatch gives native taps their original stream and cancels it once on takeover. */
internal class GlassTabSelection(
    private val bar: RadioGroup,
    private val glass: GlassBackdropView,
) : AutoCloseable {
    private enum class Stream { OUTSIDE, NATIVE, DRAGGING, CANCEL_PENDING, CANCELLED }

    private class Slot(private val view: View) {
        private val id = view.id
        private val x = view.x
        private val y = view.y
        private val width = view.width
        private val height = view.height
        private val visibility = view.visibility
        private val enabled = view.isEnabled

        fun matches(current: View) = view === current && id == current.id && x == current.x && y == current.y &&
            width == current.width && height == current.height && visibility == current.visibility && enabled == current.isEnabled
    }

    /** Reordering removes and re-adds the same buttons. Neither an index nor a view alone is stable. */
    private class Pickup(bar: RadioGroup, val selected: RadioButton, val startX: Float) {
        val width = bar.width
        val height = bar.height
        private val scrollX = bar.scrollX
        private val slots = List(bar.childCount) { Slot(bar.getChildAt(it)) }

        fun valid(bar: RadioGroup) = bar.checkedRadioButtonId == selected.id && bar.width == width &&
            bar.height == height && bar.scrollX == scrollX && bar.childCount == slots.size &&
            slots.indices.all { slots[it].matches(bar.getChildAt(it)) }
    }

    private val motion = glass.motion
    private val haptics = GlassHaptics(bar)
    var hapticsEnabled: Boolean
        get() = haptics.enabled
        set(value) { haptics.enabled = value }

    private val location = IntArray(2)
    private val inset = 4f * bar.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(bar.context).scaledTouchSlop
    private val translation = OwnedProperty({ bar.translationX }, { bar.translationX = it })
    private val highlight = if (Build.VERSION.SDK_INT >= 33 && glass.foreground != null) {
        GlassTabHighlightContent(bar)
    } else null
    private val native = if (highlight == null) GlassNativeTabAppearance() else null
    private var stream = Stream.OUTSIDE
    private var pickup: Pickup? = null
    private var preview: RadioButton? = null
    private var closed = false

    init {
        motion.onInteractionOffset = { offset -> translation.update { it + offset } }
        if (native != null) glass.onInteractionProgress = { progress -> native.scale(preview ?: selected(), progress) }
    }

    fun dispatchTouch(event: MotionEvent, dispatchNative: (MotionEvent) -> Boolean): Boolean {
        if (closed) return dispatchNative(event)
        val action = event.actionMasked
        val x = event.rawX
        val y = event.rawY
        if (action == MotionEvent.ACTION_DOWN) begin(x, y, event.eventTime)
        if (stream == Stream.OUTSIDE) return dispatchNative(event)
        if (stream == Stream.CANCELLED) return true

        val start = pickup
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN ||
            event.pointerCount > 1 || !validTouch()) {
            abortTouch()
        }
        if (stream == Stream.CANCEL_PENDING) {
            stream = Stream.CANCELLED
            if (action == MotionEvent.ACTION_CANCEL) return dispatchNative(event)
            dispatchCancel(event, dispatchNative)
            return true
        }
        if (stream == Stream.CANCELLED) return true

        if (stream == Stream.NATIVE && start != null && action == MotionEvent.ACTION_MOVE &&
            abs(x - start.startX) > slop) {
            stream = Stream.DRAGGING
            dispatchCancel(event, dispatchNative)
            // A native CANCEL can rewrite the drawable state or even rebuild the row.
            if (closed || stream != Stream.DRAGGING) return true
            if (!validTouch()) {
                abortTouch()
                return true
            }
            // During a click animation the picked-up lens can still be over the previous tab.
            preview?.let { native?.preview(start.selected, it) }
        }

        val handled = if (stream == Stream.DRAGGING) {
            if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                bar.getLocationOnScreen(location)
                motion.moveSelectionDrag(x - location[0], event.eventTime)
                if (action == MotionEvent.ACTION_UP) drop(requireNotNull(start))
                else movePreview(requireNotNull(start))
            }
            true
        } else {
            val result = dispatchNative(event)
            if (!closed && stream == Stream.NATIVE && action == MotionEvent.ACTION_UP) {
                endTouch()
                update()
                if (start != null) motion.releaseSelectionDrag(dropped = false)
            }
            result
        }
        if (!closed) glass.observeTouch(action, x, y)
        return handled
    }

    private fun begin(x: Float, y: Float, eventTime: Long) {
        if (stream == Stream.NATIVE || stream == Stream.DRAGGING) abortTouch()
        stream = Stream.OUTSIDE
        if (!bar.isShown || !bar.isEnabled || bar.alpha <= 0f) return
        bar.getLocationOnScreen(location)
        val localX = x - location[0]
        val localY = y - location[1]
        if (localX < 0f || localX >= bar.width || localY < 0f || localY >= bar.height) return
        stream = Stream.NATIVE
        val tab = selected() ?: return
        if (tab.isEnabled && motion.hitSelection(localX, localY) && motion.beginSelectionDrag(localX, eventTime)) {
            pickup = Pickup(bar, tab, x)
            preview = nearestTab()
        }
    }

    private fun dispatchCancel(event: MotionEvent, dispatchNative: (MotionEvent) -> Boolean) {
        val cancel = MotionEvent.obtain(event)
        try {
            cancel.action = MotionEvent.ACTION_CANCEL
            dispatchNative(cancel)
        } finally {
            cancel.recycle()
        }
    }

    private fun validTouch(): Boolean {
        if (!bar.isShown || !bar.isEnabled || bar.alpha <= 0f) return false
        val start = pickup ?: return true
        return motion.selectionDragActive && start.valid(bar)
    }

    private fun movePreview(start: Pickup) {
        val candidate = nearestTab() ?: return
        val previous = preview
        if (candidate === previous) return
        val center = motion.selectionCenterX ?: return
        if (previous != null && abs(center - candidate.center()) + inset >= abs(center - previous.center())) return
        preview = candidate
        native?.preview(start.selected, candidate)
        native?.scale(candidate, motion.progress)
        haptics.tick()
    }

    private fun drop(start: Pickup) {
        // UP can be newer than the last MOVE. Commit its rendered center without tick hysteresis.
        val target = nearestTab()
        val targetId = target?.id ?: View.NO_ID
        val bounds = target?.let(::selectionBounds)
        endTouch()
        if (target != null && bounds != null && targetId != bar.checkedRadioButtonId) target.performClick()
        if (closed || !motion.selectionDragActive) return
        val matched = bounds != null && bar.checkedRadioButtonId == targetId
        // Native click listeners may re-layout or replace every button synchronously.
        if (matched && bar.width == start.width && bar.height == start.height) {
            syncSelection(bounds)
        } else update()
        motion.releaseSelectionDrag(dropped = matched)
        if (matched) haptics.confirm()
    }

    private fun selected(): RadioButton? {
        val id = bar.checkedRadioButtonId
        if (id == View.NO_ID) return null
        val tab = bar.findViewById<View>(id) as? RadioButton ?: return null
        return tab.takeIf { it.parent === bar && it.visibility == View.VISIBLE && it.width > 0 && it.height > 0 }
    }

    private fun RadioButton.center() = x - bar.scrollX + width / 2f

    private fun enabledTab(index: Int): RadioButton? {
        val tab = bar.getChildAt(index) as? RadioButton ?: return null
        return tab.takeIf { it.visibility == View.VISIBLE && it.isEnabled && it.id != View.NO_ID &&
            it.width > 0 && it.height > 0 }
    }

    private fun nearestTab(): RadioButton? {
        val center = motion.selectionCenterX ?: return null
        var nearest: RadioButton? = null
        var distance = Float.MAX_VALUE
        for (index in 0 until bar.childCount) {
            val tab = enabledTab(index) ?: continue
            val delta = abs(center - tab.center())
            if (delta < distance) {
                distance = delta
                nearest = tab
            }
        }
        return nearest
    }

    private fun selectionBounds(tab: RadioButton): RectF? {
        val left = tab.x - bar.scrollX
        val bounds = RectF(maxOf(left, 0f), 0f, minOf(left + tab.width, bar.width.toFloat()), bar.height.toFloat())
        return bounds.takeUnless { it.isEmpty }
    }

    fun update() {
        if (closed) return
        if (pickup != null && !validTouch()) abortTouch()
        syncSelection()
    }

    private fun syncSelection(dropBounds: RectF? = null) {
        val selected = selected()
        val bounds = selected?.let(::selectionBounds)
        glass.setTabContent(if (bounds != null) highlight?.read(selected) else null)
        native?.scale(preview ?: selected, motion.progress)
        if (bounds == null) {
            if (dropBounds != null) {
                motion.setSelection(dropBounds.left, dropBounds.top, dropBounds.right, dropBounds.bottom)
            } else if (!motion.selectionDragActive && !motion.running) motion.clearSelection()
            return
        }
        var first = Float.POSITIVE_INFINITY
        var last = Float.NEGATIVE_INFINITY
        for (index in 0 until bar.childCount) {
            val center = enabledTab(index)?.center() ?: continue
            first = minOf(first, center)
            last = maxOf(last, center)
        }
        motion.setSelectionTravelRange(first, last)
        motion.setSelection(bounds.left, bounds.top, bounds.right, bounds.bottom)
    }

    private fun endTouch() {
        pickup = null
        preview = null
        native?.clearPreview()
        stream = Stream.OUTSIDE
    }

    private fun abortTouch() {
        val pending = stream == Stream.NATIVE || stream == Stream.CANCEL_PENDING
        endTouch()
        stream = if (pending) Stream.CANCEL_PENDING else Stream.CANCELLED
        motion.cancelSelectionDrag()
        native?.scale(selected(), motion.progress)
    }

    fun cancelTouch() {
        if (stream != Stream.OUTSIDE) abortTouch()
        motion.reset()
        native?.close()
        translation.close()
    }

    override fun close() {
        if (closed) return
        closed = true
        cancelTouch()
        glass.onInteractionProgress = null
        motion.onInteractionOffset = null
        glass.setTabContent(null)
        highlight?.close()
    }
}
