package com.xiyunmn.cwmhook.core.logging

import android.os.Process
import android.util.Log
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale

internal object ModuleLogLineFormatter {
    private val timestamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)

    fun format(
        priority: Int,
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ): String {
        val time = LocalDateTime.now().format(timestamp)
        val priorityName = when (priority) {
            Log.VERBOSE -> "V"
            Log.DEBUG -> "D"
            Log.INFO -> "I"
            Log.WARN -> "W"
            Log.ERROR -> "E"
            Log.ASSERT -> "A"
            else -> priority.toString()
        }
        val base = "$time ${Process.myPid()}/${Thread.currentThread().id} $priorityName/$tag: $message"
        if (throwable == null) return base
        // 宿主异常的 message 可能带有整段请求、正文或本地路径。保留异常类型、因果链和栈帧。
        return buildString {
            append(base)
            val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
            var error: Throwable? = throwable
            while (error != null && seen.add(error)) {
                append(if (error === throwable) "\n" else "\nCaused by: ").append(error.javaClass.name)
                for (frame in error.stackTrace) append("\n    at ").append(frame)
                error = error.cause
            }
        }
    }
}
