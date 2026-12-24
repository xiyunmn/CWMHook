package com.xiyunmn.cwmhook.feature.startuptab

import android.app.Activity
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.MainFrameHost
import io.github.libxposed.api.XposedModule

object StartupTabHookInstaller {
    private const val TAG = "CWMHook.StartupTab"

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val method = MainFrameHost.widgets(classLoader) ?: return
        val position = MainFrameHost.startPosition(method.declaringClass) ?: return
        XposedCompat.interceptProtective(module, method, "$TAG.DGFrameActivity.initWidgets") { chain ->
            (chain.thisObject as? Activity)?.let { StartupTabSelector.prepareBeforeInitWidgets(it, position) }
            chain.proceed()
        }
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        ModuleFileLogger.i(TAG, "Retry startup tab hook: $reason")
        install(module, classLoader)
    }
}
