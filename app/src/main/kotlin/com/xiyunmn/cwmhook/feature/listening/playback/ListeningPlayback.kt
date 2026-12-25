package com.xiyunmn.cwmhook.feature.listening.playback

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.PowerManager
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.feature.listening.audio.SpeechOutput
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice
import java.util.UUID
import com.xiyunmn.cwmhook.feature.listening.playback.SpeechChannel as Channel

/** 相同的播放、焦点和媒体键逻辑。优先由模块前台服务持有，系统无法连接模块时由宿主进程持有。 */
internal class ListeningPlayback(
    private val context: Context,
    private val link: PendingIntent,
    private val deliver: (Message) -> Unit,
) {
    private val service = context as? Service
    private val main = Handler(Looper.getMainLooper())
    private val controls = "com.xiyunmn.cwmhook.media." + UUID.randomUUID()
    private val audio by lazy { context.getSystemService(AudioManager::class.java)!! }
    private val notifications by lazy { context.getSystemService(NotificationManager::class.java)!! }
    private val wakeLock by lazy {
        context.getSystemService(PowerManager::class.java)!!.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CWMHook:Speech").apply {
            setReferenceCounted(false)
        }
    }
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(::focusChanged, main)
            .build()
    }
    private var hasFocus = false
    private var interrupted = false
    var active = false
        private set
    private var playing = false
    private var speed = 1f
    private var outputId: Int? = null
    private var player: SpeechOutput? = null
    private var media: MediaSession? = null
    private var book = "刺猬猫阅读"
    private var chapter = "准备朗读"
    private var status: String? = null

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun start() {
        val channel = NotificationChannel(NOTIFICATION_CHANNEL, "听书", NotificationManager.IMPORTANCE_LOW)
        if (service != null) notifications.createNotificationChannel(channel)
        else runCatching { notifications.createNotificationChannel(channel) }
        media = MediaSession(context, "CWMHook 听书").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = command(Channel.PLAY)
                override fun onPause() = command(Channel.PAUSE)
                override fun onSkipToNext() = command(Channel.NEXT)
                override fun onSkipToPrevious() = command(Channel.PREVIOUS)
                override fun onStop() = command(Channel.STOP)
            }, main)
            setSessionActivity(link)
            isActive = true
        }
        val filter = IntentFilter(controls).apply { addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY) }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
        if (service != null) {
            val initial = notification()
            if (Build.VERSION.SDK_INT >= 29) {
                service.startForeground(NOTIFICATION_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else service.startForeground(NOTIFICATION_ID, initial)
        }
        active = true
    }

    fun receive(message: Message) {
        if (!active) return
        when (message.what) {
            Channel.SILENCE -> silence(reason = message.data.getString(Channel.REASON))
            Channel.HOLD -> silence(retain = true)
            Channel.CONTINUE -> resume(message.arg1)
            Channel.PREPARING -> {
                releaseOutput()
                if (interrupted) return emit(Channel.INTERRUPTED)
                // 切章时缓存读取、下载预检和原生队列仍在宿主进程。锁屏后也须等到新一段接管。
                // 宿主预检上限 330 秒，下载队列上限 300 秒。暂停、失败和断开均主动释放。
                wakeLock.acquire(11 * 60_000L)
                book = message.data.getString(Channel.BOOK).orEmpty()
                chapter = message.data.getString(Channel.CHAPTER).orEmpty()
                status = "正在读取章节"
                playing = true
                refreshMedia()
            }
            Channel.SPEAK -> {
                try {
                    speak(message.arg1, message.data)
                } catch (_: Exception) {
                    error(message.arg1, "语音引擎启动失败，请检查朗读设置")
                }
            }
        }
    }

    private fun acquireAudio(sequence: Int): Boolean {
        if (interrupted) {
            // 焦点短暂丢失时，刚发出的下一段也必须等到 GAIN 再播。
            emit(Channel.INTERRUPTED)
            return false
        }
        if (!hasFocus) {
            hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!hasFocus) {
                error(sequence, "暂时无法使用音频，请稍后继续")
                return false
            }
        }
        wakeLock.acquire(4 * 60_000L)
        return true
    }

    private fun resume(sequence: Int) {
        if (!active || !acquireAudio(sequence)) return
        if (outputId != sequence || player?.resume() != true) {
            // 合成尚未完成或引擎仅支持直接朗读，从宿主保留的文字断点重试。
            releaseOutput()
            emit(Channel.REPLAY, sequence)
            return
        }
        playing = true
        refreshMedia()
        emit(Channel.RESUMED, sequence)
    }

    private fun speak(sequence: Int, data: Bundle) {
        // 新请求可能正好与来电交错；丢焦后不能把旧片段恢复到新序号上。
        if (outputId != null) releaseOutput()
        val text = data.getString(Channel.TEXT).orEmpty()
        if (text.isBlank() || text.length > 4000) return error(sequence, "朗读片段长度无效")
        val source = data.getString(Channel.SOURCE)
        val voice = ListeningVoice(
            id = "current", label = "", enginePackage = data.getString(Channel.ENGINE),
            voiceName = data.getString(Channel.VOICE), onlineJson = source,
        )
        if (!acquireAudio(sequence)) return
        outputId = sequence
        val title = data.getString(Channel.BOOK).orEmpty()
        val label = data.getString(Channel.CHAPTER).orEmpty()
        val rate = data.getFloat(Channel.SPEED, 1f)
        if (status != null || !playing || book != title || chapter != label || speed != rate) {
            status = null
            playing = true
            book = title
            chapter = label
            speed = rate
            refreshMedia()
        }
        val output = player ?: SpeechOutput(context).also { player = it }
        output.speak(text, voice, speed,
            onRange = { start, end -> emit(Channel.RANGE, sequence, start, Bundle().apply { putInt(Channel.END, end) }) },
            onDone = {
                outputId = null
                emit(Channel.DONE, sequence)
            },
            onError = { error(sequence, it) },
        )
    }

    private fun error(sequence: Int, reason: String) {
        silence()
        emit(Channel.ERROR, sequence, extras = Bundle().apply { putString(Channel.REASON, reason) })
    }

    private fun releaseOutput() {
        outputId = null
        player?.stop()
    }

    fun silence(transient: Boolean = false, retain: Boolean = false, reason: String? = null) {
        if (!retain || outputId == null || (playing && player?.pause() != true)) releaseOutput()
        if (wakeLock.isHeld) wakeLock.release()
        interrupted = transient
        if (!transient && hasFocus) {
            hasFocus = false
            audio.abandonAudioFocusRequest(focus)
        }
        if (playing || status != reason) {
            playing = false
            status = reason
            refreshMedia()
        }
    }

    private fun focusChanged(change: Int) {
        if (!hasFocus || !active) return
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> command(Channel.PAUSE)
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (playing) command(Channel.INTERRUPTED)
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (interrupted) {
                interrupted = false
                command(Channel.PLAY)
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> command(Channel.PAUSE)
                controls -> command(intent.getIntExtra("action", -1))
            }
        }
    }

    private fun command(what: Int) {
        if (!active || what !in Channel.PLAY..Channel.INTERRUPTED) return
        when (what) {
            Channel.PAUSE -> silence(retain = true)
            Channel.STOP -> silence()
            Channel.INTERRUPTED -> silence(transient = true, retain = true)
        }
        emit(what)
    }

    private fun emit(what: Int, sequence: Int = 0, start: Int = 0, extras: Bundle? = null) {
        if (!active) return
        val message = Message.obtain(null, what, sequence, start)
        if (extras != null) message.data = extras
        deliver(message)
    }

    private fun refreshMedia() {
        if (!active) return
        if (service != null) {
            notifications.notify(NOTIFICATION_ID, notification())
        } else {
            // 宿主的通知权限由用户掌控，未授权时仍可使用播放页和媒体会话。
            runCatching { notifications.notify(NOTIFICATION_CHANNEL, NOTIFICATION_ID, notification()) }
        }
    }

    private fun action(id: Int, icon: Int, label: String): Notification.Action {
        val intent = Intent(controls).setPackage(context.packageName).putExtra("action", id)
        val control = PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(context, icon), label, control).build()
    }

    private fun notification(): Notification {
        val session = checkNotNull(media)
        val actions = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_STOP
        val state = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        session.setPlaybackState(PlaybackState.Builder().setActions(actions)
            .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (playing) speed else 0f).build())
        val subtitle = status ?: book
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, chapter)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle).build())
        val play = if (playing) action(Channel.PAUSE, android.R.drawable.ic_media_pause, "暂停")
            else action(Channel.PLAY, android.R.drawable.ic_media_play, "继续")
        return Notification.Builder(context, NOTIFICATION_CHANNEL)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setContentTitle(chapter).setContentText(subtitle).setContentIntent(link)
            .setSmallIcon(if (service != null) R.drawable.ic_listening else android.R.drawable.ic_media_play)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .addAction(action(Channel.PREVIOUS, android.R.drawable.ic_media_previous, "上一段"))
            .addAction(play)
            .addAction(action(Channel.NEXT, android.R.drawable.ic_media_next, "下一段"))
            .addAction(action(Channel.STOP, android.R.drawable.ic_menu_close_clear_cancel, "结束朗读"))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    fun release() {
        active = false
        silence()
        player?.release()
        player = null
        media?.release()
        media = null
        runCatching { context.unregisterReceiver(receiver) }
        if (service == null) runCatching { notifications.cancel(NOTIFICATION_CHANNEL, NOTIFICATION_ID) }
    }

    private companion object {
        const val NOTIFICATION_ID = 0x434d
        const val NOTIFICATION_CHANNEL = "cwm_listening"
    }
}
