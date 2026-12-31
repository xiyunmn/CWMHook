package com.xiyunmn.cwmhook.feature.listening.playback

import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.feature.listening.ChapterTimeline
import com.xiyunmn.cwmhook.feature.listening.audio.SpeechOutput
import com.xiyunmn.cwmhook.feature.listening.audio.SpeechWindow
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice

internal enum class PlaybackCommand { PLAY, PAUSE, NEXT, PREVIOUS, STOP, INTERRUPTED, PREVIOUS_CHAPTER, NEXT_CHAPTER }

/** 只持有宿主 Application。会话、音频焦点和输出回调都在主线程串行切换。 */
internal class ListeningPlayback(
    private val context: Context,
    private val seek: (Long) -> Unit,
    private val transport: (PlaybackCommand) -> Unit,
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder()
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setUsage(AudioAttributes.USAGE_MEDIA).build())
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(::focusChanged, Handler(Looper.getMainLooper()))
        .build()
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CWMHook:Speech")
        ?.apply { setReferenceCounted(false) }
    private var media: ListeningMedia? = null
    private var player: SpeechOutput? = null
    private var preview: SpeechOutput? = null
    private var hasFocus = false
    private var interrupted = false
    private var held = false
    private var speaking = false
    private var bookStarted = false
    val holdingPlatform get() = held && player?.platform == true
    val startError = "无法初始化朗读，请稍后重试"

    fun start(): Boolean {
        if (media != null) return true
        if (!ModuleLifetime.beginTask()) return false
        try {
            val controls = ListeningMedia(context, seek, transport)
            media = controls
            controls.open()
            return true
        } catch (failure: Exception) {
            ModuleFileLogger.w("CWMHook.Listening", "Media initialization failed: " + failure.javaClass.simpleName)
            if (media == null) ModuleLifetime.finishTask() else close()
            return false
        }
    }

    fun preparing(book: String, chapter: String) {
        stopOutput()
        // 宿主预检最长 330 秒，下载最长 300 秒。暂停、失败或退出会提前释放。
        stayAwake(11 * 60_000L)
        media?.prepare(book, chapter)
    }

    fun position(book: String, chapter: String, text: String, timeline: ChapterTimeline) {
        media?.position(book, chapter, text, timeline)
    }

    fun refreshTheme() {
        media?.refreshTheme()
    }

    fun setArtwork(image: Bitmap?, accent: Int?) {
        media?.setArtwork(image, accent)
    }

    fun setOriginal(intent: PendingIntent?) {
        media?.setOriginal(intent)
    }

    private fun stayAwake(durationMs: Long) {
        runCatching { wakeLock?.acquire(durationMs) }.onFailure {
            ModuleFileLogger.w("CWMHook.Listening", "Wake lock unavailable: " + it.javaClass.simpleName)
        }
    }

    private fun acquireAudio(): Boolean {
        if (interrupted) return false
        if (!hasFocus) {
            hasFocus = runCatching { audio?.requestAudioFocus(focus) }.getOrNull() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        if (hasFocus) stayAwake(4 * 60_000L)
        return hasFocus
    }

    // 试听也使用宿主音频输出，但保留书籍原有的媒体信息。
    fun speak(
        text: String,
        voice: ListeningVoice,
        speed: Float,
        book: String? = null,
        chapter: String = "",
        timeline: ChapterTimeline? = null,
        window: SpeechWindow? = null,
        onPlayback: (Boolean) -> Unit = {},
        onRange: (Int, Int) -> Unit,
        onFinish: (String?) -> Unit,
    ) {
        val controls = media ?: return onFinish(startError)
        if (book == null && holdingPlatform) endPreview()
        else stopOutput(keepPlayer = book != null && window != null)
        try {
            if (!acquireAudio()) return onFinish("暂时无法使用音频，请稍后继续")
            if (book == null) {
                // 试听独立持有输出，替换试听或试听失败均不触碰后台保留的正文请求。
                val sample = SpeechOutput(context)
                preview = sample
                sample.speak(text, voice, speed, onStart = { _, _ -> }, onRange = onRange,
                    onDone = { onFinish(null) }, onError = onFinish)
                return
            }
            val output = player ?: SpeechOutput(context).also { player = it }
            speaking = true
            if (timeline != null) controls.waitForAudio(timeline)
            output.speak(text, voice, speed, window = window, onPlayback = onPlayback,
                onStart = { duration, rate ->
                    bookStarted = true
                    if (timeline != null) {
                        timeline.begin(SystemClock.elapsedRealtime(), rate, duration)
                        controls.begin(book, chapter, text, timeline)
                    }
                },
                onRange = { start, end ->
                    if (start > 0 || end < text.length) controls.range(start, end)
                    onRange(start, end)
                },
                onDone = {
                    speaking = false
                    timeline?.finish(SystemClock.elapsedRealtime())
                    onFinish(null)
                },
                onError = {
                    speaking = false
                    held = false
                    onFinish(it)
                },
            )
        } catch (failure: Exception) {
            ModuleFileLogger.w("CWMHook.Listening", "Speech initialization failed: " + failure.javaClass.simpleName)
            if (book != null) silence() else if (preview != null) endPreview() else pauseAudio(false)
            onFinish("语音引擎启动失败，请检查朗读设置")
        }
    }

    fun endPreview() {
        val sample = preview ?: return
        preview = null
        sample.release()
        pauseAudio(false)
    }

    fun changeSpeed(rate: Float, timeline: ChapterTimeline?) {
        player?.changeSpeed(rate)
        if (timeline != null) {
            timeline.changeSpeed(SystemClock.elapsedRealtime(), rate)
            media?.waitForAudio(timeline)
        }
    }

    fun hold(interruption: Boolean) {
        if (!held) held = speaking && player?.pause() == true
        if (!held) stopOutput()
        pauseAudio(interruption)
        media?.pause()
    }

    enum class Resume { NONE, ACCEPTED, NO_FOCUS }

    fun resumeHeld(): Resume {
        if (!held) return Resume.NONE
        if (!acquireAudio()) return Resume.NO_FOCUS
        held = false
        if (player?.resume() != true) {
            stopOutput()
            return Resume.NONE
        }
        // 合成尚未完成时由首次 onStart 启动时间轴。
        if (bookStarted) media?.resume()
        return Resume.ACCEPTED
    }

    private fun stopOutput(keepPlayer: Boolean = false) {
        endPreview()
        held = false
        speaking = false
        bookStarted = false
        if (!keepPlayer) player?.stop()
    }

    fun silence(reason: String? = null, keepReplay: Boolean = false) {
        stopOutput(keepPlayer = keepReplay)
        if (keepReplay) player?.park()
        pauseAudio(false)
        media?.pause(reason)
    }

    private fun pauseAudio(transient: Boolean) {
        wakeLock?.let { lock -> if (lock.isHeld) runCatching { lock.release() } }
        interrupted = transient
        if (!transient && hasFocus) {
            hasFocus = false
            runCatching { audio?.abandonAudioFocusRequest(focus) }
        }
    }

    private fun focusChanged(change: Int) {
        if (!hasFocus || media == null) return
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> transport(PlaybackCommand.PAUSE)
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (!interrupted) transport(PlaybackCommand.INTERRUPTED)
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (interrupted) {
                interrupted = false
                transport(PlaybackCommand.PLAY)
            }
        }
    }

    fun close() {
        val controls = media ?: return
        media = null
        try {
            stopOutput()
            pauseAudio(false)
            player?.release()
            player = null
        } finally {
            controls.close()
            ModuleLifetime.finishTask()
        }
    }
}
