package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.widget.FrameLayout
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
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
class StatusBarRuntimeTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).apply {
        get().setTheme(android.R.style.Theme_Material_Light_NoActionBar)
    }.setup().visible()
    private val activity = controller.get()
    private var enabled = true
    private val runtime = StatusBarRuntime({ enabled }, { true })
    @After fun tearDown() { runtime.close(); controller.pause().stop().destroy() }

    private fun ready() {
        activity.setContentView(FrameLayout(activity))
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 400, 800)
        runtime.activityReady(activity, true)
    }

    @Test fun configAppliesImmediatelyAndOldCallbacksCannotWriteAfterRetirement() {
        activity.window.statusBarColor = Color.MAGENTA
        ready()
        assertEquals(Color.WHITE, StatusBarTestDrawing.statusPixel(activity.window))
        enabled = false
        runtime.applyRuntimeConfig(activity)
        assertEquals(Color.MAGENTA, activity.window.statusBarColor)
        runtime.changed(activity)
        assertEquals(Color.MAGENTA, activity.window.statusBarColor)
        enabled = true
        runtime.applyRuntimeConfig(activity)
        runtime.activityReady(activity, true)
        assertEquals(Color.WHITE, StatusBarTestDrawing.statusPixel(activity.window))
        runtime.close()
        activity.window.statusBarColor = Color.GREEN
        runtime.themeChanged()
        runtime.activityReady(activity, true)
        assertEquals(Color.GREEN, activity.window.statusBarColor)
    }

    @Test fun nativeDimAndSelfManagedDialogsDoNotWriteTheirOwnersColor() {
        ready()
        val dialog = Dialog(activity).apply {
            setContentView(FrameLayout(activity))
            window!!.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window!!.setDimAmount(0.6f)
            show()
        }
        runtime.dialogShown(dialog)
        assertEquals(Color.WHITE, StatusBarTestDrawing.statusPixel(activity.window))
        runtime.overlayHidden(dialog)
        ModuleSystemBarWindows.mark(dialog.window)
        dialog.window!!.statusBarColor = Color.BLUE
        runtime.dialogShown(dialog)
        runtime.themeChanged()
        assertEquals(Color.BLUE, dialog.window!!.statusBarColor)
        assertEquals(Color.WHITE, StatusBarTestDrawing.statusPixel(activity.window))
        dialog.dismiss()
        runtime.overlayDismissed(dialog)
    }

    @Test fun floatingActivityKeepsItsOwnWindowPropertiesAndNeverBecomesAnOrdinaryPage() {
        ready()
        val floatingController = Robolectric.buildActivity(Activity::class.java).apply {
            get().setTheme(android.R.style.Theme_Material_Light_Dialog)
        }.setup().visible()
        val floating = floatingController.get()
        floating.window.statusBarColor = Color.CYAN
        val flags = floating.window.attributes.flags
        runtime.activityReady(floating, true)
        assertEquals(Color.CYAN, floating.window.statusBarColor)
        assertEquals(flags, floating.window.attributes.flags)
        floatingController.pause().stop().destroy()
        runtime.activityDestroyed(floating)
    }

    @Test fun frameCalibrationRequiresActualTraversalsAndRejectsSupersededRequests() {
        ready()
        val root = activity.window.decorView
        val scheduler = StatusBarFrameScheduler(root)
        var old = 0
        var latest = 0
        scheduler.schedule({ true }) { old++ }
        scheduler.schedule({ true }) { latest++ }
        assertEquals(0, latest)
        root.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(0, old)
        assertEquals(1, latest)
        repeat(5) { root.viewTreeObserver.dispatchOnPreDraw() }
        assertEquals(1, latest)
        scheduler.schedule({ false }) { latest++ }
        repeat(3) { root.viewTreeObserver.dispatchOnPreDraw() }
        assertEquals(1, latest)
        scheduler.close()
    }
}
