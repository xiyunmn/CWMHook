package com.xiyunmn.cwmhook.feature.listening.playback

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import java.security.MessageDigest
import com.xiyunmn.cwmhook.feature.listening.playback.SpeechChannel as Channel

/** 仅模块进程使用。阅读位置和章节权限归宿主管理，服务只接收已授权的当前短句。 */
class ListeningService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val incoming = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.sendingUid == hostUid && hostUid >= 0) receive(message)
        true
    })
    private val hostUid by lazy { verifiedHostUid() }
    private var playback: ListeningPlayback? = null
    private var client: Messenger? = null
    private var death: IBinder.DeathRecipient? = null
    private val connectTimeout = Runnable { if (client == null) shutdown() }

    override fun onBind(intent: Intent): IBinder? = if (hostUid >= 0) incoming.binder else null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val target = verifiedLink(intent, hostUid)
        if (target == null) {
            if (playback == null) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        @Suppress("DEPRECATION")
        val callback = runCatching { intent?.getParcelableExtra<Messenger>(Channel.CALLBACK) }.getOrNull()
        try {
            if (playback == null) {
                val output = ListeningPlayback(this, target, ::deliver)
                playback = output
                output.start()
                main.postDelayed(connectTimeout, 12_000L)
                if (client != null) deliver(Message.obtain(null, Channel.READY))
            }
            // 只回传服务端点，CONNECT 和之后的每条消息仍校验 Binder 的真实发送 UID。
            callback?.send(Message.obtain(null, Channel.SERVICE_AVAILABLE).apply { replyTo = incoming })
        } catch (failure: Exception) {
            notifyStartFailure(callback, "startMedia: " + failure.javaClass.simpleName)
            if (client == null || playback?.active != true) shutdown()
        }
        return START_NOT_STICKY
    }

    private fun receive(message: Message) {
        val sender = message.replyTo ?: return
        if (message.what == Channel.CONNECT) {
            unlink()
            playback?.silence()
            client = sender
            val token = sender.binder
            val watcher = IBinder.DeathRecipient { main.post { if (client?.binder == token) shutdown() } }
            death = watcher
            try {
                token.linkToDeath(watcher, 0)
                if (playback?.active == true) deliver(Message.obtain(null, Channel.READY))
            } catch (_: Exception) {
                shutdown()
            }
            return
        }
        if (sender.binder != client?.binder) return
        if (message.what == Channel.CLOSE) shutdown() else playback?.receive(message)
    }

    private fun deliver(message: Message) {
        val target = client ?: return
        try {
            target.send(message)
        } catch (_: Exception) {
            shutdown()
        }
        if (message.what == Channel.STOP) shutdown()
    }

    private fun unlink() {
        val listener = death
        if (listener != null) runCatching { client?.binder?.unlinkToDeath(listener, 0) }
        death = null
        client = null
    }

    private fun shutdown() {
        main.removeCallbacks(connectTimeout)
        unlink()
        playback?.release()
        playback = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }
}

@Suppress("DEPRECATION")
private fun Context.verifiedHostUid(): Int = runCatching {
    val pkg = CiweiMaoPackages.NOVEL
    val digest = CiweiMaoPackages.SIGNING_CERT_SHA256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    val matches = if (Build.VERSION.SDK_INT >= 28) {
        packageManager.hasSigningCertificate(pkg, digest, PackageManager.CERT_INPUT_SHA256)
    } else {
        packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures.orEmpty().any {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).contentEquals(digest)
        }
    }
    if (matches) packageManager.getPackageUid(pkg, 0) else -1
}.getOrDefault(-1)

internal fun Context.verifiedLink(intent: Intent?, hostUid: Int = verifiedHostUid()): PendingIntent? = runCatching {
    @Suppress("DEPRECATION")
    val pi = intent?.getParcelableExtra<PendingIntent>(Channel.RETURN_TO_HOST) ?: return null
    if (hostUid < 0 || pi.creatorUid != hostUid || pi.creatorPackage != CiweiMaoPackages.NOVEL) return null
    if (Build.VERSION.SDK_INT >= 31 && (!pi.isActivity || !pi.isImmutable)) return null
    pi
}.getOrNull()
