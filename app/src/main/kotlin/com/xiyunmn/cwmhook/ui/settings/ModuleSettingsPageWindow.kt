package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.MotionEvent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.xiyunmn.cwmhook.core.compose.ModuleCompositionOwner
import com.xiyunmn.cwmhook.core.compose.bindModuleWindow
import com.xiyunmn.cwmhook.core.compose.useModulePageAnimation
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import java.util.WeakHashMap

object ModuleSettingsPageWindow {
    private const val TAG = "CWMHook.SettingsPage"
    private const val RESTORE_TTL_MS = 60_000L
    private val activeWindows = WeakHashMap<Activity, Holder>()
    private var pendingRestore: PendingRestore? = null

    interface BackHandler {
        fun handleBack(): Boolean
    }

    interface RestorablePage : BackHandler {
        fun refreshTheme(theme: PanelTheme)
        fun captureRestoreState(): Any?
    }

    fun show(
        activity: Activity,
        createPage: (Activity, FrameLayout, PanelTheme, Any?) -> View,
        restoreState: Any? = null,
        animateFromReader: Boolean = false,
        onShown: (Activity) -> Unit,
        onReused: (Activity) -> Unit,
        onClosed: (String) -> Unit,
    ) {
        val existing = activeWindows[activity]?.takeIf { it.dialog.isShowing }
        if (existing != null) {
            refreshHolder(existing, "show:reuse")
            pendingRestore = null
            existing.overlay.visibility = View.VISIBLE
            existing.overlay.bringToFront()
            existing.overlay.requestFocus()
            onReused(activity)
            return
        }
        if (restoreState == null) {
            pendingRestore = null
        }

        val skin = HostSkinPalette.from(activity)
        val theme = PanelTheme.from(skin)
        val overlay = ModuleSystemBarFrame(activity).apply {
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
        }
        val openedAt = SystemClock.uptimeMillis()
        val windowTheme = if (HostSkinPalette.readableTextOn(theme.panelBackground) == Color.BLACK) {
            android.R.style.Theme_Material_Light_NoActionBar
        } else android.R.style.Theme_Material_NoActionBar
        val dialog = object : Dialog(activity, windowTheme) {
            // 长按宿主入口的同一次手势可能在设置页上抬起。
            override fun dispatchTouchEvent(event: MotionEvent): Boolean =
                event.downTime < openedAt || super.dispatchTouchEvent(event)
        }.apply {
            ModuleSystemBarWindows.mark(window)
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
            setCanceledOnTouchOutside(false)
        }
        val page = createPage(activity, overlay, theme, restoreState)
        overlay.addView(page, frameMatch())
        val holder = Holder(
            activity,
            dialog,
            overlay,
            page,
            theme,
            createPage,
            onClosed,
        )
        activeWindows[activity] = holder
        dialog.setContentView(overlay, frameMatch())
        holder.configureWindow(theme)
        if (animateFromReader) dialog.window?.useModulePageAnimation()
        dialog.bindModuleWindow(activity, initialSkin = skin, previewBack = {
            (holder.page as? ModuleSettingsPage)?.canPreviewWindowBack != false
        }) { handleBack(overlay, onClosed) }
        dialog.setOnDismissListener {
            if (activeWindows[activity] === holder) {
                activeWindows.remove(activity)
            }
            if (!holder.closed) {
                holder.closed = true
                holder.onClosed(holder.closeReason)
            }
        }
        try {
            dialog.show()
        } catch (error: Throwable) {
            activeWindows.remove(activity)
            holder.detach()
            throw error
        }
        overlay.requestFocus()
        onShown(activity)
    }

    fun refreshActiveThemes(reason: String) {
        val holders = activeWindows.values.toList()
        holders.forEach { holder ->
            if (holder.dialog.isShowing) {
                ModuleViewTaskRegistry.post(holder.overlay) {
                    if (activeWindows[holder.activity] === holder && holder.dialog.isShowing) {
                        refreshHolder(holder, reason)
                    }
                }
            }
        }
    }

    fun captureActiveForHostChange(reason: String) {
        val holder = activeWindows.values.firstOrNull { !it.closed && it.dialog.isShowing } ?: return
        pendingRestore = PendingRestore(
            activityClassName = holder.activity.javaClass.name,
            state = holder.captureState(),
            createdAtMillis = System.currentTimeMillis(),
        )
        ModuleFileLogger.i(TAG, "Module settings page restore state captured: reason=$reason activity=${holder.activity.javaClass.name}")
    }

    fun handleHostActivityDestroy(activity: Activity, reason: String) {
        val holder = activeWindows[activity] ?: return
        if (!holder.closed && holder.dialog.isShowing) {
            pendingRestore = PendingRestore(
                activityClassName = activity.javaClass.name,
                state = holder.captureState(),
                createdAtMillis = System.currentTimeMillis(),
            )
            ModuleFileLogger.i(TAG, "Module settings page detached from destroyed host: reason=$reason activity=${activity.javaClass.name}")
        }
        activeWindows.remove(activity)
        holder.detach()
    }

    fun restoreIfNeeded(
        activity: Activity,
        createPage: (Activity, FrameLayout, PanelTheme, Any?) -> View,
        reason: String,
        onShown: (Activity) -> Unit,
        onReused: (Activity) -> Unit,
        onClosed: (String) -> Unit,
    ): Boolean {
        val state = pendingRestore ?: return false
        if (hasPanel(activity)) {
            pendingRestore = null
            return false
        }
        if (!state.isFresh() || state.activityClassName != activity.javaClass.name) {
            if (!state.isFresh()) {
                pendingRestore = null
            }
            return false
        }
        pendingRestore = null
        ModuleViewTaskRegistry.post(activity.window.decorView, 80L) {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    show(
                        activity = activity,
                        createPage = createPage,
                        restoreState = state.state,
                        onShown = onShown,
                        onReused = onReused,
                        onClosed = onClosed,
                    )
                    ModuleFileLogger.i(TAG, "Module settings page restored: reason=$reason activity=${activity.javaClass.name}")
                }
            }
        return true
    }

    fun hasPanel(activity: Activity): Boolean {
        return activeWindows[activity]?.dialog?.isShowing == true
    }

    fun closeExisting(activity: Activity, reason: String, onClosed: (String) -> Unit): Boolean {
        val holder = activeWindows[activity]?.takeIf { it.dialog.isShowing } ?: return false
        val page = holder.page as? BackHandler
        if (page?.handleBack() == true) {
            return true
        }
        holder.onClosed = onClosed
        close(holder.overlay, reason, onClosed)
        return true
    }

    fun detachAll(reason: String) {
        val holders = activeWindows.values.toList()
        activeWindows.clear()
        pendingRestore = null
        holders.forEach { holder ->
            holder.closeReason = reason
            holder.detach()
        }
    }

    fun close(overlay: View, reason: String, onClosed: (String) -> Unit) {
        val holder = activeWindows.values.firstOrNull { it.overlay === overlay }
        if (holder != null) {
            if (holder.closed) return
            pendingRestore = null
            holder.closed = true
            holder.closeReason = reason
            if (holder.dialog.isShowing) {
                val owner = overlay.findViewTreeLifecycleOwner() as? ModuleCompositionOwner
                if (owner != null) owner.dismissWithSlide() else holder.dialog.dismiss()
            }
        } else {
            (overlay.parent as? ViewGroup)?.removeView(overlay)
        }
        onClosed(reason)
    }

    fun isBackKey(event: KeyEvent?): Boolean {
        return event?.keyCode == KeyEvent.KEYCODE_BACK
    }

    private fun handleBack(overlay: FrameLayout, onClosed: (String) -> Unit) {
        val page = overlay.getChildAt(overlay.childCount - 1) as? BackHandler
        if (page?.handleBack() == true) {
            return
        }
        close(overlay, "viewKey", onClosed)
    }

    private fun refreshHolder(holder: Holder, reason: String) {
        if (holder.closed) return
        val theme = PanelTheme.from(holder.activity)
        val configuration = holder.activity.resources.configuration
        if (holder.theme == theme && holder.configuration == configuration) return
        val current = holder.page
        if (current is RestorablePage && holder.configuration == configuration) {
            current.refreshTheme(theme)
        } else {
            val next = holder.createPage(holder.activity, holder.overlay, theme, holder.captureState())
            holder.overlay.removeView(current)
            holder.configuration.setTo(configuration)
            holder.page = next
            holder.overlay.addView(next, frameMatch())
            holder.overlay.requestFocus()
        }
        holder.theme = theme
        holder.configureWindow(theme)
        ModuleFileLogger.i(TAG, "Module settings page theme refreshed: reason=$reason activity=${holder.activity.javaClass.name}")
    }

    private fun frameMatch(): FrameLayout.LayoutParams {
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }

    private class Holder(
        val activity: Activity,
        val dialog: Dialog,
        val overlay: ModuleSystemBarFrame,
        var page: View,
        var theme: PanelTheme,
        val createPage: (Activity, FrameLayout, PanelTheme, Any?) -> View,
        var onClosed: (String) -> Unit,
    ) {
        val configuration = Configuration(activity.resources.configuration)
        var closed: Boolean = false
        var closeReason: String = "dismiss"

        fun configureWindow(theme: PanelTheme) {
            val window = dialog.window ?: return
            // 底色由安全区容器绘制，手势平移时露出下方的宿主窗口。
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.setDimAmount(0f)
            overlay.configure(window, titleColor = theme.panelBackground, footerColor = theme.rowBackground)
        }

        fun captureState(): Any? {
            return (page as? RestorablePage)?.captureRestoreState()
        }

        fun isAttached(): Boolean {
            return dialog.isShowing && overlay.isAttachedToWindow
        }

        fun detach() {
            dialog.setOnDismissListener(null)
            runCatching {
                if (dialog.isShowing) {
                    dialog.dismiss()
                }
            }.onFailure { throwable ->
                ModuleFileLogger.w(TAG, "Failed to detach module settings page", throwable)
            }
            closed = true
        }
    }

    private data class PendingRestore(
        val activityClassName: String,
        val state: Any?,
        val createdAtMillis: Long,
    ) {
        fun isFresh(): Boolean {
            return System.currentTimeMillis() - createdAtMillis <= RESTORE_TTL_MS
        }
    }
}
