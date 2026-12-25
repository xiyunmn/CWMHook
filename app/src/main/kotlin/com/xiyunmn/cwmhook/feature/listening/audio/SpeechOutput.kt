package com.xiyunmn.cwmhook.feature.listening.audio

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.xiyunmn.cwmhook.BuildConfig
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice
import com.xiyunmn.cwmhook.feature.listening.voice.OnlineSpeechRequest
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
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    @Volatile private var current: Segment? = null
    private var released = false
    private var engine: Engine? = null
    private var nextId = 0L

    fun speak(
        text: String,
        voice: ListeningVoice,
        speed: Float,
        onRange: (Int, Int) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit,
    ) {
        stop()
        if (released) return onError("朗读服务已关闭")
        if (text.isBlank()) return onError("当前片段没有可朗读的内容")
        if (!speed.isFinite()) return onError("朗读语速无效")
        val segment = Segment(text, voice, speed.coerceIn(0.5f, 3f), onRange, onDone, onError)
        current = segment
        segment.start()
    }

    /** 仅已开始播放的文件音频可保留。返回 true 表示已受理，平台执行失败仍走本段 onError。 */
    fun pause(): Boolean = current?.setPaused(true) == true

    /** 复用原音频和回调，恢复后重新报告当前文字范围。 */
    fun resume(): Boolean = current?.setPaused(false) == true

    fun stop() {
        val old = current ?: return
        current = null
        main.removeCallbacksAndMessages(null)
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

    private class Engine(val tts: TextToSpeech, val packageName: String?, val voiceName: String?) {
        var ready = false
        var directOnly = false
    }

    private fun closeEngine() {
        val old = engine ?: return
        engine = null
        runCatching { old.tts.shutdown() }
    }

    private inner class Segment(
        private val text: String,
        private val voice: ListeningVoice,
        private val speed: Float,
        private val onRange: (Int, Int) -> Unit,
        private val onDone: () -> Unit,
        private val onError: (String) -> Unit,
    ) {
        private var deadline: Runnable? = null
        @Volatile private var finished = false
        @Volatile private var control: Any? = null
        // 以下播放状态只在主线程读写。暂停期间保留最后一个有效范围和剩余播放超时。
        private var paused = false
        private var completedWhilePaused = false
        private var remainingMs = 0L
        private var playingSince = 0L
        private var rangeStart = 0
        private var rangeEnd = text.length

        private var file: File? = null
        private var request: OnlineSpeechRequest? = null
        private var downloadTask: Future<*>? = null
        private var player: SpeechPlayback? = null
        private var utterance: String? = null
        private var direct = false
        private var started = false
        private val markers = SpeechMarkers(text.length)
        private val fileTimeout = Runnable {
            if (active && utterance != null && !direct) speakDirectly()
        }
        private val active get() = current === this && !finished

        fun start() {
            val config = voice.onlineJson
            if (config != null) {
                watch(60_000L, "在线语音下载超时")
                audio.post { if (active) download(config) }
            } else {
                watch(15_000L, "语音引擎初始化超时")
                audio.post { if (active) initialize() }
            }
        }

        fun setPaused(value: Boolean): Boolean {
            if (remainingMs == 0L) return false
            if (paused == value) return paused
            if (finished) {
                if (value) return false
                // 段末与暂停交错时，终结可能正在投递，也可能已暂存。续播只交付一次段末。
                paused = false
                if (!completedWhilePaused) return true
                return main.post { if (current === this) complete(null) }
            }
            val previous = control
            val command = Any()
            control = command
            if (!audio.post { applyControl(command, value) }) {
                control = previous
                return false
            }
            paused = value
            if (value && playingSince != 0L) {
                val elapsed = SystemClock.uptimeMillis() - playingSince
                remainingMs = (remainingMs - elapsed).coerceAtLeast(1L)
                playingSince = 0L
            }
            watch(5_000L, if (value) "暂停朗读超时" else "恢复朗读超时")
            return true
        }

        private fun applyControl(command: Any, value: Boolean) {
            if (!active || control !== command) return
            try {
                checkNotNull(player).setPaused(value)
            } catch (_: Exception) {
                return finish(if (value) "无法暂停朗读" else "无法恢复朗读")
            }
            main.post {
                if (current !== this || control !== command || finished) return@post
                control = null
                if (value) {
                    clearWatch()
                } else {
                    playingSince = SystemClock.uptimeMillis()
                    watch(remainingMs, "朗读音频播放超时")
                    onRange(rangeStart, rangeEnd)
                }
            }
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
                    stop()
                    onError(message)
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
            if (error != null && voice.onlineJson == null) engine?.ready = false
            main.post {
                if (current !== this) return@post
                if (paused && error == null) {
                    clearWatch()
                    completedWhilePaused = true
                    audio.post { player?.release() }
                } else {
                    complete(error)
                }
            }
        }

        private fun complete(error: String?) {
            stop()
            if (error == null) onDone() else onError(error)
        }

        private fun download(config: String) {
            val destination = createFile() ?: return finish("无法创建朗读缓存")
            val source = OnlineSpeechRequest()
            request = source
            downloadTask = downloads.submit {
                if (current !== this) return@submit
                try {
                    val playbackSpeed = source.download(config, text, speed, destination)
                    if (current === this) audio.post { if (active) play(destination, playbackSpeed) }
                } catch (failure: Exception) {
                    // 此接口约定只抛已脱敏的用户提示，不转发底层异常或请求参数。
                    val message = failure.message ?: "在线语音下载失败"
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
                // 指定引擎缺失时 Android 会尝试系统默认引擎，先按系统的服务条件确认包名。
                if (pkg != null) {
                    val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(pkg)
                    val services = app.packageManager.queryIntentServices(intent, PackageManager.MATCH_DEFAULT_ONLY)
                    if (services.singleOrNull()?.serviceInfo?.packageName != pkg) {
                        return finish("找不到所选语音引擎，请检查安装状态")
                    }
                }
                if (!active) return
                val tts = TextToSpeech(app, { status ->
                    // 无可用引擎时，构造函数返回前就可能收到回调。
                    if (current === this) audio.post { if (active) initialized(status) }
                }, pkg)
                engine = Engine(tts, pkg, name)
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
                if (name != null) {
                    val choice = tts.voices?.singleOrNull { it.name == name }
                        ?: return finish("所选音色不可用，请重新选择")
                    if (tts.setVoice(choice) != TextToSpeech.SUCCESS) return finish("语音引擎无法加载所选音色")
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
            val tts = engine?.tts ?: return finish("语音引擎已断开")
            stopUtterance()
            player?.release()
            player = null
            file?.delete()
            file = null
            if (!active) return
            direct = true
            val id = (++nextId).toString()
            utterance = id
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
                markers.sampleRate = rate
            }

            override fun onStart(id: String?) = dispatch(id) {
                if (direct && !started) playing(playbackBudget())
            }

            override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) = dispatch(id) {
                if (direct) report(start, end) else markers.add(start, end, frame)
            }

            override fun onDone(id: String?) = dispatch(id) {
                utterance = null
                audio.removeCallbacks(fileTimeout)
                if (direct) {
                    if (!started) return@dispatch finish("语音引擎未开始播放")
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

        private fun play(output: File, playbackSpeed: Float = 1f) {
            main.post { if (current === this) watch(15_000L, "朗读音频加载超时") }
            val playback = SpeechPlayback(
                audio, attributes, markers,
                isCurrent = { active && player != null },
                onStart = { duration ->
                    val budget = if (duration > 0L) {
                        (duration / playbackSpeed.toDouble()).toLong() + 15_000L
                    } else {
                        playbackBudget()
                    }
                    playing(budget)
                },
                onRange = ::report,
                onDone = { if (started) finish() else finish("朗读音频未开始播放") },
                onFailure = {
                    if (!started && voice.onlineJson == null) speakDirectly()
                    else finish("朗读音频无法播放，请检查语音来源")
                },
            )
            player = playback
            playback.prepare(output, playbackSpeed)
        }

        private fun playbackBudget() = 20_000L + (text.length * 1000L / speed).toLong()

        private fun playing(timeout: Long) {
            started = true
            val fileAudio = !direct
            main.post {
                if (current !== this) return@post
                if (fileAudio) {
                    remainingMs = timeout
                    playingSince = SystemClock.uptimeMillis()
                }
                watch(timeout, "朗读音频播放超时")
            }
            report(0, text.length)
        }

        private fun createFile(): File? = runCatching {
            // 宿主缓存与模块原有的合成目录隔离，只清理由本播放器创建的片段。
            val path = if (app.packageName == BuildConfig.APPLICATION_ID) "speech" else "cwmhook/speech"
            val directory = File(app.cacheDir, path)
            directory.mkdirs()
            clearPreviousRun(directory)
            File.createTempFile("segment-", ".tmp", directory).also { file = it }
        }.getOrNull()

        private fun stopUtterance() {
            audio.removeCallbacks(fileTimeout)
            if (utterance == null) return
            utterance = null
            val selected = engine ?: return
            if (runCatching { selected.tts.stop() }.getOrNull() != TextToSpeech.SUCCESS) selected.ready = false
        }

        fun dispose() {
            player?.release()
            player = null
            downloadTask?.cancel(true)
            runCatching { request?.cancel() }
            stopUtterance()
            runCatching { engine?.tts?.setOnUtteranceProgressListener(null) }
            if (engine?.ready == false) closeEngine()
            file?.delete()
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
