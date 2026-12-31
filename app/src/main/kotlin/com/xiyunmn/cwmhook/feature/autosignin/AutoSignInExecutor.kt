package com.xiyunmn.cwmhook.feature.autosignin

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.xiyunmn.cwmhook.config.autosignin.AutoSignInConfigStore
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.core.runtime.HostLoadActivityTracker
import java.lang.ref.WeakReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal class AutoSignInExecutor(
    classLoader: ClassLoader,
) {
    private enum class Trigger {
        AUTO,
        MANUAL,
    }

    private val bridge = AutoSignInHostBridge(classLoader)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "CWMHook-AutoSignIn").apply { isDaemon = true }
    }
    private val lock = Any()
    private var inFlight = false
    private var pendingWorkerTasks = 0
    private var shuttingDown = false

    fun tryAuto(activity: Activity, reason: String, onChecked: (Boolean) -> Unit) {
        if (activity.isFinishing || activity.isDestroyed || !activity.hasWindowFocus()) {
            onChecked(false)
            return
        }
        val appContext = appContext(activity)
        val activityRef = WeakReference(activity)
        val accepted = executeOnWorker("auto eligibility") {
            var deferred = false
            try {
                val config = AutoSignInConfigStore.readLocal(appContext)
                if (!config.enabled) {
                    return@executeOnWorker
                }
                val user = bridge.currentUser() ?: run {
                    ModuleFileLogger.throttled(
                        key = "$TAG.noUser",
                        intervalMs = 60_000L,
                        priority = android.util.Log.INFO,
                        tag = TAG,
                        message = "Auto sign-in skipped, user not logged in",
                    )
                    return@executeOnWorker
                }
                val today = AutoSignInConfigStore.today()
                if (AutoSignInConfigStore.hasAttemptedToday(appContext, user.readerId, today)) {
                    return@executeOnWorker
                }
                // Eligibility checks can involve disk IO. Recheck loading immediately before dispatch,
                // since another Tab may have started a request while this worker was queued.
                if (bridge.hostRequestsBusy() ||
                    HostLoadActivityTracker.remainingQuietDelayMs(AutoSignInFeature.HOST_QUIET_PERIOD_MS) > 0L
                ) {
                    deferred = true
                    return@executeOnWorker
                }
                request(activityRef, appContext, user, today, Trigger.AUTO, reason)
            } finally {
                mainHandler.post { onChecked(deferred) }
            }
        }
        if (!accepted) {
            onChecked(false)
        }
    }

    fun triggerManual(activity: Activity, onRunningChanged: (Boolean) -> Unit) {
        val appContext = appContext(activity)
        val activityRef = WeakReference(activity)
        // 手动请求从检查登录状态开始占用同一个名额，避免连续点击排队或与自动签到竞争。
        if (!beginRequest()) {
            toast(activityRef, appContext, "签到请求进行中")
            return
        }
        onRunningChanged(true)
        val finished = { onRunningChanged(false) }
        val accepted = executeOnWorker("manual eligibility") {
            var submitted = false
            try {
                val user = bridge.currentUser() ?: run {
                    HookDiagnostics.recordResult("autosignin", "手动签到未执行 · 未登录")
                    toast(activityRef, appContext, "请先登录刺猬猫账号")
                    return@executeOnWorker
                }
                request(
                    activityRef,
                    appContext,
                    user,
                    AutoSignInConfigStore.today(),
                    Trigger.MANUAL,
                    "manual",
                    onManualFinished = finished,
                )
                submitted = true
            } finally {
                if (!submitted) endRequest(finished)
            }
        }
        if (!accepted) {
            endRequest(finished)
            toast(activityRef, appContext, "自动签到正在重新加载，请稍后重试")
        }
    }

    private fun request(
        activityRef: WeakReference<Activity>,
        appContext: Context,
        user: AutoSignInHostBridge.HostUser,
        date: String,
        trigger: Trigger,
        reason: String,
        onManualFinished: (() -> Unit)? = null,
    ) {
        if (trigger == Trigger.AUTO && !beginRequest()) return
        val startedAt = SystemClock.elapsedRealtime()
        val actionName = if (trigger == Trigger.AUTO) "自动签到" else "手动签到"
        val callback = object : AutoSignInHostBridge.Callback, Runnable {
            // Each request owns its completion flag, including after a timeout and a new request.
            private val completed = AtomicBoolean()

            private fun finish(label: String, action: () -> Unit) {
                if (!completed.compareAndSet(false, true)) return
                mainHandler.removeCallbacks(this)
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                HookDiagnostics.recordResult("autosignin", "$actionName · $label · $elapsed ms")
                val accepted = executeOnWorker("result $label") {
                    try {
                        action()
                    } finally {
                        endRequest(onManualFinished)
                    }
                }
                if (!accepted) endRequest(onManualFinished)
            }

            override fun run() = onFailure("请求超时，请稍后手动重试")

            override fun onSuccess(result: AutoSignInHostBridge.HostResult) {
                finish("宿主返回成功") {
                    bridge.applyResultToHost(user, result)
                    val message = successMessage(trigger, result)
                    AutoSignInConfigStore.recordResult(appContext, user.readerId, date, true, message)
                    if (bridge.currentUser() == user) toast(activityRef, appContext, message)
                }
            }

            override fun onFailure(message: String) {
                val cause = when (message) {
                    "请求超时，请稍后手动重试" -> "请求超时"
                    "网络异常，请稍后手动重试" -> "网络异常"
                    "无法提交签到请求" -> "请求提交失败"
                    else -> "宿主返回失败"
                }
                finish(cause) {
                    val cleanMessage = message.ifBlank { "服务端未返回失败原因" }
                    val toastMessage = failureMessage(trigger, cleanMessage)
                    if (trigger == Trigger.AUTO) {
                        AutoSignInConfigStore.recordResult(appContext, user.readerId, date, false, toastMessage)
                    }
                    if (bridge.currentUser() == user) toast(activityRef, appContext, toastMessage)
                }
            }

            override fun onNetworkUnavailable() {
                onFailure("网络异常，请稍后手动重试")
            }

            override fun onSessionChanged() {
                // No request was sent, so this does not count as today's attempt.
                finish("登录状态变化，已跳过") {
                    if (trigger == Trigger.MANUAL) toast(activityRef, appContext, "登录状态已变化，请重新签到")
                }
            }
        }
        try {
            check(mainHandler.postDelayed(callback, REQUEST_TIMEOUT_MS))
            ModuleFileLogger.i(TAG, "Sign-in requested: trigger=$trigger, reason=$reason")
            bridge.signIn(appContext, user, callback)
        } catch (throwable: Throwable) {
            callback.onFailure("无法提交签到请求")
            ModuleFileLogger.e(TAG, "Failed to submit sign-in request", throwable)
        }
    }

    private fun beginRequest(): Boolean {
        synchronized(lock) {
            if (inFlight || shuttingDown) {
                return false
            }
            inFlight = true
            return true
        }
    }

    private fun endRequest(onManualFinished: (() -> Unit)?) {
        // 手动请求在主线程交付完成状态时才释放名额，旧回调不能清掉新请求的忙碌状态。
        if (onManualFinished != null && Looper.myLooper() != Looper.getMainLooper()) {
            if (mainHandler.post { endRequest(onManualFinished) }) return
        }
        synchronized(lock) {
            inFlight = false
            onManualFinished?.invoke()
        }
    }

    fun shutdownIfIdle(): Boolean {
        synchronized(lock) {
            if (inFlight || pendingWorkerTasks > 0) {
                return false
            }
            shuttingDown = true
        }
        mainHandler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        return true
    }

    fun isIdle(): Boolean = synchronized(lock) { !inFlight && pendingWorkerTasks == 0 }

    private fun successMessage(trigger: Trigger, result: AutoSignInHostBridge.HostResult): String {
        val prefix = if (trigger == Trigger.AUTO) "自动签到成功" else "签到成功"
        return prefix + result.reward.toToastSuffix()
    }

    private fun failureMessage(trigger: Trigger, message: String): String {
        val prefix = if (trigger == Trigger.AUTO) "自动签到失败" else "签到失败"
        return "$prefix：$message"
    }

    private fun toast(activityRef: WeakReference<Activity>, fallbackContext: Context, message: String) {
        mainHandler.post {
            val activity = activityRef.get()
            val liveActivity = activity?.takeUnless { it.isFinishing || it.isDestroyed }
            val context = liveActivity ?: fallbackContext
            val showToast = Runnable {
                runCatching {
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }.onSuccess {
                    ModuleFileLogger.i(TAG, "Toast requested: activity=${activity?.javaClass?.name ?: "none"}")
                }.onFailure { throwable ->
                    ModuleFileLogger.w(TAG, "Toast request failed: activity=${activity?.javaClass?.name ?: "none"}", throwable)
                }
            }
            if (liveActivity == null) {
                showToast.run()
            } else {
                ModuleViewTaskRegistry.post(liveActivity.window.decorView) { showToast.run() }
            }
        }
    }

    private fun executeOnWorker(label: String, action: () -> Unit): Boolean {
        synchronized(lock) {
            if (shuttingDown) {
                return false
            }
            pendingWorkerTasks += 1
        }
        return runCatching {
            worker.execute {
                try {
                    runCatching {
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                    }
                    action()
                } catch (throwable: Throwable) {
                    ModuleFileLogger.e(TAG, "Auto sign-in worker failed: $label", throwable)
                } finally {
                    synchronized(lock) {
                        pendingWorkerTasks = (pendingWorkerTasks - 1).coerceAtLeast(0)
                    }
                }
            }
            true
        }.getOrElse { throwable ->
            synchronized(lock) {
                pendingWorkerTasks = (pendingWorkerTasks - 1).coerceAtLeast(0)
            }
            ModuleFileLogger.e(TAG, "Auto sign-in worker rejected: $label", throwable)
            false
        }
    }

    private fun appContext(context: Context): Context {
        return context.applicationContext ?: context
    }

    private companion object {
        const val TAG = "CWMHook.AutoSignIn"
        // 371 uses libcurl's default 300 s connect limit. Allow for queueing and transfer.
        const val REQUEST_TIMEOUT_MS = 330_000L
    }
}
