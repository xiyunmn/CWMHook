package com.xiyunmn.cwmhook.feature.readtime

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.reader.ReaderAccount
import com.xiyunmn.cwmhook.host.readtime.ReadingDelivery
import com.xiyunmn.cwmhook.host.readtime.ReportReceipt
import java.lang.ref.WeakReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** 手动确认与自动补足共用在途保护，自动任务只使用宿主已跳过的实际阅读区间。 */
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

    fun configure(enabled: Boolean) {
        generation++
        journal.main.removeCallbacks(checkAutomatic)
        if (enabled == watching) return
        if (enabled) {
            watching = runCatching { network.registerDefaultNetworkCallback(recovery, journal.main) }.isSuccess
        } else {
            runCatching { network.unregisterNetworkCallback(recovery) }
            watching = false
        }
    }

    fun foreground(activity: Activity?) {
        foreground = WeakReference(activity)
        schedule()
    }

    fun pause(activity: Activity) {
        if (foreground.get() === activity) foreground.clear()
    }

    fun invalidate() {
        generation++
        schedule()
    }

    fun schedule() {
        journal.main.removeCallbacks(checkAutomatic)
        if (ReadTimeFeature.active && !XposedCompat.isRetiring()) {
            journal.main.postDelayed(checkAutomatic, 1500L)
        }
    }

    private val checkAutomatic = Runnable {
        val owner = ReadTimeFeature.account() ?: return@Runnable
        val activity = foreground.get() ?: return@Runnable
        if (!ReaderAccount.signedIn(owner) || !activity.hasWindowFocus() || journal.submitting) return@Runnable
        if (!ReadTimeFeature.active || ReadTimeFeature.interrupted()) return@Runnable
        submit(activity, owner, null)
    }

    private fun canSubmit(activity: Activity, key: String, revision: Long, automatic: Boolean): Boolean =
        generation == revision && ReadTimeFeature.active && ReadTimeFeature.available &&
            !activity.isFinishing && !activity.isDestroyed && !ReadTimeFeature.interrupted() &&
            (!automatic || (activity === foreground.get() && activity.hasWindowFocus())) &&
            ReaderAccount.signedIn(key) && key == ReadTimeFeature.account()

    fun submit(activity: Activity, key: String, input: ManualReport?) {
        val automatic = input == null
        val revision = generation
        fun valid() = canSubmit(activity, key, revision, automatic)
        if (journal.submitting || !valid()) {
            if (!automatic) journal.message(key, "请确认账号与开关，并在阅读和宿主提交结束后再试")
            return
        }
        val period = ReadingPeriod(System.currentTimeMillis())
        journal.launch {
            submitting = true
            try {
                while (valid()) {
                    val now = System.currentTimeMillis()
                    if (now !in period.today until period.tomorrow) break
                    if (runCatching { network.activeNetwork == null }.getOrDefault(true)) {
                        if (!automatic) message(key, "当前网络不可用，请稍后再试")
                        break
                    }
                    val row = query {
                        if (input != null) return@query claimManual(input, now)
                        val settings = options(key)
                        if (!settings.automatic || settings.library.books.isEmpty()) return@query null
                        val next = period.automatic(settings, reports(key, period.today)).firstOrNull()
                        next?.takeIf { claim(it, ReportSource.AUTO, now) }
                    }
                    if (row == null) {
                        if (!automatic) message(key, "上报区间已占用或选书已变化，请重新核对")
                        break
                    }
                    // 事务返回前可能切号、关闭开关或由宿主接管。撤回时只恢复自动任务的原始记录。
                    if (!valid() || System.currentTimeMillis() !in period.today until period.tomorrow) {
                        query { if (automatic) release(row) else cancelManual(row.id) }
                        if (!automatic) message(key, "提交条件已变化，请重新核对")
                        break
                    }
                    val receipt = sendOnce(activity, row, automatic)
                    val state = receipt.state()
                    query { settle(row, receipt, automatic) }
                    val result = when (state) {
                        ReportState.SUCCESS -> "上报成功"
                        ReportState.FAILED -> "上报失败 · ${receipt.tip.ifBlank { receipt.code.toString() }}"
                        else -> "上报结果未知，请查看上报记录"
                    }
                    message(key, result)
                    HookDiagnostics.recordResult(ReadTimeFeature.ID, "主动上报 · ${row.source} · $state")
                    if (!automatic || state != ReportState.SUCCESS) break
                }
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

    private fun ReadTimeStore.settle(row: ReadingReport, receipt: ReportReceipt, automatic: Boolean) {
        if (automatic) finish(row.id, receipt.state(), receipt.code, receipt.tip)
        else finishManual(row, receipt.state(), receipt.code, receipt.tip)
    }

    private suspend fun sendOnce(activity: Activity, row: ReadingReport, automatic: Boolean): ReportReceipt {
        val result = CompletableDeferred<ReportReceipt>()
        val unknown = ReportReceipt(null, "")
        try {
            delivery.send(activity, row.book.id, row.start, row.end) { response ->
                journal.main.post {
                    // 超时后只接受原任务自己的明确回执，绝不重新发送。
                    if (!result.complete(response) && result.isCancelled && response.code != null) {
                        journal.write { settle(row, response, automatic) }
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
