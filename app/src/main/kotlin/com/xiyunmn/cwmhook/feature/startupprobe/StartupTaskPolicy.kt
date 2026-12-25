package com.xiyunmn.cwmhook.feature.startupprobe

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.xiyunmn.cwmhook.core.FeatureHooks
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HostLoadActivityTracker
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.host.performance.PerformanceHost
import com.xiyunmn.cwmhook.host.performance.StartupHost
import com.xiyunmn.cwmhook.host.performance.StartupHost.Auxiliary
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Method

/** 只有冷启动的第一个主界面能建立让行窗口。延迟发生在创建任务前，不占宿主工作线程。 */
internal object StartupTaskPolicy {
    private const val TAG = "CWMHook.StartupNetwork"
    private const val MAX_WAIT_MS = 1_800L
    private const val QUIET_MS = 150L
    private const val GAP_MS = 64L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var coldStart = false
    private var owner = WeakReference<Activity>(null)
    private var deadline = 0L
    private val pending = linkedMapOf<Auxiliary, Pending>()
    private var delivering: Method? = null
    private var nextDispatch = 0L

    fun onColdStart() {
        coldStart = true
    }

    fun onMainCreated(page: Activity) {
        if (!coldStart) return
        coldStart = false
        owner = WeakReference(page)
        deadline = SystemClock.elapsedRealtime() + MAX_WAIT_MS
    }

    fun install(module: XposedModule, loader: ClassLoader) {
        if (!coldStart) return
        val hooks = FeatureHooks(module, "CWMHook.Startup")
        val host = PerformanceHost(loader)
        hooks.target("主界面辅助任务") {
            val page = StartupHost.Main(host)
            check(hooks.after(page.destroy, "destroy") { chain ->
                if (chain.thisObject === owner.get()) {
                    owner.clear()
                    pending.values.toList().forEach { it.cancel() }
                }
            })
            for (source in Auxiliary.entries) {
                hooks.target("主界面辅助任务 ${source.method}") {
                    val method = StartupHost.auxiliary(host, source)
                    hooks.intercept(method, "defer.${source.method}") { chain ->
                        val activity = chain.thisObject as? Activity
                        if (activity == null || activity !== owner.get() || method == delivering ||
                            Looper.myLooper() != Looper.getMainLooper() || SystemClock.elapsedRealtime() >= deadline
                        ) return@intercept chain.proceed()
                        if (source == Auxiliary.SPLASH && StartupNetworkTaskProbe.config.disableStartPagePrefetch) {
                            return@intercept chain.proceed()
                        }
                        if (source == Auxiliary.PROFILE && !page.profileInBackground(activity)) {
                            return@intercept chain.proceed()
                        }
                        val account = page.account() ?: return@intercept chain.proceed()
                        val scheduled = Pending(source, method, page, account).schedule()
                        if (scheduled) null else chain.proceed()
                    }
                }
            }
        }
    }

    private class Pending(
        val source: Auxiliary,
        val method: Method,
        val host: StartupHost.Main,
        val account: String,
    ) : Runnable {
        fun schedule(): Boolean {
            if (source in pending || !ModuleLifetime.beginTask()) return false
            pending[source] = this
            if (main.postDelayed(this, GAP_MS)) return true
            cancel()
            return false
        }

        fun cancel() {
            if (pending.remove(source, this)) {
                main.removeCallbacks(this)
                ModuleLifetime.finishTask()
            }
        }

        override fun run() {
            if (pending[source] !== this) return
            val activity = owner.get()
            if (activity == null || activity.isDestroyed || activity.isFinishing) return cancel()
            val now = SystemClock.elapsedRealtime()
            val ready = activity.hasWindowFocus() && activity.window.decorView.isLaidOut
            val quiet = HostLoadActivityTracker.remainingQuietDelayMs(QUIET_MS, now) == 0L
            if (now < deadline && (!ready || !quiet || now < nextDispatch)) {
                if (main.postDelayed(this, minOf(GAP_MS, deadline - now))) return
            }
            pending.remove(source)
            try {
                if (host.account() != account) return
                nextDispatch = now + GAP_MS
                delivering = method
                method.invoke(activity)
                StartupTimelineProbe.mark("StartupOptimize.dispatched", source.method)
            } catch (failure: Throwable) {
                ModuleFileLogger.w(TAG, "Startup auxiliary request failed: ${source.method}", failure)
            } finally {
                delivering = null
                ModuleLifetime.finishTask()
            }
        }
    }
}
