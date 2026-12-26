package com.xiyunmn.cwmhook.core

import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/** 展示与性能规则采用独立安装单元，单个符号缺失时仍可继续安装其余规则。 */
internal open class FeatureHooks(val module: XposedModule, private val prefix: String) {
    fun target(label: String, block: () -> Unit) {
        try {
            block()
            HookDiagnostics.resolved(label)
        } catch (failure: Throwable) {
            HookDiagnostics.unavailable(label, HookDiagnostics.failure(failure))
        }
    }

    fun intercept(method: Method, id: String, block: (XposedInterface.Chain) -> Any?): Boolean =
        XposedCompat.interceptProtective(module, method, "$prefix.$id", block)

    fun after(method: Method, id: String, block: (XposedInterface.Chain) -> Unit): Boolean =
        XposedCompat.hookAfter(module, method, "$prefix.$id", block)
}
