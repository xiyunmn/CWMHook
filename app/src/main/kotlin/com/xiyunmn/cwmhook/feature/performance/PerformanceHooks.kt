package com.xiyunmn.cwmhook.feature.performance

import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.core.FeatureHooks
import com.xiyunmn.cwmhook.host.performance.PerformanceHost
import io.github.libxposed.api.XposedModule

internal class PerformanceHooks(module: XposedModule, loader: ClassLoader) : FeatureHooks(module, "CWMHook.Performance") {
    val host = PerformanceHost(loader)

    fun enabled(rule: PerformanceRule): Boolean = rule in PerformanceFeature.config.activeRules
}
