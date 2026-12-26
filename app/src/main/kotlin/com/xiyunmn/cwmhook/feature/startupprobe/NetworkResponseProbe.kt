package com.xiyunmn.cwmhook.feature.startupprobe

import android.os.SystemClock
import com.xiyunmn.cwmhook.core.FeatureHooks
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.performance.PerformanceHost
import com.xiyunmn.cwmhook.host.performance.StartupHost
import io.github.libxposed.api.XposedModule
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger

internal object NetworkResponseProbe {
    private const val TAG = "CWMHook.StartupNetwork"
    private val currentPrefix = ThreadLocal<String>()
    private val sequence = AtomicInteger()
    private val pending = Collections.synchronizedMap(WeakHashMap<Any, Timing>())

    private class Timing(val id: Int, val queued: Long) {
        var started = 0L
        var posted = 0L
    }

    fun install(module: XposedModule, loader: ClassLoader, quiet: Boolean) {
        if (!quiet && !StartupNetworkTaskProbe.probeEnabled) return
        val host = PerformanceHost(loader)
        val hooks = FeatureHooks(module, TAG)
        if (quiet) hooks.target("网络响应调试日志") {
            hooks.intercept(StartupHost.responseLogger(host), "responseLog") { chain ->
                val prefix = currentPrefix.get()
                val line = chain.getArg(0) as? String
                if (prefix != null && line != null && line.startsWith(prefix)) {
                    currentPrefix.remove()
                    null
                } else chain.proceed()
            }
        }
        for (factory in StartupHost.workers) {
            if (factory != "getC" && !quiet) continue
            hooks.target("网络任务 $factory") {
                val worker = StartupHost.Worker(host, factory)
                check(hooks.intercept(worker.run, "worker.$factory") { chain ->
                    val task = chain.thisObject ?: return@intercept chain.proceed()
                    if (factory == "getC" && StartupNetworkTaskProbe.probeEnabled) {
                        pending[task]?.started = SystemClock.uptimeMillis()
                    }
                    if (!quiet) return@intercept chain.proceed()
                    val previous = currentPrefix.get()
                    currentPrefix.set(runCatching { worker.prefix(task) }.getOrNull())
                    try {
                        chain.proceed()
                    } finally {
                        if (previous == null) currentPrefix.remove() else currentPrefix.set(previous)
                    }
                })
                if (quiet) module.deoptimize(worker.run)
            }
        }
        if (StartupNetworkTaskProbe.probeEnabled) hooks.target("网络排队与回调耗时") {
            observeDispatch(hooks, StartupHost.Dispatch(host))
        }
    }

    // 一次执行对应一个 Runnable。仅记录时间和进程内序号，不保存请求参数或响应。
    private fun observeDispatch(hooks: FeatureHooks, target: StartupHost.Dispatch) {
        val module = hooks.module
        check(XposedCompat.hookAfter(module, target.createWorker, "$TAG.enqueue") { chain ->
            if (!StartupNetworkTaskProbe.probeEnabled) return@hookAfter
            val worker = chain.thisObject ?: return@hookAfter
            pending[worker] = Timing(sequence.incrementAndGet(), SystemClock.uptimeMillis())
        })
        check(XposedCompat.hookAfter(module, target.createReply, "$TAG.postReply") { chain ->
            if (!StartupNetworkTaskProbe.probeEnabled) return@hookAfter
            val timing = pending.remove(chain.getArg(0)) ?: return@hookAfter
            val reply = chain.thisObject ?: return@hookAfter
            timing.posted = SystemClock.uptimeMillis()
            pending[reply] = timing
        })
        hooks.intercept(target.deliver, "deliver") { chain ->
            if (!StartupNetworkTaskProbe.probeEnabled) return@intercept chain.proceed()
            val timing = pending.remove(chain.thisObject)
            if (timing == null || timing.started == 0L) {
                return@intercept chain.proceed()
            }
            val received = SystemClock.uptimeMillis()
            val result = chain.proceed()
            val elapsed = SystemClock.uptimeMillis()
            if (timing.id <= 120 || elapsed - timing.queued >= 900L) {
                ModuleFileLogger.i(TAG, "dispatch #${timing.id} queue≈${timing.started - timing.queued}ms " +
                    "worker=${timing.posted - timing.started}ms mainWait≈${received - timing.posted}ms " +
                    "callback=${elapsed - received}ms")
            }
            result
        }
    }

    fun clear() {
        pending.clear()
        sequence.set(0)
        currentPrefix.remove()
    }
}
