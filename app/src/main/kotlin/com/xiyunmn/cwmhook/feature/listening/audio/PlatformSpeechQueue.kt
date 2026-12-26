package com.xiyunmn.cwmhook.feature.listening.audio

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.feature.listening.voice.FishNarration
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice
import com.xiyunmn.cwmhook.feature.listening.voice.ProviderApi
import com.xiyunmn.cwmhook.feature.listening.voice.ProviderHttp
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceProblem
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceStore
import com.xiyunmn.cwmhook.feature.listening.voice.WesternSpeech
import com.xiyunmn.cwmhook.feature.listening.voice.ProviderKind
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 一次已授权章节加载使用同一 scope。音频线程只读取定位时的快照。 */
internal class SpeechWindow(
    val scope: Any,
    val index: Int,
    val fullText: String,
    val from: Int,
    val fraction: Double,
    val following: List<Upcoming>,
    val continuing: Boolean,
    val onWaiting: () -> Unit,
    val allowed: () -> Boolean,
) {
    class Upcoming(val text: String, val durationMs: Long)

    fun isAllowed() = runCatching(allowed).getOrDefault(false)

    // 与 Media3 的缓冲时长换算一致。时间轴是 1× 时长，倍速越高，需提前准备的正文越多。
    fun aheadCount(rate: Float, silent: (Int) -> Boolean): Int {
        val target = (BUFFER_MS * rate).toLong()
        var buffered = 0L
        var spoken = 0
        val limit = minOf(following.size, MAX_AHEAD)
        for (offset in 0 until limit) {
            if (silent(offset)) continue
            buffered += following[offset].durationMs
            spoken++
            if (spoken >= DEFAULT_AHEAD && buffered >= target) return offset + 1
        }
        return limit
    }

    companion object {
        const val DEFAULT_AHEAD = 4
        private const val BUFFER_MS = 30_000L
        const val MAX_AHEAD = 12
    }
}

/** 一次连续朗读对应一个队列。音频线程独占段序、文件和回调，网络线程只写自己的临时文件。 */
internal class PlatformSpeechQueue(
    private val app: Context,
    private val audio: Handler,
    private val voice: ListeningVoice,
    private val authorized: () -> Boolean,
    private val throttle: Throttle,
    private val replay: SpeechReplay,
    private val temporaryFile: () -> File?,
) {
    // 由同一输出持有，手动定位不会绕过服务刚返回的等待时间。
    class Throttle {
        var profileId: String? = null
        var until = 0L
        var serialUntil = 0L
    }

    private class Part(val index: Int, val text: String, val estimatedMs: Long = 0L) {
        var request: Request? = null
        var ready: File? = null
        var silent = false
        var problem: String? = null
        var rejections = 0
    }

    private class Receiver(val onReady: (File?, Boolean) -> Unit, val onError: (String) -> Unit) {
        val since = SystemClock.elapsedRealtime()
    }

    // The worker unlocks the source once per continuous queue. Authorization is checked per request and on delivery.
    private val source by lazy { VoiceStore(app).unlocked(voice) }
    private val sequence = nextSequence.incrementAndGet()

    @Volatile private var closed = false
    @Volatile private var paused = false
    private val parts = ArrayDeque<Part>()
    private var receiver: Receiver? = null
    private var window: SpeechWindow? = null
    private var playbackRate = 1f
    private var started = false
    private var nextPrefetch = 0L
    private val wake = Runnable { pump() }
    private val expire = Runnable {
        if (paused) lookahead().forEach(::discard)
    }

    fun allowed(): Boolean = !closed && runCatching(authorized).getOrDefault(false)

    private fun lookahead() = if (receiver == null) parts else parts.drop(1)

    fun take(
        window: SpeechWindow,
        text: String,
        cached: Boolean,
        onReady: (File?, Boolean) -> Unit,
        onError: (String) -> Unit,
    ): Boolean {
        if (closed) return false
        if (!window.continuing || cached || parts.firstOrNull()?.index != window.index) {
            // 同章定位复用重合的成品和在途请求，当前段优先，真正起播后再补后文。
            audio.removeCallbacks(wake)
            audio.removeCallbacks(expire)
            started = false
            val old = parts.associateByTo(linkedMapOf()) { it.index }
            parts.clear()
            if (!cached) {
                val current = old[window.index]
                if (current != null && current.problem == null && (current.text == window.fullText || current.text == text)) {
                    parts.addLast(current)
                    old.remove(window.index)
                } else parts.addLast(Part(window.index, text))
            }
            window.following.forEachIndexed { offset, upcoming ->
                val index = window.index + offset + 1
                val part = old[index]
                if (part != null && part.text == upcoming.text) {
                    parts.addLast(part)
                    old.remove(index)
                } else parts.addLast(Part(index, upcoming.text, upcoming.durationMs))
            }
            // 快进跨过的已完成预取同样可供回听。只保存已知为整段的成功结果。
            for (part in old.values) {
                val file = part.ready
                if (file != null && part.estimatedMs > 0L) {
                    part.ready = null
                    replay.keep(part.index, SpeechReplay.Clip(
                        file, part.text, 0, 0.0, 1f, SpeechMarkers(part.text.length), part.estimatedMs,
                    ))
                }
                discard(part)
            }
        }
        this.window = window
        if (cached) {
            receiver = null
            return false
        }
        receiver = Receiver(onReady, onError)
        pump()
        return receiver != null
    }

    fun reposition() {
        paused = false
        audio.post {
            receiver = null
            started = false
            window = null
            audio.removeCallbacks(wake)
            audio.removeCallbacks(expire)
        }
    }

    fun started(rate: Float) {
        if (closed) return
        started = true
        playbackRate = rate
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
        window = null
        started = false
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

    /** 变速或时长校准使窗口缩小时保留已付费的音频，只暂停向更远处提交。 */
    private fun nextPart(): Part? {
        val current = window ?: return null
        val waiting = receiver != null
        if (waiting && parts.first().request == null) return parts.first()
        if (!started) return null
        val first = if (waiting) 1 else 0
        val depth = current.aheadCount(playbackRate) { parts.getOrNull(first + it)?.silent == true }
        for (offset in 0 until depth) {
            val upcoming = current.following[offset]
            val part = parts.getOrNull(first + offset) ?: Part(
                current.index + 1 + offset, upcoming.text, upcoming.durationMs,
            ).also(parts::addLast)
            if (part.problem != null) return null
            if (replay.hasFull(part.index, part.text)) continue
            if (!part.silent && part.ready == null && part.request == null) return part
        }
        return null
    }

    private fun pump() {
        audio.removeCallbacks(wake)
        if (closed || window == null) return
        val waiting = receiver
        if (waiting != null) {
            val first = parts.first()
            first.problem?.let { return fail(it) }
            if (first.silent || first.ready != null) {
                if (!allowed()) return fail(DENIED)
                parts.removeFirst()
                receiver = null
                val waited = SystemClock.elapsedRealtime() - waiting.since
                if (started && waited > 0L) {
                    ModuleFileLogger.i("CWMHook.Speech", "queue=$sequence part=${first.index} waitMs=$waited rate=$playbackRate")
                }
                // 文件所有权只转交一次。只有播放器结束回调可以推进下一个窗口。
                waiting.onReady(first.ready, first.text == window?.fullText)
                if (window == null || closed) return
            }
        }
        if (paused || closed) return
        val next = nextPart() ?: return
        val prefetch = receiver == null || next !== parts.first()
        val now = SystemClock.elapsedRealtime()
        val throttled = throttle.profileId == voice.profileId
        if (throttled && now < throttle.until) {
            val delay = throttle.until - now
            if (delay > MAX_WAIT_MS) {
                if (!prefetch) fail(LIMITED)
            } else audio.postDelayed(wake, delay)
            return
        }
        // 预取深度与并发数独立。段末等候已在合成的下一段时，另一槽仍可补充后文。
        val concurrency = if (throttled && now < throttle.serialUntil) 1 else MAX_CONCURRENT
        if (parts.count { it.request != null } >= concurrency) return
        if (prefetch && now < nextPrefetch) {
            audio.postDelayed(wake, nextPrefetch - now)
            return
        }
        if (!allowed()) return fail(DENIED)
        val file = temporaryFile() ?: return reject(next, "无法创建朗读缓存")
        val request = Request(next, file, prefetch)
        next.request = request
        try {
            workers.execute(request)
        } catch (_: RejectedExecutionException) {
            discard(next)
            return reject(next, "无法启动语音请求，请稍后重试")
        }
        audio.postDelayed(request.timeout, 60_000L)
        nextPrefetch = now + SPACING_MS
        if (started && concurrency > 1) audio.postDelayed(wake, SPACING_MS)
    }

    private fun reject(part: Part, reason: String) {
        part.problem = reason
        if (receiver != null && parts.first() === part) fail(reason)
    }

    private inner class Request(val part: Part, val file: File, private val prefetch: Boolean) : Runnable {
        val http = ProviderHttp()
        private var silent = false
        private var sentBytes = 0
        private var model = "other"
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
                    val profile = source
                    val text = if (profile.fishAudio) {
                        model = profile.model.takeIf { it in WesternSpeech.models(ProviderKind.FISH) } ?: "fish-compatible"
                        FishNarration.prepare(part.text)
                    } else part.text
                    silent = text.isEmpty()
                    if (!silent) {
                        sentBytes = text.toByteArray().size
                        http.checkActive()
                        if (!allowed()) throw VoiceProblem(DENIED)
                        ProviderApi.download(app, voice, text, 1f, file, http, profile)
                    }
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
            if (part.request !== this || closed) {
                file.delete()
                return
            }
            audio.removeCallbacks(timeout)
            part.request = null
            val result = when {
                problem != null -> http.failure?.name ?: "failed"
                silent -> "no_speech"
                else -> "ready"
            }
            ModuleFileLogger.i("CWMHook.Speech", "queue=$sequence part=${part.index} prefetch=$prefetch " +
                "model=$model chars=${part.text.length} utf8=$sentBytes body=${http.bodySize} " +
                "http=${http.status ?: 0} retry=${part.rejections} result=$result")
            if (problem == null && silent) {
                part.silent = true
                file.delete()
            } else if (problem == null) {
                part.ready = file
            } else {
                file.delete()
                val retry = http.retryAfterMs
                if (retry != null) backoff(part, retry, problem) else part.problem = problem
            }
            pump()
        }
    }

    // 只自动重发明确遭到拒绝的请求。超时、断线和解析失败都可能已经扣费。
    private fun backoff(part: Part, retry: Long, reason: String) {
        val now = SystemClock.elapsedRealtime()
        val delay = maxOf(retry, 1_000L shl part.rejections)
        if (throttle.profileId != voice.profileId) {
            throttle.profileId = voice.profileId
            throttle.until = 0L
        }
        throttle.until = maxOf(throttle.until, now + delay.coerceAtMost(86_400_000L))
        throttle.serialUntil = throttle.until + 30_000L
        if (++part.rejections > 2 || delay > MAX_WAIT_MS) part.problem = reason
    }

    companion object {
        private val nextSequence = AtomicInteger()
        const val DENIED = "阅读账号或语音授权已变更，请重新选择音色"
        private const val LIMITED = "语音服务请求过于频繁，请稍后继续"
        private const val MAX_WAIT_MS = 60_000L
        private const val SPACING_MS = 400L
        private const val MAX_CONCURRENT = 2

        // 旧请求断开连接期间也占用原来的槽位。切书或重建输出不能突破并发上限。
        private val workers = ThreadPoolExecutor(
            MAX_CONCURRENT, MAX_CONCURRENT, 15L, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(MAX_CONCURRENT),
        ) { task: Runnable ->
            Thread(task, "CWMHook-SpeechSynthesis")
        }.apply { allowCoreThreadTimeOut(true) }
    }
}
