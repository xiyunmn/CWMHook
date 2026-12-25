package com.xiyunmn.cwmhook.feature.listening.playback

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.feature.listening.ChapterTimeline
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.feature.listening.spokenLine
import com.xiyunmn.cwmhook.host.listening.ListeningNotificationHost
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** 宿主进程中的单一媒体会话。通知不可用时仍向系统媒体控制器提供播放状态。 */
internal class ListeningMedia(
    private val app: Context,
    private val seek: (Long) -> Unit,
    private val transport: (PlaybackCommand) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val action = app.packageName + ".listening." + UUID.randomUUID()
    private val link = app.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
        PendingIntent.getActivity(app, ID, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
    private val session = MediaSession(app, "CWMHook 听书")
    private val colorOs = Build.MANUFACTURER.lowercase(Locale.ROOT) in setOf("oppo", "oneplus", "realme")
    private var themeAccent = HostSkinPalette.from(app).accent
    private var coverAccent: Int? = null
    private val accent get() = coverAccent ?: themeAccent
    private var tray = createTray()
    private var original: PendingIntent? = null
    private var lastCard: ChapterCard? = null
    private var lastPercent: Int? = null
    private val updateProgress = Runnable { notifyChapter() }
    private var closed = false
    private var canNotify = false
    private var book = ""
    private var artwork: Bitmap? = null
    private var chapter = ""
    private var segment = ""
    private var line = ""
    private var state = PlaybackState.STATE_NONE
    private var timeline: ChapterTimeline? = null
    private var clip = 0L
    private val lyrics = StringBuilder()
    private var lastNotify = 0L
    private val postNotification = Runnable { deliverContent() }
    private var lastContent: MediaContent? = null

    private fun createTray(): ListeningNotificationHost? {
        if (Build.VERSION.SDK_INT < 31) return null
        return runCatching { ListeningNotificationHost(app, accent, colorOs) }.getOrNull()
    }

    fun refreshTheme() {
        if (closed) return
        val next = HostSkinPalette.from(app).accent
        if (next == themeAccent) return
        themeAccent = next
        if (coverAccent != null) return
        tray = createTray()
        lastCard = null
        if (state != PlaybackState.STATE_NONE) {
            notifyPlayer()
            notifyChapter()
        }
    }

    private fun command(value: PlaybackCommand) {
        if (!closed) transport(value)
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> command(PlaybackCommand.PAUSE)
                action -> PlaybackCommand.entries.getOrNull(intent.getIntExtra("control", -1))?.let(::command)
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun open() {
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = command(PlaybackCommand.PLAY)
            override fun onPause() = command(PlaybackCommand.PAUSE)
            override fun onSkipToNext() = command(PlaybackCommand.NEXT)
            override fun onSkipToPrevious() = command(PlaybackCommand.PREVIOUS)
            override fun onStop() = command(PlaybackCommand.STOP)
            override fun onSeekTo(pos: Long) {
                if (!closed && timeline != null) seek(pos)
            }
        }, main)
        session.setSessionActivity(link)
        val filter = IntentFilter(action).apply { addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY) }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(receiver, filter)
        canNotify = runCatching {
            val channel = NotificationChannel(CHANNEL, "听书", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                setShowBadge(false)
            }
            notifications?.createNotificationChannel(channel)
        }.onFailure(::notificationFailure).isSuccess
    }

    private fun resetClip(title: String, chapterTitle: String, text: String, clock: ChapterTimeline?) {
        if (clock == null || timeline !== clock) {
            clip++
            main.removeCallbacks(updateProgress)
        }
        timeline = clock
        book = title.ifBlank { "刺猬猫阅读" }
        chapter = chapterTitle
        segment = text
        line = text
        lyrics.setLength(0)
        if (colorOs && text.isNotEmpty()) appendLyric(text)
    }

    fun setArtwork(image: Bitmap?, color: Int?) {
        if (artwork === image && coverAccent == color) return
        val previous = accent
        artwork = image
        coverAccent = color
        if (accent != previous) {
            tray = createTray()
            lastCard = null
            lastContent = null
        }
        if (state != PlaybackState.STATE_NONE) queueContent()
    }

    fun setOriginal(intent: PendingIntent?) {
        if (original == intent) return
        original = intent
        session.setSessionActivity(intent ?: link)
        if (state != PlaybackState.STATE_NONE) queueContent()
    }

    fun prepare(title: String, chapterTitle: String) {
        val continuing = state == PlaybackState.STATE_PLAYING && title == book && line.isNotEmpty()
        resetClip(title, chapterTitle, "", null)
        line = chapterTitle.ifBlank { "正在读取章节" }
        // 快速换章时先维持上一句。只有加载较慢才显示新章名。
        publish(PlaybackState.STATE_BUFFERING, if (continuing) 250L else 0L)
    }

    fun position(title: String, chapterTitle: String, text: String, clock: ChapterTimeline) {
        resetClip(title, chapterTitle, text, clock)
        publish(PlaybackState.STATE_PAUSED)
    }

    fun waitForAudio(clock: ChapterTimeline) {
        // 合成和下载等待时间不算已播时长。连续两段间保持播放键状态稳定。
        if (timeline === clock) publishPosition()
    }

    fun begin(title: String, chapterTitle: String, text: String, clock: ChapterTimeline) {
        resetClip(title, chapterTitle, text, clock)
        // 同一轮回调通常先给整段再给第一个词，避免先闪出整段。
        publish(PlaybackState.STATE_PLAYING, 80L)
    }

    private fun appendLyric(value: String) {
        val ms = timeline?.position(SystemClock.elapsedRealtime()) ?: 0L
        if (lyrics.isNotEmpty()) lyrics.appendLine()
        lyrics.append(String.format(Locale.ROOT, "[%02d:%02d.%03d]", ms / 60_000, ms / 1000 % 60, ms % 1000))
            .append(value)
    }

    fun range(start: Int, end: Int) {
        if (state != PlaybackState.STATE_PLAYING || start !in 0 until end || end > segment.length) return
        val next = spokenLine(segment, start, end)
        if (next.isBlank() || next == line) return
        if (colorOs) {
            // 首个词级回调将整段替换为首句。后续时间戳来自实际播放，不按字数推算。
            if (line == segment) lyrics.setLength(0)
            appendLyric(next)
        }
        line = next
        queueContent()
    }

    fun pause(reason: String? = null) {
        if (state == PlaybackState.STATE_NONE || state == PlaybackState.STATE_PAUSED && reason == null) return
        timeline?.pause(SystemClock.elapsedRealtime())
        if (reason != null || state == PlaybackState.STATE_BUFFERING) {
            segment = ""
            lyrics.setLength(0)
            line = reason ?: chapter.ifBlank { "已暂停" }
        }
        publish(PlaybackState.STATE_PAUSED)
    }

    fun resume() {
        timeline?.resume(SystemClock.elapsedRealtime())
        publish(PlaybackState.STATE_PLAYING)
    }

    private fun publishPosition() {
        val clock = timeline
        val now = SystemClock.elapsedRealtime()
        val rate = if (state == PlaybackState.STATE_PLAYING && clock?.running == true) clock.rate else 0f
        val actions = if (clock == null) ACTIONS else ACTIONS or PlaybackState.ACTION_SEEK_TO
        session.setPlaybackState(PlaybackState.Builder().setActions(actions)
            .setState(state, clock?.position(now) ?: 0L, rate, now).build())
    }

    private fun publish(next: Int, delayMs: Long = 0L) {
        state = next
        publishPosition()
        if (!session.isActive) session.isActive = true
        main.removeCallbacks(postNotification)
        if (delayMs == 0L) deliverContent() else queueContent(delayMs)
    }

    private fun queueContent(delayMs: Long = 32L) {
        // 媒体会话与通知使用同一份最终文本。暂停、结束及重新定位会撤销旧任务。
        main.removeCallbacks(postNotification)
        main.postAtTime(postNotification, maxOf(SystemClock.uptimeMillis() + delayMs, lastNotify + 250L))
    }

    private data class MediaContent(
        val clip: Long,
        val chapter: String,
        val line: String,
        val duration: Long?,
        val artwork: Bitmap?,
        val original: PendingIntent?,
        val playing: Boolean,
    )

    private fun deliverContent() {
        if (closed || line.isBlank()) return
        val content = MediaContent(clip, chapter, line, timeline?.duration, artwork, original, state != PlaybackState.STATE_PAUSED)
        if (lastContent != content) {
            lastContent = content
            lastNotify = SystemClock.uptimeMillis()
            metadata()
            notifyPlayer()
        }
        notifyChapter()
    }

    private fun metadata() {
        val data = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "$action:$clip")
            .putString(MediaMetadata.METADATA_KEY_TITLE, book)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, book)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, line)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, line)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, chapter)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, chapter)
        timeline?.let { data.putLong(MediaMetadata.METADATA_KEY_DURATION, it.duration) }
        artwork?.let { image ->
            data.putBitmap(MediaMetadata.METADATA_KEY_ART, image)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, image)
                .putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, image)
        }
        if (colorOs) data.putString("lyricInfo", lyricInfo())
        runCatching { session.setMetadata(data.build()) }.onFailure {
            ModuleFileLogger.w("CWMHook.Listening", "Media metadata unavailable: " + it.javaClass.simpleName)
        }
    }

    // ColorOS 的时间轴只覆盖本次合成片段。按实际范围回调记录换句时间，暂停时间不计入。
    private fun lyricInfo(): String {
        val payload = JSONObject().put("songName", book).put("artist", chapter)
            .put("songId", "$action:$clip").put("lyricType", 0).put("provider", app.packageName)
        if (segment.isEmpty()) return payload.put("noLyric", true).put("noLyricReason", "idle").toString()
        return payload.put("noLyric", false).put("lyric", lyrics.toString()).toString()
    }

    private fun control(command: PlaybackCommand): PendingIntent {
        val intent = Intent(action).setPackage(app.packageName).putExtra("control", command.ordinal)
        return PendingIntent.getBroadcast(app, command.ordinal, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun button(command: PlaybackCommand, icon: Int, label: String): Notification.Action {
        return Notification.Action.Builder(Icon.createWithResource("android", icon), label, control(command)).build()
    }

    @SuppressLint("MissingPermission")
    private fun notifyPlayer() {
        if (!canNotify || closed) return
        runCatching {
            val active = state != PlaybackState.STATE_PAUSED
            val toggle = if (active) button(PlaybackCommand.PAUSE, android.R.drawable.ic_media_pause, "暂停")
                else button(PlaybackCommand.PLAY, android.R.drawable.ic_media_play, "继续")
            val notification = Notification.Builder(app, CHANNEL)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setColor(accent).setColorized(false)
                .setContentTitle(book).setContentText(line).setContentIntent(original ?: link)
                .setLargeIcon(artwork)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setOngoing(active).setOnlyAlertOnce(true).setShowWhen(false)
                .addAction(button(PlaybackCommand.PREVIOUS, android.R.drawable.ic_media_previous, "上一段"))
                .addAction(toggle)
                .addAction(button(PlaybackCommand.NEXT, android.R.drawable.ic_media_next, "下一段"))
                .addAction(button(PlaybackCommand.STOP, android.R.drawable.ic_menu_close_clear_cancel, "结束朗读"))
                .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
                .build()
            notifications?.notify(CHANNEL, ID, notification)
        }.onFailure(::notificationFailure)
    }

    private data class ChapterCard(
        val title: String,
        val chapter: String,
        val art: Bitmap?,
        val playing: Boolean,
        val original: PendingIntent?,
    )

    // 独立于逐句字幕，只在进度跨过整数百分比时更新章卡。暂停、跳转和换章立即重新校准。
    private fun chapterProgress(): Int? {
        main.removeCallbacks(updateProgress)
        val clock = timeline ?: return null
        val duration = clock.duration
        if (tray == null || duration <= 0L) return null
        val position = clock.position(SystemClock.elapsedRealtime()).coerceIn(0L, duration)
        val percent = (position * 100L / duration).toInt()
        if (state == PlaybackState.STATE_PLAYING && clock.running && percent < 100) {
            val next = (duration * (percent + 1) + 99L) / 100L
            val delay = ((next - position) / clock.rate.coerceAtLeast(.1f)).toLong()
            main.postDelayed(updateProgress, delay.coerceIn(2_000L, 15_000L))
        }
        return percent
    }

    @SuppressLint("MissingPermission")
    private fun notifyChapter() {
        if (closed || Build.VERSION.SDK_INT < 30 || !canNotify || notifications == null) return
        val playing = state != PlaybackState.STATE_PAUSED
        val card = ChapterCard(book, chapter, artwork, playing, original)
        if (card == lastCard && playing && main.hasCallbacks(updateProgress)) return
        val percent = chapterProgress()
        if (card == lastCard && percent == lastPercent) return
        runCatching {
            if (!notifications.areNotificationsEnabled()) {
                lastCard = card
                lastPercent = percent
                main.removeCallbacks(updateProgress)
                return
            }
            val toggle = if (playing) PlaybackCommand.PAUSE else PlaybackCommand.PLAY
            val builder = Notification.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(book).setContentText(chapter).setContentIntent(original ?: link)
                .setShowWhen(false).setOnlyAlertOnce(true).setOngoing(playing)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setColor(accent).setColorized(false)
            val views = if (Build.VERSION.SDK_INT >= 31) {
                runCatching {
                    tray?.content(
                        book, chapter, artwork, playing, percent,
                        control(PlaybackCommand.PREVIOUS_CHAPTER), control(toggle),
                        control(PlaybackCommand.NEXT_CHAPTER), control(PlaybackCommand.STOP), original,
                    )
                }.onFailure {
                    ModuleFileLogger.w("CWMHook.Listening", "章卡布局生成失败，使用系统样式")
                }.getOrNull()
            } else null
            if (views != null) {
                // 系统模板显示应用名，封面和操作只在自定义内容中出现一次。
                builder.setStyle(Notification.DecoratedCustomViewStyle())
                    .setCustomContentView(views.compact)
                    .setCustomBigContentView(views.expanded)
            } else {
                builder.setLargeIcon(artwork)
                builder.addAction(if (playing) button(toggle, android.R.drawable.ic_media_pause, "暂停")
                    else button(toggle, android.R.drawable.ic_media_play, "继续"))
                builder.addAction(button(PlaybackCommand.STOP, android.R.drawable.ic_menu_close_clear_cancel, "结束朗读"))
                original?.let {
                    builder.addAction(Notification.Action.Builder(Icon.createWithResource("android",
                        android.R.drawable.ic_menu_view), "查看原文", it).build())
                }
            }
            notifications.notify(CHANNEL, CHAPTER_ID, builder.build())
            lastCard = card
            lastPercent = percent
        }.onFailure {
            main.removeCallbacks(updateProgress)
            ModuleFileLogger.w("CWMHook.Listening", "听书章卡发送失败")
        }
    }

    private fun notificationFailure(failure: Throwable) {
        canNotify = false
        ModuleFileLogger.w("CWMHook.Listening", "Media notification unavailable: " + failure.javaClass.simpleName)
    }

    fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        runCatching { app.unregisterReceiver(receiver) }
        runCatching { session.release() }
        runCatching { notifications?.cancel(CHANNEL, ID) }
        runCatching { notifications?.cancel(CHANNEL, CHAPTER_ID) }
    }

    private companion object {
        const val ID = 0x434d
        const val CHAPTER_ID = 0x434e
        const val CHANNEL = "cwm_listening"
        const val ACTIONS = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_STOP
    }
}
