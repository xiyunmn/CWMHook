package com.xiyunmn.cwmhook.host

import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import com.xiyunmn.cwmhook.BuildConfig
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics.ResolutionFailure
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import org.json.JSONArray
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.util.zip.ZipFile

/** 一次构建本代的创建关系索引。跨代仅共享宿主私有目录下的描述符，不共享 JNI 对象。 */
internal object HostDexIndex {
    private const val TAG = "CWMHook.DexKit"
    private const val SCHEMA = 6
    private class Index(val source: String, val entries: Map<String, List<String>>, val complete: Boolean = true)
    @Volatile private var index: Index? = null
    @Volatile private var loader: ClassLoader? = null
    private var pageReady = false
    private var retried = false
    private var running = false
    private var pending: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    fun source() = index?.source ?: "等待 DexKit"

    fun names(owner: Class<*>, factory: String): List<String> {
        val snapshot = index ?: throw ResolutionFailure("等待 DexKit 解析")
        if (owner.classLoader !== loader && Class.forName(owner.name, false, loader) !== owner) {
            throw ResolutionFailure("宿主加载器已变化")
        }
        return snapshot.entries["${owner.name}#$factory"].orEmpty()
    }

    fun factory(owner: String, name: String): String =
        index?.entries?.get("alias:$owner#$name")?.singleOrNull() ?: name

    fun special(key: String): List<String> =
        (index ?: throw ResolutionFailure("等待 DexKit 解析")).entries[key].orEmpty()

    @Synchronized
    fun start(
        app: Application, host: ClassLoader, module: ApplicationInfo, activityReady: Boolean,
        ready: () -> Unit,
    ) {
        if (running && loader !== host) {
            pending = { start(app, host, module, activityReady, ready) }
            return
        }
        if (loader !== host) {
            index = null
            loader = host
            pageReady = false
            retried = false
        }
        pageReady = pageReady || activityReady
        if (running || index?.complete == true) return
        if (index != null && (!pageReady || retried)) return
        if (!ModuleLifetime.beginTask()) return
        if (index != null) retried = true
        val previous = index
        running = true
        try {
            Thread({
                var posted = false
                try {
                    val start = SystemClock.elapsedRealtime()
                    val attempt = runCatching { prepare(app, host, module) }.getOrElse {
                        ModuleFileLogger.w(TAG, "DexKit unavailable", it)
                        if (BuildConfig.DEBUG) Log.w(TAG, "DexKit unavailable", it)
                        Index("DexKit 未就绪 · ${HookDiagnostics.failure(it)}", emptyMap(), false)
                    }
                    // 同一加载器的补扫异常时继续使用此前已确认的结果，不写入残缺缓存。
                    val result = if (attempt.entries.isEmpty() && previous != null && previous.entries.isNotEmpty()) {
                        previous
                    } else attempt
                    val message = "${result.source} · ${result.entries.size} 组 · ${SystemClock.elapsedRealtime() - start} ms"
                    ModuleFileLogger.i(TAG, message)
                    if (BuildConfig.DEBUG) Log.i(TAG, message)
                    posted = main.post {
                        try {
                            synchronized(this) {
                                running = false
                                if (XposedCompat.isRetiring()) return@post
                                pending?.let { next ->
                                    pending = null
                                    next()
                                    return@post
                                }
                                index = result
                                if (!result.complete && pageReady && !retried) {
                                    start(app, host, module, true, ready)
                                    if (running) return@post
                                }
                            }
                            HookDiagnostics.dexStatus = message
                            ready()
                        } finally {
                            ModuleLifetime.finishTask()
                        }
                    }
                } finally {
                    if (!posted) {
                        synchronized(this) { running = false }
                        ModuleLifetime.finishTask()
                    }
                }
            }, "CWMHook-DexKit").start()
        } catch (failure: Throwable) {
            running = false
            ModuleLifetime.finishTask()
            ModuleFileLogger.w(TAG, "Cannot start resolver", failure)
        }
    }

    @Suppress("DEPRECATION")
    private fun prepare(app: Application, host: ClassLoader, module: ApplicationInfo): Index {
        val pkg = app.packageManager.getPackageInfo(app.packageName, 0)
        val info = app.applicationInfo
        val apkPaths = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
        val fingerprint = buildString {
            append("$SCHEMA|${pkg.packageName}|${pkg.longVersionCode}|${pkg.lastUpdateTime}")
            for (path in apkPaths) {
                val file = File(path)
                append("|$path:${file.length()}:${file.lastModified()}")
            }
        }
        val file = AtomicFile(File(app.codeCacheDir, "cwmhook-targets.json"))
        val cache = runCatching {
            val root = JSONObject(file.readFully().toString(Charsets.UTF_8))
            require(root.getString("host") == fingerprint)
            val data = root.getJSONObject("targets")
            require(data.length() == root.getInt("count"))
            data.keys().asSequence().associateWith { key ->
                val list = data.getJSONArray(key)
                List(list.length()) { list.getString(it) }
            }.also { values ->
                require(HostDexQueries.isComplete(values))
                for ((key, names) in values) {
                    if (key.startsWith("alias:")) {
                        require(names.size == 1 && key.removePrefix("alias:") in values)
                        continue
                    }
                    if ('#' !in key) continue
                    val owner = key.substringBefore('#')
                    require(names.isNotEmpty() && names.all { it.startsWith("$owner\$") })
                    for (name in names) Class.forName(name, false, host)
                }
            }
        }.getOrNull()
        if (cache != null) return Index("DexKit 缓存", cache)

        loadLibrary(app, module)
        val scan = DexKitBridge.create(host, true).use { bridge ->
            bridge.setThreadNum(1)
            HostDexQueries(bridge).scan()
        }
        val targets = scan.entries
        if (!scan.complete) return Index("DexKit 部分结果", targets, false)
        runCatching {
            val data = JSONObject()
            for ((key, values) in targets) data.put(key, JSONArray(values))
            val bytes = JSONObject().put("host", fingerprint).put("count", data.length())
                .put("targets", data).toString().toByteArray()
            val output = file.startWrite()
            try {
                output.write(bytes)
                file.finishWrite(output)
            } catch (failure: Throwable) {
                file.failWrite(output)
                throw failure
            }
        }.onFailure { ModuleFileLogger.w(TAG, "Cannot persist host descriptors", it) }
        return Index("DexKit 扫描", targets)
    }

    private fun loadLibrary(app: Application, module: ApplicationInfo) {
        try {
            System.loadLibrary("dexkit")
            return
        } catch (_: UnsatisfiedLinkError) {
            // 热重载时同一库可能仍归旧 ClassLoader 所有，使用本代独立的文件。
        }
        val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        val target = File.createTempFile("cwmhook-dexkit-", ".so", app.codeCacheDir)
        try {
            ZipFile(module.sourceDir).use { apk ->
                val entry = abis.firstNotNullOfOrNull { apk.getEntry("lib/$it/libdexkit.so") }
                    ?: throw ResolutionFailure("当前 ABI 缺少 DexKit")
                target.outputStream().use { output ->
                    check(target.setReadOnly())
                    apk.getInputStream(entry).use { it.copyTo(output) }
                }
            }
            System.load(target.absolutePath)
        } finally {
            target.delete()
        }
    }
}
