package com.xiyunmn.cwmhook.feature.readtime

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 会话在主线程变更。数据库按入队顺序串行读写，避免回调早于记录落盘。 */
internal class ReadTimeJournal(context: Context) {
    val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(main.asCoroutineDispatcher().immediate)
    private val worker = Dispatchers.IO.limitedParallelism(1)
    private val store = ReadTimeStore(context)
    private val observers = mutableSetOf<(ReadTimeSnapshot) -> Unit>()
    private var refreshId = 0L
    private var statusOwner: String? = null
    private var status = ""
    private val dismissStatus = Runnable {
        status = ""
        statusOwner = null
        changed()
    }
    var submitting = false
        set(value) {
            field = value
            changed()
        }

    fun launch(action: suspend ReadTimeJournal.() -> Unit) {
        if (!ModuleLifetime.beginTask()) return
        scope.launch {
            try {
                action()
            } catch (error: Exception) {
                failure(error)
            } finally {
                ModuleLifetime.finishTask()
            }
        }
    }

    suspend fun <T> query(block: ReadTimeStore.() -> T): T = withContext(worker) { store.block() }

    fun write(block: ReadTimeStore.() -> Unit) = launch {
        query(block)
        changed()
    }

    fun message(account: String, text: String) {
        if (observers.isEmpty()) return
        statusOwner = account
        status = text
        main.removeCallbacks(dismissStatus)
        main.postDelayed(dismissStatus, 6000)
        changed()
    }

    private fun failure(error: Exception) {
        HookDiagnostics.recordResult(ReadTimeFeature.ID, "时长记录异常 · ${error.javaClass.simpleName}")
        val key = ReadTimeFeature.account().orEmpty()
        val unavailable = empty(key, "读取或保存阅读记录失败，请稍后重试")
        observers.toList().forEach { it(unavailable) }
    }

    private fun empty(account: String, reason: String) = ReadTimeSnapshot(
        account, false, 0, ReadingTotals(), ReadingTotals(), emptyList(), emptyList(),
        emptyList(), ReadTimeOptions(), reason, busy = false, available = false,
    )

    fun observe(listener: (ReadTimeSnapshot) -> Unit): AutoCloseable {
        observers.add(listener)
        refresh()
        return AutoCloseable {
            observers.remove(listener)
            if (observers.isEmpty()) {
                main.removeCallbacks(update)
                main.removeCallbacks(dismissStatus)
                status = ""
                statusOwner = null
            }
        }
    }

    private val update = Runnable { refresh() }

    fun changed() {
        if (observers.isEmpty()) return
        main.removeCallbacks(update)
        main.post(update)
    }

    private fun refresh() {
        if (observers.isEmpty() || XposedCompat.isRetiring()) return
        main.removeCallbacks(update)
        val token = ++refreshId
        val key = ReadTimeFeature.account()
        if (key == null) {
            val unknown = empty("", "暂时无法识别当前账号")
            observers.toList().forEach { it(unknown) }
            return
        }
        val live = ReadTimeFeature.live()
        launch {
            val snapshot = query { snapshot(key, live, ReadingPeriod(System.currentTimeMillis())) }
            if (observers.isEmpty() || token != refreshId) return@launch
            if (key != ReadTimeFeature.account()) return@launch changed()
            val view = snapshot.copy(
                status = if (statusOwner == key) status else "",
                busy = submitting,
                available = ReadTimeFeature.available,
                active = ReadTimeFeature.active,
            )
            observers.toList().forEach { it(view) }
            // 界面挂载时跨午夜更新今日/本周。朗读计时通过实际播放事件和定时落盘更新。
            val period = ReadingPeriod(System.currentTimeMillis())
            main.removeCallbacks(update)
            main.postDelayed(update, (period.tomorrow - System.currentTimeMillis()).coerceAtLeast(1000))
        }
    }

    fun close(last: List<ReadingInterval>) {
        observers.clear()
        main.removeCallbacksAndMessages(null)
        CoroutineScope(worker).launch {
            try {
                if (last.isNotEmpty()) store.append(last)
            } catch (_: Exception) {
                HookDiagnostics.recordResult(ReadTimeFeature.ID, "退出时保存时长失败")
            } finally {
                store.close()
            }
        }
    }
}
