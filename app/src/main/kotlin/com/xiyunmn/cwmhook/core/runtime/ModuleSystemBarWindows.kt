package com.xiyunmn.cwmhook.core.runtime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams as WindowParams
import android.widget.FrameLayout
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import java.util.WeakHashMap

/** Module pages render their own system bars. Shared metadata, without hooks or UI ownership. */
object ModuleSystemBarWindows {
    private val windows = WeakHashMap<Window, Boolean>()

    fun mark(window: Window?) {
        if (window != null) synchronized(windows) { windows[window] = true }
    }

    fun contains(window: Window): Boolean = synchronized(windows) { windows[window] == true }
}

/** Full-screen module dialogs own their insets independently of the underlying Activity. */
internal class ModuleSystemBarFrame(context: Context) : FrameLayout(context) {
    private val statusFill = Paint()

    init {
        setWillNotDraw(false)
    }

    @Suppress("DEPRECATION")
    fun configure(window: Window, titleColor: Int, footerColor: Int) {
        statusFill.color = titleColor
        setBackgroundColor(footerColor)
        invalidate()

        window.setLayout(MATCH_PARENT, MATCH_PARENT)
        window.clearFlags(
            WindowParams.FLAG_DIM_BEHIND or WindowParams.FLAG_TRANSLUCENT_STATUS or
                WindowParams.FLAG_TRANSLUCENT_NAVIGATION,
        )
        window.addFlags(WindowParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.navigationBarDividerColor = Color.TRANSPARENT
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        val darkStatusIcons = HostSkinPalette.readableTextOn(titleColor) == Color.BLACK
        val darkNavigationIcons = HostSkinPalette.readableTextOn(footerColor) == Color.BLACK
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.setSoftInputMode(WindowParams.SOFT_INPUT_ADJUST_NOTHING)
            val status = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            val navigation = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            var appearance = 0
            if (darkStatusIcons) appearance = appearance or status
            if (darkNavigationIcons) appearance = appearance or navigation
            window.insetsController?.setSystemBarsAppearance(appearance, status or navigation)
        } else {
            window.setSoftInputMode(WindowParams.SOFT_INPUT_ADJUST_RESIZE)
            val decor = window.decorView
            val iconMask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            var flags = (decor.systemUiVisibility and iconMask.inv()) or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            if (darkStatusIcons) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (darkNavigationIcons) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            decor.systemUiVisibility = flags
        }
        requestApplyInsets()
    }

    @Suppress("DEPRECATION")
    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // getInsets takes the maximum on each edge, including where the IME covers navigation.
            val safe = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
            )
            setPadding(safe.left, safe.top, safe.right, safe.bottom)
        } else {
            // With adjustResize, the legacy system window insets already include the visible IME.
            val cutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) insets.displayCutout else null
            setPadding(
                maxOf(insets.systemWindowInsetLeft, cutout?.safeInsetLeft ?: 0),
                maxOf(insets.systemWindowInsetTop, cutout?.safeInsetTop ?: 0),
                maxOf(insets.systemWindowInsetRight, cutout?.safeInsetRight ?: 0),
                maxOf(insets.systemWindowInsetBottom, cutout?.safeInsetBottom ?: 0),
            )
        }
        return insets
    }

    override fun onDraw(canvas: Canvas) {
        // The frame background extends the footer behind bottom and side navigation bars.
        canvas.drawRect(0f, 0f, width.toFloat(), paddingTop.toFloat(), statusFill)
    }
}
