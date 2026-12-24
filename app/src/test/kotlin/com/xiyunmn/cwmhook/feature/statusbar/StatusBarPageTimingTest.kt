package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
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
@Suppress("DEPRECATION")
class StatusBarPageTimingTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).apply {
        get().setTheme(android.R.style.Theme_Material_Light_NoActionBar)
    }.setup().visible()
    private val activity = controller.get()
    private val decor = activity.window.decorView
    private var pageDraws = 0
    private val root = object : FrameLayout(activity) {
        override fun draw(canvas: Canvas) { pageDraws++; super.draw(canvas) }
    }.apply { setBackgroundColor(Color.WHITE) }
    private val title = View(activity).apply { setBackgroundColor(Color.TRANSPARENT) }
    private var session: StatusBarSession? = null

    @After fun tearDown() { session?.close(); controller.pause().stop().destroy() }

    private fun layout() {
        activity.setContentView(root)
        decor.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 400, 800)
    }

    private fun start(scene: () -> StatusBarSceneResolver.Scene, skin: () -> String = { "yellow" }): StatusBarSession =
        StatusBarSession(activity, { true }, { scene() }, { skin() }).also {
            session = it
            it.setActive(true)
            it.refresh(calibrate = false)
        }

    @Test fun resolvedSolidTitleAppliesBeforeItsFirstLayout() {
        title.setBackgroundColor(Color.GREEN)
        root.addView(title, FrameLayout.LayoutParams(-1, 44))
        activity.setContentView(root)
        assertEquals(0, title.width)
        val scene = StatusBarSceneResolver.Scene("main-tab:store", title, root)
        start({ scene })
        assertEquals(Color.GREEN, StatusBarTestDrawing.statusPixel(activity.window))
        assertEquals(0, pageDraws)
    }

    @Test fun newSkinAndFirstTabAttachmentDoNotInsertFallbackBetweenValidColors() {
        title.setBackgroundColor(Color.BLUE)
        root.addView(title, FrameLayout.LayoutParams(-1, 44))
        layout()
        var scene = StatusBarSceneResolver.Scene("main-tab:shelf", title, root)
        var skin = "yellow"
        val session = start({ scene }, { skin })
        assertEquals(Color.BLUE, StatusBarTestDrawing.statusPixel(activity.window))
        skin = "green"
        scene = StatusBarSceneResolver.Scene("main-tab:store", null, root)
        session.refresh()
        assertEquals(Color.BLUE, StatusBarTestDrawing.statusPixel(activity.window))
        val store = View(activity).apply { setBackgroundColor(Color.GREEN) }
        root.addView(store, FrameLayout.LayoutParams(-1, 44))
        scene = scene.copy(target = store)
        decor.viewTreeObserver.dispatchOnGlobalLayout()
        decor.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(Color.GREEN, StatusBarTestDrawing.statusPixel(activity.window))
        // A later unavailable target uses this scene's own successful color.
        scene = scene.copy(target = null)
        session.refresh(calibrate = false)
        assertEquals(Color.GREEN, StatusBarTestDrawing.statusPixel(activity.window))
    }

    @Test fun profileImageLoadAndReloadUpdateOnTheFirstDrawWithoutSamplingRefreshContainer() {
        val image = ImageView(activity)
        root.addView(image, FrameLayout.LayoutParams(-1, 200))
        root.addView(title, FrameLayout.LayoutParams(-1, 44))
        layout()
        val scene = StatusBarSceneResolver.Scene("author|profile", title, root, backingImage = image)
        start({ scene })
        assertNull(StatusBarSceneResolver.sample(scene))
        image.setImageDrawable(ColorDrawable(Color.rgb(40, 70, 100)))
        decor.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(Color.rgb(40, 70, 100), StatusBarTestDrawing.statusPixel(activity.window))
        // XListView moves its header down, then Glide clears/replaces the image on refresh.
        image.translationY = 100f
        image.setImageDrawable(null)
        decor.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(Color.rgb(40, 70, 100), StatusBarTestDrawing.statusPixel(activity.window))
        image.setImageDrawable(ColorDrawable(Color.rgb(80, 110, 140)))
        decor.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(Color.rgb(80, 110, 140), StatusBarTestDrawing.statusPixel(activity.window))
        assertEquals(0, pageDraws)
        title.setBackgroundColor(Color.rgb(34, 34, 34))
        decor.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(Color.rgb(34, 34, 34), StatusBarTestDrawing.statusPixel(activity.window))
    }

    @Test fun localMineBackgroundIgnoresViewportAndAnimatedChildren() {
        var childDraws = 0
        val header = FrameLayout(activity).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(60, 67, 75), Color.rgb(60, 67, 75)))
        }
        header.addView(object : View(activity) {
            override fun draw(canvas: Canvas) { childDraws++; canvas.drawColor(Color.WHITE) }
        }, FrameLayout.LayoutParams(-1, -1))
        root.addView(header, FrameLayout.LayoutParams(-1, 200))
        layout()
        val scene = StatusBarSceneResolver.Scene("main-tab:mine", header, root, localHeader = true)
        start({ scene })
        header.translationY = -180f
        repeat(30) {
            header.invalidate()
            decor.viewTreeObserver.dispatchOnPreDraw()
        }
        assertEquals(Color.rgb(60, 67, 75), StatusBarTestDrawing.statusPixel(activity.window))
        assertEquals(0, pageDraws)
        assertEquals(0, childDraws)
    }

    @Test fun animatedTitleChildDoesNotTriggerRepeatedSoftwareSamples() {
        var draws = 0
        val header = object : View(activity) {
            override fun draw(canvas: Canvas) { draws++; canvas.drawColor(Color.CYAN) }
        }
        root.addView(header, FrameLayout.LayoutParams(-1, 200))
        layout()
        val scene = StatusBarSceneResolver.Scene("book|detail", header, root)
        start({ scene })
        assertEquals(1, draws)
        repeat(60) { header.invalidate(); decor.viewTreeObserver.dispatchOnPreDraw() }
        assertEquals(1, draws)
        assertEquals(Color.CYAN, StatusBarTestDrawing.statusPixel(activity.window))
    }

    @Test fun repeatedTabTransactionsNeverBorrowTheOutgoingTitleAndCommitOnTheFirstReadyDraw() {
        val store = FrameLayout(activity).apply { setBackgroundColor(Color.BLUE) }
        store.addView(View(activity).apply { tag = "toplay"; setBackgroundColor(Color.BLUE) }, FrameLayout.LayoutParams(-1, 44))
        // Same ID name as the rank toolbar, but this is the store's horizontal label container.
        store.addView(View(activity).apply { tag = "titleLay"; setBackgroundColor(Color.MAGENTA) }, FrameLayout.LayoutParams(-1, 44))
        val rank = FrameLayout(activity).apply { setBackgroundColor(Color.rgb(53, 53, 53)) }
        rank.addView(View(activity).apply { tag = "titleLay"; setBackgroundColor(0xf2222222.toInt()) }, FrameLayout.LayoutParams(-1, 44))
        root.addView(store, FrameLayout.LayoutParams(-1, -1))
        layout()
        var selected = 0
        var attached: View? = store
        val find: (View, String) -> View? = { parent, tag -> parent.findViewWithTag(tag) }
        val session = start({ StatusBarSceneResolver.mainTabScene(root, selected, attached, find) })
        val rankColor = StatusBarComposition.over(0xf2222222.toInt(), Color.rgb(53, 53, 53))
        var previous = Color.BLUE
        repeat(8) { turn ->
            selected = if (turn % 2 == 0) 1 else 0
            attached = null
            // RadioGroup has changed; FragmentTabHost's asynchronous transaction is pending.
            session.refresh()
            assertEquals(previous, StatusBarTestDrawing.statusPixel(activity.window))
            val pending = StatusBarSceneResolver.mainTabScene(root, selected, null, find)
            assertNull(pending.target)
            assertFalse(pending.ready)
            val incoming = if (selected == 1) rank else store
            root.removeAllViews()
            root.addView(incoming, FrameLayout.LayoutParams(-1, -1))
            attached = incoming
            incoming.alpha = 0f
            session.refresh(calibrate = false)
            assertEquals(previous, StatusBarTestDrawing.statusPixel(activity.window))
            // Fragment.performResume finishes the host skin, then the new root becomes visible.
            incoming.alpha = 1f
            decor.viewTreeObserver.dispatchOnGlobalLayout()
            decor.viewTreeObserver.dispatchOnPreDraw()
            previous = if (selected == 1) rankColor else Color.BLUE
            assertEquals("first visible frame $turn", previous, StatusBarTestDrawing.statusPixel(activity.window))
        }
        assertEquals(0, pageDraws)
    }

    @Test fun translucentRankTitleComposesBeforeLayoutWithoutDrawingPagerOrSiblingPages() {
        var pagerDraws = 0
        val rank = FrameLayout(activity).apply { setBackgroundColor(Color.rgb(53, 53, 53)) }
        val rankTitle = View(activity).apply { setBackgroundColor(0xf2222222.toInt()) }
        rank.addView(rankTitle, FrameLayout.LayoutParams(-1, 44))
        rank.addView(object : View(activity) {
            override fun draw(canvas: Canvas) { pagerDraws++; error("must not draw off-target content") }
        }, FrameLayout.LayoutParams(-1, -1))
        root.addView(rank, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(root)
        val scene = StatusBarSceneResolver.Scene("main-tab:rank", rankTitle, rank)
        assertEquals(0, rankTitle.width)
        assertEquals(StatusBarComposition.over(0xf2222222.toInt(), Color.rgb(53, 53, 53)), StatusBarSceneResolver.sample(scene))
        assertEquals(0, pagerDraws)
        assertEquals(0, pageDraws)
    }

    @Test fun unchangedTitleDoesNotResampleWhenLayoutRequestsAndChildScrollKeepChanging() {
        title.setBackgroundColor(Color.BLUE)
        root.addView(title, FrameLayout.LayoutParams(-1, 44))
        layout()
        var resolutions = 0
        start({ resolutions++; StatusBarSceneResolver.Scene("main-tab:store", title, root) })
        val before = resolutions
        repeat(100) { step ->
            title.requestLayout()
            root.scrollTo(step, step)
            decor.viewTreeObserver.dispatchOnPreDraw()
        }
        assertEquals(before, resolutions)
        assertEquals(Color.BLUE, StatusBarTestDrawing.statusPixel(activity.window))
    }
}
