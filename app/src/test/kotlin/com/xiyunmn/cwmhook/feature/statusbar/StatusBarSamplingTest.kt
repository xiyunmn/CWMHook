package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatusBarSamplingTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).apply {
        get().setTheme(android.R.style.Theme_Material_Light_NoActionBar)
    }.setup().visible()
    private val activity = controller.get()
    @After fun tearDown() { controller.pause().stop().destroy() }
    private fun layout(root: View) {
        activity.setContentView(root)
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 400, 800)
    }

    @Test fun aScrollCallbackFiredBySoftwareDrawingCannotStartAnotherSample() {
        val sampler = StatusBarRenderedColorSampler(32, 3)
        val root = FrameLayout(activity).apply { setBackgroundColor(Color.WHITE) }
        var callbacks = 0
        var nestedResult: Int? = Color.RED
        val scroll = object : ScrollView(activity) {
            override fun computeScroll() {
                super.computeScroll()
                callbacks++
                // Keep an unfixed implementation bounded while reproducing the host callback.
                if (callbacks <= 5) nestedResult = sampler.sample(root, 1)
            }
        }
        scroll.addView(View(activity), FrameLayout.LayoutParams(400, 1200))
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        layout(root)
        callbacks = 0
        sampler.sample(root, 1)
        assertEquals(1, callbacks)
        assertNull(nestedResult)
        assertFalse(StatusBarSamplingGuard.active)
    }

    @Test fun collapsedDetailColorDoesNotDrawThePageOrTriggerItsScrollCallbacks() {
        var pageDraws = 0
        val root = object : FrameLayout(activity) {
            override fun draw(canvas: Canvas) { pageDraws++; super.draw(canvas) }
        }
        val title = View(activity).apply { setBackgroundColor(Color.rgb(53, 53, 53)) }
        root.addView(title, FrameLayout.LayoutParams(-1, 44))
        layout(root)
        val scene = StatusBarSceneResolver.Scene("${CiweiMaoClasses.BOOK_DETAIL_ACTIVITY}|detail", title, root)
        repeat(200) { assertEquals(Color.rgb(53, 53, 53), StatusBarSceneResolver.sample(scene)) }
        assertEquals(0, pageDraws)
    }

    @Test fun nonSolidDetailHeaderIsSampledWithoutDrawingItsScrollAncestor() {
        var pageDraws = 0
        var headerDraws = 0
        val root = object : FrameLayout(activity) {
            override fun draw(canvas: Canvas) { pageDraws++; super.draw(canvas) }
        }
        val header = object : View(activity) {
            override fun draw(canvas: Canvas) { headerDraws++; canvas.drawColor(Color.rgb(80, 100, 120)) }
        }
        root.addView(header, FrameLayout.LayoutParams(-1, 200))
        layout(root)
        val scene = StatusBarSceneResolver.Scene("${CiweiMaoClasses.BOOK_DETAIL_ACTIVITY}|detail", header, root)
        assertEquals(Color.rgb(80, 100, 120), StatusBarSceneResolver.sample(scene))
        assertEquals(0, pageDraws)
        assertEquals(1, headerDraws)
    }

    @Test fun samplingGuardIsReleasedEvenWhenAHostDrawThrows() {
        val view = object : View(activity) {
            override fun draw(canvas: Canvas) { error("host draw failure") }
        }
        view.layout(0, 0, 100, 100)
        assertTrue(runCatching { StatusBarRenderedColorSampler(32, 3).sample(view, 1) }.isFailure)
        assertFalse(StatusBarSamplingGuard.active)
    }
}
