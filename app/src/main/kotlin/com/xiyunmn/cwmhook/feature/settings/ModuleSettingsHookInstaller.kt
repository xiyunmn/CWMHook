package com.xiyunmn.cwmhook.feature.settings

import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.ProfileSettingsHost
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable

internal class ModuleSettingsHookInstaller(
    private val logTag: String,
    private val onBookShelfEntryReady: (Any) -> Unit,
    private val onProfileEntryReady: (TextView) -> Unit,
    private val onMainFrameActivityReady: (Activity, String) -> Unit,
    private val onReaderActivityReady: (Activity, String) -> Unit,
    private val onMainFrameActivitySaveState: (Activity, String) -> Unit,
    private val onMainFrameActivityDestroy: (Activity, String) -> Unit,
    private val onHostThemeChangeStarted: (String) -> Unit,
    private val onHostThemeChanged: (String) -> Unit,
    private val isBackKey: (KeyEvent?) -> Boolean,
    private val hasPanel: (Activity) -> Boolean,
    private val closePanel: (Activity, String) -> Boolean,
) {
    private var profile: ProfileSettingsHost? = null

    fun install(module: XposedModule, classLoader: ClassLoader) {
        ModuleFilePicker.install(module)
        hookMainActivityLifecycle(module)
        hookSkinChange(module, classLoader)
        hookBookShelfEntry(module, classLoader)
        runCatching {
            val host = ProfileSettingsHost(classLoader)
            check(hookAfter(module, host.resume) { chain ->
                host.root(chain.thisObject)?.let(::attachProfile)
            })
            profile = host
            HookDiagnostics.resolved("我的设置入口")
        }.onFailure { HookDiagnostics.unavailable("我的设置入口", it.javaClass.simpleName) }
    }

    fun attachProfile(root: View) {
        profile?.anchor(root)?.let(onProfileEntryReady)
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        ModuleFileLogger.i(logTag, "Retry settings hooks: $reason")
        install(module, classLoader)
    }

    private fun hookBookShelfEntry(module: XposedModule, classLoader: ClassLoader) {
        val fragmentClass = XposedCompat.findClassOrNull(CiweiMaoClasses.BOOK_SHELF_FRAGMENT, classLoader) ?: return
        val method = runCatching {
            fragmentClass.getDeclaredMethod(
                "onCreateView",
                LayoutInflater::class.java,
                ViewGroup::class.java,
                Bundle::class.java,
            ).also { it.isAccessible = true }
        }.getOrElse { throwable ->
            HookDiagnostics.unavailable("书架设置入口", throwable.javaClass.simpleName)
            ModuleFileLogger.e(logTag, "BookShelfFrgment1.onCreateView not found", throwable)
            return
        }

        HookDiagnostics.resolved("书架设置入口")
        hookAfter(module, method) { chain -> onBookShelfEntryReady(chain.thisObject) }
    }

    private fun hookMainActivityLifecycle(module: XposedModule) {
        hookAfter(module, Activity::class.java.getDeclaredMethod("onPostResume")) { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            if (!activity.isModuleSettingsHostActivity()) return@hookAfter
            ModuleViewTaskRegistry.post(activity.window.decorView) {
                dispatchActivityReady(activity, "activity:onPostResume")
            }
        }
        hookAfter(module, Activity::class.java.getDeclaredMethod("onWindowFocusChanged", Boolean::class.javaPrimitiveType)) { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            val hasFocus = chain.args.firstOrNull() as? Boolean ?: return@hookAfter
            if (hasFocus && activity.isModuleSettingsHostActivity()) {
                ModuleViewTaskRegistry.post(activity.window.decorView) {
                    dispatchActivityReady(activity, "activity:onWindowFocus")
                }
            }
        }
        hookAfter(module, Activity::class.java.getDeclaredMethod("onSaveInstanceState", Bundle::class.java)) { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            if (activity.isModuleSettingsHostActivity()) {
                onMainFrameActivitySaveState(activity, "activity:onSaveInstanceState")
            }
        }
        hookAfter(module, Activity::class.java.getDeclaredMethod("onDestroy")) { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            if (activity.isModuleSettingsHostActivity()) {
                onMainFrameActivityDestroy(activity, "activity:onDestroy")
            }
        }
        hookBackClose(module)
    }

    private fun dispatchActivityReady(activity: Activity, reason: String) {
        if (activity.isDestroyed || activity.isFinishing || XposedCompat.isRetiring()) return
        when (activity.javaClass.name) {
            CiweiMaoClasses.MAIN_FRAME_ACTIVITY -> onMainFrameActivityReady(activity, reason)
            CiweiMaoClasses.READER_ACTIVITY, CiweiMaoClasses.READER_LANDSCAPE -> onReaderActivityReady(activity, reason)
        }
    }

    private fun Activity.isModuleSettingsHostActivity(): Boolean {
        return javaClass.name == CiweiMaoClasses.MAIN_FRAME_ACTIVITY ||
            javaClass.name == CiweiMaoClasses.READER_ACTIVITY || javaClass.name == CiweiMaoClasses.READER_LANDSCAPE
    }

    private fun hookSkinChange(module: XposedModule, classLoader: ClassLoader) {
        val helperClass = XposedCompat.findClassOrNull(CiweiMaoClasses.SKIN_CHANGE_HELPER, classLoader) ?: return
        val listenerClass = XposedCompat.findClassOrNull(CiweiMaoClasses.SKIN_CHANGE_LISTENER, classLoader) ?: return
        hookSkinMethod(module, helperClass, "switchSkinMode", String::class.java, listenerClass)
        hookSkinMethod(module, helperClass, "refreshSkin", listenerClass)
    }

    private fun hookSkinMethod(
        module: XposedModule,
        helperClass: Class<*>,
        methodName: String,
        vararg parameterTypes: Class<*>,
    ): Boolean {
        val method = runCatching {
            helperClass.getDeclaredMethod(methodName, *parameterTypes).also { it.isAccessible = true }
        }.getOrElse {
            HookDiagnostics.unavailable(methodName, it.javaClass.simpleName)
            return false
        }
        HookDiagnostics.resolved(methodName)
        return XposedCompat.interceptProtective(module, method, "$logTag.SkinChangeHelper.$methodName") { chain ->
            onHostThemeChangeStarted("SkinChangeHelper.$methodName:before")
            val result = chain.proceed()
            onHostThemeChanged("SkinChangeHelper.$methodName")
            result
        }
    }

    private fun hookBackClose(module: XposedModule) {
        XposedCompat.interceptProtective(
            module,
            Activity::class.java.getDeclaredMethod("dispatchKeyEvent", KeyEvent::class.java),
            "$logTag.Activity.dispatchKeyEvent",
        ) { chain ->
            val activity = chain.thisObject as? Activity
            val event = chain.args.firstOrNull() as? KeyEvent
            if (activity != null && isBackKey(event) && hasPanel(activity)) {
                if (event?.action == KeyEvent.ACTION_UP) {
                    closePanel(activity, "dispatchKeyEvent")
                }
                true
            } else {
                chain.proceed()
            }
        }

        XposedCompat.interceptProtective(
            module,
            Activity::class.java.getDeclaredMethod("onBackPressed"),
            "$logTag.Activity.onBackPressed",
        ) { chain ->
            val activity = chain.thisObject as? Activity
            if (activity != null && closePanel(activity, "onBackPressed")) {
                null
            } else {
                chain.proceed()
            }
        }
    }

    private fun hookAfter(
        module: XposedModule,
        executable: Executable,
        after: (XposedInterface.Chain) -> Unit,
    ): Boolean {
        val feature = "$logTag.${executable.declaringClass.name}.${executable.name}"
        return XposedCompat.hookAfter(module, executable, feature, after)
    }
}
