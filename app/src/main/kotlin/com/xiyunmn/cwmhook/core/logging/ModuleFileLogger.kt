package com.xiyunmn.cwmhook.core.logging

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.xiyunmn.cwmhook.config.debug.DebugConfigStore
import java.io.File
import java.io.OutputStream
import java.util.concurrent.FutureTask

object ModuleFileLogger {
    private const val TAG = "CWMHook.FileLogger"
    private const val LOG_DIR = "cwmhook/logs"
    private const val LOG_FILE = "cwmhook.log"
    private const val MAX_LOG_BYTES = 1024 * 1024L
    private const val MAX_BACKUP_COUNT = 4
    private const val MAX_EARLY_LINES = 240
    private const val MAX_THROTTLE_KEYS = 256
    private const val MAX_LINE_CHARS = 32 * 1024

    private val lock = Any()
    private val earlyLines = ArrayDeque<String>()
    private val throttler = ModuleLogThrottler(MAX_THROTTLE_KEYS)

    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var writer: ModuleLogFileWriter? = null
    @Volatile private var initialized = false
    @Volatile private var fileLoggingEnabled = false
    internal val recording get() = !initialized || fileLoggingEnabled
    private var droppedEarlyLines = 0

    fun init(context: Context, processName: String) {
        val appContext = context.applicationContext ?: context
        val dir = File(appContext.filesDir, LOG_DIR)
        val enabled = DebugConfigStore.readLocal(appContext).detailedFileLogEnabled
        synchronized(lock) {
            if (!initialized) {
                writer = ModuleLogFileWriter(dir, LOG_FILE, MAX_LOG_BYTES, MAX_BACKUP_COUNT)
                if (enabled) {
                    val lines = buildList {
                        add(ModuleLogLineFormatter.format(Log.INFO, TAG, "Logger initialized process=$processName"))
                        if (droppedEarlyLines > 0) {
                            add(ModuleLogLineFormatter.format(Log.WARN, TAG, "Dropped $droppedEarlyLines early lines"))
                        }
                        addAll(earlyLines)
                    }
                    enqueueLocked(lines)
                }
                earlyLines.clear()
                droppedEarlyLines = 0
            }
            fileLoggingEnabled = enabled
            initialized = true
        }
    }

    fun setDetailedFileLoggingEnabled(enabled: Boolean) {
        synchronized(lock) {
            if (fileLoggingEnabled == enabled) return
            if (initialized) {
                val state = if (enabled) "enabled" else "disabled"
                enqueueLocked(listOf(ModuleLogLineFormatter.format(Log.INFO, TAG, "Detailed file logging $state")))
            }
            fileLoggingEnabled = enabled
        }
    }

    fun shutdownForHotReload() {
        val thread = synchronized(lock) {
            val currentThread = handlerThread
            handler = null
            handlerThread = null
            writer = null
            initialized = false
            fileLoggingEnabled = false
            earlyLines.clear()
            droppedEarlyLines = 0
            currentThread
        } ?: return
        thread.quitSafely()
        runCatching { thread.join(1_500L) }
            .onFailure { throwable -> Log.w(TAG, "Failed waiting for logger shutdown", throwable) }
    }

    // 只从文件选择器或 IO 协程调用。等待队列中更早的写入，压缩、SAF 写入均留在调用线程。
    private fun <T> afterPending(action: (ModuleLogFileWriter) -> T): T {
        val task = synchronized(lock) {
            val target = checkNotNull(writer)
            val queue = handler
            val pending = FutureTask { action(target) }
            if (queue != null && Thread.currentThread() !== handlerThread) check(queue.post(pending))
            else pending.run()
            pending
        }
        return task.get()
    }

    internal fun hasLogs(): Boolean = afterPending { it.hasLogs() }

    internal fun export(diagnostics: String, openOutput: () -> OutputStream): Int {
        val files = afterPending { it.snapshot() }
        return files.export(diagnostics, openOutput)
    }

    internal fun clear(): Boolean = afterPending { it.clear() }

    fun i(tag: String, message: String, throwable: Throwable? = null) {
        log(Log.INFO, tag, message, throwable)
    }

    fun w(tag: String, message: String, throwable: Throwable? = null) {
        log(Log.WARN, tag, message, throwable)
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        log(Log.ERROR, tag, message, throwable)
    }

    fun throttled(
        key: String,
        intervalMs: Long,
        priority: Int,
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        if (!shouldLog(key, intervalMs)) return
        log(priority, tag, message, throwable)
    }

    internal fun shouldLog(key: String, intervalMs: Long) =
        recording && throttler.shouldLog(key, intervalMs, SystemClock.uptimeMillis())

    internal inline fun throttledDebug(tag: String, owner: Any, intervalMs: Long, message: () -> String) {
        if (!recording) return
        if (shouldLog("$tag:${System.identityHashCode(owner)}", intervalMs)) log(Log.DEBUG, tag, message())
    }

    fun log(priority: Int, tag: String, message: String, throwable: Throwable? = null) {
        if (!recording) return
        val line = trimLine(ModuleLogLineFormatter.format(priority, tag, message, throwable))
        synchronized(lock) {
            if (!initialized) {
                if (earlyLines.size >= MAX_EARLY_LINES) {
                    earlyLines.removeFirst()
                    droppedEarlyLines++
                }
                earlyLines.addLast(line)
            } else if (fileLoggingEnabled) {
                enqueueLocked(listOf(line))
            }
        }
    }

    // 停止记录后仍让已接收的事件按顺序落盘，包括关闭开关的最后一条。
    private fun enqueueLocked(lines: List<String>) {
        val target = writer ?: return
        val queue = handler ?: HandlerThread("CWMHookFileLogger", Process.THREAD_PRIORITY_BACKGROUND).let { thread ->
            thread.start()
            handlerThread = thread
            Handler(thread.looper).also { handler = it }
        }
        queue.post {
            try {
                target.write(lines)
            } catch (failure: Throwable) {
                Log.e(TAG, "Failed to write module log: ${failure.javaClass.simpleName}")
            }
        }
    }

    private fun trimLine(line: String): String {
        if (line.length <= MAX_LINE_CHARS) {
            return line
        }
        return line.take(MAX_LINE_CHARS) + "\n... truncated by CWMHook file logger ..."
    }
}
