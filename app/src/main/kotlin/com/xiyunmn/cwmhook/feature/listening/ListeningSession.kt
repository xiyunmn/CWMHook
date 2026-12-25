package com.xiyunmn.cwmhook.feature.listening

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.feature.listening.playback.SpeechChannel
import com.xiyunmn.cwmhook.feature.listening.playback.SpeechClient
import com.xiyunmn.cwmhook.feature.listening.reader.ListeningReader
import com.xiyunmn.cwmhook.feature.listening.reader.ReaderAnchor
import com.xiyunmn.cwmhook.feature.listening.reader.ReaderChapter
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoices
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceStore
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** 一本书对应一个会话。主线程串行处理媒体键、手动定位及播放回调，后台只取目录和分段。 */
internal class ListeningSession(
    private val context: Context,
    val book: ReaderAnchor,
    private val client: SpeechClient,
    private val history: ListeningHistory,
    private val changed: () -> Unit,
    private val finished: (String?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "CWMHook-Listening") }
    private val store = VoiceStore(context)
    private var generation = 0
    private var cancelLoad: (() -> Unit)? = null
    private var closed = false
    private var track: ReadingTrack? = null
    private var desiredOffset = 0
    private var catalogReady = false
    private var nextNeedsSubscription = false
    private var waitingForNext = false
    private var started = false
    private var remainingMs = 0L
    private var timerStarted = 0L
    private var remainingChapters = 0
    private var selectedMinutes = 0
    private var naturalEnd = false
    private val discardIdleAudio = Runnable { if (!playing && !loading) client.close() }
    var chapters: List<ReaderChapter> = listOf(ReaderChapter(book.chapterId, book.chapterTitle))
        private set
    var chapter: ReaderChapter = chapters.first()
        private set
    var voice = ListeningVoices.current(context, book.bookId)
        private set
    var speed = history.speed
        private set
    var following = true
        private set
    var loading = false
        private set
    var playing = true
        private set
    var error: String? = null
        private set
    var index = 0
        private set
    var start = 0
        private set
    var end = 0
        private set
    val count: Int get() = track?.parts?.size ?: 0
    val part: ReadingTrack.Part? get() = track?.parts?.getOrNull(index)
    fun captionAt(position: Int): String {
        val content = track ?: return ""
        return content.parts.getOrNull(position)?.let(content::text).orEmpty()
    }
    val chapterIndex: Int get() = chapters.indexOfFirst { it.id == chapter.id }
    val progress: Float get() = when {
        count == 0 -> 0f
        naturalEnd -> 1f
        else -> index.toFloat() / count
    }
    val timerLabel: String get() = when {
        remainingChapters == 1 -> "章末停"
        remainingChapters > 1 -> "剩 $remainingChapters 章"
        remainingMs > 0L -> "${(timeLeft() + 59_999L) / 60_000L} 分钟"
        else -> "定时"
    }
    val timerSelection: String get() = when {
        remainingChapters == 1 -> "本章结束"
        remainingChapters > 1 -> "再听 $remainingChapters 章"
        remainingMs > 0L -> "$selectedMinutes 分钟"
        else -> "关闭定时"
    }

    fun start(position: ListeningPosition) {
        if (closed) return
        main.postDelayed(checkAccount, 1500L)
        readCatalog(position)
        load(ReaderChapter(position.chapter, position.title), position.offset)
    }

    private val checkAccount = object : Runnable {
        override fun run() {
            if (!sameAccount()) return
            main.postDelayed(this, 1500L)
        }
    }

    private fun sameAccount(): Boolean {
        if (closed || XposedCompat.isRetiring()) return false
        if (ListeningReader.accountId() == book.readerId) return true
        finished("阅读账号已切换，已结束朗读")
        return false
    }

    private fun readCatalog(position: ListeningPosition) {
        val origin = book.copy(chapterId = position.chapter, chapterTitle = position.title, offset = position.offset)
        background({ ListeningReader.catalog(origin) }) { result ->
            result.getOrNull()?.let { catalog ->
                chapters = catalog.chapters
                nextNeedsSubscription = catalog.nextNeedsSubscription
            }
            catalogReady = true
            if (waitingForNext) nextChapter(true) else changed()
        }
    }

    private fun <T> background(task: () -> T, deliver: (Result<T>) -> Unit) {
        if (!ModuleLifetime.beginTask()) return
        try {
            worker.execute {
                val result = runCatching(task)
                val posted = main.post {
                    try {
                        if (sameAccount()) deliver(result)
                    } finally {
                        ModuleLifetime.finishTask()
                    }
                }
                if (!posted) ModuleLifetime.finishTask()
            }
        } catch (_: RejectedExecutionException) {
            ModuleLifetime.finishTask()
            if (!closed) fail("无法读取书籍，请重新开始朗读")
        }
    }

    private fun load(target: ReaderChapter, offset: Int) {
        if (!sameAccount()) return
        val request = ++generation
        cancelLoad?.invoke()
        cancelLoad = null
        waitingForNext = false
        pauseClock()
        ListeningReader.clearFollow()
        error = null
        naturalEnd = false
        chapter = target
        track = null
        started = false
        index = 0
        start = 0
        end = 0
        desiredOffset = offset.coerceAtLeast(0)
        loading = true
        if (playing) {
            if (!prepareChapter()) return
        } else client.silence()
        changed()
        val cancel = ListeningReader.load(context, book, target.id) callback@ { response ->
            if (request != generation || !sameAccount()) return@callback
            cancelLoad = null
            val content = response.getOrElse {
                fail(it.message ?: "无法读取章节，请在阅读页重试")
                return@callback
            }
            background({ ReadingTrack(content.text) }) { result ->
                if (request != generation) return@background
                val loaded = result.getOrNull()
                if (loaded == null || loaded.parts.isEmpty()) return@background fail("本章没有可朗读的文字")
                chapter = ReaderChapter(target.id, content.title.ifBlank { target.title })
                track = loaded
                loading = false
                select(loaded.indexAt(desiredOffset), desiredOffset)
            }
        }
        if (request == generation && loading) cancelLoad = cancel else cancel()
    }

    private fun prepareChapter(): Boolean {
        main.removeCallbacks(discardIdleAudio)
        if (!client.start()) {
            fail(client.startError)
            return false
        }
        client.preparing(book.bookTitle, chapter.title)
        return !closed
    }

    /** 应用精确的可见行或上次断点偏移。上下段与进度条选择的是完整片段。 */
    private fun select(at: Int, offset: Int = 0) {
        val selected = track?.parts?.getOrNull(at) ?: return
        index = at
        waitingForNext = false
        error = null
        naturalEnd = false
        started = false
        start = offset.takeIf { it in selected.start until selected.end } ?: selected.start
        end = selected.end
        remember()
        if (playing) speak() else {
            client.silence()
            changed()
        }
    }

    private fun remember() {
        if (part != null) history.save(book, ListeningPosition(chapter.id, chapter.title, start))
    }

    private fun speak() {
        if (!sameAccount()) return
        val current = part ?: return
        main.removeCallbacks(discardIdleAudio)
        pauseClock()
        val selected = voice
        if (selected.onlineJson != null && !store.allowed(selected)) return fail("请先在语音来源中确认在线服务")
        if (!client.start()) return fail(client.startError)
        val text = captionAt(index)
        var from = (start - current.start).coerceIn(0, text.lastIndex)
        if (from > 0 && text[from].isLowSurrogate()) from--
        val base = current.start + from
        val request = ++generation
        started = false
        changed()
        client.speak(book.bookTitle, chapter.title, text.substring(from), selected, speed,
            onRange = { first, last ->
                if (generation == request && playing && first >= 0 && last > first && base + last <= current.end) {
                    started = true
                    resumeClock()
                    if (start != base + first || end != base + last) {
                        start = base + first
                        end = base + last
                        changed()
                    }
                }
            },
            onFinish = { reason ->
                if (request == generation && sameAccount()) {
                    pauseClock()
                    when {
                        reason != null -> fail(reason)
                        index + 1 < count -> select(index + 1)
                        else -> nextChapter(natural = true)
                    }
                }
            },
        )
    }

    private fun nextChapter(natural: Boolean) {
        waitingForNext = false
        if (natural && !catalogReady) {
            waitingForNext = true
            return
        }
        val i = chapterIndex
        val next = if (i >= 0) chapters.getOrNull(i + 1) else null
        if (natural && remainingChapters > 0 && --remainingChapters == 0) {
            naturalEnd = true
            pause()
            return
        }
        if (next == null) {
            if (natural) {
                naturalEnd = true
                remainingChapters = 0
                error = if (nextNeedsSubscription) "下一章需要订阅，请在阅读页订阅后继续" else "已读至可用章节末尾"
                pause()
            }
            return
        }
        load(next, 0)
    }

    fun openChapter(target: ReaderChapter) {
        if (target !in chapters) return
        playing = true
        load(target, 0)
    }

    fun stepChapter(delta: Int) {
        val at = chapterIndex
        if (at < 0) return
        chapters.getOrNull(at + delta)?.let(::openChapter)
    }

    fun stepParagraph(delta: Int) {
        val position = track?.position(index, delta) ?: return
        when {
            position < 0 -> if (chapterIndex > 0) load(chapters[chapterIndex - 1], Int.MAX_VALUE) else select(0)
            position >= count -> nextChapter(natural = false)
            else -> select(position)
        }
    }

    fun seek(at: Int) {
        if (at in 0 until count) select(at)
    }

    fun browse() {
        if (!following) return
        following = false
        ListeningReader.clearFollow()
        changed()
    }

    fun resumeFollow() { following = true }

    fun pause(interruption: Boolean = false) {
        playing = false
        if (error != null) client.silence(error) else client.hold(interruption)
        pauseClock()
        main.removeCallbacks(discardIdleAudio)
        main.postDelayed(discardIdleAudio, 10 * 60_000L)
        remember()
        changed()
    }

    fun resume() {
        if (!sameAccount() || playing) return
        main.removeCallbacks(discardIdleAudio)
        playing = true
        error = null
        when {
            loading -> if (prepareChapter()) changed()
            track == null -> load(chapter, desiredOffset)
            naturalEnd && chapterIndex in 0 until chapters.lastIndex -> nextChapter(natural = false)
            naturalEnd && nextNeedsSubscription -> {
                // 只在读者主动继续时重新读取宿主目录，仍未订阅就停在原章末。
                if (!prepareChapter()) return
                waitingForNext = true
                if (catalogReady) {
                    catalogReady = false
                    readCatalog(ListeningPosition(chapter.id, chapter.title, start))
                }
                changed()
            }
            naturalEnd -> select(0)
            client.resumeHeld() -> changed()
            else -> speak()
        }
    }

    fun command(what: Int) {
        when (what) {
            SpeechChannel.PAUSE -> pause()
            SpeechChannel.INTERRUPTED -> pause(interruption = true)
            SpeechChannel.PLAY -> resume()
            SpeechChannel.RESUMED -> if (playing) resumeClock()
            SpeechChannel.REPLAY -> if (playing) speak()
            SpeechChannel.STOP -> finished(null)
            SpeechChannel.NEXT -> stepParagraph(1)
            SpeechChannel.PREVIOUS -> stepParagraph(-1)
        }
    }

    fun changeSpeed(rate: Float) {
        if (speed == rate || !rate.isFinite() || rate !in .5f..3f) return
        speed = rate
        history.speed = rate
        restartOutput()
    }

    fun changeVoice(selected: ListeningVoice) {
        if (voice == selected) return
        voice = selected
        restartOutput()
    }

    private fun restartOutput() {
        if (playing && track != null) speak() else {
            client.silence()
            changed()
        }
    }

    private fun fail(reason: String) {
        loading = false
        error = reason
        pause()
        ModuleFileLogger.w("CWMHook.Listening", "Playback suspended: $reason")
    }

    fun connectionLost(reason: String) {
        if (closed) return
        generation++
        cancelLoad?.invoke()
        cancelLoad = null
        waitingForNext = false
        fail(reason)
    }

    private fun timeLeft(): Long = (remainingMs - if (timerStarted != 0L) {
        SystemClock.elapsedRealtime() - timerStarted
    } else 0L).coerceAtLeast(0)

    private val timeout = Runnable {
        remainingMs = 0L
        timerStarted = 0L
        pause()
    }

    private fun resumeClock() {
        if (timerStarted != 0L || remainingMs <= 0L) return
        timerStarted = SystemClock.elapsedRealtime()
        main.postDelayed(timeout, remainingMs)
    }

    private fun pauseClock() {
        main.removeCallbacks(timeout)
        remainingMs = timeLeft()
        timerStarted = 0L
    }

    fun stopAfter(minutes: Int = 0, chapters: Int = 0) {
        pauseClock()
        selectedMinutes = minutes
        remainingChapters = chapters
        remainingMs = minutes * 60_000L
        if (playing && started) resumeClock()
        changed()
    }

    fun close() {
        if (closed) return
        remember()
        closed = true
        generation++
        cancelLoad?.invoke()
        cancelLoad = null
        // 已投递的 worker 结果仍需执行 finally，归还 ModuleLifetime 计数。
        main.removeCallbacks(checkAccount)
        main.removeCallbacks(timeout)
        main.removeCallbacks(discardIdleAudio)
        worker.shutdown()
        ListeningReader.clearFollow()
        client.silence()
        track = null
    }
}
