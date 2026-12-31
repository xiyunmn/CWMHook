package com.xiyunmn.cwmhook.feature.readtime

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfig
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.host.reader.ReaderAccount
import com.xiyunmn.cwmhook.host.readtime.ReadingDelivery
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal object ReadTimeFeature : Application.ActivityLifecycleCallbacks {
    const val ID = "readtime"
    private var identity: ReaderAccount? = null
    private var app: Application? = null
    private var journal: ReadTimeJournal? = null
    private var manual: ActiveReadTime? = null
    private var config = LibraryToolsConfig()
    private val timeline = ReadingTimeline()
    private val held = WeakHashMap<Activity, MutableList<ReadingInterval>>()
    private var window = WeakReference<Activity>(null)
    private val pending = mutableMapOf<HostSubmission, Runnable>()
    private val buffer = mutableListOf<ReadingInterval>()
    private var lastOwner: String? = null
    private var sampling = false
    val enabled get() = config.readTime && !XposedCompat.isRetiring()
    val active get() = enabled && config.activeReadTime
    val available get() = identity != null && manual != null && HostReports.available

    fun account(): String? = runCatching { identity?.accountId() }.getOrNull()

    fun install(module: XposedModule, loader: ClassLoader) {
        val application = HostProcessInspector.currentApplication() ?: error("宿主应用尚未就绪")
        val data = journal ?: ReadTimeJournal(application).also {
            app = application
            journal = it
            config = LibraryToolsConfigStore.readLocal(application)
            application.registerActivityLifecycleCallbacks(this)
        }
        installPart("阅读账号") { if (identity == null) identity = ReaderAccount(loader) }
        installPart("小说与漫画计时") { ReadingWindows.install(module, loader) }
        installPart("听书计时") { NativeListeningHooks.install(module, loader) }
        installPart("阅读上报记录") { HostReports.install(module, loader) }
        installPart("主动上报") {
            if (manual == null) manual = ActiveReadTime(application, data, ReadingDelivery(loader))
        }
        manual?.configure(active)
    }

    private inline fun installPart(name: String, block: () -> Unit) {
        runCatching(block).onSuccess { HookDiagnostics.resolved(name) }
            .onFailure { HookDiagnostics.unavailable(name, HookDiagnostics.failure(it)) }
    }

    @Suppress("UNUSED_PARAMETER")
    fun retryDeferredHooks(module: XposedModule, loader: ClassLoader, reason: String) = install(module, loader)

    fun applyRuntimeConfig(activity: Activity, config: LibraryToolsConfig) {
        this.config = config
        manual?.configure(active)
        if (!enabled) {
            ReadingWindows.close()
            NativeListeningHooks.close()
            stopClocks()
            lastOwner = null
        }
        restore(activity)
        journal?.changed()
    }

    fun restore(activity: Activity?) {
        if (!enabled) return
        checkOwner()
        manual?.foreground(activity)
        ReadingWindows.refresh(activity)
    }

    private fun checkOwner() {
        val current = account()
        if (lastOwner == current) return
        stopClocks()
        lastOwner = current
        manual?.invalidate()
        if (current != null) {
            val now = System.currentTimeMillis()
            journal?.write { begin(current, now) }
        }
        journal?.changed()
    }

    override fun onActivityResumed(activity: Activity) {
        if (!enabled) {
            journal?.changed()
            return
        }
        checkOwner()
        manual?.foreground(activity)
    }

    override fun onActivityPaused(activity: Activity) { manual?.pause(activity) }
    override fun onActivityDestroyed(activity: Activity) { held.remove(activity) }
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit

    fun visible(activity: Activity, kind: ReadKind, book: ReadingBook?) {
        if (!enabled || book == null && window.get() !== activity) return
        if (book != null && window.get() !== activity) {
            change(ReadKind.NOVEL, null)
            change(ReadKind.COMIC, null)
            window = WeakReference(activity)
        }
        change(kind, book)
    }

    fun playback(kind: ReadKind, book: ReadingBook?) {
        if (enabled) change(kind, book)
    }

    private fun change(kind: ReadKind, book: ReadingBook?) {
        if (book != null && book.account != account()) return
        val previous = timeline.change(kind, book, System.currentTimeMillis(), SystemClock.elapsedRealtime())
        if (previous != null) record(previous)
        val main = journal?.main ?: return
        if (sampling != timeline.running) {
            sampling = timeline.running
            main.removeCallbacks(checkpoint)
            if (sampling) main.postDelayed(checkpoint, 60_000L)
        }
        if (previous != null) {
            if (kind == ReadKind.NOVEL || kind == ReadKind.COMIC) flush() else {
                // 音频会逐段切换输出，合并短时间内的落盘。
                if (buffer.size == 1) main.postDelayed(saveAudio, 5000L)
            }
            if (!sampling) manual?.schedule()
        }
    }

    private val saveAudio = Runnable { flush() }
    private val checkpoint = object : Runnable {
        override fun run() {
            if (!enabled) return
            checkOwner()
            timeline.checkpoint(System.currentTimeMillis(), SystemClock.elapsedRealtime(), lastOwner).forEach(::record)
            flush()
            sampling = timeline.running
            if (sampling) journal?.main?.postDelayed(this, 60_000L)
        }
    }

    private fun record(part: ReadingInterval) {
        if (part.end <= part.start) return
        buffer += part
        if (part.kind != ReadKind.NOVEL) return
        val owner = window.get() ?: return
        val parts = held.getOrPut(owner) { mutableListOf() }
        val previous = parts.lastOrNull()
        if (previous != null && previous.book == part.book && previous.end == part.start) {
            parts[parts.lastIndex] = previous.copy(end = part.end)
        } else parts += part
    }

    private fun flush() {
        journal?.main?.removeCallbacks(saveAudio)
        if (buffer.isEmpty()) return
        val parts = buffer.toList()
        buffer.clear()
        journal?.write { append(parts) }
    }

    private fun stopClocks() {
        journal?.main?.removeCallbacks(checkpoint)
        sampling = false
        buffer += timeline.checkpoint(System.currentTimeMillis(), SystemClock.elapsedRealtime(), null)
        window.clear()
        held.clear()
        flush()
    }

    internal fun live() = buffer.toList() + timeline.current(SystemClock.elapsedRealtime())
    internal fun interrupted() = timeline.running || pending.isNotEmpty()

    /** 仅在宿主生命周期明确跳过整个提交、又有本窗口真实可见区间时才允许补报。 */
    fun readerSaved(activity: Activity, skipped: Boolean) {
        if (window.get() === activity) change(ReadKind.NOVEL, null)
        val parts = held.remove(activity) ?: return
        if (!enabled || !skipped || !available) return
        val owner = account() ?: return
        if (!ReaderAccount.signedIn(owner) || parts.any { it.book.account != owner }) return
        journal?.write { ready(parts) }
        manual?.schedule()
    }

    fun hostStarted(event: HostSubmission) {
        val data = journal ?: return
        if (!ModuleLifetime.beginTask()) return
        // 另一个提交可能刚取得了数据库占用，等待回主线程。即使宿主同步完成也要让它重新核对。
        manual?.invalidate()
        val now = System.currentTimeMillis()
        val timeout = Runnable { hostFinished(event, ReportState.UNKNOWN, null, "") }
        pending[event] = timeout
        data.main.postDelayed(timeout, 30_000L)
        data.write { event.rowId = hostStart(event, now) }
    }

    fun hostFinished(event: HostSubmission, state: ReportState, code: Int?, tip: String) {
        val data = journal ?: return
        val timeout = pending.remove(event)
        try {
            timeout?.let(data.main::removeCallbacks)
            data.write {
                val id = event.rowId
                if (id != null) finish(id, state, code, tip)
                else HookDiagnostics.recordResult(ID, "未关联的宿主补传")
            }
        } finally {
            // write 接管落盘期间的代次保护。迟到的回执不再持有网络阶段的计数。
            if (timeout != null) ModuleLifetime.finishTask()
        }
        manual?.schedule()
    }

    fun observe(activity: Activity, listener: (ReadTimeSnapshot) -> Unit): AutoCloseable {
        val data = journal ?: ReadTimeJournal(activity.application).also { journal = it }
        if (enabled) checkOwner()
        val subscription = data.observe(listener)
        return AutoCloseable {
            subscription.close()
            manual?.schedule()
        }
    }

    fun submit(activity: Activity, input: ManualReport) {
        val key = input.book.account
        if (active && key == account()) manual?.submit(activity, key, input) else journal?.changed()
    }

    fun saveLibrary(account: String, library: ReportLibrary, saved: (Boolean) -> Unit) {
        saveForAccount(account, saved) { saveLibrary(account, library) }
    }

    fun saveOptions(account: String, automatic: Boolean, minutes: Int, saved: (Boolean) -> Unit) {
        if (minutes !in 1..1440) return saved(false)
        saveForAccount(account, saved) { saveOptions(account, automatic, minutes) }
    }

    private fun saveForAccount(account: String, saved: (Boolean) -> Unit, write: ReadTimeStore.() -> Unit) {
        val data = journal
        if (data == null || account != account() || !ReaderAccount.signedIn(account)) {
            saved(false)
            return
        }
        manual?.invalidate()
        data.launch {
            val success = runCatching { query(write) }.isSuccess
            saved(success && account == account())
            if (success) {
                changed()
                manual?.schedule()
            } else message(account, "本账号设置保存失败，请重试")
        }
    }

    fun clearHistory(account: String) {
        val data = journal ?: return
        if (account != account() || data.submitting || pending.isNotEmpty()) {
            data.message(account, "请等待当前提交结束后再清除")
            return
        }
        val now = System.currentTimeMillis()
        manual?.invalidate()
        timeline.checkpoint(now, SystemClock.elapsedRealtime(), account)
        held.clear()
        buffer.clear()
        data.launch {
            query { clear(account, now) }
            message(account, "已清除本账号的时长记录，自动补足已关闭")
        }
    }

    fun close() {
        app?.unregisterActivityLifecycleCallbacks(this)
        manual?.configure(false)
        ReadingWindows.close()
        NativeListeningHooks.close()
        HostReports.close()
        val last = buffer + timeline.checkpoint(System.currentTimeMillis(), SystemClock.elapsedRealtime(), null)
        journal?.close(last)
        pending.clear()
        held.clear()
        buffer.clear()
        window.clear()
        manual = null
        journal = null
        app = null
    }
}
