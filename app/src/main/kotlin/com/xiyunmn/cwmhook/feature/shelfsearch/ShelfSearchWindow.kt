package com.xiyunmn.cwmhook.feature.shelfsearch

import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.host.bookshelf.ShelfHost
import com.xiyunmn.cwmhook.host.bookshelf.ShelfTitle
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

internal class ShelfSearchWindow(
    private val host: ShelfHost,
    val title: ShelfTitle,
    private val worker: Executor,
    private val onClose: (ShelfSearchWindow) -> Unit,
) {
    private val activity = title.activity
    private val reader = host.currentReader()
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicLong()
    private val pendingDeliveries = mutableSetOf<Long>()
    private var displayed = -1L
    @Volatile private var closed = false
    private val dialog = Dialog(activity)
    private val palette = HostSkinPalette.from(activity)
    private val panel = ShelfSearchPanel(activity, palette, ::refresh, ::close, ::openDetail)

    fun show() {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(panel.root)
        dialog.setOnDismissListener { release() }
        dialog.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(palette.rowBackground)
                cornerRadius = 14 * activity.resources.displayMetrics.density
            })
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
        val decor = activity.window.decorView
        dialog.window?.setLayout((decor.width * 0.94f).toInt(), (decor.height * 0.80f).toInt())
        refresh()
    }

    fun close() {
        release()
        dialog.setOnDismissListener(null)
        if (dialog.isShowing) runCatching { dialog.dismiss() }
            .onFailure { ModuleFileLogger.w(ShelfSearchFeature.TAG, "Dismiss failed", it) }
    }

    private fun release() {
        if (closed) return
        val cancelled = synchronized(pendingDeliveries) {
            closed = true
            generation.incrementAndGet()
            main.removeCallbacksAndMessages(null)
            pendingDeliveries.size.also { pendingDeliveries.clear() }
        }
        // 仍在查库的任务由工作线程结束，只接管已经入队但还没开始交付的任务。
        repeat(cancelled) { ModuleLifetime.finishTask() }
        onClose(this)
    }

    // DAO 通知可能来自同步线程。立即让结果失效，同一轮批量写入结束后再读一次。
    fun invalidateBooks() {
        if (closed) return
        val next = generation.incrementAndGet()
        main.post {
            if (current(next)) {
                panel.message("正在更新本机书架…")
                main.postDelayed({ if (current(next)) load(next) }, 250L)
            }
        }
    }

    private fun refresh() {
        val next = generation.incrementAndGet()
        if (!current(next)) return
        panel.message("正在读取本机书架…")
        load(next)
    }

    private fun current(token: Long): Boolean {
        if (closed || token != generation.get() || XposedCompat.isRetiring()) return false
        val sameReader = runCatching { host.currentReader() == reader }.getOrElse {
            ModuleFileLogger.w(ShelfSearchFeature.TAG, "Reader check failed", it)
            false
        }
        if (!sameReader || !dialog.isShowing || !title.bar.isAttachedToWindow || activity.isFinishing || activity.isDestroyed) {
            close()
            return false
        }
        return true
    }

    private fun load(token: Long) {
        val readerId = reader ?: run {
            panel.message("请先登录，再打开书架搜索")
            return
        }
        if (!ModuleLifetime.beginTask()) return
        try {
            worker.execute {
                var posted = false
                try {
                    val result = runCatching {
                        ShelfSnapshot.read(host, readerId) { closed || token != generation.get() }
                    }
                    posted = postResult(token, result)
                } finally {
                    if (!posted) ModuleLifetime.finishTask()
                }
            }
        } catch (failure: Throwable) {
            try {
                failed(failure)
            } finally {
                ModuleLifetime.finishTask()
            }
        }
    }

    // 投递成功才移交计数。主线程先取走 token，交付期间即使关闭窗口也不会重复释放。
    private fun postResult(token: Long, result: Result<ShelfSnapshot?>): Boolean = synchronized(pendingDeliveries) {
        if (closed || token != generation.get()) return false
        val accepted = main.post {
            if (!synchronized(pendingDeliveries) { pendingDeliveries.remove(token) }) return@post
            try {
                publish(token, result)
            } finally {
                ModuleLifetime.finishTask()
            }
        }
        if (accepted) pendingDeliveries.add(token)
        accepted
    }

    private fun publish(token: Long, result: Result<ShelfSnapshot?>) {
        if (!current(token)) return
        val data = result.getOrElse {
            failed(it)
            return
        }
        if (data == null) {
            close()
            return
        }
        displayed = token
        panel.show(data)
    }

    private fun failed(failure: Throwable) {
        val cause = failure.cause ?: failure
        ModuleFileLogger.e(ShelfSearchFeature.TAG, "Shelf read failed: ${cause.javaClass.name} at ${cause.stackTrace.firstOrNull()}")
        panel.message("读取本机书架失败，请点刷新重试")
    }

    private fun openDetail(id: String) {
        if (!current(displayed)) return
        runCatching { host.openDetail(activity, id) }
            .onSuccess { close() }
            .onFailure {
                ModuleFileLogger.e(ShelfSearchFeature.TAG, "Cannot open book detail", it)
                Toast.makeText(activity, "无法打开书籍详情", Toast.LENGTH_SHORT).show()
            }
    }
}
