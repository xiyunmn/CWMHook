package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import com.xiyunmn.cwmhook.host.CiweiMaoIds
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
class StatusBarReaderDrawerTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).apply {
        get().setTheme(android.R.style.Theme_Material_Light_NoActionBar)
    }.setup().visible()
    private val activity = controller.get()
    private val root = DrawerHost(activity)
    private val drawer = FrameLayout(activity)
    private val fill = View(activity).apply { tag = CiweiMaoIds.CATALOG_STATUS_FILL; setBackgroundColor(Color.WHITE) }
    private val title = View(activity).apply { tag = CiweiMaoIds.CATALOG_TITLE; setBackgroundColor(Color.WHITE) }

    init {
        drawer.addView(fill, FrameLayout.LayoutParams(-1, 24))
        drawer.addView(title, FrameLayout.LayoutParams(-1, 44).apply { topMargin = 24 })
        root.addView(drawer, FrameLayout.LayoutParams(300, -1))
        activity.setContentView(root)
        activity.window.decorView.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        activity.window.decorView.layout(0, 0, 400, 800)
    }
    @After fun tearDown() { controller.pause().stop().destroy() }

    @Test fun drawerUsesAppliedHeaderColorsAndNativeScrimWithoutScanningOnEverySlide() {
        var lookups = 0
        var body = Color.rgb(240, 230, 210)
        val resolver = StatusBarReaderDrawer(drawer, activity.window.decorView, { body }) { view, name ->
            lookups++
            view.findViewWithTag<View>(name)
        }
        repeat(120) { index ->
            val progress = index / 119f
            drawer.translationX = -300f * (1f - progress)
            val frame = requireNotNull(resolver.frame(progress))
            assertEquals(Color.WHITE, frame.catalogColor)
            assertEquals((153 * progress).toInt(), Color.alpha(frame.scrim))
        }
        assertEquals(2, lookups)
        assertEquals(0, resolver.frame(1f)!!.left)
        assertEquals(300, resolver.frame(1f)!!.right)
        fill.setBackgroundColor(Color.rgb(53, 53, 53))
        body = Color.rgb(44, 44, 44)
        val night = requireNotNull(resolver.frame(1f))
        assertEquals(Color.rgb(53, 53, 53), night.catalogColor)
        assertEquals(Color.rgb(44, 44, 44), night.bodyColor)
        assertEquals(2, lookups)
    }

    @Test fun aHiddenCutoutFillerUsesTheVisibleCatalogueTitleAndMissingBodyDoesNotGuess() {
        fill.visibility = View.GONE
        fill.setBackgroundColor(Color.RED)
        title.setBackgroundColor(Color.rgb(53, 53, 53))
        val resolver = StatusBarReaderDrawer(drawer, activity.window.decorView, { Color.BLACK }) { view, name -> view.findViewWithTag<View>(name) }
        assertEquals(Color.rgb(53, 53, 53), resolver.frame(1f)!!.catalogColor)
        val unavailable = StatusBarReaderDrawer(drawer, activity.window.decorView, { null }) { view, name -> view.findViewWithTag<View>(name) }
        assertNull(unavailable.frame(1f))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun fullscreenCatalogueNeverPaintsOverTitleButtonsDuringInsetChanges() {
        fill.visibility = View.GONE
        val source = StatusBarReaderDrawer(drawer, activity.window.decorView, { Color.WHITE }) { view, name ->
            view.findViewWithTag<View>(name)
        }
        val layer = StatusBarWindowController.ReaderDrawerDrawable().apply {
            setBounds(0, 0, 400, 24)
            bind(source)
        }
        val image = Bitmap.createBitmap(400, 24, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val initialTop = requireNotNull(source.frame(1f)?.titleTop)
        for (gap in listOf(0, 12, 24, 0)) {
            title.translationY = (gap - initialTop).toFloat()
            image.eraseColor(Color.MAGENTA)
            layer.draw(canvas)
            if (gap > 0) assertEquals(Color.WHITE, image.getPixel(80, gap - 1))
            if (gap < 24) assertEquals(Color.MAGENTA, image.getPixel(80, gap))
        }
        layer.release()
        image.recycle()
    }

    @Test fun liveFrameUsesTheScrimAlreadyResolvedByDrawerLayoutAndTheLatestPosition() {
        val resolver = StatusBarReaderDrawer(drawer, activity.window.decorView, { Color.WHITE }) { view, name ->
            view.findViewWithTag<View>(name)
        }
        root.mScrimOpacity = 0.25f
        drawer.offsetLeftAndRight(-150)
        // The layout has already moved to 50%, but computeScroll resolved its scrim before moving.
        val frame = requireNotNull(resolver.frame())
        assertEquals(-150, frame.left)
        assertEquals(150, frame.right)
        assertEquals((153 * 0.25f).toInt(), Color.alpha(frame.scrim))
        root.mScrimColor = 0x80402010.toInt()
        root.mScrimOpacity = 0.75f
        drawer.offsetLeftAndRight(100)
        val next = requireNotNull(resolver.frame())
        assertEquals(-50, next.left)
        assertEquals(250, next.right)
        assertEquals(0x60402010, next.scrim)
    }

    @Test fun reconciliationDistinguishesIdleClosureFromOpeningAndFirstLayoutRestoration() {
        val params = DrawerParams(300, -1)
        drawer.layoutParams = params
        assertTrue(StatusBarReaderDrawer.idleClosed(drawer))
        root.mDrawerState = 2
        drawer.visibility = View.INVISIBLE
        // The opening drawer remains offscreen until its first animation frame.
        assertFalse(StatusBarReaderDrawer.idleClosed(drawer))
        root.mDrawerState = 0
        params.onScreen = 1f
        // First-layout restoration sets onScreen directly without any drawer callbacks.
        assertFalse(StatusBarReaderDrawer.idleClosed(drawer))
        params.onScreen = 0f
        assertTrue(StatusBarReaderDrawer.idleClosed(drawer))
        drawer.layoutParams = FrameLayout.LayoutParams(300, -1)
        assertFalse(StatusBarReaderDrawer.idleClosed(drawer))
    }

    class DrawerHost(activity: Activity) : FrameLayout(activity) {
        @JvmField var mScrimColor: Int = 0x99000000.toInt()
        @JvmField var mScrimOpacity: Float = 0f
        @JvmField var mDrawerState: Int = 0
    }

    class DrawerParams(width: Int, height: Int) : FrameLayout.LayoutParams(width, height) {
        @JvmField var onScreen: Float = 0f
    }
}
