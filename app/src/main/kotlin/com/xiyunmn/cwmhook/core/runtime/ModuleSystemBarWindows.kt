package com.xiyunmn.cwmhook.core.runtime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams as WindowParams
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.DialogWindowProvider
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
internal class ModuleSystemBarFrame(
    context: Context,
    private val applyInsetsPadding: Boolean = true,
) : FrameLayout(context), DialogWindowProvider {
    override lateinit var window: Window
        private set
    // COUI 的根浮层铺满整个窗口，只有页面内容使用这组安全边距。
    var contentInsets by mutableStateOf(Rect())
        private set
    private val statusFill = Paint()
    private var configured = false
    private var transparent = false
    private var darkStatusIcons = false
    private var darkNavigationIcons = false
    internal var backGesture: ((MotionEvent) -> Boolean)? = null
    internal var backFinishing = false
    internal var verticalBack: ((Float) -> Unit)? = null
    private var trackingBack = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (backFinishing) return true
        val gesture = backGesture ?: return super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) trackingBack = false
        val handled = gesture(event)
        if (!trackingBack && handled) {
            // 方向确定前仍允许列表纵滑和普通点击。接管后只向原控件发一次取消。
            trackingBack = true
            val cancel = MotionEvent.obtain(event)
            try {
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
        }
        return trackingBack || super.dispatchTouchEvent(event)
    }

    init {
        setWillNotDraw(false)
    }

    // 浮动面板也会使用安全区容器。只有明确标记的全屏窗口才接管尺寸和系统栏。
    fun bindWindow(window: Window, skin: HostSkinPalette, transparent: Boolean) {
        this.window = window
        this.transparent = transparent
        if (transparent) {
            ModuleSystemBarWindows.mark(window)
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        if (ModuleSystemBarWindows.contains(window) && (!configured || transparent)) {
            configure(window, skin.mainBackground, skin.rowBackground)
        }
    }

    @Suppress("DEPRECATION")
    fun configure(window: Window, titleColor: Int, footerColor: Int) {
        this.window = window
        configured = true
        statusFill.color = if (transparent) Color.TRANSPARENT else titleColor
        setBackgroundColor(if (transparent) Color.TRANSPARENT else footerColor)
        invalidate()

        window.setLayout(MATCH_PARENT, MATCH_PARENT)
        window.clearFlags(
            WindowParams.FLAG_DIM_BEHIND or WindowParams.FLAG_TRANSLUCENT_STATUS or
                WindowParams.FLAG_TRANSLUCENT_NAVIGATION,
        )
        window.addFlags(WindowParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.navigationBarDividerColor = Color.TRANSPARENT
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        darkStatusIcons = HostSkinPalette.readableTextOn(titleColor) == Color.BLACK
        darkNavigationIcons = HostSkinPalette.readableTextOn(footerColor) == Color.BLACK
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.setSoftInputMode(WindowParams.SOFT_INPUT_ADJUST_NOTHING)
            // DecorView 挂载前由 PendingInsetsController 记录，随首帧提交给系统栏。
            applyIconAppearance()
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
        if (isAttachedToWindow) requestApplyInsets()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (configured && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) applyIconAppearance()
        requestApplyInsets()
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    private fun applyIconAppearance() {
        val status = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        val navigation = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        var appearance = 0
        if (darkStatusIcons) appearance = appearance or status
        if (darkNavigationIcons) appearance = appearance or navigation
        val controller = window.decorView.windowInsetsController ?: return
        val mask = status or navigation
        if (!isAttachedToWindow || (controller.systemBarsAppearance and mask) != appearance) {
            controller.setSystemBarsAppearance(appearance, mask)
        }
    }

    @Suppress("DEPRECATION")
    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        // 全屏遮罩绘制到系统栏下方，由 Compose 在面板内部处理安全区。
        if (!applyInsetsPadding) return insets
        val next = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // getInsets takes the maximum on each edge, including where the IME covers navigation.
            val safe = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
            )
            Rect(safe.left, safe.top, safe.right, safe.bottom)
        } else {
            // With adjustResize, the legacy system window insets already include the visible IME.
            val cutout = insets.displayCutout
            Rect(
                maxOf(insets.systemWindowInsetLeft, cutout?.safeInsetLeft ?: 0),
                maxOf(insets.systemWindowInsetTop, cutout?.safeInsetTop ?: 0),
                maxOf(insets.systemWindowInsetRight, cutout?.safeInsetRight ?: 0),
                maxOf(insets.systemWindowInsetBottom, cutout?.safeInsetBottom ?: 0),
            )
        }
        if (next != contentInsets) {
            contentInsets = next
            invalidate()
        }
        return insets
    }

    override fun onDraw(canvas: Canvas) {
        // The frame background extends the footer behind bottom and side navigation bars.
        canvas.drawRect(0f, 0f, width.toFloat(), contentInsets.top.toFloat(), statusFill)
    }
}
