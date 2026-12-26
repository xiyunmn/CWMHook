package com.xiyunmn.cwmhook.feature.listening.audio

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Handler
import java.io.File
import java.io.FileInputStream

/** 合成文件时范围回调先于声音。只保留有效的帧标记，等播放器到达对应位置再交付。 */
internal class SpeechMarkers(private val length: Int) {
    data class Marker(val frame: Int, val start: Int, val end: Int)

    var sampleRate = 0
    private val queue = ArrayDeque<Marker>()

    fun copy() = SpeechMarkers(length).also {
        it.sampleRate = sampleRate
        it.queue.addAll(queue)
    }

    fun add(start: Int, end: Int, frame: Int) {
        val marker = when {
            start in 0 until end && end <= length && frame >= 0 -> Marker(frame, start, end)
            // 部分系统的 FileSynthesisCallback 以 (frame, start, end) 分发参数。
            end in 0 until frame && frame <= length && start >= 0 -> Marker(start, end, frame)
            else -> return
        }
        if (marker.frame < (queue.lastOrNull()?.frame ?: 0)) return
        queue.addLast(marker)
    }

    fun advance(position: Int, onRange: (Int, Int) -> Unit): Long? {
        if (sampleRate <= 0) return null
        while (queue.isNotEmpty()) {
            val next = queue.first()
            val remaining = next.frame * 1000L / sampleRate - position
            if (remaining > 0) return remaining
            queue.removeFirst()
            onRange(next.start, next.end)
        }
        return null
    }
}

/** 所有 MediaPlayer 调用和事件都在音频线程串行执行。 */
internal class SpeechPlayback(
    private val audio: Handler,
    private val attributes: AudioAttributes,
    private val markers: SpeechMarkers,
    private val isCurrent: () -> Boolean,
    private val onStart: (Long) -> Unit,
    private val onRange: (Int, Int) -> Unit,
    private val onDone: () -> Unit,
    private val onFailure: () -> Unit,
) {
    private var player: MediaPlayer? = null
    private var paused = true
    private var rate = 1f
    private val update = Runnable { updateRange() }

    fun prepare(
        file: File, engineFile: Boolean = false, seekFraction: Double = 0.0,
        onPrepared: (Long, Long) -> Unit,
    ) {
        try {
            val media = MediaPlayer()
            player = media
            media.setAudioAttributes(attributes)
            media.setOnErrorListener { _, _, _ ->
                if (isCurrent()) onFailure()
                true
            }
            media.setOnCompletionListener { if (isCurrent()) onDone() }
            media.setOnPreparedListener {
                if (!isCurrent()) return@setOnPreparedListener
                try {
                    val duration = it.duration.toLong()
                    // 系统引擎输出的 WAV 必须有有效时长，损坏的文件交回同一个引擎直接朗读。
                    if (duration == 0L || engineFile && duration < 0L) return@setOnPreparedListener onFailure()
                    val offset = if (duration > 1L) (duration * seekFraction).toLong().coerceIn(0L, duration - 1) else 0L
                    fun ready() {
                        if (!isCurrent()) return
                        onPrepared(duration, offset)
                    }
                    if (offset > 0L) {
                        // 等待实际定位完成再起播，避免回退时先漏出一小段段首音频。
                        it.setOnSeekCompleteListener { source ->
                            source.setOnSeekCompleteListener(null)
                            try { ready() } catch (_: Exception) { if (isCurrent()) onFailure() }
                        }
                        it.seekTo(offset, MediaPlayer.SEEK_CLOSEST)
                    } else {
                        ready()
                    }
                } catch (_: Exception) {
                    if (isCurrent()) onFailure()
                }
            }
            FileInputStream(file).use { media.setDataSource(it.fd) }
            media.prepareAsync()
        } catch (_: Exception) {
            if (isCurrent()) onFailure()
        }
    }

    fun startPrepared(playbackSpeed: Float, duration: Long) {
        playAt(playbackSpeed)
        onStart(duration)
        updateRange()
    }

    /** 设置非零倍速会启动 Prepared 或 Paused 状态的播放器，仅在允许发声时调用。 */
    fun playAt(speed: Float) {
        val media = checkNotNull(player)
        if (rate != speed) {
            media.playbackParams = PlaybackParams().setPitch(1f).setSpeed(speed)
            rate = speed
        } else if (paused) {
            media.start()
        }
        paused = false
    }

    fun positionMs(): Long = checkNotNull(player).currentPosition.toLong().coerceAtLeast(0L)

    /** 只由音频线程调用。快速切换可以合并，按播放器上一次实际执行的指令决定是否操作。 */
    fun setPaused(value: Boolean) {
        val media = checkNotNull(player)
        if (paused == value) return
        if (value) {
            audio.removeCallbacks(update)
            media.pause()
            paused = true
        } else {
            media.start()
            paused = false
            updateRange()
        }
    }

    private fun updateRange() {
        if (paused || !isCurrent() || markers.sampleRate <= 0) return
        val media = player ?: return
        val position = runCatching { media.currentPosition }.getOrNull() ?: return
        val delay = markers.advance(position, onRange) ?: return
        audio.postDelayed(update, delay.coerceAtLeast(16L))
    }

    fun release() {
        audio.removeCallbacks(update)
        val media = player ?: return
        player = null
        runCatching { media.release() }
    }
}
