package com.xiyunmn.cwmhook.core.runtime

import android.app.Application
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger

/** Each module generation owns its records. A callback means the method ran, not that a UI change succeeded. */
internal object HookDiagnostics {
    private const val TAG = "CWMHook.Hooks"
    private val entries = linkedMapOf<String, FeatureStatus>()
    private val installing = ThreadLocal<FeatureStatus>()
    private var process = ""
    private var hostVersion = ""
    private var application = ""
    private var reload = ""

    internal class FeatureStatus(val label: String) {
        val methods = mutableSetOf<String>()
        val missing = linkedMapOf<String, String>()
        @Volatile var receivedCallback = false
            private set

        fun onCallback() {
            if (receivedCallback) return
            synchronized(this) {
                if (receivedCallback) return
                receivedCallback = true
                ModuleFileLogger.i(TAG, "First callback: $label")
            }
        }
    }

    fun observeHost(app: Application, processName: String) {
        process = processName
        application = app.javaClass.name
        if (hostVersion.isEmpty()) {
            hostVersion = runCatching {
                @Suppress("DEPRECATION")
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                @Suppress("DEPRECATION")
                val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
                "${info.versionName} ($code)"
            }.getOrDefault("")
        }
        ModuleFileLogger.i(TAG, "Host=$hostVersion process=$process application=$application")
    }

    fun needsRetry(id: String): Boolean = synchronized(entries) {
        entries[id]?.missing?.isNotEmpty() == true
    }

    fun begin(id: String, label: String) {
        val status = synchronized(entries) { entries.getOrPut(id) { FeatureStatus(label) } }
        installing.set(status)
        resolved("安装过程")
    }

    fun end() = installing.remove()

    fun current(): FeatureStatus? = installing.get()

    fun installed(id: String) {
        val status = current() ?: return
        synchronized(entries) {
            status.methods.add(id)
            status.missing.remove(id)
        }
    }

    fun unavailable(target: String, reason: String) {
        val status = current() ?: return
        synchronized(entries) { status.missing[target] = reason }
    }

    fun resolved(target: String) {
        val status = current() ?: return
        synchronized(entries) { status.missing.remove(target) }
    }

    fun recordReload(message: String) {
        synchronized(entries) { reload = message }
    }

    fun summary(): String = synchronized(entries) {
        buildString {
            appendLine("宿主 $hostVersion")
            appendLine("进程 $process")
            appendLine("入口 $application")
            if (reload.isNotBlank()) appendLine(reload)
            for (status in entries.values) {
                append(status.label).append(" · ")
                append(if (status.methods.isEmpty()) "无已安装入口" else "已安装 ${status.methods.size} 项")
                if (status.receivedCallback) append("，收到回调")
                appendLine()
                for ((target, reason) in status.missing) {
                    val name = target.substringBefore('(').substringAfterLast('|').substringAfterLast('.')
                    appendLine("  $name · $reason")
                }
            }
        }.trimEnd()
    }
}
