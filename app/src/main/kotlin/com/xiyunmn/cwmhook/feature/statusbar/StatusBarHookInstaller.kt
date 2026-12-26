package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.widget.PopupWindow
import android.widget.TabHost
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.MainFrameHost
import com.xiyunmn.cwmhook.host.CiweiMaoViewClasses
import com.xiyunmn.cwmhook.host.statusbar.StatusBarHost
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

internal class StatusBarHookInstaller(private val runtime: StatusBarRuntime) {
    fun install(module: XposedModule, loader: ClassLoader) {
        activity(module, "onCreate", Bundle::class.java) { runtime.activityReady(it, active = true) }
        activity(module, "onContentChanged") { runtime.activityReady(it, active = true) }
        activity(module, "onResume", action = runtime::activityResumed)
        activity(module, "onPostResume") { runtime.activityReady(it, active = true) }
        activity(module, "onPause", action = runtime::activityPaused)
        activity(module, "onStop", action = runtime::activityStopped)
        activity(module, "onDestroy", action = runtime::activityDestroyed)
        activity(module, "onConfigurationChanged", Configuration::class.java, action = runtime::changed)
        after(module, method(Activity::class.java, "onWindowFocusChanged", Boolean::class.javaPrimitiveType!!)) { chain ->
            (chain.thisObject as? Activity)?.let { runtime.focusChanged(it, chain.getArg(0) as Boolean) }
        }
        after(module, method(Dialog::class.java, "show")) { (it.thisObject as? Dialog)?.let(runtime::dialogShown) }
        after(module, method(Dialog::class.java, "hide")) { runtime.overlayHidden(it.thisObject) }
        after(module, method(Dialog::class.java, "dismiss")) { runtime.overlayDismissed(it.thisObject) }
        PopupWindow::class.java.declaredMethods.filter { it.name in setOf("showAtLocation", "showAsDropDown") }.forEach { method ->
            after(module, method) { chain ->
                val popup = chain.thisObject as? PopupWindow ?: return@after
                runtime.popupShown(popup, chain.args.filterIsInstance<View>().firstOrNull())
            }
        }
        after(module, method(PopupWindow::class.java, "dismiss")) { runtime.overlayDismissed(it.thisObject) }
        installTabSelection(module, loader)
        installFragments(module, loader)
        installReader(module, loader)
        installDetail(module, loader)
        installSkin(module, loader)
    }

    private fun activity(module: XposedModule, name: String, vararg types: Class<*>, action: (Activity) -> Unit) {
        after(module, method(Activity::class.java, name, *types)) { (it.thisObject as? Activity)?.let(action) }
    }

    private fun installTabSelection(module: XposedModule, loader: ClassLoader) {
        val host = XposedCompat.findClassOrNull(StatusBarHost.TAB_HOST, loader) ?: return
        // DGFrameActivity maps the checked ID to setCurrentTab(index). onTabChanged commits
        // asynchronously, so only the matching Fragment root may supply the new title.
        after(module, required(host, "onTabChanged", "状态栏·底栏切换", String::class.java)) { chain ->
            val tab = chain.thisObject as? TabHost ?: return@after
            val activity = StatusBarSceneResolver.activity(tab.context) ?: return@after
            if (activity.javaClass.name != CiweiMaoClasses.MAIN_FRAME_ACTIVITY ||
                StatusBarSceneResolver.resourceName(tab) != StatusBarHost.TAB_HOST_ID) return@after
            val tag = chain.getArg(0) as? String ?: return@after
            val tabs = MainFrameHost.tabs(activity) ?: return@after
            if (tab.currentTab in tabs.classes.indices && tag == tab.currentTab.toString()) {
                runtime.changed(activity)
            }
        }
    }

    private fun installFragments(module: XposedModule, loader: ClassLoader) {
        val type = XposedCompat.findClassOrNull(StatusBarHost.FRAGMENT, loader) ?: return
        val getActivity = runCatching { type.getMethod("getActivity") }.getOrElse {
            HookDiagnostics.unavailable("状态栏·主页面归属", "Fragment.getActivity 缺失")
            return
        }
        HookDiagnostics.resolved("状态栏·主页面归属")
        fun changed(chain: XposedInterface.Chain) {
            val fragment = chain.thisObject
            val activity = getActivity.invoke(fragment) as? Activity ?: return
            val tabs = MainFrameHost.tabs(activity) ?: return
            if (fragment.javaClass in tabs.classes) runtime.changed(activity)
        }
        // The host applies its skin AFTER super.onResume(). Observing the base onResume's
        // return sampled the previous skin and cached it under the newly selected scene.
        after(module, required(type, "performResume", "状态栏·主页面恢复"), ::changed)
        XposedCompat.findClassOrNull(CiweiMaoClasses.RECOMMEND_FRAGMENT, loader)?.let { fragment ->
            after(module, method(fragment, "onHiddenChanged", Boolean::class.javaPrimitiveType!!)) { if (it.getArg(0) == false) changed(it) }
            after(module, method(fragment, "setUserVisibleHint", Boolean::class.javaPrimitiveType!!)) { if (it.getArg(0) == true) changed(it) }
        }
    }

    private fun installReader(module: XposedModule, loader: ClassLoader) {
        val title = XposedCompat.findClassOrNull(CiweiMaoClasses.READER_TITLE_BAR, loader)
        after(module, title?.let { required(it, "setVisibility", "状态栏·阅读菜单", Int::class.javaPrimitiveType!!) }) {
            (it.thisObject as? View)?.let(runtime::readerVisibility)
        }
        // The landscape subclass inherits both commands and delegates onResume to this class.
        XposedCompat.findClassOrNull(CiweiMaoClasses.READER_ACTIVITY, loader)?.let { reader ->
            after(module, method(reader, "showTop")) { (it.thisObject as? Activity)?.let(runtime::syncReader) }
            after(module, method(reader, "onResume")) { (it.thisObject as? Activity)?.let(runtime::syncReader) }
            // toCatalog opens the drawer before closeTitle. Reserve the surface before either.
            required(reader, "toCatalog", "状态栏·打开阅读目录")?.let { method ->
                intercept(module, method) { chain ->
                    (chain.thisObject as? Activity)?.let(runtime::readerDrawerOpening)
                    chain.proceed()
                }
            }
        }
        val drawer = XposedCompat.findClassOrNull(CiweiMaoViewClasses.DRAWER_LAYOUT, loader) ?: return
        after(module, method(drawer, "onLayout", Boolean::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)) { chain ->
            (chain.thisObject as? View)?.context?.let(StatusBarSceneResolver::activity)?.let(runtime::syncReader)
        }
        after(module, required(drawer, "dispatchOnDrawerSlide", "状态栏·目录滑动", View::class.java, Float::class.javaPrimitiveType!!)) { chain ->
            (chain.getArg(0) as? View)?.let { runtime.readerDrawerChanged(it, chain.getArg(1) as Float) }
        }
        after(module, method(drawer, "dispatchOnDrawerOpened", View::class.java)) { chain ->
            (chain.getArg(0) as? View)?.let { runtime.readerDrawerChanged(it, 1f) }
        }
        after(module, required(drawer, "dispatchOnDrawerClosed", "状态栏·目录关闭", View::class.java)) { chain ->
            (chain.getArg(0) as? View)?.let { runtime.readerDrawerChanged(it, 0f, settled = true) }
        }
    }

    private fun installDetail(module: XposedModule, loader: ClassLoader) {
        val top = XposedCompat.findClassOrNull(CiweiMaoClasses.BOOK_INFO_TOP_LAYOUT, loader)
        after(module, top?.let { required(it, "blurBitmap", "状态栏·详情头图", Bitmap::class.java, View::class.java) }) { chain ->
            val view = chain.getArg(1) as? View ?: return@after
            val activity = StatusBarSceneResolver.activity(view.context) ?: return@after
            if (activity.javaClass.name == CiweiMaoClasses.BOOK_DETAIL_ACTIVITY) runtime.captureHero(activity, view)
        }
        val page = XposedCompat.findClassOrNull(CiweiMaoClasses.BOOK_DETAIL_ACTIVITY, loader) ?: return
        val target = "状态栏·详情滚动监听"
        val binding = runCatching { StatusBarHost.DetailScrollBinding(page) }.getOrElse {
            HookDiagnostics.unavailable(target, "scrollView.listener 字段不匹配 (${it.javaClass.simpleName})")
            return
        }
        HookDiagnostics.resolved(target)
        after(module, required(page, "onResume", "状态栏·详情恢复")) { chain ->
            val activity = chain.thisObject as? Activity ?: return@after
            if (activity.isFinishing || activity.isDestroyed) return@after
            runtime.changed(activity)
            val callback = runCatching { binding.resolve(activity) }.getOrElse {
                ModuleFileLogger.throttled("status-detail-listener", 30_000L, android.util.Log.WARN,
                    "CWMHook.StatusBar", "详情页当前滚动监听未通过归属或签名校验", it)
                return@after
            }
            bindDetailScroll(module, callback)
        }
    }

    private fun bindDetailScroll(module: XposedModule, callback: StatusBarHost.DetailScroll) {
        // Capture only reflection metadata. Each instance belongs to its own Activity window.
        after(module, callback.method) { chain ->
            if (StatusBarSamplingGuard.active) return@after
            val owner = callback.owner.get(chain.thisObject) as? Activity ?: return@after
            runtime.detailScrolled(owner, chain.getArg(0) as Int)
        }
    }

    private fun installSkin(module: XposedModule, loader: ClassLoader) {
        val listener = XposedCompat.findClassOrNull(StatusBarHost.SKIN_LOAD_LISTENER, loader) ?: return
        after(module, required(listener, "onLoadSuccess", "状态栏·换肤完成", String::class.java)) {
            runtime.skinLoaded()
        }
    }

    private fun required(type: Class<*>, name: String, target: String, vararg args: Class<*>): Method? {
        val method = method(type, name, *args)?.takeIf { it.returnType == Void.TYPE }
        if (method == null) HookDiagnostics.unavailable(target, "${type.simpleName}.$name 签名不匹配")
        else HookDiagnostics.resolved(target)
        return method
    }

    private fun method(type: Class<*>, name: String, vararg args: Class<*>): Method? =
        runCatching { type.getDeclaredMethod(name, *args).also { it.isAccessible = true } }.getOrNull()

    private fun after(module: XposedModule, method: Method?, action: (XposedInterface.Chain) -> Unit) {
        if (method != null) XposedCompat.hookAfter(module, method, featureId(method), action)
    }

    private fun intercept(module: XposedModule, method: Method, action: (XposedInterface.Chain) -> Any?) {
        XposedCompat.interceptProtective(module, method, featureId(method), action)
    }

    private fun featureId(method: Method) = "CWMHook.StatusBar.${method.declaringClass.name}.${method.name}"
}
