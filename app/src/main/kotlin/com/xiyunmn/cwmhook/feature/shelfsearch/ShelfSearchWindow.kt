package com.xiyunmn.cwmhook.feature.shelfsearch

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.host.bookshelf.ShelfGroup
import com.xiyunmn.cwmhook.host.bookshelf.ShelfHost
import com.xiyunmn.cwmhook.host.bookshelf.ShelfTitle
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

internal class ShelfSearchWindow(
    private val host: ShelfHost,
    val title: ShelfTitle,
    private val worker: Executor,
    private val menu: ShelfSearchMenu?,
    private val onClose: (ShelfSearchWindow) -> Unit,
) {
    private val activity = title.activity
    private val reader = host.currentReader()
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicLong()
    private val pendingDeliveries = mutableSetOf<Any>()
    private var hasResults = false
    private var openingMenu = -1L
    @Volatile private var closed = false
    private val panel = ShelfSearchPanel(activity, HostSkinPalette.from(activity), ::refresh, ::back, ::openDetail, ::openMenu)
    private val overlay = ShelfSearchOverlay(title, panel, ::back)

    fun show() {
        overlay.attach()
        refresh()
    }

    private fun back() {
        if (!panel.root.isShown || menu?.dismiss(title) != true) close()
    }

    fun close() {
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
        runCatching { menu?.dismiss(title) }
            .onFailure { ModuleFileLogger.w(ShelfSearchFeature.TAG, "Cannot dismiss native book menu", it) }
        runCatching { overlay.close() }
            .onFailure { ModuleFileLogger.w(ShelfSearchFeature.TAG, "Cannot remove shelf search", it) }
    }

    // DAO 通知可能来自同步线程。旧请求立即失效，列表等新数据就绪后再替换。
    fun invalidateBooks() {
        if (closed) return
        val next = generation.incrementAndGet()
        main.post {
            if (current(next)) {
                menu?.dismiss(title)
                main.postDelayed({ if (current(next)) load(next) }, 250L)
            }
        }
    }

    private fun refresh() {
        val next = generation.incrementAndGet()
        if (!current(next)) return
        if (!hasResults) panel.message("正在读取本机书架…")
        load(next)
    }

    private fun current(token: Long): Boolean {
        if (closed || token != generation.get() || XposedCompat.isRetiring()) return false
        val sameReader = runCatching { host.currentReader() == reader }.getOrElse {
            ModuleFileLogger.w(ShelfSearchFeature.TAG, "Reader check failed", it)
            false
        }
        if (!sameReader || !panel.root.isAttachedToWindow || !title.bar.isAttachedToWindow || activity.isFinishing || activity.isDestroyed) {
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
        submit(token, { ShelfSnapshot.read(host, readerId) { closed || token != generation.get() } }, ::publish)
    }

    private fun <T> submit(token: Long, read: () -> T, deliver: (Result<T>) -> Unit) {
        if (!ModuleLifetime.beginTask()) return
        try {
            worker.execute {
                var posted = false
                try {
                    val result = runCatching(read)
                    posted = postResult(token) { deliver(result) }
                } finally {
                    if (!posted) ModuleLifetime.finishTask()
                }
            }
        } catch (failure: Throwable) {
            try {
                if (current(token)) deliver(Result.failure(failure))
            } finally {
                ModuleLifetime.finishTask()
            }
        }
    }

    // 后台刷新时仍可点开菜单。同代的整架查询与单书查询须分别交付和释放。
    private fun postResult(token: Long, deliver: () -> Unit): Boolean = synchronized(pendingDeliveries) {
        if (closed || token != generation.get()) return false
        val delivery = Any()
        val accepted = main.post {
            if (!synchronized(pendingDeliveries) { pendingDeliveries.remove(delivery) }) return@post
            try {
                if (current(token)) deliver()
            } finally {
                ModuleLifetime.finishTask()
            }
        }
        if (accepted) pendingDeliveries.add(delivery)
        accepted
    }

    private fun publish(result: Result<ShelfSnapshot?>) {
        val data = result.getOrElse {
            failed(it)
            return
        }
        if (data == null) {
            close()
            return
        }
        hasResults = true
        panel.show(data)
    }

    private fun openMenu(item: ShelfMatch, group: ShelfGroup) {
        val token = generation.get()
        val readerId = reader ?: return
        if (!hasResults || openingMenu == token || !current(token) || group !in item.groups) return
        val actions = menu ?: run {
            Toast.makeText(activity, "书架菜单暂不可用", Toast.LENGTH_SHORT).show()
            return
        }
        val bookId = item.book.bookId
        openingMenu = token
        submit(token, { actions.api.readRow(group.id, bookId) }) { result ->
            openingMenu = -1L
            result.mapCatching { row ->
                if (row == null) {
                    invalidateBooks()
                    return@mapCatching
                }
                if (!actions.show(title, row, readerId, group.id, bookId)) {
                    Toast.makeText(activity, "书架正在更新，请稍后重试", Toast.LENGTH_SHORT).show()
                }
            }.onFailure {
                ModuleFileLogger.w(ShelfSearchFeature.TAG, "Cannot show native book menu", it)
                Toast.makeText(activity, "无法打开书架菜单", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun failed(failure: Throwable) {
        hasResults = false
        val cause = failure.cause ?: failure
        ModuleFileLogger.e(ShelfSearchFeature.TAG, "Shelf read failed: ${cause.javaClass.name} at ${cause.stackTrace.firstOrNull()}")
        panel.message("读取本机书架失败", canRetry = true)
    }

    private fun openDetail(id: String) {
        if (!hasResults || !current(generation.get())) return
        runCatching { host.openDetail(activity, id) }
            .onSuccess { close() }
            .onFailure {
                ModuleFileLogger.e(ShelfSearchFeature.TAG, "Cannot open book detail", it)
                Toast.makeText(activity, "无法打开书籍详情", Toast.LENGTH_SHORT).show()
            }
    }
}
