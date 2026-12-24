package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.WindowManager
import android.widget.FrameLayout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@Suppress("DEPRECATION")
class StatusBarWindowControllerTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).apply {
        get().setTheme(android.R.style.Theme_Material_Light_NoActionBar)
    }.setup().visible()
    private val activity = controller.get()
    private val window = activity.window
    private val root = FrameLayout(activity).apply { setPadding(2, 3, 4, 5); setBackgroundColor(Color.rgb(240, 230, 210)) }
    private val renderer = StatusBarWindowController(window)

    init {
        activity.setContentView(root)
        window.decorView.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        window.decorView.layout(0, 0, 400, 800)
    }
    @After fun tearDown() { renderer.close(); controller.pause().stop().destroy() }

    private fun dispatchInsetsToChildren() {
        window.decorView.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onProgress(insets: WindowInsets, runningAnimations: MutableList<WindowInsetsAnimation>) = insets
        })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun normalRenderingPreservesContentBoundsAndNavigationAndRestoresOwnedValues() {
        val before = listOf(root.left, root.top, root.right, root.bottom, root.paddingTop, root.paddingBottom)
        window.statusBarColor = Color.MAGENTA
        window.navigationBarColor = Color.CYAN
        val flags = window.attributes.flags
        renderer.render(StatusBarSurface.Solid(Color.WHITE))
        renderer.setMask(0x88000000.toInt())
        assertEquals(Color.TRANSPARENT, window.statusBarColor)
        assertEquals(Color.rgb(119, 119, 119), StatusBarTestDrawing.statusPixel(window))
        assertEquals(Color.CYAN, window.navigationBarColor)
        assertEquals(before, listOf(root.left, root.top, root.right, root.bottom, root.paddingTop, root.paddingBottom))
        renderer.close()
        assertEquals(Color.MAGENTA, window.statusBarColor)
        assertEquals(flags, window.attributes.flags)
        assertEquals(Color.CYAN, window.navigationBarColor)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun rapidPopupMasksOnlyRepaintTheSameStripAndKeepWindowColorAndContentGeometryStable() {
        renderer.render(StatusBarSurface.Solid(Color.WHITE))
        val layer = requireNotNull(StatusBarTestDrawing.statusLayer(window))
        val before = listOf(root.left, root.top, root.right, root.bottom, root.paddingTop, root.paddingBottom)
        val flags = window.attributes.flags
        repeat(30) { index ->
            val mask = if (index % 2 == 0) 0x88000000.toInt() else Color.TRANSPARENT
            renderer.setMask(mask)
            assertEquals(Color.TRANSPARENT, window.statusBarColor)
            assertSame(layer, StatusBarTestDrawing.statusLayer(window))
            assertEquals(StatusBarComposition.over(mask, Color.WHITE), StatusBarTestDrawing.statusPixel(window))
            assertEquals(flags, window.attributes.flags)
            assertEquals(before, listOf(root.left, root.top, root.right, root.bottom, root.paddingTop, root.paddingBottom))
        }
        renderer.render(StatusBarSurface.Solid(Color.CYAN))
        assertSame(layer, StatusBarTestDrawing.statusLayer(window))
        assertEquals(Color.CYAN, StatusBarTestDrawing.statusPixel(window))
        renderer.close()
        assertNull(StatusBarTestDrawing.statusLayer(window))
    }

    @Test fun hostChangesMadeAfterTheModuleWritesAreNotUndoneOnDisable() {
        renderer.render(StatusBarSurface.Solid(Color.WHITE))
        window.statusBarColor = Color.GREEN
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        renderer.setMask(0x88000000.toInt())
        assertEquals(Color.GREEN, window.statusBarColor)
        renderer.close()
        assertEquals(Color.GREEN, window.statusBarColor)
        assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
    }

    @Test fun readerRapidReopenRejectsOldCleanupAndNeverReplacesHostInsetsCallback() {
        var hostPreparations = 0
        window.decorView.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onPrepare(animation: WindowInsetsAnimation) { hostPreparations++ }
            override fun onProgress(insets: WindowInsets, runningAnimations: MutableList<WindowInsetsAnimation>) = insets
        })
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        val flags = window.attributes.flags
        val legacy = window.decorView.systemUiVisibility
        window.statusBarColor = Color.BLACK
        renderer.render(StatusBarSurface.Solid(Color.WHITE, reader = true))
        renderer.hideReader()
        val oldAnimation = WindowInsetsAnimation(WindowInsets.Type.statusBars(), null, 100)
        window.decorView.dispatchWindowInsetsAnimationPrepare(oldAnimation)
        assertEquals(1, hostPreparations)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        renderer.render(StatusBarSurface.Solid(Color.rgb(53, 53, 53), reader = true))
        window.decorView.dispatchWindowInsetsAnimationEnd(oldAnimation)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(Color.rgb(53, 53, 53), window.statusBarColor)
        assertEquals(flags, window.attributes.flags)
        assertEquals(legacy, window.decorView.systemUiVisibility)
    }

    @Test
    @Config(sdk = [26])
    fun readerFallbackOnOlderAndroidIsCancelledByClose() {
        window.statusBarColor = Color.BLACK
        renderer.render(StatusBarSurface.Solid(Color.WHITE, reader = true))
        renderer.hideReader()
        renderer.close()
        window.statusBarColor = Color.RED
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(Color.RED, window.statusBarColor)
    }

    @Test fun readerObserverSurvivesTheInsetsTraversalAndIsRemovedOnTheNextMainTask() {
        dispatchInsetsToChildren()
        val decor = window.decorView as ViewGroup
        renderer.render(StatusBarSurface.Solid(Color.WHITE, reader = true))
        renderer.hideReader(Color.YELLOW)
        val observer = (0 until decor.childCount).map(decor::getChildAt)
            .single { it.tag == "cwmhook_status_bar_insets_observer" }
        var laterChildEnds = 0
        val laterChild = View(activity).apply {
            setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                override fun onProgress(insets: WindowInsets, runningAnimations: MutableList<WindowInsetsAnimation>) = insets
                override fun onEnd(animation: WindowInsetsAnimation) { laterChildEnds++ }
            })
        }
        decor.addView(laterChild, ViewGroup.LayoutParams(0, 0))
        val count = decor.childCount
        val animation = WindowInsetsAnimation(WindowInsets.Type.statusBars(), null, 100)
        decor.dispatchWindowInsetsAnimationPrepare(animation)
        decor.dispatchWindowInsetsAnimationEnd(animation)
        assertEquals(1, laterChildEnds)
        assertEquals(count, decor.childCount)
        assertSame(decor, observer.parent)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(observer.parent)
        decor.removeView(laterChild)
    }

    @Test fun queuedMenuCleanupCannotRemoveTheNewCatalogueSurface() {
        dispatchInsetsToChildren()
        window.statusBarColor = Color.BLACK
        renderer.render(StatusBarSurface.Solid(Color.WHITE, reader = true))
        renderer.hideReader(Color.YELLOW)
        val animation = WindowInsetsAnimation(WindowInsets.Type.statusBars(), null, 100)
        window.decorView.dispatchWindowInsetsAnimationPrepare(animation)
        window.decorView.dispatchWindowInsetsAnimationEnd(animation)
        renderer.render(StatusBarSurface.ReaderDrawer(0, 300, Color.WHITE, Color.YELLOW, 0x99000000.toInt()))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(Color.TRANSPARENT, window.statusBarColor)
    }

    @Test fun closingReaderMenuDoesNotDrawTheReaderContents() {
        var draws = 0
        val reader = object : View(activity) {
            override fun draw(canvas: Canvas) { draws++; super.draw(canvas) }
        }
        root.addView(reader, FrameLayout.LayoutParams(400, 800))
        renderer.render(StatusBarSurface.Solid(Color.WHITE, reader = true))
        renderer.hideReader(Color.rgb(44, 44, 44))
        assertEquals(0, draws)
        assertEquals(Color.rgb(44, 44, 44), window.statusBarColor)
    }

    @Test fun catalogueCloseKeepsItsTransparentWindowAndRestoresOnHiddenInsetsWithoutWaitingForTimeout() {
        dispatchInsetsToChildren()
        window.statusBarColor = Color.MAGENTA
        renderer.render(StatusBarSurface.ReaderDrawer(0, 300, Color.WHITE, Color.YELLOW, 0x99000000.toInt()))
        renderer.hideReader()
        assertEquals(Color.TRANSPARENT, window.statusBarColor)
        val decor = window.decorView as ViewGroup
        val observer = (0 until decor.childCount).map(decor::getChildAt)
            .single { it.tag == "cwmhook_status_bar_insets_observer" }
        observer.dispatchApplyWindowInsets(WindowInsets.Builder().setVisible(WindowInsets.Type.statusBars(), false).build())
        assertSame(decor, observer.parent)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(observer.parent)
        assertEquals(Color.MAGENTA, window.statusBarColor)
    }

    @Test fun hiddenInsetsDoNotRemoveCatalogueSurfaceDuringAnActiveStatusBarAnimation() {
        dispatchInsetsToChildren()
        renderer.render(StatusBarSurface.ReaderDrawer(0, 300, Color.WHITE, Color.YELLOW, 0x99000000.toInt()))
        renderer.hideReader()
        val decor = window.decorView as ViewGroup
        val observer = (0 until decor.childCount).map(decor::getChildAt)
            .single { it.tag == "cwmhook_status_bar_insets_observer" }
        observer.dispatchApplyWindowInsets(WindowInsets.Builder().setVisible(WindowInsets.Type.statusBars(), false).build())
        val animation = WindowInsetsAnimation(WindowInsets.Type.statusBars(), null, 100)
        decor.dispatchWindowInsetsAnimationPrepare(animation)
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(decor, observer.parent)
        decor.dispatchWindowInsetsAnimationEnd(animation)
        assertSame(decor, observer.parent)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(observer.parent)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun liveCatalogueReadsGeometryAtDrawTimeAndDoesNotScheduleAnotherDrawFromDrawing() {
        val host = StatusBarReaderDrawerTest.DrawerHost(activity)
        val drawer = FrameLayout(activity).apply { setBackgroundColor(Color.WHITE) }
        host.addView(drawer, FrameLayout.LayoutParams(300, -1))
        root.addView(host, FrameLayout.LayoutParams(-1, -1))
        window.decorView.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        window.decorView.layout(0, 0, 400, 800)
        val resolver = StatusBarReaderDrawer(drawer, window.decorView, { Color.YELLOW }) { _, _ -> null }
        val drawable = StatusBarWindowController.ReaderDrawerDrawable().apply {
            setBounds(0, 0, 400, 24)
            bind(resolver)
        }
        var invalidations = 0
        drawable.callback = object : Drawable.Callback {
            override fun invalidateDrawable(who: Drawable) { invalidations++ }
            override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) { fail("draw must not schedule tasks") }
            override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
        }
        // No update/bind between movement and draw: a pre-draw snapshot would paint the old edge.
        drawer.offsetLeftAndRight(-150)
        host.mScrimOpacity = 0.25f
        val bitmap = Bitmap.createBitmap(400, 24, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.draw(canvas)
        val right = requireNotNull(resolver.frame()).right
        assertEquals(Color.WHITE, bitmap.getPixel(right - 1, 5))
        assertEquals(StatusBarComposition.over(0x26000000, Color.YELLOW), bitmap.getPixel(right + 1, 5))
        drawer.offsetLeftAndRight(100)
        host.mScrimOpacity = 0.75f
        drawable.draw(canvas)
        assertEquals(Color.WHITE, bitmap.getPixel(right + 80, 5))
        assertEquals(0, invalidations)
        drawable.release()
        bitmap.recycle()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun overlayRegisteredBeforeLayoutCoversTheInitialAndResizedWindow() {
        val decor = window.decorView
        decor.layout(0, 0, 0, 800)
        renderer.render(StatusBarSurface.Image(ColorDrawable(Color.RED)))
        fun layoutAndRead(width: Int): Int {
            decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, width, 800)
            val bitmap = Bitmap.createBitmap(width, 800, Bitmap.Config.ARGB_8888)
            decor.draw(Canvas(bitmap))
            val pixel = bitmap.getPixel(width - 10, 5)
            bitmap.recycle()
            return pixel
        }
        assertEquals(Color.RED, layoutAndRead(400))
        assertEquals(Color.RED, layoutAndRead(600))
        renderer.close()
        assertNotEquals(Color.RED, layoutAndRead(700))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun catalogueStripFollowsTheDrawerPositionAndKeepsTheBodyScrimOutsideIt() {
        val drawable = StatusBarWindowController.ReaderDrawerDrawable().apply {
            setBounds(0, 0, 400, 24)
            update(StatusBarSurface.ReaderDrawer(-150, 150, Color.WHITE, Color.rgb(240, 230, 210), 0x4c000000))
        }
        val bitmap = Bitmap.createBitmap(400, 24, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.draw(canvas)
        assertEquals(Color.WHITE, bitmap.getPixel(149, 5))
        assertEquals(StatusBarComposition.over(0x4c000000, Color.rgb(240, 230, 210)), bitmap.getPixel(151, 5))
        drawable.update(StatusBarSurface.ReaderDrawer(0, 300, Color.rgb(53, 53, 53), Color.rgb(44, 44, 44), 0x99000000.toInt()))
        drawable.draw(canvas)
        assertEquals(Color.rgb(53, 53, 53), bitmap.getPixel(250, 5))
        assertEquals(Color.rgb(18, 18, 18), bitmap.getPixel(350, 5))
        bitmap.recycle()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun imageSurfaceRetainsItsPixelsWhenMaskedAndHeroUsesOneScale() {
        val bitmap = Bitmap.createBitmap(20, 224, Bitmap.Config.ARGB_8888)
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) bitmap.setPixel(x, y, Color.rgb(y, x * 10, 100))
        val header = StatusBarBookDetailHeroController.ExpandedHeroDrawable(bitmap, 224, 0)
        val body = StatusBarBookDetailHeroController.ExpandedHeroDrawable(bitmap, 224, 24)
        val layer = StatusBarWindowController.SurfaceDrawable().apply {
            update(header, Color.TRANSPARENT, 0x80000000.toInt())
            setBounds(0, 0, 20, 24)
        }
        val output = Bitmap.createBitmap(20, 224, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        layer.draw(canvas)
        body.setBounds(0, 24, 20, 224)
        body.draw(canvas)
        assertEquals(24, Color.red(output.getPixel(5, 24)))
        assertTrue(Color.red(output.getPixel(5, 20)) in 9..11)
        assertNotEquals(output.getPixel(2, 10), output.getPixel(17, 10))
        layer.update(header, Color.TRANSPARENT, Color.TRANSPARENT)
        layer.draw(canvas)
        assertEquals(23, Color.red(output.getPixel(5, 23)))
        layer.release()
        bitmap.recycle()
        output.recycle()
    }
}
