package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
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
        fun captureRestoreState(): Any?
    }

    fun show(
        activity: Activity,
        createPage: (Activity, FrameLayout, PanelTheme, Any?) -> View,
        restoreState: Any? = null,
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

        val theme = PanelTheme.from(activity)
        val overlay = ModuleSystemBarFrame(activity).apply {
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
        }
        // Key focus can belong to an editor field. Route back through the dialog itself.
        val dialog = object : Dialog(activity, android.R.style.Theme_Material_NoActionBar) {
            @Deprecated("Dialog back dispatch")
            override fun onBackPressed() = handleBack(overlay, onClosed)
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
        dialog.setOnDismissListener {
            if (activeWindows[activity] === holder) {
                activeWindows.remove(activity)
            }
            if (!holder.closed) {
                holder.closed = true
                holder.onClosed(holder.closeReason)
            }
        }
        dialog.show()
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
        val holder = activeWindows.values.firstOrNull { it.dialog.isShowing } ?: return
        pendingRestore = PendingRestore(
            activityClassName = holder.activity.javaClass.name,
            state = holder.captureState(),
            createdAtMillis = System.currentTimeMillis(),
        )
        ModuleFileLogger.i(TAG, "Module settings page restore state captured: reason=$reason activity=${holder.activity.javaClass.name}")
    }

    fun handleHostActivityDestroy(activity: Activity, reason: String) {
        val holder = activeWindows[activity] ?: return
        if (holder.dialog.isShowing) {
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
                if (!activity.isFinishing && !activity.isDestroyedCompat()) {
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
            if (holder.dialog.isShowing) holder.dialog.dismiss()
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
        val theme = PanelTheme.from(holder.activity)
        val configuration = holder.activity.resources.configuration
        if (holder.theme == theme && holder.configuration == configuration) return
        val state = holder.captureState()
        val next = holder.createPage(holder.activity, holder.overlay, theme, state)
        holder.overlay.removeAllViews()
        holder.theme = theme
        holder.configuration.setTo(configuration)
        holder.page = next
        holder.overlay.addView(holder.page, frameMatch())
        holder.configureWindow(theme)
        holder.overlay.requestFocus()
        ModuleFileLogger.i(TAG, "Module settings page theme refreshed: reason=$reason activity=${holder.activity.javaClass.name}")
    }

    private fun frameMatch(): FrameLayout.LayoutParams {
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }

    private fun Activity.isDestroyedCompat(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed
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
            window.setBackgroundDrawable(ColorDrawable(theme.panelBackground))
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
