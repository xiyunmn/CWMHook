package com.xiyunmn.cwmhook.feature.listening.audio

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice
import com.xiyunmn.cwmhook.feature.listening.voice.ProviderApi
import com.xiyunmn.cwmhook.feature.listening.voice.ProviderHttp
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceProblem
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 由会话从同一章截取。只有上一段自然播完时才能沿用上一个窗口。 */
internal class SpeechWindow(
    val index: Int,
    val following: List<String>,
    val continuing: Boolean,
    val allowed: () -> Boolean,
) {
    companion object {
        const val AHEAD = 2
    }
}

/** 一次连续朗读对应一个队列。音频线程独占段序、文件和回调，网络线程只写自己的临时文件。 */
internal class PlatformSpeechQueue(
    private val app: Context,
    private val audio: Handler,
    val voice: ListeningVoice,
    private val authorized: () -> Boolean,
    private val throttle: Throttle,
    private val temporaryFile: () -> File?,
) {
    // 由同一输出持有，手动定位不会绕过服务刚返回的等待时间。
    class Throttle {
        var profileId: String? = null
        var until = 0L
        var serialUntil = 0L
    }

    private class Part(val index: Int, val text: String) {
        var request: Request? = null
        var ready: File? = null
        var problem: String? = null
        var rejections = 0
    }

    private class Receiver(val onReady: (File) -> Unit, val onError: (String) -> Unit)

    @Volatile private var closed = false
    @Volatile private var paused = false
    private val parts = ArrayDeque<Part>()
    private var receiver: Receiver? = null
    private var playing = false
    private var nextPrefetch = 0L
    private val wake = Runnable { pump() }
    private val expire = Runnable {
        if (paused) lookahead().forEach(::discard)
    }

    fun allowed(): Boolean = !closed && runCatching(authorized).getOrDefault(false)

    private fun lookahead() = if (receiver == null) parts else parts.drop(1)

    fun take(window: SpeechWindow, text: String, onReady: (File) -> Unit, onError: (String) -> Unit) {
        if (closed) return
        val first = parts.firstOrNull()
        if (first != null && (first.index != window.index || first.text != text)) clear()
        if (parts.isEmpty()) parts.addLast(Part(window.index, text))
        while (parts.size <= minOf(window.following.size, SpeechWindow.AHEAD)) {
            parts.addLast(Part(window.index + parts.size, window.following[parts.size - 1]))
        }
        playing = false
        receiver = Receiver(onReady, onError)
        pump()
    }

    fun started() {
        if (playing || closed) return
        playing = true
        pump()
    }

    /** 暂停和试听停止推送后文。保留当前段，已完成的后文允许短时间续用。 */
    fun hold(value: Boolean) {
        paused = value
        audio.post {
            if (closed || paused != value) return@post
            audio.removeCallbacks(expire)
            if (!value) return@post pump()
            audio.removeCallbacks(wake)
            for (part in lookahead()) {
                val request = part.request ?: continue
                // 只撤回排队中的请求。服务端已接收的合成可能已经计费，短暂停顿后复用结果。
                if (workers.remove(request)) discard(part)
            }
            audio.postDelayed(expire, 10 * 60_000L)
        }
    }

    fun close() {
        closed = true
        audio.post { clear() }
    }

    private fun clear() {
        audio.removeCallbacks(wake)
        audio.removeCallbacks(expire)
        receiver = null
        playing = false
        parts.forEach(::discard)
        parts.clear()
    }

    private fun discard(part: Part) {
        part.request?.let {
            part.request = null
            audio.removeCallbacks(it.timeout)
            workers.remove(it)
            it.http.cancel()
            it.file.delete()
        }
        part.ready?.delete()
        part.ready = null
    }

    private fun fail(message: String) {
        val waiting = receiver
        clear()
        waiting?.onError?.invoke(message)
    }

    private fun pump() {
        audio.removeCallbacks(wake)
        if (closed || parts.isEmpty()) return
        val waiting = receiver
        if (waiting != null) {
            val first = parts.first()
            if (first.request != null) return
            first.problem?.let { return fail(it) }
            first.ready?.let { file ->
                if (!allowed()) return fail(DENIED)
                parts.removeFirst()
                receiver = null
                // 文件所有权只转交一次。只有播放器结束回调可以推进下一个窗口。
                waiting.onReady(file)
            }
        }
        if (paused || closed || parts.isEmpty() || receiver == null && !playing) return
        val now = SystemClock.elapsedRealtime()
        val throttled = throttle.profileId == voice.profileId
        if (throttled && now < throttle.until) {
            val delay = throttle.until - now
            if (delay > MAX_WAIT_MS) {
                if (receiver != null) fail(LIMITED)
            } else audio.postDelayed(wake, delay)
            return
        }
        // 当前段真正起播后才允许两个预取请求错峰并行。
        val next = parts.firstOrNull { it.ready == null && it.request == null } ?: return
        if (next.problem != null) return
        if (receiver == null) {
            if (throttled && now < throttle.serialUntil && parts.any { it.request != null }) return
            if (now < nextPrefetch) {
                audio.postDelayed(wake, nextPrefetch - now)
                return
            }
        }
        if (!allowed()) return fail(DENIED)
        val file = temporaryFile() ?: return reject(next, "无法创建朗读缓存")
        val request = Request(next, file)
        next.request = request
        try {
            workers.execute(request)
        } catch (_: RejectedExecutionException) {
            discard(next)
            return reject(next, "无法启动语音请求，请稍后重试")
        }
        audio.postDelayed(request.timeout, 60_000L)
        nextPrefetch = now + SPACING_MS
        if (receiver == null && next !== parts.last()) audio.postDelayed(wake, SPACING_MS)
    }

    private fun reject(part: Part, reason: String) {
        part.problem = reason
        if (receiver != null) fail(reason)
    }

    private inner class Request(val part: Part, val file: File) : Runnable {
        val http = ProviderHttp()
        val timeout = Runnable {
            if (part.request === this) {
                discard(part)
                part.problem = ProviderHttp.TIMEOUT
                pump()
            }
        }

        override fun run() {
            val problem = if (!ModuleLifetime.beginTask()) DENIED else try {
                http.checkActive()
                if (!allowed()) DENIED else {
                    ProviderApi.download(app, voice, part.text, 1f, file, http)
                    null
                }
            } catch (failure: Exception) {
                (failure as? VoiceProblem)?.message ?: "在线语音下载失败，请检查服务配置"
            } finally {
                ModuleLifetime.finishTask()
            }
            if (!audio.post { complete(problem) }) file.delete()
        }

        private fun complete(problem: String?) {
            if (part.request !== this || closed) return
            audio.removeCallbacks(timeout)
            part.request = null
            if (problem == null) {
                part.ready = file
            } else {
                file.delete()
                val retry = http.retryAfterMs
                if (retry != null) backoff(part, retry) else part.problem = problem
            }
            pump()
        }
    }

    // 只自动重发明确遭到拒绝的请求。超时、断线和解析失败都可能已经扣费。
    private fun backoff(part: Part, retry: Long) {
        val now = SystemClock.elapsedRealtime()
        val delay = maxOf(retry, 1_000L shl part.rejections)
        if (throttle.profileId != voice.profileId) {
            throttle.profileId = voice.profileId
            throttle.until = 0L
        }
        throttle.until = maxOf(throttle.until, now + delay.coerceAtMost(86_400_000L))
        throttle.serialUntil = throttle.until + 30_000L
        if (++part.rejections > 2) part.problem = LIMITED
    }

    companion object {
        const val DENIED = "阅读账号或语音授权已变更，请重新选择音色"
        private const val LIMITED = "语音服务请求过于频繁，请稍后继续"
        private const val MAX_WAIT_MS = 60_000L
        private const val SPACING_MS = 400L

        // 旧请求断开连接期间也占用原来的槽位。切书或重建输出不能突破并发上限。
        private val workers = ThreadPoolExecutor(2, 2, 15L, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(2)) { task: Runnable ->
            Thread(task, "CWMHook-SpeechSynthesis")
        }.apply { allowCoreThreadTimeOut(true) }
    }
}
