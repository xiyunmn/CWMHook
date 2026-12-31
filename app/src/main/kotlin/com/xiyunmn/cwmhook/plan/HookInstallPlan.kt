package com.xiyunmn.cwmhook.plan

import android.util.Log
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import io.github.libxposed.api.XposedModule

internal data class HookInstallEntry(
    val id: String,
    val label: String,
    val install: (XposedModule, ClassLoader) -> Unit,
    val retry: (XposedModule, ClassLoader, String) -> Unit,
    val early: Boolean = false,
)

/** A failed installer can run again when the next host loader becomes available. */
internal class HookInstaller(private val module: XposedModule) {
    private val started = mutableSetOf<String>()

    @Synchronized
    fun retryMissing(entries: List<HookInstallEntry>, loader: ClassLoader, phase: String = "firstActivity") {
        val pending = entries.filter { it.id !in started || HookDiagnostics.needsRetry(it.id) }
        install(pending, loader, phase)
    }

    @Synchronized
    fun install(entries: List<HookInstallEntry>, loader: ClassLoader, phase: String) {
        for (entry in entries) {
            HookDiagnostics.begin(entry.id, entry.label)
            try {
                if (entry.id in started) {
                    entry.retry(module, loader, phase)
                } else {
                    entry.install(module, loader)
                    started.add(entry.id)
                }
            } catch (failure: Throwable) {
                HookDiagnostics.unavailable("安装过程", HookDiagnostics.failure(failure))
                runCatching {
                    module.log(Log.ERROR, "CWMHook.HookInstaller", "Install failed: ${entry.id} phase=$phase · ${failure.javaClass.name}")
                }
                ModuleFileLogger.e("CWMHook.HookInstaller", "Install failed: ${entry.id} phase=$phase", failure)
            } finally {
                HookDiagnostics.end()
            }
        }
    }
}
