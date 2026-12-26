package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager.LayoutParams
import android.widget.PopupWindow
import com.xiyunmn.cwmhook.config.statusbar.StatusBarConfigStore
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.host.CiweiMaoIds
import com.xiyunmn.cwmhook.host.statusbar.StatusBarHost
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import java.util.WeakHashMap

/** All callbacks execute on the host main thread. No global current color or focus-based owner guesses. */
internal class StatusBarRuntime(
    private val enabledProvider: (Context) -> Boolean = { StatusBarConfigStore.readLocal(it).enabled },
    private val accepts: (Activity) -> Boolean = { it.javaClass.name.startsWith("${CiweiMaoPackages.NOVEL}.") },
) {
    private val sessions = IdentityHashMap<Activity, StatusBarSession>()
    private val leaving = IdentityHashMap<StatusBarSession, View.OnAttachStateChangeListener>()
    private val overlays = IdentityHashMap<Any, OverlayObservation>()
    private val floatingOwners = WeakHashMap<Activity, WeakReference<Activity>>()
    private val known = mutableListOf<WeakReference<Activity>>()
    private var enabled: Boolean? = null
    @Volatile private var retired = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun deferToMain(action: () -> Unit): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return false
        if (!retired) mainHandler.post { if (!retired) action() }
        return true
    }

    fun activityReady(activity: Activity, active: Boolean = false) {
        if (retired || !accepts(activity) || activity.isFinishing || activity.isDestroyed) return
        remember(activity)
        if (StatusBarSceneResolver.floating(activity)) {
            val owner = ownerForFloating(activity) ?: return
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            observe(activity, owner, content, activity.window)
            return
        }
        val session = session(activity) ?: return
        if (active) session.setActive(true)
        if (session.reader) syncReader(activity) else session.refresh()
    }

    fun activityResumed(activity: Activity) {
        activityReady(activity, active = true)
        sessions[activity]?.resumed = true
    }

    fun activityPaused(activity: Activity) {
        val session = sessions[activity] ?: return
        session.resumed = false
        session.setActive(overlays.values.any { it.owner === activity && !it.selfManaged })
    }

    fun activityStopped(activity: Activity) {
        val session = sessions[activity] ?: return
        session.resumed = false
        session.setActive(false)
    }

    // 详情请求完成时加载弹窗先撤走，Activity 要到之后几帧才重新获得焦点。
    // 这段间隔仍由可见详情页接收头图，模块自管的全屏窗口继续独占系统栏。
    private fun syncObservation(session: StatusBarSession, focused: Boolean) {
        val owner = session.activity
        val managed = overlays.values.any { it.owner === owner && it.selfManaged }
        val detail = session.resumed && owner.javaClass.name == CiweiMaoClasses.BOOK_DETAIL_ACTIVITY &&
            !owner.isFinishing && !owner.isDestroyed
        session.setActive(!managed && (focused || detail || overlays.values.any { it.owner === owner }))
    }

    fun focusChanged(activity: Activity, focused: Boolean) {
        if (focused) activityReady(activity, active = true)
        else sessions[activity]?.let { syncObservation(it, focused = false) }
    }

    fun activityDestroyed(activity: Activity) {
        overlays.values.toList().filter { it.owner === activity || it.source === activity }.forEach { it.close() }
        floatingOwners.remove(activity)
        known.removeAll { it.get() == null || it.get() === activity }
        val session = sessions.remove(activity) ?: return
        session.stopObserving()
        if (!session.decor.isAttachedToWindow) { session.close(); return }
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                v.removeOnAttachStateChangeListener(this)
                leaving.remove(session)
                session.close()
            }
        }
        leaving[session] = listener
        session.decor.addOnAttachStateChangeListener(listener)
    }

    fun changed(activity: Activity) {
        if (retired) return
        if (sessions[activity] == null) activityReady(activity)
        sessions[activity]?.let { if (it.reader) syncReader(activity) else it.refresh() }
    }

    fun themeChanged() {
        if (deferToMain(::themeChanged)) return
        if (retired) return
        sessions.values.toList().filter { it.active }.forEach { session ->
            if (session.reader) syncReader(session.activity) else session.refresh()
        }
    }

    // The host has just posted its optional onSuccess callback to the main Looper.
    fun skinLoaded() {
        if (!retired) mainHandler.post { themeChanged() }
    }

    fun captureHero(activity: Activity, view: View) {
        if (deferToMain { captureHero(activity, view) }) return
        session(activity)?.captureHero(view)
    }

    fun invalidateDetailHeader(activity: Activity) {
        if (retired || activity.isFinishing || activity.isDestroyed) return
        sessions[activity]?.invalidateDetailHeader()
    }

    fun detailScrolled(activity: Activity, scrollY: Int) {
        if (retired || StatusBarSamplingGuard.active || activity.isFinishing || activity.isDestroyed) return
        sessions[activity]?.detailScrolled(scrollY)
    }

    fun readerBackgroundChanged(activity: Activity, backdrop: StatusBarReaderBackdrop?) {
        if (retired || !StatusBarSceneResolver.reader(activity)) return
        if (backdrop == null && enabled != true) {
            releaseSession(activity)
            return
        }
        val session = session(activity, customReader = backdrop != null) ?: return
        session.setReaderBackground(backdrop)
        session.setActive(activity.hasWindowFocus() || overlays.values.any { it.owner === activity && !it.selfManaged })
        syncReader(activity)
        overlays.values.toList().filter { it.owner === activity }.forEach { it.update() }
    }

    fun readerVisibility(title: View) {
        val activity = StatusBarSceneResolver.activity(title.context) ?: return
        if (!accepts(activity) || !StatusBarSceneResolver.reader(activity)) return
        session(activity)?.let {
            if (title.visibility == View.VISIBLE) it.showReader(title) else it.hideReader()
        }
    }

    fun syncReader(activity: Activity) {
        if (retired || StatusBarSamplingGuard.active || !accepts(activity) || !StatusBarSceneResolver.reader(activity)) return
        val drawer = StatusBarSceneResolver.find(activity.window.decorView, CiweiMaoIds.READER_CATALOG)
        if (drawer != null) {
            val progress = StatusBarReaderDrawer.visibleOffset(drawer)
            if (progress > 0f) {
                session(activity)?.readerDrawerChanged(drawer, progress)
                return
            }
            if (StatusBarReaderDrawer.idleClosed(drawer)) {
                session(activity)?.readerDrawerChanged(drawer, 0f, settled = true)
            }
        }
        val title = StatusBarSceneResolver.find(activity.window.decorView, "titleBar")
        if (title != null) readerVisibility(title) else sessions[activity]?.takeIf { it.hasReaderBackdrop }?.hideReader()
    }

    fun readerDrawerOpening(activity: Activity) {
        if (retired || !accepts(activity) || !StatusBarSceneResolver.reader(activity)) return
        val drawer = StatusBarSceneResolver.find(activity.window.decorView, CiweiMaoIds.READER_CATALOG) ?: return
        session(activity)?.readerDrawerChanged(drawer, StatusBarReaderDrawer.visibleOffset(drawer), opening = true)
    }

    fun readerDrawerChanged(drawer: View, progress: Float, settled: Boolean = false) {
        if (retired || StatusBarSamplingGuard.active) return
        val activity = StatusBarSceneResolver.activity(drawer.context) ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        sessions[activity]?.readerDrawerChanged(drawer, progress, settled = settled)
    }

    fun dialogShown(dialog: Dialog) {
        if (retired) return
        val window = dialog.window ?: return
        val content = window.findViewById<ViewGroup>(android.R.id.content) ?: return
        val owner = resolveOwner(dialog.ownerActivity ?: StatusBarSceneResolver.activity(dialog.context), window.decorView) ?: return
        observe(dialog, owner, content, window)
    }

    fun popupShown(popup: PopupWindow, anchor: View?) {
        if (retired || !popup.isShowing) return
        val content = popup.contentView ?: return
        val activity = StatusBarSceneResolver.activity(anchor?.context) ?: StatusBarSceneResolver.activity(content.context)
        val owner = resolveOwner(activity, anchor ?: content) ?: return
        observe(popup, owner, content, background = { popup.background })
    }

    fun overlayHidden(source: Any) { overlays[source]?.close() }
    fun overlayDismissed(source: Any) {
        // OnDismiss callbacks may synchronously show the very same instance again before the
        // outer dismiss hook returns. That old dismissal must not retire the new observation.
        if (source is PopupWindow && source.isShowing || source is Dialog && source.isShowing) return
        overlays[source]?.let { if (!it.presented || !it.content.isAttachedToWindow) it.close() else it.dismissing = true }
    }

    fun applyRuntimeConfig(context: Context) {
        if (deferToMain { applyRuntimeConfig(context) }) return
        if (retired) return
        enabled = enabledProvider(context)
        if (enabled != true) {
            // A custom reader still owns its page extension with global optimization off.
            sessions.values.toList().filterNot { it.hasReaderBackdrop }.forEach { releaseSession(it.activity) }
            leaving.keys.toList().forEach(::closeLeaving)
            return
        }
        known.mapNotNull { it.get() }.forEach { activity ->
            activityReady(activity, active = activity.hasWindowFocus() || overlays.values.any { it.owner === activity })
        }
        overlays.values.toList().forEach { it.update() }
    }

    fun clearColorCache(context: Context): Boolean {
        context.getSharedPreferences("cwmhook_status_bar_cache", Context.MODE_PRIVATE).edit().clear().apply()
        sessions.values.toList().forEach(StatusBarSession::clearCache)
        return true
    }

    fun reapplyForeground() { sessions.values.toList().filter { it.active }.forEach { changed(it.activity) } }

    fun close() {
        retired = true
        mainHandler.removeCallbacksAndMessages(null)
        overlays.values.toList().forEach { it.close() }
        sessions.values.toList().forEach(StatusBarSession::close)
        sessions.clear()
        leaving.keys.toList().forEach(::closeLeaving)
        known.clear()
        floatingOwners.clear()
    }

    private fun closeLeaving(session: StatusBarSession) {
        leaving.remove(session)?.let(session.decor::removeOnAttachStateChangeListener)
        session.close()
    }

    private fun releaseSession(activity: Activity) {
        overlays.values.filter { it.owner === activity }.forEach { it.resetToken() }
        sessions.remove(activity)?.close()
    }

    private fun isEnabled(activity: Activity): Boolean {
        if (enabled == null) enabled = enabledProvider(activity)
        return !retired && (enabled == true || sessions[activity]?.hasReaderBackdrop == true)
    }

    private fun session(activity: Activity, customReader: Boolean = false): StatusBarSession? {
        if (!accepts(activity) || activity.isFinishing || activity.isDestroyed || retired) return null
        if ((!isEnabled(activity) && !customReader) || StatusBarSceneResolver.floating(activity)) return null
        return sessions.getOrPut(activity) { StatusBarSession(activity, enabled = { isEnabled(activity) }) }
    }

    private fun remember(activity: Activity) {
        known.removeAll { it.get() == null }
        if (known.none { it.get() === activity }) known.add(WeakReference(activity))
    }

    private fun resolveOwner(activity: Activity?, anchor: View): Activity? {
        if (activity != null && accepts(activity)) {
            if (!StatusBarSceneResolver.floating(activity)) return activity
            return ownerForFloating(activity)
        }
        val token = anchor.applicationWindowToken ?: return null
        return known.mapNotNull { it.get() }.firstOrNull {
            !it.isDestroyed && it.window.decorView.applicationWindowToken === token && !StatusBarSceneResolver.floating(it)
        }
    }

    private fun ownerForFloating(activity: Activity): Activity? {
        floatingOwners[activity]?.get()?.takeUnless { it.isDestroyed || it.isFinishing }?.let { return it }
        // A floating Activity is a separate token. Link only to an existing page in its task/display.
        val owner = known.asReversed().mapNotNull { it.get() }.firstOrNull {
            it !== activity && !it.isFinishing && !it.isDestroyed && it.taskId == activity.taskId &&
                it.window.decorView.display?.displayId == activity.window.decorView.display?.displayId && !StatusBarSceneResolver.floating(it)
        } ?: return null
        floatingOwners[activity] = WeakReference(owner)
        return owner
    }

    private fun observe(source: Any, owner: Activity, content: View, window: Window? = null, background: () -> Drawable? = { null }) {
        if (!accepts(owner)) return
        remember(owner)
        val current = overlays[source]
        if (current?.owner === owner && current.content === content && current.windowRoot === content.rootView && !current.dismissing) {
            current.update()
            return
        }
        if (current?.owner !== owner) current?.close()
        val observation = OverlayObservation(source, owner, content, window, background)
        overlays[source] = observation
        observation.attach()
        // Publish the replacement and its mask before removing old listeners/tokens. Closing
        // first would render an unshaded frame between two show episodes of the same window.
        current?.close()
    }

    private inner class OverlayObservation(
        val source: Any,
        val owner: Activity,
        val content: View,
        val window: Window?,
        background: () -> Drawable?,
    ) : AutoCloseable, View.OnAttachStateChangeListener {
        var dismissing = false
        var presented = false
            private set
        val windowRoot = content.rootView
        val selfManaged: Boolean get() = window?.let(ModuleSystemBarWindows::contains) == true
        private var token: StatusBarOverlayStack.Token? = null
        private var tokenSession: StatusBarSession? = null
        private var shelfLayout: AutoCloseable? = null
        private var appearance: StatusBarWindowController.TransparentOverlay? = null
        private var released = false
        private val probe = StatusBarMaskProbe(content, background)
        private var watched: ViewTreeObserver? = null
        private val layout = ViewTreeObserver.OnGlobalLayoutListener { probe.invalidateLayout() }
        private val draw = ViewTreeObserver.OnPreDrawListener {
            runCatching { update(fromDraw = true) }.onFailure {
                ModuleFileLogger.w("CWMHook.StatusBar", "Overlay observation released after failure", it)
                close()
            }
            true
        }

        fun attach() {
            content.addOnAttachStateChangeListener(this)
            watch()
            val needsBase = sessions[owner] == null
            val session = session(owner)
            update()
            if (selfManaged) session?.setActive(false)
            else {
                session?.setActive(true)
                // A popup does not change the page baseline. Re-sampling it here both blocks
                // the show call and can publish a temporary fallback before the mask is ready.
                if (needsBase) session?.refresh()
            }
        }
        private fun unwatch() {
            val previous = watched ?: return
            val observer = if (previous.isAlive) previous else content.viewTreeObserver
            observer.removeOnPreDrawListener(draw)
            observer.removeOnGlobalLayoutListener(layout)
            watched = null
        }
        private fun watch() {
            unwatch()
            watched = content.viewTreeObserver.also {
                it.addOnPreDrawListener(draw)
                it.addOnGlobalLayoutListener(layout)
            }
        }
        override fun onViewAttachedToWindow(v: View) { if (!released) { watch(); update() } }
        override fun onViewDetachedFromWindow(v: View) { close() }
        fun update(fromDraw: Boolean = false) {
            if (released || overlays[source] !== this || retired || owner.isDestroyed || selfManaged || !isEnabled(owner)) return
            val session = session(owner) ?: return
            if (tokenSession !== session) {
                resetToken()
                tokenSession = session
                // Reserve/replace the episode without painting an unrendered popup. The stack
                // preserves any displayed contribution of the replaced episode until drawing.
                token = session.overlays.open(source)
                if (Build.VERSION.SDK_INT >= 30 && source is PopupWindow &&
                    owner.javaClass.name == CiweiMaoClasses.MAIN_FRAME_ACTIVITY && !owner.isInMultiWindowMode &&
                    StatusBarHost.isShelfBookMenu(content, StatusBarSceneResolver::resourceName)
                ) {
                    shelfLayout = extendShelfMenu(owner, source)
                }
            }
            // showAtLocation only schedules a window traversal. A rapid show/dismiss may never
            // draw at all; applying a root-color guess here creates a visible status-bar pulse.
            if (!presented && !fromDraw) return
            if (!presented && source is PopupWindow && !source.isShowing) { close(); return }
            val color = probe.readWhenReady(session.pageBounds(), session.statusBounds()) ?: return
            presented = true
            // 原生 dim 及已经铺到状态栏的遮罩只影响图标对比度，避免向底图重复叠色。
            val attrs = window?.attributes ?: windowRoot.layoutParams as? LayoutParams
            val dim = if (attrs != null && attrs.flags and LayoutParams.FLAG_DIM_BEHIND != 0) {
                StatusBarComposition.opacity(Color.BLACK, attrs.dimAmount)
            } else Color.TRANSPARENT
            val visible = StatusBarComposition.over(probe.visibleMask, dim)
            if (session.overlays.update(requireNotNull(token), color, visible)) {
                session.composeOverlays()
                ModuleFileLogger.throttled("status-overlay:${System.identityHashCode(source)}", 500L,
                    android.util.Log.DEBUG, "CWMHook.StatusBar",
                    "Overlay ${source.javaClass.simpleName}: mask=#%08X visible=#%08X count=${session.overlays.size}".format(color, visible))
            }
            syncWindowAppearance(session)
        }

        @Suppress("DEPRECATION")
        private fun syncWindowAppearance(session: StatusBarSession) {
            val target = window ?: return
            val transparent = probe.fullWindow && target !== owner.window &&
                windowRoot.background?.opacity != PixelFormat.OPAQUE && content.background?.opacity != PixelFormat.OPAQUE
            if (!transparent) {
                appearance?.close()
                appearance = null
                return
            }
            val controller = appearance ?: StatusBarWindowController.TransparentOverlay(target).also { appearance = it }
            controller.sync(session.darkStatusIcons)
        }

        fun resetToken() {
            appearance?.close()
            appearance = null
            shelfLayout?.close()
            shelfLayout = null
            val oldSession = tokenSession
            token?.let { oldSession?.overlays?.close(it) }
            token = null
            tokenSession = null
        }
        override fun close() {
            if (released) return
            released = true
            content.removeOnAttachStateChangeListener(this)
            unwatch()
            val oldSession = tokenSession
            resetToken()
            if (overlays[source] !== this) return
            overlays.remove(source)
            if (!retired && !owner.isDestroyed && !owner.isFinishing) {
                oldSession?.composeOverlays()
                if (oldSession != null) syncObservation(oldSession, owner.hasWindowFocus())
            }
        }
    }
}

/** 让书籍菜单的根遮罩和状态栏区域随同一扇窗口提交、撤销，底部操作仍避开导航区。 */
@android.annotation.TargetApi(30)
@Suppress("DEPRECATION")
internal fun extendShelfMenu(owner: Activity, popup: PopupWindow): AutoCloseable? {
    val root = popup.contentView.rootView
    val original = root.layoutParams as? LayoutParams ?: return null
    if (root === owner.window.decorView || original.width != LayoutParams.MATCH_PARENT ||
        original.height != LayoutParams.MATCH_PARENT
    ) return null
    val extended = LayoutParams().apply {
        copyFrom(original)
        flags = flags or LayoutParams.FLAG_LAYOUT_IN_SCREEN
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = (fitInsetsTypes and WindowInsets.Type.statusBars().inv()) or
            WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout()
        fitInsetsSides = fitInsetsSides and WindowInsets.Side.TOP.inv()
    }
    // showAtLocation 已添加窗口，但尚未开始首次布局。若系统仍裁掉顶部，原有几何探测会补齐。
    try {
        owner.windowManager.updateViewLayout(root, extended)
    } catch (failure: RuntimeException) {
        ModuleFileLogger.w("CWMHook.StatusBar", "Cannot extend bookshelf popup", failure)
        return null
    }
    return AutoCloseable {
        if (popup.isShowing && popup.contentView.rootView === root && root.layoutParams === extended) {
            runCatching { owner.windowManager.updateViewLayout(root, original) }
                .onFailure { ModuleFileLogger.w("CWMHook.StatusBar", "Cannot restore bookshelf popup", it) }
        }
    }
}
