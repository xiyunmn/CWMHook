package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.PopupWindow
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatusBarPopupTimingTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).apply {
        get().setTheme(android.R.style.Theme_Material_Light_NoActionBar)
    }.setup().visible()
    private val activity = controller.get()
    private val runtime = StatusBarRuntime({ true }, { true })
    private val popups = mutableListOf<PopupWindow>()
    private val gray = Color.rgb(127, 127, 127)

    @After fun tearDown() {
        popups.forEach { it.dismiss() }
        runtime.close()
        controller.pause().stop().destroy()
    }

    private fun ready() {
        activity.setContentView(FrameLayout(activity))
        activity.window.decorView.apply {
            measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layout(0, 0, 400, 800)
        }
        runtime.activityReady(activity, true)
        // Supply the non-edge-to-edge host content frame that WindowManager owns on device.
        val statusHeight = StatusBarWindowController.statusBarHeight(activity.window.decorView)
        activity.findViewById<View>(android.R.id.content).layout(0, statusHeight, 400, 800)
    }

    private fun popup(mask: Int = 0x80000000.toInt()): PopupWindow =
        PopupWindow(FrameLayout(activity).apply { setBackgroundColor(mask) }, -1, -1).also(popups::add)

    private fun show(popup: PopupWindow) {
        popup.showAtLocation(activity.window.decorView, Gravity.CENTER, 0, 0)
        runtime.popupShown(popup, activity.window.decorView)
    }

    private fun dismiss(popup: PopupWindow) {
        popup.dismiss()
        runtime.overlayDismissed(popup)
    }

    private fun popupFrame(popup: PopupWindow) {
        val content = popup.contentView
        val root = content.rootView
        val page = activity.findViewById<View>(android.R.id.content)
        root.measure(View.MeasureSpec.makeMeasureSpec(page.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(page.height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, page.width, page.height)
        // Robolectric's WindowManager does not give this separate popup its status-bar inset.
        // Supply its resolved clipping rect in root coordinates, as the real viewport does.
        val pagePosition = IntArray(2).also(page::getLocationOnScreen)
        val rootPosition = IntArray(2).also(root::getLocationOnScreen)
        val left = pagePosition[0] - rootPosition[0]
        val top = pagePosition[1] - rootPosition[1]
        shadowOf(content).setGlobalVisibleRect(Rect(left, top, left + page.width, top + page.height))
        val pageBounds = Rect(pagePosition[0], pagePosition[1], pagePosition[0] + page.width, pagePosition[1] + page.height)
        val decor = activity.window.decorView
        val decorPosition = IntArray(2).also(decor::getLocationOnScreen)
        val statusBounds = Rect(decorPosition[0], decorPosition[1], decorPosition[0] + decor.width,
            decorPosition[1] + StatusBarWindowController.statusBarHeight(decor))
        assertEquals("popup frame probe: shown=${content.isShown}, attached=${content.isAttachedToWindow}, " +
            "content=${content.width}x${content.height}, root=${root.width}x${root.height}, " +
            "page=$pageBounds, status=$statusBounds, rootPosition=${rootPosition.contentToString()}",
            (content.background as ColorDrawable).color, StatusBarMaskProbe(content).readWhenReady(pageBounds, statusBounds))
        // Until WindowManager dispatches attachment, content and decor can have distinct
        // floating observers in Robolectric. Exercise the observer where Runtime registered.
        content.viewTreeObserver.dispatchOnPreDraw()
        val sessionField = StatusBarRuntime::class.java.getDeclaredField("sessions").apply { isAccessible = true }
        val session = (sessionField.get(runtime) as Map<*, *>)[activity] as StatusBarSession
        assertNotEquals("the popup pre-draw must reach the runtime overlay stack", Color.TRANSPARENT, session.overlays.composite())
    }

    private fun statusPixel(): Int {
        val bitmap = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
        return try {
            activity.window.decorView.draw(Canvas(bitmap))
            bitmap.getPixel(10, 10)
        } finally { bitmap.recycle() }
    }

    @Test fun rapidShowsDismissedBeforeAnyPopupFrameNeverFlashTheStatusBand() {
        ready()
        val popup = popup()
        repeat(8) {
            show(popup)
            assertEquals("an unrendered show must not dim the owner", Color.WHITE, statusPixel())
            dismiss(popup)
            popup.contentView.viewTreeObserver.dispatchOnPreDraw()
            assertEquals("dismissed episode $it must not return in a later traversal", Color.WHITE, statusPixel())
        }
    }

    @Test fun maskStartsAtTheFirstRealPopupFrameAndDoesNotAccumulateOnFollowingFrames() {
        ready()
        val popup = popup()
        show(popup)
        assertEquals(Color.WHITE, statusPixel())
        popupFrame(popup)
        assertEquals(gray, statusPixel())
        repeat(4) { popup.contentView.viewTreeObserver.dispatchOnPreDraw(); assertEquals(gray, statusPixel()) }
        dismiss(popup)
        assertEquals(Color.WHITE, statusPixel())
    }

    @Test fun aDismissHookReturningAfterReentrantShowCannotRetireTheShowingPopup() {
        ready()
        val popup = popup()
        show(popup)
        popupFrame(popup)
        // State seen by the outer dismiss hook when OnDismiss reopened the same instance.
        runtime.overlayDismissed(popup)
        runtime.popupShown(popup, activity.window.decorView)
        assertEquals(gray, statusPixel())
    }

    @Test fun measuredContentReopenedInANewWindowWaitsForItsOwnFrame() {
        ready()
        val popup = popup()
        show(popup)
        popupFrame(popup)
        val content = popup.contentView
        val firstWindow = content.rootView
        val oldCallbacks = shadowOf(content).onAttachStateChangeListeners.toList()
        assertTrue(content.isLaidOut)
        dismiss(popup)
        show(popup)
        assertNotSame(firstWindow, content.rootView)
        assertTrue(content.width > 0 && content.height > 0)
        assertFalse(content.rootView.isLaidOut)
        assertEquals(Color.WHITE, statusPixel())
        popupFrame(popup)
        oldCallbacks.forEach { it.onViewDetachedFromWindow(content) }
        assertEquals(gray, statusPixel())
    }

    @Test fun aPreDrawWithoutResolvedWindowGeometryDoesNotInventAMask() {
        ready()
        val popup = popup()
        show(popup)
        popup.contentView.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(Color.WHITE, statusPixel())
        popupFrame(popup)
        assertEquals(gray, statusPixel())
    }

    @Test fun independentlyDrawnPopupsRestoreTheRemainingMaskWhenClosedOutOfOrder() {
        ready()
        val first = popup()
        val second = popup(0x88000000.toInt())
        show(first)
        popupFrame(first)
        show(second)
        assertEquals(gray, statusPixel())
        popupFrame(second)
        val combined = StatusBarComposition.over(0x88000000.toInt(), 0x80000000.toInt())
        assertEquals(StatusBarComposition.over(combined, Color.WHITE), statusPixel())
        dismiss(first)
        assertEquals(Color.rgb(119, 119, 119), statusPixel())
        dismiss(second)
        assertEquals(Color.WHITE, statusPixel())
    }

    @Test fun replacingAShowEpisodePreservesItsContributionUntilGeometryIsReady() {
        val stack = StatusBarOverlayStack()
        val source = Any()
        val old = stack.open(source, 0x80000000.toInt())
        val nested = stack.open(Any(), 0x77000000)
        val composite = stack.composite()
        val replacement = stack.open(source)
        assertFalse(stack.close(old))
        assertFalse(stack.update(old, Color.TRANSPARENT))
        assertEquals(composite, stack.composite())
        assertEquals(2, stack.size)
        stack.update(replacement, 0x88000000.toInt())
        stack.close(nested)
        assertEquals(0x88000000.toInt(), stack.composite())
        stack.close(replacement)
        assertEquals(Color.TRANSPARENT, stack.composite())
    }

    @Test fun anExplicitlyUnshadedReplacementClearsThePreviousMaskAtomically() {
        val stack = StatusBarOverlayStack()
        val source = Any()
        val old = stack.open(source, 0x80000000.toInt())
        stack.open(source, Color.TRANSPARENT)
        assertFalse(stack.close(old))
        assertEquals(Color.TRANSPARENT, stack.composite())
    }

    @Test fun anUnlaidRootDoesNotPredictAVisibleMaskFromItsBackground() {
        val root = FrameLayout(activity).apply { setBackgroundColor(0x88ff0000.toInt()); alpha = 0.5f }
        val probe = StatusBarMaskProbe(root)
        assertNull(probe.readWhenReady(Rect(0, 24, 400, 800), Rect(0, 0, 400, 24)))
    }
}
