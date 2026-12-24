package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.content.Context
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundFeature
import io.github.libxposed.api.XposedModule

object ImmersiveStatusBarFeature {
    private val runtime = StatusBarRuntime()
    private val hooks = StatusBarHookInstaller(runtime)
    fun install(module: XposedModule, classLoader: ClassLoader) = hooks.install(module, classLoader)
    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) = hooks.install(module, classLoader)
    fun clearColorCache(context: Context): Boolean = runtime.clearColorCache(context)
    fun reapplyForegroundWindow(reason: String) = runtime.reapplyForeground()
    fun applyRuntimeConfig(context: Context) = runtime.applyRuntimeConfig(context)
    fun prepareForHotReload(activities: List<Activity>) = runtime.close()
    internal fun notifyDetailHeroUpdated(activity: Activity, view: android.view.View) = runtime.captureHero(activity, view)
    internal fun invalidateDetailHeader(activity: Activity) = runtime.invalidateDetailHeader(activity)
    internal fun readerBackgroundChanged(activity: Activity, backdrop: StatusBarReaderBackdrop?) =
        runtime.readerBackgroundChanged(activity, backdrop)

    internal fun restoreLiveWindows() = HostProcessInspector.activities().forEach { activity ->
        if (StatusBarSceneResolver.reader(activity)) ReaderBackgroundFeature.restoreReader(activity)
        runtime.activityReady(activity, activity.hasWindowFocus())
    }
}
