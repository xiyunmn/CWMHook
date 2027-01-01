package com.xiyunmn.cwmhook.feature.readtime

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.view.ViewTreeObserver
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.reader.ReaderAccount
import com.xiyunmn.cwmhook.host.readtime.ReadingDelivery
import com.xiyunmn.cwmhook.host.readtime.ReportReceipt
import java.lang.ref.WeakReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** 手动与自动只在选书和生成区间时有区别，提交和回执处理共用一条路径。 */
internal class ActiveReadTime(
    context: Context,
    private val journal: ReadTimeJournal,
    private val delivery: ReadingDelivery,
) {
    private val network = context.getSystemService(ConnectivityManager::class.java)
    private var foreground = WeakReference<Activity>(null)
    private var watching = false
    private var generation = 0L
    private val recovery = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = schedule()
    }

    private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        // 设置窗口关闭时宿主 Activity 通常没有重新触发 onResume。
        if (focused) schedule() else journal.main.removeCallbacks(checkAutomatic)
    }

    fun configure(enabled: Boolean) {
        generation++
        if (!enabled) foreground(null)
        if (enabled == watching) return
        if (enabled) {
            watching = runCatching { network.registerDefaultNetworkCallback(recovery, journal.main) }.isSuccess
        } else {
            runCatching { network.unregisterNetworkCallback(recovery) }
            watching = false
        }
    }

    fun foreground(activity: Activity?) {
        val next = activity.takeIf { ReadTimeFeature.active }
        val previous = foreground.get()
        if (previous !== next) {
            previous?.window?.decorView?.viewTreeObserver?.takeIf { it.isAlive }
                ?.removeOnWindowFocusChangeListener(focusListener)
            foreground = WeakReference(next)
            next?.window?.decorView?.viewTreeObserver?.addOnWindowFocusChangeListener(focusListener)
        }
        schedule()
    }

    fun pause(activity: Activity) {
        if (foreground.get() === activity) foreground(null)
    }

    fun invalidate() {
        generation++
        schedule()
    }

    fun schedule(delay: Long = 1500L) {
        journal.main.removeCallbacks(checkAutomatic)
        if (foreground.get() != null && ReadTimeFeature.active && !XposedCompat.isRetiring()) {
            journal.main.postDelayed(checkAutomatic, delay.coerceAtLeast(1000L))
        }
    }

    private val checkAutomatic = Runnable {
        val owner = ReadTimeFeature.account() ?: return@Runnable
        val activity = foreground.get() ?: return@Runnable
        if (activity.hasWindowFocus() && !journal.submitting) submit(activity, owner, null)
    }

    private fun canSubmit(activity: Activity, key: String, revision: Long, automatic: Boolean): Boolean =
        generation == revision && ReadTimeFeature.active && ReadTimeFeature.available &&
            !activity.isFinishing && !activity.isDestroyed && !ReadTimeFeature.interrupted() &&
            (!automatic || (activity === foreground.get() && activity.hasWindowFocus())) &&
            ReaderAccount.signedIn(key) && key == ReadTimeFeature.account()

    fun submit(activity: Activity, key: String, input: ReportRequest?) {
        val automatic = input == null
        val revision = generation
        fun valid() = canSubmit(activity, key, revision, automatic)
        if (journal.submitting || !valid()) {
            if (!automatic) journal.message(key, "请确认账号与开关，并在阅读和宿主提交结束后再试")
            return
        }
        if (runCatching { network.activeNetwork == null }.getOrDefault(true)) {
            if (!automatic) journal.message(key, "当前网络不可用，请稍后再试")
            return
        }
        val now = System.currentTimeMillis()
        val period = ReadingPeriod(now)
        journal.launch {
            submitting = true
            try {
                val claim = query { claimActive(key, input, now) }
                val row = claim.row
                if (row == null) {
                    if (!automatic) message(key, "上报区间已占用或选书已变化，请重新核对")
                    if (valid()) claim.nextCheckAt?.let { schedule(it - System.currentTimeMillis()) }
                    return@launch
                }
                // 等待数据库期间可能切号、换书、进入阅读或跨日，只有未发送的占用可以撤销。
                if (!valid() || System.currentTimeMillis() !in period.today until period.tomorrow) {
                    query { cancelActive(row.id) }
                    if (!automatic) message(key, "提交条件已变化，请重新核对")
                    schedule()
                    return@launch
                }
                val receipt = sendOnce(activity, row)
                val state = receipt.state()
                query { finishActive(row, state, receipt.code, receipt.tip) }
                val result = when (state) {
                    ReportState.SUCCESS -> "上报成功"
                    ReportState.FAILED -> "上报失败 · ${receipt.tip.ifBlank { receipt.code.toString() }}"
                    else -> "上报结果未知，请查看上报记录"
                }
                message(key, result)
                HookDiagnostics.recordResult(ReadTimeFeature.ID, "主动上报 · ${row.source} · $state")
                // 一轮只发一次。下一轮重新读取成功总量、书库顺序和剩余目标。
                val untilTomorrow = period.tomorrow - System.currentTimeMillis()
                if (automatic && valid()) {
                    schedule(if (state == ReportState.SUCCESS) minOf(60_000L, untilTomorrow) else untilTomorrow)
                } else schedule()
            } finally {
                submitting = false
            }
        }
    }

    private fun ReportReceipt.state() = when (code) {
        100000 -> ReportState.SUCCESS
        null -> ReportState.UNKNOWN
        else -> ReportState.FAILED
    }

    private suspend fun sendOnce(activity: Activity, row: ReadingReport): ReportReceipt {
        val result = CompletableDeferred<ReportReceipt>()
        val unknown = ReportReceipt(null, "")
        try {
            delivery.send(activity, row.book.id, row.start, row.end) { response ->
                journal.main.post {
                    // 超时后只接受原任务自己的明确回执，绝不重新发送。
                    if (!result.complete(response) && result.isCancelled && response.code != null) {
                        journal.write { finishActive(row, response.state(), response.code, response.tip) }
                        schedule()
                    }
                }
            }
        } catch (_: Exception) {
            result.cancel()
            return unknown
        }
        val reply = withTimeoutOrNull(30_000L) { result.await() }
        if (reply != null) return reply
        result.cancel()
        return if (result.isCancelled) unknown else result.await()
    }
}
