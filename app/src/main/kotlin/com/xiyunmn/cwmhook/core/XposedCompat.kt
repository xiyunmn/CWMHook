package com.xiyunmn.cwmhook.core

import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.Collections
import java.util.IdentityHashMap

object XposedCompat {
    private const val TAG = "CWMHook.XposedCompat"

    @Volatile
    var module: XposedModule? = null
        private set

    @Volatile
    private var retiring = false

    private val registrationLock = Any()
    // Executable equality includes the declaring Class, so distinct host loaders cannot alias.
    private val installed = mutableMapOf<Executable, MutableMap<String, HookDiagnostics.EntryStatus>>()
    private var replacement: Replacement? = null

    private class Replacement(handles: List<XposedInterface.HookHandle>) {
        val pending = Collections.newSetFromMap(IdentityHashMap<XposedInterface.HookHandle, Boolean>())
        val byId = handles.groupBy { runCatching { it.id }.getOrNull() }
        var added = 0
        var failures = 0

        init {
            pending.addAll(handles)
        }
    }

    fun attach(module: XposedModule) {
        this.module = module
        retiring = false
    }

    fun beginHotReload() {
        retiring = true
    }

    // 仅在首个执行器明确拒绝、尚未释放任何资源时撤销退役。
    internal fun cancelBeforeCleanup() {
        retiring = false
    }

    fun isRetiring(): Boolean = retiring

    fun beginHookReplacement(oldHandles: List<XposedInterface.HookHandle>) {
        synchronized(registrationLock) { replacement = Replacement(oldHandles) }
    }

    fun finishHookReplacement(): String {
        val batch = synchronized(registrationLock) {
            checkNotNull(replacement).also { replacement = null }
        }
        val replaced = batch.byId.values.sumOf { it.size } - batch.pending.size
        var removed = 0
        for (obsolete in batch.pending) {
            try {
                obsolete.unhook()
                removed++
            } catch (failure: Throwable) {
                batch.failures++
                ModuleFileLogger.w(TAG, "Failed to remove obsolete hook", failure)
            }
        }
        return "热重载 · 替换 $replaced，新增 ${batch.added}，卸载 $removed，失败 ${batch.failures}"
    }

    fun hookAfter(
        executable: Executable,
        feature: String,
        after: (XposedInterface.Chain) -> Unit,
    ): Boolean {
        val activeModule = module ?: run {
            ModuleFileLogger.w(TAG, "hookAfter skipped, module unavailable: $feature")
            return false
        }
        return hookAfter(activeModule, executable, feature, after)
    }

    fun hookAfter(
        module: XposedModule,
        executable: Executable,
        feature: String,
        after: (XposedInterface.Chain) -> Unit,
    ): Boolean {
        return installHook(module, executable, feature) { chain ->
            val result = chain.proceed()
            if (!retiring) after(chain)
            result
        }
    }

    fun interceptProtective(
        executable: Executable,
        feature: String,
        intercept: (XposedInterface.Chain) -> Any?,
    ): Boolean {
        val activeModule = module ?: run {
            ModuleFileLogger.w(TAG, "intercept skipped, module unavailable: $feature")
            return false
        }
        return interceptProtective(activeModule, executable, feature, intercept)
    }

    fun interceptProtective(
        module: XposedModule,
        executable: Executable,
        feature: String,
        intercept: (XposedInterface.Chain) -> Any?,
    ): Boolean {
        return installHook(module, executable, feature) { chain ->
            intercept(chain)
        }
    }

    fun findClassOrNull(name: String, classLoader: ClassLoader, optional: Boolean = false): Class<*>? {
        return try {
            Class.forName(name, false, classLoader).also { HookDiagnostics.resolved(name) }
        } catch (failure: Throwable) {
            if (!optional || failure !is ClassNotFoundException) {
                HookDiagnostics.unavailable(name, failure.javaClass.simpleName)
            }
            null
        }
    }

    private fun installHook(
        module: XposedModule,
        executable: Executable,
        feature: String,
        hooker: XposedInterface.Hooker,
    ): Boolean = synchronized(registrationLock) {
        if (retiring) return false
        val existing = installed[executable]?.get(feature)
        if (existing != null) {
            HookDiagnostics.installed(existing)
            return true
        }
        val id = hookId(feature, executable)
        val status = HookDiagnostics.EntryStatus(id)
        val guarded = XposedInterface.Hooker { chain ->
            if (retiring) return@Hooker chain.proceed()
            status.onCallback()
            hooker.intercept(chain)
        }
        val batch = replacement
        try {
            val old = batch?.byId?.get(id)?.firstOrNull { it in batch.pending && it.executable == executable }
            if (old != null) {
                old.replaceHook(guarded)
                batch.pending.remove(old)
            } else {
                module.hook(executable)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId(id)
                    .intercept(guarded)
                if (batch != null) batch.added++
            }
            installed.getOrPut(executable) { mutableMapOf() }[feature] = status
            HookDiagnostics.installed(status)
            true
        } catch (failure: Throwable) {
            if (batch != null) batch.failures++
            HookDiagnostics.unavailable(id, failure.javaClass.simpleName)
            ModuleFileLogger.e(TAG, "Hook install failed: $id", failure)
            false
        }
    }

    private fun hookId(feature: String, executable: Executable): String {
        val parameters = executable.parameterTypes.joinToString(",") { it.name }
        val result = (executable as? Method)?.returnType?.name ?: "<init>"
        return "$feature|${executable.declaringClass.name}#${executable.name}($parameters):$result"
    }
}
