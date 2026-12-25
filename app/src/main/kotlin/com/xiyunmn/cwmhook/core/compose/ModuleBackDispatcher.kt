package com.xiyunmn.cwmhook.core.compose

import android.annotation.TargetApi
import android.view.View
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger

/**
 * 宿主 2.9.371 未在清单启用返回回调。只把 AndroidX 的动画回调接到本次
 * 模块 Dialog 已挂载的 ViewRoot，避免改动宿主 ApplicationInfo 或 Activity 的分派器。
 */
@TargetApi(34)
internal class ModuleBackDispatcher(
    decor: View,
    fallback: OnBackInvokedDispatcher,
) : OnBackInvokedDispatcher {
    private val window = decor.findOnBackInvokedDispatcher() ?: fallback

    override fun registerOnBackInvokedCallback(priority: Int, callback: OnBackInvokedCallback) {
        val registered = runCatching {
            val register = window.javaClass.getMethod(
                "registerOnBackInvokedCallbackUnchecked",
                OnBackInvokedCallback::class.java,
                Int::class.javaPrimitiveType,
            )
            register.invoke(window, callback, priority)
        }
        if (registered.isFailure) {
            ModuleFileLogger.w("CWMHook.Back", "Window callback unavailable: " +
                registered.exceptionOrNull()?.javaClass?.simpleName)
            window.registerOnBackInvokedCallback(priority, callback)
        }
    }

    override fun unregisterOnBackInvokedCallback(callback: OnBackInvokedCallback) {
        window.unregisterOnBackInvokedCallback(callback)
    }
}
