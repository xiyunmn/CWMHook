package com.xiyunmn.cwmhook.feature.listening.audio

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.feature.listening.voice.DeviceEngine
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice
import com.xiyunmn.cwmhook.feature.listening.voice.OnlineSpeechRequest
import com.xiyunmn.cwmhook.feature.listening.voice.ProviderApi
import com.xiyunmn.cwmhook.feature.listening.voice.ProviderHttp
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceProblem
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** 主线程持有当前段和超时计时器。引擎、播放器和临时文件由同一个音频线程管理。 */
internal class SpeechOutput(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("CWMHook-Speech").apply { start() }
    private val audio = Handler(thread.looper)
    private val downloads = Executors.newSingleThreadExecutor { Thread(it, "CWMHook-SpeechDownload") }
    private val throttle = PlatformSpeechQueue.Throttle()
    private var queue: PlatformSpeechQueue? = null
    private var replay: SpeechReplay? = null
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    @Volatile private var current: Segment? = null
    val platform get() = current?.platform == true
    private var released = false
    private var engine: Engine? = null
    private var nextId = 0L

    fun speak(
        text: String,
        voice: ListeningVoice,
        speed: Float,
        window: SpeechWindow? = null,
        onPlayback: (Boolean) -> Unit = {},
        onStart: (Long, Float) -> Unit,
        onRange: (Int, Int) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit,
    ) {
        if (released) return onError("朗读已结束")
        if (window == null || replay?.matches(window, voice, speed) != true) {
            stop()
        } else if (!window.continuing || current != null) {
            queue?.reposition()
            detachSegment()
        }
        if (text.isBlank()) return onError("当前片段没有可朗读的内容")
        if (!speed.isFinite()) return onError("朗读语速无效")
        if (window != null && replay == null) {
            val history = SpeechReplay(window.scope, voice, speed, audio)
            replay = history
            if (voice.profileId != null) {
                queue = PlatformSpeechQueue(app, audio, voice, window.allowed, throttle, history, ::temporaryFile)
            }
        }
        val segment = Segment(text, voice, speed.coerceIn(0.5f, 3f), onPlayback, onStart, onRange,
            onDone, onError, queue, window, replay)
        current = segment
        segment.start()
    }

    /** 平台语音从请求提交起即可暂停，其他来源仍只保留已开始播放的文件。 */
    fun pause(): Boolean {
        if (current?.setPaused(true) != true) return false
        queue?.hold(true)
        return true
    }

    fun changeSpeed(rate: Float) {
        current?.changeSpeed(rate)
    }

    /** 复用原音频和回调，恢复后重新报告当前文字范围。 */
    fun resume(): Boolean {
        if (current?.setPaused(false) != true) return false
        queue?.hold(false)
        return true
    }

    fun park() {
        queue?.reposition()
        queue?.hold(true)
        detachSegment()
    }

    fun stop() {
        queue?.close()
        queue = null
        detachSegment()
        replay?.let { history -> audio.post { history.clear() } }
        replay = null
    }

    private fun detachSegment() {
        val old = current ?: return
        current = null
        main.removeCallbacksAndMessages(null)
        old.onPlayback(false)
        audio.post { old.dispose() }
    }

    fun release() {
        if (released) return
        released = true
        stop()
        audio.post {
            closeEngine()
            downloads.shutdownNow()
            thread.quitSafely()
        }
    }

    private class Engine(val connection: DeviceEngine.Connection, val packageName: String?, val voiceName: String?) {
        val tts get() = connection.tts
        var ready = false
        var directOnly = false
    }

    private fun closeEngine() {
        val old = engine ?: return
        engine = null
        old.connection.close()
    }

    private fun temporaryFile(): File? = runCatching {
        val directory = File(app.cacheDir, "cwmhook/speech")
        directory.mkdirs()
        clearPreviousRun(directory)
        File.createTempFile("segment-", ".tmp", directory)
    }.getOrNull()

    private inner class Segment(
        private val text: String,
        private val voice: ListeningVoice,
        private val speed: Float,
        val onPlayback: (Boolean) -> Unit,
        private val onStart: (Long, Float) -> Unit,
        private val onRange: (Int, Int) -> Unit,
        private val onDone: () -> Unit,
        private val onError: (String) -> Unit,
        private val buffered: PlatformSpeechQueue?,
        private val window: SpeechWindow?,
        private val history: SpeechReplay?,
    ) {
        private var deadline: Runnable? = null
        @Volatile private var timedOut = false
        @Volatile private var finished = false
        @Volatile private var control: Any? = null
        // 以下播放状态只在主线程读写。暂停期间保留最后一个有效范围和剩余播放超时。
        private var paused = false
        private var completedWhilePaused = false
        private var heldError: String? = null
        val platform = voice.profileId != null
        private var localRate = if (voice.sampleUrl == null) speed else 1f
        private var preparedDuration: Long? = null
        private var remainingMs = 0L
        private var playingSince = 0L
        private var rangeStart = 0
        private var rangeEnd = text.length

        private var file: File? = null
        private var cancelRequest: (() -> Unit)? = null
        private var downloadTask: Future<*>? = null
        private var player: SpeechPlayback? = null
        private var utterance: String? = null
        private var direct = false
        private var directSynthesis = false
        private var directStarted = false
        @Volatile private var awaitingAudio: String? = null
        private var started = false
        private var markers = SpeechMarkers(text.length)
        private var reusable: SpeechReplay.Clip? = null
        private var initialPosition = 0L
        private val fileTimeout = Runnable {
            if (active && utterance != null && !direct) speakDirectly()
        }
        private val active get() = current === this && !finished

        fun start() {
            if (buffered == null) {
                if (voice.remote) watch(60_000L, "在线语音下载超时")
                else watch(15_000L, "语音引擎初始化超时")
            }
            audio.post {
                if (!active) return@post
                if (window != null && !window.isAllowed()) {
                    return@post finish(PlatformSpeechQueue.DENIED)
                }
                val cached = if (window != null) history?.take(window) else null
                if (buffered != null && window != null) {
                    val waiting = buffered.take(window, text, cached != null, onReady = { output, full ->
                        if (output == null) {
                            // Fish 无法朗读纯标点分隔行，走自然段末回调，保留已预取的后文。
                            finish()
                        } else if (active) {
                            file = output
                            play(output, full = full)
                        } else output.delete()
                    }, onError = { finish(it) })
                    if (waiting && window.continuing) {
                        main.post { if (current === this && !paused && !finished) window.onWaiting() }
                    }
                }
                if (window != null && cached != null) {
                    file = cached.file
                    reusable = cached
                    markers = cached.markers.copy()
                    ModuleFileLogger.i("CWMHook.Speech", "part=${window.index} replay=true")
                    play(cached.file, cached.playbackSpeed)
                } else if (buffered == null) {
                    if (voice.remote) download() else initialize()
                }
            }
        }

        fun changeSpeed(rate: Float) {
            if (!platform || finished || rate == localRate) return
            localRate = rate
            if (!paused && preparedDuration != null) postControl(false)
        }

        fun setPaused(value: Boolean): Boolean {
            if (!platform && remainingMs == 0L) return false
            if (paused == value) return paused
            if (finished) {
                if (value && !platform) return false
                // 段末与暂停交错时，终结可能正在投递，也可能已暂存。续播只交付一次段末。
                paused = value
                if (value || !completedWhilePaused) return true
                return main.post { if (current === this && !paused) complete(heldError) }
            }
            if (platform && preparedDuration == null) {
                // 下载和 prepareAsync 继续受原超时保护，尚无可操作的播放器。
                paused = value
                return true
            }
            return postControl(value)
        }

        private fun postControl(value: Boolean): Boolean {
            val previous = control
            val command = Any()
            val rate = localRate
            control = command
            if (!audio.post { applyControl(command, value, rate) }) {
                control = previous
                return false
            }
            paused = value
            if (!platform && value && playingSince != 0L) {
                val elapsed = SystemClock.uptimeMillis() - playingSince
                remainingMs = (remainingMs - elapsed).coerceAtLeast(1L)
                playingSince = 0L
            }
            watch(5_000L, if (value) "暂停朗读超时" else "播放控制超时")
            return true
        }

        private fun applyControl(command: Any, value: Boolean, rate: Float) {
            if (!active || control !== command) return
            if (!value && buffered != null && !buffered.allowed()) return finish(PlatformSpeechQueue.DENIED)
            val position = try {
                val playback = checkNotNull(player)
                if (platform && !value) {
                    playback.playAt(rate)
                    started = true
                    playback.positionMs()
                } else {
                    playback.setPaused(value)
                    0L
                }
            } catch (_: Exception) {
                return finish(if (value) "无法暂停朗读" else "无法播放，请检查语速或音频")
            }
            main.post {
                if (current !== this || control !== command || finished) return@post
                control = null
                // 只有播放器执行成功才切换计时。下载中恢复、被替换的指令都不会走到这里。
                onPlayback(!value)
                if (value) {
                    clearWatch()
                } else {
                    val duration = preparedDuration
                    if (duration != null) {
                        val initial = remainingMs == 0L
                        remainingMs = if (duration > 0) {
                            ((duration - position).coerceAtLeast(0L) / rate.toDouble()).toLong() + 15_000L
                        } else playbackBudget(rate)
                        if (initial) onStart((duration - initialPosition).coerceAtLeast(0L), rate)
                    } else playingSince = SystemClock.uptimeMillis()
                    watch(remainingMs, "朗读音频播放超时")
                    onRange(rangeStart, rangeEnd)
                }
            }
            if (!value) buffered?.started(rate)
        }

        private fun clearWatch() {
            deadline?.let { main.removeCallbacks(it) }
            deadline = null
        }

        // 超时由主线程裁决，避免第三方引擎的同步调用阻塞错误交付。
        private fun watch(delay: Long, message: String) {
            clearWatch()
            val timeout = Runnable {
                if (current === this) {
                    timedOut = true
                    if (platform && paused) {
                        finished = true
                        holdResult(message)
                    } else complete(message)
                }
            }
            deadline = timeout
            main.postDelayed(timeout, delay)
        }

        private fun report(start: Int, end: Int) {
            if (start < 0 || end <= start || end > text.length) return
            main.post {
                if (current !== this) return@post
                rangeStart = start
                rangeEnd = end
                if (!paused && control == null) onRange(start, end)
            }
        }

        private fun finish(error: String? = null) {
            if (!active) return
            finished = true
            if (error != null && !voice.remote) engine?.ready = false
            main.post {
                if (current !== this) return@post
                if (paused && (platform || error == null)) {
                    holdResult(error)
                } else {
                    complete(error)
                }
            }
        }

        private fun holdResult(error: String?) {
            clearWatch()
            onPlayback(false)
            heldError = error
            completedWhilePaused = true
            audio.post { dispose() }
        }

        private fun complete(error: String?) {
            if (error == null && window != null) detachSegment() else stop()
            if (error == null) onDone() else onError(error)
        }

        private fun download() {
            val destination = createFile() ?: return finish("无法创建朗读缓存")
            val http = if (voice.profileId != null) ProviderHttp() else null
            val source = if (http == null) OnlineSpeechRequest() else null
            cancelRequest = { http?.cancel(); source?.cancel() }
            downloadTask = downloads.submit {
                if (current !== this) return@submit
                try {
                    val playbackSpeed = if (http != null) ProviderApi.download(app, voice, text, 1f, destination, http)
                    else checkNotNull(source).download(checkNotNull(voice.onlineJson), text, speed, destination)
                    if (current === this) audio.post { if (active) play(destination, playbackSpeed) }
                } catch (failure: Exception) {
                    // 此接口约定只抛已脱敏的用户提示，不转发底层异常或请求参数。
                    val message = (failure as? VoiceProblem)?.message ?: "在线语音下载失败，请检查服务配置"
                    if (current === this) audio.post { finish(message) }
                } finally {
                    if (current !== this) destination.delete()
                }
            }
        }

        private fun initialize() {
            if (text.length > TextToSpeech.getMaxSpeechInputLength()) return finish("朗读片段过长")
            val pkg = voice.enginePackage
            val name = voice.voiceName
            val existing = engine
            if (existing != null && existing.ready && existing.packageName == pkg && existing.voiceName == name) {
                submit(existing)
                return
            }
            closeEngine()
            try {
                if (pkg != null && DeviceEngine.services(app, pkg).isEmpty()) {
                    return finish("找不到所选语音应用，请检查安装状态和应用可见性")
                }
                if (!active) return
                val connection = DeviceEngine.Connection(app, pkg) { status ->
                    // 无可用引擎时，构造函数返回前就可能收到回调。
                    if (current === this) audio.post { if (active) initialized(status) }
                }
                engine = Engine(connection, pkg, name)
            } catch (_: Exception) {
                finish("无法连接语音引擎")
            }
        }

        private fun initialized(status: Int) {
            val selected = engine ?: return finish("语音引擎已断开")
            if (status != TextToSpeech.SUCCESS) return finish("语音引擎初始化失败，请检查系统朗读设置")
            try {
                val tts = selected.tts
                val name = selected.voiceName
                // 应用默认音色由引擎决定，部分第三方引擎支持合成但没有语言或音色目录。
                if (name != null) {
                    DeviceEngine.problem(tts, selected.packageName)?.let { return finish(it) }
                    val choice = DeviceEngine.voices(tts).firstOrNull { it.name == name }
                        ?: return finish("所选音色不可用，请刷新音色库或选择应用默认音色")
                    if (!active) return
                    if (tts.setVoice(choice) != TextToSpeech.SUCCESS) {
                        return finish("无法加载所选音色，请尝试应用默认音色")
                    }
                }
                if (tts.setAudioAttributes(attributes) != TextToSpeech.SUCCESS) return finish("无法设置朗读音频属性")
                selected.ready = true
                submit(selected)
            } catch (_: Exception) {
                finish("语音引擎配置失败")
            }
        }

        private fun submit(selected: Engine) {
            if (!active) return
            val tts = selected.tts
            DeviceEngine.problem(tts, selected.packageName)?.let { return finish(it) }
            try {
                if (tts.setSpeechRate(speed) != TextToSpeech.SUCCESS ||
                    tts.setOnUtteranceProgressListener(progress) != TextToSpeech.SUCCESS
                ) return finish("语音引擎不支持当前朗读设置")
            } catch (_: Exception) {
                return finish("语音引擎配置失败")
            }
            if (selected.directOnly) return speakDirectly()
            val destination = createFile() ?: return speakDirectly()
            if (!active) return
            val id = (++nextId).toString()
            utterance = id
            main.post { if (current === this) watch(35_000L, "语音合成超时") }
            audio.postDelayed(fileTimeout, 30_000L)
            val result = runCatching { tts.synthesizeToFile(text, Bundle(), destination, id) }
            if (result.getOrNull() != TextToSpeech.SUCCESS) {
                utterance = null
                speakDirectly()
            }
        }

        // 仅在还没有播放时回退一次。分配新 ID，防止文件合成迟到的回调结束直接朗读。
        private fun speakDirectly() {
            if (!active || direct || started) return
            val selected = engine ?: return finish("语音引擎已断开")
            val tts = selected.tts
            stopUtterance()
            if (!selected.ready) return finish("语音引擎未能停止上次合成，请重新连接")
            DeviceEngine.problem(tts, selected.packageName)?.let { return finish(it) }
            player?.release()
            player = null
            file?.delete()
            file = null
            if (!active) return
            direct = true
            val id = (++nextId).toString()
            utterance = id
            awaitingAudio = id
            main.post { if (current === this) watch(30_000L, "语音引擎启动朗读超时") }
            val result = runCatching { tts.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id) }
            if (result.getOrNull() != TextToSpeech.SUCCESS) finish("语音引擎未接受朗读请求")
        }

        private val progress = object : UtteranceProgressListener() {
            private fun dispatch(id: String?, action: () -> Unit) {
                if (current !== this@Segment || id == null) return
                audio.post { if (active && id == utterance) action() }
            }

            override fun onBeginSynthesis(id: String?, rate: Int, format: Int, channels: Int) = dispatch(id) {
                if (direct) directSynthesis = true else markers.sampleRate = rate
            }

            override fun onStart(id: String?) = dispatch(id) {
                if (!direct || started) return@dispatch
                directStarted = true
                // 系统播放队列可能在引擎给出首块 PCM 之前就报告开始。此时仍受启动超时保护。
                if (!directSynthesis || awaitingAudio == null) playing(playbackBudget())
            }

            override fun onAudioAvailable(id: String?, audio: ByteArray?) {
                if (id == null || id != awaitingAudio || audio == null || audio.isEmpty()) return
                dispatch(id) {
                    awaitingAudio = null
                    if (directStarted && !started) playing(playbackBudget())
                }
            }

            override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) = dispatch(id) {
                if (!direct) markers.add(start, end, frame)
                else if (started) report(start, end)
            }

            override fun onDone(id: String?) = dispatch(id) {
                utterance = null
                audio.removeCallbacks(fileTimeout)
                if (direct) {
                    if (!started) return@dispatch finish("语音引擎未输出音频，请检查应用中的音色设置")
                    engine?.directOnly = true
                    finish()
                } else {
                    val output = file
                    if (output == null || output.length() <= WAV_HEADER_BYTES) speakDirectly() else play(output)
                }
            }

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(id: String?) = onError(id, TextToSpeech.ERROR)

            override fun onError(id: String?, code: Int) = dispatch(id) {
                utterance = null
                when (code) {
                    TextToSpeech.ERROR_NETWORK, TextToSpeech.ERROR_NETWORK_TIMEOUT -> finish("语音引擎网络请求失败")
                    TextToSpeech.ERROR_NOT_INSTALLED_YET -> finish("所选音色尚未安装")
                    else -> if (direct) finish("语音引擎朗读失败") else speakDirectly()
                }
            }

            override fun onStop(id: String?, interrupted: Boolean) = dispatch(id) {
                finish("语音引擎中断了朗读")
            }
        }

        private fun play(output: File, playbackSpeed: Float = 1f, full: Boolean = false) {
            main.post { if (current === this) watch(15_000L, "朗读音频加载超时") }
            val sourceFrom = reusable?.from ?: if (full) 0 else window?.from ?: 0
            val sourceFraction = reusable?.fraction ?: if (full) 0.0 else window?.fraction ?: 0.0
            val skip = (window?.from ?: 0) - sourceFrom
            val seekFraction = if (skip > 0 && window != null && sourceFraction < 1.0) {
                (window.fraction - sourceFraction) / (1.0 - sourceFraction)
            } else 0.0
            val playback = SpeechPlayback(
                audio, attributes, markers,
                isCurrent = { active && player != null },
                onStart = { duration ->
                    val budget = if (duration > 0L) {
                        (duration / playbackSpeed.toDouble()).toLong() + 15_000L
                    } else {
                        playbackBudget()
                    }
                    // 系统合成和部分在线源已在音频里应用语速，纯本地倍速则由播放器实现。
                    playing(budget, (duration * speed.toDouble() / playbackSpeed).toLong())
                },
                onRange = { first, last -> report((first - skip).coerceAtLeast(0), last - skip) },
                onDone = { if (started) finish() else finish("朗读音频未开始播放") },
                onFailure = {
                    reusable = null
                    if (!started && !voice.remote) speakDirectly()
                    else finish("朗读音频无法播放，请检查语音来源")
                },
            )
            player = playback
            playback.prepare(output, engineFile = !voice.remote, seekFraction = seekFraction) { duration, offset ->
                if (window != null && !window.isAllowed()) {
                    return@prepare finish(PlatformSpeechQueue.DENIED)
                }
                if (window != null && duration > 0) {
                    val cached = reusable
                    if (cached != null) cached.durationMs = duration
                    else reusable = SpeechReplay.Clip(output, window.fullText, sourceFrom, sourceFraction,
                        playbackSpeed, markers.copy(), duration)
                }
                if (platform) main.post {
                    if (!active) return@post
                    initialPosition = offset
                    preparedDuration = duration
                    clearWatch()
                    if (!paused) postControl(false)
                } else playback.startPrepared(playbackSpeed, duration - offset)
            }
        }

        private fun playbackBudget(rate: Float = speed) = 20_000L + (text.length * 1000L / rate).toLong()

        private fun playing(timeout: Long, durationAtNormalSpeed: Long = 0L) {
            started = true
            val fileAudio = !direct
            main.post {
                if (current !== this) return@post
                if (fileAudio) {
                    remainingMs = timeout
                    playingSince = SystemClock.uptimeMillis()
                }
                watch(timeout, "朗读音频播放超时")
                onPlayback(true)
                onStart(durationAtNormalSpeed, speed)
            }
            report(0, text.length)
        }

        private fun createFile(): File? = temporaryFile()?.also { file = it }

        private fun stopUtterance() {
            audio.removeCallbacks(fileTimeout)
            awaitingAudio = null
            if (utterance == null) return
            utterance = null
            val selected = engine ?: return
            if (runCatching { selected.tts.stop() }.getOrNull() != TextToSpeech.SUCCESS) selected.ready = false
        }

        fun dispose() {
            player?.release()
            player = null
            downloadTask?.cancel(true)
            runCatching { cancelRequest?.invoke() }
            cancelRequest = null
            stopUtterance()
            runCatching { engine?.tts?.setOnUtteranceProgressListener(null) }
            if (engine?.ready == false || timedOut && !voice.remote) closeEngine()
            val clip = reusable
            if (clip != null && window != null && history != null && !timedOut) {
                history.keep(window.index, clip)
            } else file?.delete()
            reusable = null
            file = null
        }
    }

    private companion object {
        private const val WAV_HEADER_BYTES = 44L
        private var cleared = false

        @Synchronized
        fun clearPreviousRun(directory: File) {
            if (cleared) return
            directory.listFiles()?.forEach { file ->
                val name = file.name
                if (name.startsWith("segment-") && name.endsWith(".tmp") ||
                    name.startsWith("speech-") && name.endsWith(".part")
                ) file.delete()
            }
            cleared = true
        }
    }
}
