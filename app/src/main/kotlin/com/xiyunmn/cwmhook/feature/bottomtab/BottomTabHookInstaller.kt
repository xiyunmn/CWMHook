package com.xiyunmn.cwmhook.feature.bottomtab

import android.app.Activity
import android.widget.RadioButton
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.host.MainFrameHost
import io.github.libxposed.api.XposedModule

object BottomTabHookInstaller {
    private const val TAG = "CWMHook.BottomTab"

    fun install(
        module: XposedModule,
        classLoader: ClassLoader,
        onActivityReady: (Activity, String) -> Unit,
    ) {
        hookActivityResume(module, onActivityReady)
        hookFrameWidgets(module, classLoader, onActivityReady)
        // CompoundButton.performClick 会先 toggle 再通知监听器。只有切换前已经选中的按钮才是重选。
        val toggle = RadioButton::class.java.getDeclaredMethod("toggle")
        XposedCompat.interceptProtective(module, toggle, "$TAG.reselect") { chain ->
            val button = chain.thisObject as? RadioButton
            if (button != null && button.isChecked) BottomTabReselect.onReselect(button)
            chain.proceed()
        }
    }

    fun retryDeferredHooks(
        module: XposedModule,
        classLoader: ClassLoader,
        reason: String,
        onActivityReady: (Activity, String) -> Unit,
    ) {
        ModuleFileLogger.i(TAG, "Retry bottom tab hooks: $reason")
        install(module, classLoader, onActivityReady)
    }

    private fun hookFrameWidgets(
        module: XposedModule,
        classLoader: ClassLoader,
        onActivityReady: (Activity, String) -> Unit,
    ) {
        val method = MainFrameHost.widgets(classLoader) ?: return
        XposedCompat.hookAfter(module, method, "$TAG.DGFrameActivity.initWidgets") { chain ->
            (chain.thisObject as? Activity)?.let { onActivityReady(it, "DGFrameActivity.initWidgets") }
        }
    }

    private fun hookActivityResume(module: XposedModule, onActivityReady: (Activity, String) -> Unit) {
        val resume = Activity::class.java.getDeclaredMethod("onPostResume")
        XposedCompat.hookAfter(module, resume, "$TAG.Activity.onPostResume") { chain ->
            (chain.thisObject as? Activity)?.let { onActivityReady(it, "Activity.onPostResume") }
        }
    }
}
