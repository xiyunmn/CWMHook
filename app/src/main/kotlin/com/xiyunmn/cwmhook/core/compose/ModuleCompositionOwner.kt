package com.xiyunmn.cwmhook.core.compose

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.OnBackInvokedDefaultInput
import androidx.navigationevent.setViewTreeNavigationEventDispatcherOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry

/** 阅读页内的 Compose 控件随选区一次性挂载。宿主窗口使用另一个类加载器的 AndroidX。 */
internal fun ComposeView.bindModuleOverlay() {
    val owner = object : SavedStateRegistryOwner {
        override val lifecycle = LifecycleRegistry(this)
        val controller = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = controller.savedStateRegistry
    }
    owner.controller.performAttach()
    owner.controller.performRestore(null)
    setViewTreeLifecycleOwner(owner)
    setViewTreeSavedStateRegistryOwner(owner)
    setParentCompositionContext(createLifecycleAwareWindowRecomposer(lifecycle = owner.lifecycle))
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
        }

        override fun onViewDetachedFromWindow(v: View) {
            removeOnAttachStateChangeListener(this)
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            setViewTreeLifecycleOwner(null)
            setViewTreeSavedStateRegistryOwner(null)
        }
    })
}

/** 在 setContentView 后、show 前调用。自绘全屏遮罩使用 transparent，保留窗口的触摸边界。 */
internal fun Dialog.bindModuleWindow(
    activity: Activity,
    transparent: Boolean = false,
    initialSkin: HostSkinPalette = HostSkinPalette.from(activity),
    previewBack: () -> Boolean = { !transparent },
    onBack: () -> Unit,
) {
    val window = checkNotNull(window)
    val decor = window.decorView
    check(!decor.isAttachedToWindow && decor.findViewTreeLifecycleOwner() !is ModuleCompositionOwner)
    val host = activity.window.attributes
    if (host.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    if (host.screenBrightness in 0f..1f) {
        window.attributes = window.attributes.apply { screenBrightness = host.screenBrightness }
    }
    val content = window.findViewById<ViewGroup>(android.R.id.content)
    val root = checkNotNull(content.getChildAt(0))
    val owner = ModuleCompositionOwner(activity, this, root as? ModuleSystemBarFrame, initialSkin, previewBack, onBack)
    if (root is ModuleSystemBarFrame) {
        root.bindWindow(window, owner.skin, transparent)
    } else {
        if (transparent) {
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        // COUI 通过父节点定位预测返回所属窗口。直接挂载 ComposeView 时只补这一层。
        val params = root.layoutParams
        content.removeViewAt(0)
        val container = object : FrameLayout(context), DialogWindowProvider {
            override val window: Window = checkNotNull(this@bindModuleWindow.window)
        }
        container.addView(root, FrameLayout.LayoutParams(params.width, params.height))
        content.addView(container, 0, params)
    }
    owner.bind(decor)
}

internal class ModuleCompositionOwner(
    private val host: Activity,
    private val dialog: Dialog,
    val frame: ModuleSystemBarFrame?,
    initialSkin: HostSkinPalette,
    private val previewBack: () -> Boolean,
    private val onBack: () -> Unit,
) : SavedStateRegistryOwner, NavigationEventDispatcherOwner, View.OnAttachStateChangeListener,
    Application.ActivityLifecycleCallbacks {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
    override val navigationEventDispatcher = NavigationEventDispatcher()
    var exitingOverlays = 0
    var pagePreview: PageBackPreview? = null
    private val backMotion = frame?.let(::ModuleBackMotion)
    private val backInput = DirectNavigationEventInput()
    private var platformBack: ModuleBackDispatcher? = null
    private var closed = false
    private var attached = false
    private var backKeyDown = false
    var skin by mutableStateOf(initialSkin)
        private set

    fun bind(decor: View) {
        savedState.performAttach()
        savedState.performRestore(null)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        decor.setViewTreeLifecycleOwner(this)
        decor.setViewTreeSavedStateRegistryOwner(this)
        decor.setViewTreeNavigationEventDispatcherOwner(this)
        decor.addOnAttachStateChangeListener(this)
    }

    override fun onViewAttachedToWindow(v: View) {
        if (attached || closed) return
        attached = true
        ModuleComposeEnvironment.attached(this)
        host.application.registerActivityLifecycleCallbacks(this)
        // 先注册页面，再挂载子树。COUI 弹层优先接收同一 dispatcher 上的手势与按键。
        navigationEventDispatcher.addHandler(object : NavigationEventHandler<NavigationEventInfo>(NavigationEventInfo.None, true) {
            private var page: PageBackPreview? = null
            private var moveWindow = false
            private var dismissIme = false

            override fun onBackStarted(event: NavigationEvent) {
                if (frame?.backFinishing == true) return
                dismissIme = Build.VERSION.SDK_INT >= 30 && v.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                if (dismissIme || exitingOverlays > 0) return
                page = pagePreview?.takeIf { it.canStart() }
                moveWindow = pagePreview == null && previewBack()
                if (moveWindow || page != null) backMotion?.start(page, event)
            }

            override fun onBackProgressed(event: NavigationEvent) {
                if (moveWindow || page != null) backMotion?.update(event)
            }

            override fun onBackCancelled() {
                dismissIme = false
                if (moveWindow || page != null) backMotion?.cancel()
                page = null
                moveWindow = false
            }

            override fun onBackCompleted() {
                if (closed || !dialog.isShowing || frame?.backFinishing == true) return
                if (dismissIme && Build.VERSION.SDK_INT >= 30) {
                    dismissIme = false
                    v.windowInsetsController?.hide(WindowInsets.Type.ime())
                    return
                }
                val target = page
                val windowExit = moveWindow
                fun valid(): Boolean = !closed && dialog.isShowing && exitingOverlays == 0 &&
                    (target == null || target === pagePreview && target.canStart()) &&
                    (!windowExit || pagePreview == null && previewBack())
                if (!valid()) {
                    onBackCancelled()
                    return
                }
                page = null
                moveWindow = false
                if (backMotion == null || !windowExit && target == null) {
                    onBack()
                    return
                }
                backMotion.finish {
                    if (valid()) {
                        if (windowExit && frame?.backFinishing == true) dialog.window?.setWindowAnimations(0)
                        onBack()
                    } else target?.reset()
                }
            }
        })
        navigationEventDispatcher.addInput(backInput)
        if (Build.VERSION.SDK_INT >= 34) {
            platformBack = ModuleBackDispatcher(v, dialog.onBackInvokedDispatcher, backInput, frame) {
                frame?.backFinishing != true && exitingOverlays == 0 && (pagePreview?.canStart() ?: previewBack())
            }
        } else if (Build.VERSION.SDK_INT >= 33) {
            navigationEventDispatcher.addInput(OnBackInvokedDefaultInput(dialog.onBackInvokedDispatcher))
        }
        dialog.setOnKeyListener { _, code, event ->
            if (code != KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
            when (event.action) {
                KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) backKeyDown = true
                KeyEvent.ACTION_UP -> {
                    val complete = backKeyDown && !event.isCanceled && !closed
                    backKeyDown = false
                    if (complete) {
                        if (Build.VERSION.SDK_INT >= 34) platformBack?.enableEdgeFallback()
                        backInput.backCompleted()
                    }
                }
            }
            true
        }
        registry.currentState = Lifecycle.State.RESUMED
    }

    override fun onViewDetachedFromWindow(v: View) = release(v)

    private fun release(decor: View) {
        if (closed) return
        closed = true
        backKeyDown = false
        backMotion?.reset()
        pagePreview = null
        ModuleComposeEnvironment.detached(this)
        if (attached) host.application.unregisterActivityLifecycleCallbacks(this)
        decor.removeOnAttachStateChangeListener(this)
        dialog.setOnKeyListener(null)
        if (Build.VERSION.SDK_INT >= 34) runCatching { platformBack?.close() }
        platformBack = null
        try {
            registry.currentState = Lifecycle.State.DESTROYED
        } finally {
            try {
                navigationEventDispatcher.dispose()
            } finally {
                decor.setViewTreeNavigationEventDispatcherOwner(null)
                decor.setViewTreeSavedStateRegistryOwner(null)
                decor.setViewTreeLifecycleOwner(null)
            }
        }
    }

    fun dismissWithSlide() {
        if (closed || frame == null || backMotion == null || frame.backFinishing ||
            !frame.isAttachedToWindow || frame.width == 0
        ) return dismiss()
        dialog.window?.setWindowAnimations(0)
        backMotion.exitWindow(::dismiss)
    }

    fun dismiss() {
        if (closed) return
        val decor = checkNotNull(dialog.window).decorView
        try {
            dialog.dismiss()
        } finally {
            if (!decor.isAttachedToWindow) release(decor)
        }
    }

    fun refreshSkin() {
        if (!closed) skin = HostSkinPalette.from(host)
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity !== host || closed) return
        refreshSkin()
        registry.currentState = Lifecycle.State.RESUMED
    }

    override fun onActivityPaused(activity: Activity) {
        if (activity === host && !closed) {
            backKeyDown = false
            if (frame?.backFinishing != true) backMotion?.reset()
            registry.currentState = Lifecycle.State.CREATED
        }
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (activity !== host || closed) return
        // Let the host's onDestroy hooks capture the settings draft before the final fallback.
        ModuleViewTaskRegistry.post(checkNotNull(dialog.window).decorView) { dismiss() }
    }

    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
}
