package com.xiyunmn.cwmhook.feature.startupprobe

import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.config.startupopt.StartupOptimizeConfig
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import java.lang.reflect.Method

internal object StartupTaskPolicy {
    private const val TAG = "CWMHook.StartupNetwork"
    private const val AUXILIARY_DELAY_WINDOW_MS = 4_000L
    private const val AUXILIARY_DELAY_MS = 1_800L

    // 2.9.371 的版本检查同时处理强制升级，保留宿主原有调度。
    private val auxiliaryStartupTasks = setOf(
        "GetCheckTask", "CheckTask1", "GetThirdTask",
        "SignRecordTask", "GetNewUserTask", "PsonHomePropTask", "SendShenceTask",
    )
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private class Delivery(val task: Any, val scheduledMs: Long)
    private val delivering = ThreadLocal<Delivery>()

    fun suppressNativeLog(config: StartupOptimizeConfig): Boolean =
        config.enabled && config.disableNativeNetworkLog

    // 仅标记本次反射回调。同一对象可以在延迟窗口内被宿主多次提交。
    fun consumeDelivery(task: Any): Long? {
        val delivery = delivering.get() ?: return null
        if (delivery.task !== task) return null
        delivering.remove()
        return delivery.scheduledMs
    }

    fun deferIfNeeded(
        config: StartupOptimizeConfig,
        ageMs: Long,
        startMs: Long,
        task: Any,
        method: Method,
        args: Array<*>?,
    ): Boolean {
        if (!config.enabled || !config.delayAuxiliaryStartupTasks || ageMs > AUXILIARY_DELAY_WINDOW_MS ||
            task.javaClass.simpleName !in auxiliaryStartupTasks || args == null
        ) return false
        val copy = args.copyOf()
        if (!ModuleLifetime.beginTask()) return false
        var posted = false
        try {
            posted = mainHandler.postDelayed({
                try {
                    delivering.set(Delivery(task, startMs))
                    method.invoke(task, copy as Any)
                } catch (error: Throwable) {
                    ModuleFileLogger.e(TAG, "Delayed startup task failed: ${task.javaClass.simpleName}", error)
                } finally {
                    delivering.remove()
                    ModuleLifetime.finishTask()
                }
            }, AUXILIARY_DELAY_MS)
            return posted
        } catch (error: Throwable) {
            ModuleFileLogger.w(TAG, "Unable to defer startup task, proceeding immediately", error)
            return false
        } finally {
            if (!posted) ModuleLifetime.finishTask()
        }
    }
}
