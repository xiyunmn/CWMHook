package com.xiyunmn.cwmhook.core.compose

import android.annotation.TargetApi
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame

/** 只在当前模块 Dialog 的 ViewRoot 注册。系统、兼容侧滑和按键共用同一个返回栈。 */
@TargetApi(34)
internal class ModuleBackDispatcher(
    private val decor: View,
    fallback: OnBackInvokedDispatcher,
    private val input: DirectNavigationEventInput,
    private val frame: ModuleSystemBarFrame?,
    private val canPreview: () -> Boolean,
) : OnBackAnimationCallback, ViewTreeObserver.OnPreDrawListener, AutoCloseable {
    private val window = decor.findOnBackInvokedDispatcher() ?: fallback
    private val tree = decor.viewTreeObserver
    private var started = false
    private var dismissIme = false
    private var closed = false
    private var edge: ModuleEdgeBack? = null
    private var receivedProgress = false

    init {
        // ViewRootImpl 在 dispatchAttachedToWindow 返回后才为旧应用注册默认优先级的按键回调。
        tree.addOnPreDrawListener(this)
    }

    override fun onPreDraw(): Boolean {
        tree.removeOnPreDrawListener(this)
        if (closed) return true
        val enabled = runCatching {
            window.javaClass.getMethod("isOnBackInvokedCallbackEnabled").invoke(window) as Boolean
        }.getOrNull()
        val priority = OnBackInvokedDispatcher.PRIORITY_OVERLAY
        // 371 以 SDK 33 为目标且未在清单启用回调。旧窗口的公开注册可能静默返回。
        val legacyRegistration = enabled != true && runCatching {
            window.javaClass.getMethod(
                "registerOnBackInvokedCallbackUnchecked",
                OnBackInvokedCallback::class.java, Integer.TYPE,
            ).invoke(window, this, priority)
        }.isSuccess
        if (!legacyRegistration) runCatching {
            window.registerOnBackInvokedCallback(priority, this)
        }
        val top = runCatching { window.javaClass.getMethod("getTopCallback").invoke(window) === this }.getOrNull()
        ModuleFileLogger.i("CWMHook.Back", "Dialog dispatcher=${window.javaClass.simpleName} enabled=$enabled top=$top")
        if (top != true) enableEdgeFallback()
        return true
    }

    fun enableEdgeFallback() {
        if (frame == null || closed || edge != null || receivedProgress) return
        edge = ModuleEdgeBack(frame, input) { !started && !closed && canPreview() }
    }

    private fun imeVisible() = decor.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true

    override fun onBackStarted(backEvent: BackEvent) {
        if (closed || started) return
        edge?.cancel()
        started = true
        dismissIme = imeVisible()
        if (!dismissIme) input.backStarted(backEvent.navigationEvent())
    }

    override fun onBackProgressed(backEvent: BackEvent) {
        if (closed) return
        if (!started) onBackStarted(backEvent)
        if (dismissIme) return
        if (!receivedProgress && backEvent.progress > 0f) {
            receivedProgress = true
            // 本窗口已收到真实进度，之后两侧全部交还系统。
            edge?.close()
            edge = null
            ModuleFileLogger.i("CWMHook.Back", "Dialog received system gesture progress")
        }
        input.backProgressed(backEvent.navigationEvent())
    }

    override fun onBackCancelled() {
        if (!started) return
        started = false
        if (!dismissIme) input.backCancelled()
        dismissIme = false
    }

    override fun onBackInvoked() {
        if (closed) return
        edge?.cancel()
        val hideIme = dismissIme || (!started && imeVisible())
        if (!hideIme && !receivedProgress) enableEdgeFallback()
        started = false
        dismissIme = false
        if (hideIme) decor.windowInsetsController?.hide(WindowInsets.Type.ime())
        else input.backCompleted()
    }

    private fun BackEvent.navigationEvent() = NavigationEvent(
        swipeEdge = swipeEdge, progress = progress, touchX = touchX, touchY = touchY,
        frameTimeMillis = if (Build.VERSION.SDK_INT >= 36) frameTimeMillis else 0L,
    )

    override fun close() {
        if (closed) return
        closed = true
        if (tree.isAlive) tree.removeOnPreDrawListener(this)
        edge?.close()
        edge = null
        window.unregisterOnBackInvokedCallback(this)
    }
}
