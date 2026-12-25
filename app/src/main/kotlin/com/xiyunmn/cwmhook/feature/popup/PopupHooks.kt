package com.xiyunmn.cwmhook.feature.popup

import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.core.FeatureHooks
import com.xiyunmn.cwmhook.host.popup.PopupHost
import io.github.libxposed.api.XposedModule

internal class PopupHooks(module: XposedModule, loader: ClassLoader) : FeatureHooks(module, "CWMHook.Popups") {
    val host = PopupHost(loader)

    fun enabled(rule: PopupRule): Boolean = rule in PopupFeature.config.hidden
}
