package com.xiyunmn.cwmhook.feature.listening.audio

import android.os.Handler
import android.os.SystemClock
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice
import java.io.File

/** 仅在当前章节内回放。音频线程把播放器用完的文件移交给缓存，再次取出时归还所有权。 */
internal class SpeechReplay(
    private val scope: Any,
    private val voice: ListeningVoice,
    private val speed: Float,
    private val audio: Handler,
) {
    class Clip(
        val file: File,
        val fullText: String,
        val from: Int,
        val fraction: Double,
        val playbackSpeed: Float,
        val markers: SpeechMarkers,
        var durationMs: Long,
    ) {
        val bytes = file.length()
        var lastUsed = 0L
    }

    private val recent = linkedMapOf<Int, Clip>()
    private val expire = Runnable { trim() }

    // 平台文件固定以 1× 合成。系统引擎和自定义源可能把语速写进文件。
    fun matches(window: SpeechWindow, selected: ListeningVoice, rate: Float): Boolean =
        window.scope === scope && voice.sameOutput(selected) && (voice.profileId != null || speed == rate)

    fun hasFull(index: Int, text: String): Boolean {
        val clip = recent[index] ?: return false
        return clip.from == 0 && clip.fullText == text && SystemClock.elapsedRealtime() - clip.lastUsed < IDLE_MS
    }

    fun take(window: SpeechWindow): Clip? {
        val clip = recent[window.index] ?: return null
        if (clip.fullText != window.fullText || clip.from > window.from) return null
        recent.remove(window.index)
        if (SystemClock.elapsedRealtime() - clip.lastUsed >= IDLE_MS || clip.file.length() != clip.bytes) {
            clip.file.delete()
            return null
        }
        return clip
    }

    fun keep(index: Int, clip: Clip) {
        if (clip.bytes !in 1L..MAX_BYTES || clip.durationMs !in 1L..MAX_AUDIO_MS) {
            clip.file.delete()
            return
        }
        recent.remove(index)?.file?.delete()
        clip.lastUsed = SystemClock.elapsedRealtime()
        recent[index] = clip
        trim()
    }

    private fun trim() {
        audio.removeCallbacks(expire)
        val now = SystemClock.elapsedRealtime()
        var duration = recent.values.sumOf { it.durationMs }
        var bytes = recent.values.sumOf { it.bytes }
        val iterator = recent.values.iterator()
        while (iterator.hasNext()) {
            val clip = iterator.next()
            val remaining = IDLE_MS - (now - clip.lastUsed)
            if (remaining > 0L && recent.size <= MAX_FILES && duration <= MAX_AUDIO_MS && bytes <= MAX_BYTES) {
                audio.postDelayed(expire, remaining)
                break
            }
            iterator.remove()
            bytes -= clip.bytes
            duration -= clip.durationMs
            clip.file.delete()
        }
    }

    fun clear() {
        audio.removeCallbacks(expire)
        recent.values.forEach { it.file.delete() }
        recent.clear()
    }

    private companion object {
        const val MAX_FILES = 64
        const val MAX_AUDIO_MS = 5 * 60_000L
        const val MAX_BYTES = 24L * 1024 * 1024
        const val IDLE_MS = 10 * 60_000L
    }
}
