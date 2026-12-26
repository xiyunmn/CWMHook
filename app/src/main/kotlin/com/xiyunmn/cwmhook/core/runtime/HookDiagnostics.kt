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

    data class Snapshot(
        val hostVersion: String,
        val process: String,
        val application: String,
        val reload: String,
        val features: List<Feature>,
    )

    data class Feature(
        val label: String,
        val entries: List<Entry>,
        val missing: Map<String, String>,
    ) {
        val installed get() = entries.size
        val receivedCallback = entries.any { it.receivedCallback }
    }

    data class Entry(val id: String, val receivedCallback: Boolean)

    // 同一方法和角色重用已安装的回调。首次触发后，热路径只读一个标志。
    internal class EntryStatus(val id: String) {
        private val feature = installing.get()
        @Volatile private var received = false

        fun onCallback() {
            if (received) return
            received = true
            feature?.logFirstCallback()
        }

        fun snapshot() = Entry(id, received)
    }

    private class FeatureStatus(val label: String) {
        val methods = linkedMapOf<String, EntryStatus>()
        val missing = linkedMapOf<String, String>()
        private var logged = false

        @Synchronized
        fun logFirstCallback() {
            if (logged) return
            logged = true
            ModuleFileLogger.i(TAG, "First callback: $label")
        }
    }

    fun observeHost(app: Application, processName: String) {
        process = processName
        application = app.javaClass.name
        if (hostVersion.isEmpty()) {
            hostVersion = runCatching {
                @Suppress("DEPRECATION")
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                "${info.versionName} (${info.longVersionCode})"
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

    fun installed(entry: EntryStatus) {
        val status = installing.get() ?: return
        synchronized(entries) {
            status.methods[entry.id] = entry
            status.missing.remove(entry.id)
        }
    }

    fun unavailable(target: String, reason: String) {
        val status = installing.get() ?: return
        synchronized(entries) { status.missing[target] = reason }
    }

    fun resolved(target: String) {
        val status = installing.get() ?: return
        synchronized(entries) { status.missing.remove(target) }
    }

    fun recordReload(message: String) {
        synchronized(entries) { reload = message }
    }

    fun snapshot(): Snapshot = synchronized(entries) {
        Snapshot(hostVersion, process, application, reload, entries.values.map { status ->
            Feature(status.label, status.methods.values.map { it.snapshot() }, status.missing.toMap())
        })
    }
}
