package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class StatusBarMaskProbeTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).apply {
        get().setTheme(android.R.style.Theme_Material_Light_NoActionBar)
    }.setup().visible()
    private val activity = controller.get()
    private val root = FrameLayout(activity)

    private fun layout() {
        activity.setContentView(root)
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 400, 800)
    }

    private fun page(): Rect {
        val xy = IntArray(2)
        root.getLocationOnScreen(xy)
        return Rect(xy[0], xy[1], xy[0] + root.width, xy[1] + root.height)
    }
    private fun probe(background: () -> android.graphics.drawable.Drawable? = { null }) =
        StatusBarMaskProbe(root, background) { it.tag as? String ?: "" }
    private fun read(probe: StatusBarMaskProbe): Int {
        val page = page()
        return probe.read(page, Rect(page.left, page.top - 24, page.right, page.top))
    }
    @After fun tearDown() { controller.pause().stop().destroy() }

    @Test fun fullPageRootAndPopupBackgroundMasksAreBothComposed() {
        root.setBackgroundColor(0x80000000.toInt())
        layout()
        assertEquals(0x80000000.toInt(), read(probe()))
        assertEquals(187, Color.alpha(read(probe { ColorDrawable(0x77000000) })))
    }

    @Test fun namedMaskAndAncestorOpacityAreReadLiveWithoutRediscovering() {
        val container = FrameLayout(activity).apply { alpha = 0.5f }
        val cover = View(activity).apply { tag = "backV"; setBackgroundColor(0x88000000.toInt()) }
        container.addView(cover, FrameLayout.LayoutParams(-1, -1))
        root.addView(container, FrameLayout.LayoutParams(-1, -1))
        layout()
        val probe = probe()
        assertEquals(68, Color.alpha(read(probe)))
        cover.alpha = 0.5f
        assertEquals(34, Color.alpha(read(probe)))
        container.visibility = View.GONE
        assertEquals(Color.TRANSPARENT, read(probe))
    }

    @Test fun nativeDimAndAnUnshadedOrLocalMenuDoNotInventAnotherMask() {
        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        activity.window.setDimAmount(0.6f)
        val panel = View(activity).apply { setBackgroundColor(Color.WHITE) }
        root.addView(panel, FrameLayout.LayoutParams(190, 200))
        layout()
        assertEquals(Color.TRANSPARENT, read(probe()))
        panel.tag = "cover"
        panel.setBackgroundColor(0x88000000.toInt())
        assertEquals(Color.TRANSPARENT, read(probe()))
    }

    @Test fun aMaskAlreadyCoveringTheStatusBandDoesNotDarkenItAgain() {
        root.setBackgroundColor(0x80000000.toInt())
        layout()
        val rectangle = page()
        val status = Rect(rectangle.left, rectangle.top, rectangle.right, rectangle.top + 24)
        rectangle.top += 24
        assertEquals(Color.TRANSPARENT, probe().read(rectangle, status))
    }
}
