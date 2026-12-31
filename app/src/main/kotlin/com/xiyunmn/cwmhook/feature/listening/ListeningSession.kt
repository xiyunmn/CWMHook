package com.xiyunmn.cwmhook.feature.listening

import android.content.Context
import android.app.PendingIntent
import android.graphics.Bitmap
import android.view.ViewGroup
import android.widget.ImageView
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.feature.listening.audio.SpeechWindow
import com.xiyunmn.cwmhook.feature.listening.playback.ListeningPlayback
import com.xiyunmn.cwmhook.feature.listening.playback.PlaybackCommand
import com.xiyunmn.cwmhook.feature.listening.reader.ListeningReader
import com.xiyunmn.cwmhook.feature.listening.reader.ReaderAnchor
import com.xiyunmn.cwmhook.feature.listening.reader.ReaderChapter
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice
import com.xiyunmn.cwmhook.feature.listening.voice.ProviderFailure
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoices
import com.xiyunmn.cwmhook.feature.listening.voice.ProviderHttp
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceStore
import com.xiyunmn.cwmhook.feature.listening.voice.systemVoice
import com.xiyunmn.cwmhook.feature.readtime.ReadKind
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeFeature
import com.xiyunmn.cwmhook.feature.readtime.ReadingBook
import com.xiyunmn.cwmhook.host.bookshelf.ShelfCoverLoader
import com.xiyunmn.cwmhook.host.listening.ArtworkPalette
import java.util.concurrent.Executors
import java.util.UUID
import java.util.concurrent.RejectedExecutionException

/** 一本书对应一个会话。主线程串行处理媒体键、手动定位及播放回调，后台只取目录和分段。 */
internal class ListeningSession(
    private val context: Context,
    val book: ReaderAnchor,
    private val playback: ListeningPlayback,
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
    private var countingPlayback = false
    private var remainingMs = 0L
    private var timerStarted = 0L
    private var remainingChapters = 0
    private var selectedMinutes = 0
    private var naturalEnd = false
    private var artwork: Bitmap? = null
    private var artworkAccent: Int? = null
    val returnToken: String = UUID.randomUUID().toString()
    private var original: PendingIntent? = null
    private val artworkLoader = ShelfCoverLoader(context.classLoader)
    private val artworkTarget = object : ImageView(context.applicationContext) {
        override fun setImageBitmap(bitmap: Bitmap?) {
            if (closed || bitmap == null || bitmap.isRecycled || artwork != null) return
            // Glide 拥有原图，媒体会话需要一份可跨进程传递、不会随页面回收的静态图。
            artwork = runCatching {
                val longest = maxOf(bitmap.width, bitmap.height)
                val media = if (longest <= 288) bitmap else Bitmap.createScaledBitmap(
                    bitmap, (bitmap.width * 288 / longest).coerceAtLeast(1),
                    (bitmap.height * 288 / longest).coerceAtLeast(1), true,
                )
                media.copy(Bitmap.Config.ARGB_8888, false)
            }.getOrNull()
            val cover = artwork ?: return
            playback.setArtwork(cover, null)
            background({ ArtworkPalette.accent(context.classLoader, cover) }) { result ->
                if (artwork === cover) {
                    artworkAccent = result.getOrNull()
                    playback.setArtwork(cover, artworkAccent)
                }
            }
        }
    }.apply {
        layoutParams = ViewGroup.LayoutParams(216, 288)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }
    private val discardIdleAudio = Runnable {
        // 暂停的付费片段只在切换或结束会话时丢弃。
        if (!playing && !loading && !playback.holdingPlatform) playback.close()
    }
    var chapters: List<ReaderChapter> = listOf(ReaderChapter(book.chapterId, book.chapterTitle))
        private set
    var chapter: ReaderChapter = chapters.first()
        private set
    private var configuredVoice = ListeningVoices.current(context, book.bookId)
    var voice = configuredVoice
        private set
    val usingFallback get() = voice == systemVoice && configuredVoice.profileId != null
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
    val generating: Boolean get() = playing && !loading && !started && !naturalEnd && error == null && part != null
    val count: Int get() = track?.parts?.size ?: 0
    val part: ReadingTrack.Part? get() = track?.parts?.getOrNull(index)
    fun captionAt(position: Int): String {
        val content = track ?: return ""
        return content.parts.getOrNull(position)?.let(content::text).orEmpty()
    }
    val chapterIndex: Int get() = chapters.indexOfFirst { it.id == chapter.id }
    val durationMs get() = track?.timeline?.duration ?: 0L
    val positionMs get() = if (naturalEnd) durationMs else track?.timeline?.position(SystemClock.elapsedRealtime()) ?: 0L
    val progress: Float get() = positionMs.toFloat() / durationMs.coerceAtLeast(1L)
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
        artworkLoader.bindMediaCover(artworkTarget, book.coverUrl)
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
        val startedAt = SystemClock.elapsedRealtime()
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
        original?.cancel()
        original = null
        playback.setOriginal(null)
        track = null
        started = false
        index = 0
        start = 0
        end = 0
        desiredOffset = offset.coerceAtLeast(0)
        loading = true
        if (playing) {
            if (!prepareChapter()) return
        } else playback.silence()
        changed()
        val cancel = ListeningReader.load(context, book, target.id) callback@ { response ->
            if (request != generation || !sameAccount()) return@callback
            cancelLoad = null
            val content = response.getOrElse {
                fail(it.message ?: "无法读取章节，请在阅读页重试", "章节读取失败 · ${it.javaClass.simpleName}")
                return@callback
            }
            background({ ReadingTrack(content.text) }) { result ->
                if (request != generation) return@background
                val loaded = result.getOrNull()
                if (loaded == null || loaded.parts.isEmpty()) return@background fail("本章没有可朗读的文字", "章节解析失败或无正文")
                chapter = ReaderChapter(target.id, content.title.ifBlank { target.title })
                original = ListeningReader.notificationIntent(context, book, target.id, returnToken)
                playback.setOriginal(original)
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                HookDiagnostics.recordResult("listening", "章节准备完成 · ${loaded.parts.size} 段 · $elapsed ms")
                track = loaded
                loading = false
                select(loaded.indexAt(desiredOffset), desiredOffset)
            }
        }
        if (request == generation && loading) cancelLoad = cancel else cancel()
    }

    private fun prepareChapter(): Boolean {
        main.removeCallbacks(discardIdleAudio)
        if (!playback.start()) {
            fail(playback.startError, "播放初始化失败")
            return false
        }
        playback.setArtwork(artwork, artworkAccent)
        playback.preparing(book.bookTitle, chapter.title)
        return !closed
    }

    /** 阅读位置、断点和时间轴定位共用正文坐标。 */
    private fun select(at: Int, offset: Int = 0, continuing: Boolean = false) {
        val selected = track?.parts?.getOrNull(at) ?: return
        index = at
        waitingForNext = false
        error = null
        naturalEnd = false
        started = false
        start = offset.takeIf { it in selected.start until selected.end } ?: selected.start
        end = selected.end
        remember()
        if (playing) speak(continuing) else {
            playback.silence(keepReplay = true)
            val timeline = checkNotNull(track).timeline
            timeline.locate(index, start)
            playback.position(book.bookTitle, chapter.title, captionAt(index).substring(start - selected.start), timeline)
            changed()
        }
    }

    private fun remember() {
        if (part != null) history.save(book, ListeningPosition(chapter.id, chapter.title, start))
    }

    private fun speak(continuing: Boolean = false) {
        if (!sameAccount()) return
        val current = part ?: return
        main.removeCallbacks(discardIdleAudio)
        pauseClock()
        val selected = if (voice.sampleUrl == null) voice else voice.copy(sampleUrl = null)
        if (selected.remote && !store.allowed(selected)) return fail("请在音色库重新确认朗读服务", "待确认朗读服务")
        if (!playback.start()) return fail(playback.startError, "播放初始化失败")
        playback.setOriginal(original)
        playback.setArtwork(artwork, artworkAccent)
        val text = captionAt(index)
        var from = (start - current.start).coerceIn(0, text.lastIndex)
        if (from > 0 && text[from].isLowSurrogate()) from--
        val base = current.start + from
        val content = checkNotNull(track)
        val timeline = content.timeline
        timeline.locate(index, base)
        val following = if (selected.profileId != null) {
            // 在会话线程截取时间轴快照，音频线程不读取正在校准的章节边界。
            val last = minOf(index + SpeechWindow.MAX_AHEAD, content.parts.lastIndex)
            (index + 1..last).map { next ->
                SpeechWindow.Upcoming(content.text(content.parts[next]), timeline.segmentDuration(next))
            }
        } else emptyList()
        val readerId = book.readerId
        val grants = store
        val window = SpeechWindow(content, index, text, from, timeline.segmentFraction(),
            following, continuing && selected.profileId != null, onWaiting = changed) {
            !XposedCompat.isRetiring() && ListeningReader.accountId() == readerId &&
                (!selected.remote || grants.allowed(selected))
        }
        val request = ++generation
        started = false
        // 队列命中时沿用朗读状态，首个范围回调直接切换正文，避免每段闪一下“正在生成”。
        if (!window.continuing) changed()
        playback.speak(text.substring(from), selected, speed, book.bookTitle, chapter.title, timeline,
            window = window,
            onPlayback = ::playbackChanged,
            onRange = { first, last ->
                if (generation == request && playing && first >= 0 && last > first && base + last <= current.end) {
                    val firstRange = !started
                    started = true
                    resumeClock()
                    if (firstRange || start != base + first || end != base + last) {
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
                        reason != null -> handleSpeechError(selected, reason)
                        index + 1 < count -> select(index + 1, continuing = true)
                        else -> nextChapter(natural = true)
                    }
                }
            },
        )
    }

    private fun playbackChanged(active: Boolean) {
        if (countingPlayback == active) return
        runCatching {
            val reading = if (active) {
                if (closed || !playing || !ReadTimeFeature.enabled || ReadTimeFeature.account() != book.readerId) return
                ReadingBook(book.readerId, book.bookId, book.bookTitle)
            } else null
            ReadTimeFeature.playback(ReadKind.LISTEN, reading)
            countingPlayback = active
        }.onFailure {
            HookDiagnostics.recordResult("listening", "朗读计时异常 · ${it.javaClass.simpleName}")
        }
    }

    private fun handleSpeechError(selected: ListeningVoice, reason: String) {
        val disconnected = reason == ProviderHttp.TIMEOUT || reason == ProviderHttp.UNREACHABLE
        if (disconnected && playing && !started && selected.profileId != null && store.matches(selected) &&
            store.profile(selected.profileId)?.systemFallback == true
        ) {
            // 本次会话临时切换，保留本书原来的音色设置。试听和认证失败始终显示真实错误。
            android.widget.Toast.makeText(context, "语音服务连接失败，已改用系统语音", android.widget.Toast.LENGTH_SHORT).show()
            HookDiagnostics.recordResult("listening", "语音服务连接失败 · 已切换系统语音")
            switchOutput(systemVoice)
        } else {
            val category = when (reason) {
                ProviderHttp.TIMEOUT -> "语音服务超时"
                ProviderHttp.UNREACHABLE -> "语音服务连接失败"
                else -> ProviderFailure.entries.firstOrNull { it.hint == reason }?.hint
                    ?: if (selected.remote) "在线朗读失败" else "本机朗读失败"
            }
            fail(reason, category)
        }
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

    fun previewTime(timeMs: Long): String {
        val current = track ?: return ""
        return captionAt(current.indexAt(current.timeline.offsetAt(timeMs)))
    }

    fun seekTime(timeMs: Long) {
        val current = track ?: return
        if (closed || !sameAccount()) return
        val offset = current.timeline.offsetAt(timeMs)
        select(current.indexAt(offset), offset)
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
        if (error != null) playback.silence(error) else playback.hold(interruption)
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
            else -> when (playback.resumeHeld()) {
                ListeningPlayback.Resume.NONE -> speak()
                ListeningPlayback.Resume.ACCEPTED -> {
                    if (started) resumeClock()
                    changed()
                }
                ListeningPlayback.Resume.NO_FOCUS -> {
                    playing = false
                    error = "暂时无法使用音频，请稍后继续"
                    main.postDelayed(discardIdleAudio, 10 * 60_000L)
                    changed()
                }
            }
        }
    }

    fun command(what: PlaybackCommand) {
        when (what) {
            PlaybackCommand.PAUSE -> pause()
            PlaybackCommand.INTERRUPTED -> pause(interruption = true)
            PlaybackCommand.PLAY -> resume()
            PlaybackCommand.STOP -> finished(null)
            PlaybackCommand.NEXT -> stepParagraph(1)
            PlaybackCommand.PREVIOUS -> stepParagraph(-1)
            PlaybackCommand.PREVIOUS_CHAPTER -> stepChapter(-1)
            PlaybackCommand.NEXT_CHAPTER -> stepChapter(1)
        }
    }

    fun changeSpeed(rate: Float) {
        if (speed == rate || !rate.isFinite() || rate !in .5f..3f) return
        speed = rate
        history.speed = rate
        if (voice.profileId != null) {
            playback.changeSpeed(rate, track?.timeline)
            changed()
        } else restartOutput()
    }

    fun changeVoice(selected: ListeningVoice, explicitlySelected: Boolean) {
        if (usingFallback && !explicitlySelected && configuredVoice.sameOutput(selected)) {
            configuredVoice = selected
            return
        }
        configuredVoice = selected
        if (voice == selected) return
        if (voice.sameOutput(selected)) {
            voice = selected
            changed()
            return
        }
        switchOutput(selected)
    }

    private fun switchOutput(selected: ListeningVoice) {
        voice = selected
        // A deliberate voice change invalidates the old segment, not a chapter load in progress.
        if (track != null && !naturalEnd) {
            if (!playing) generation++
            started = false
            error = null
        }
        restartOutput()
    }

    private fun restartOutput() {
        if (playing && track != null) speak() else {
            playback.silence()
            changed()
        }
    }

    private fun fail(reason: String, category: String = "书籍读取失败") {
        loading = false
        error = reason
        pause()
        HookDiagnostics.recordResult("listening", "朗读暂停 · $category")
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
        original?.cancel()
        original = null
        artworkLoader.clear(artworkTarget)
        artwork = null
        ListeningReader.clearFollow()
        playback.silence()
        track = null
    }
}
