package com.xiyunmn.cwmhook.feature.listening.playback

import android.app.Activity
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.view.View
import com.xiyunmn.cwmhook.BuildConfig
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice
import com.xiyunmn.cwmhook.feature.listening.playback.SpeechChannel as Channel

/** 宿主持有，连接上的一次请求对应一段语音。关闭时不再接受旧服务的消息。 */
internal class SpeechClient(
    private val app: Context,
    private val foreground: () -> Activity?,
    private val transport: (Int) -> Unit,
    private val disconnected: (String) -> Unit,
) : ServiceConnection {
    private val main = Handler(Looper.getMainLooper())
    private var receiver: Handler? = null
    private var reply: Messenger? = null
    private var endpoint: Messenger? = null
    private var death: IBinder.DeathRecipient? = null
    private var viaActivity = false
    private var moduleUid = -1
    private var pendingLink: PendingIntent? = null
    private var local: ListeningPlayback? = null
    private var ready = false
    private var pending: Message? = null
    private var bound = false
    private var active = false
    private var held = false
    private var sequence = 0
    private var range: ((Int, Int) -> Unit)? = null
    private var finish: ((String?) -> Unit)? = null
    var startError = UNAVAILABLE
        private set

    fun start(): Boolean {
        if (active) return true
        startError = UNAVAILABLE
        if (!ModuleLifetime.beginTask()) return false
        active = true
        val link = try {
            val launch = requireNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName))
            PendingIntent.getActivity(app, 0x43574d4c, launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        } catch (failure: Exception) {
            ModuleFileLogger.w(TAG, "Host launch intent failed: " + failure.javaClass.simpleName)
            close()
            return false
        }
        pendingLink = link
        // 应用列表隔离时宿主看不到模块，直接在阅读进程播放，不再发起跨应用请求。
        val service = Intent().setClassName(BuildConfig.APPLICATION_ID, SERVICE_NAME)
        val info = try {
            @Suppress("DEPRECATION")
            app.packageManager.getServiceInfo(requireNotNull(service.component), 0).applicationInfo
        } catch (failure: Exception) {
            return startLocal("service query: " + failure.javaClass.simpleName)
        }
        if (info == null || info.packageName != BuildConfig.APPLICATION_ID ||
            info.uid <= 0 || info.uid == android.os.Process.myUid()
        ) return startLocal("module identity unavailable")
        moduleUid = info.uid
        val useEntry = info.flags and ApplicationInfo.FLAG_STOPPED != 0
        val inbox = object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(message: Message) {
                if (this === receiver && message.sendingUid == moduleUid) receive(message)
            }
        }
        receiver = inbox
        reply = Messenger(inbox)
        if (useEntry || !startDirect(service, link)) {
            val activity = foreground()?.takeIf {
                !it.isFinishing && !it.isDestroyed && it.window.peekDecorView()?.windowVisibility == View.VISIBLE
            } ?: return startLocal("no visible activity")
            viaActivity = true
            val request = Intent().setClassName(BuildConfig.APPLICATION_ID, START_ACTIVITY_NAME)
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(Channel.RETURN_TO_HOST, link)
                .putExtra(Channel.CALLBACK, reply)
            try {
                activity.startActivityForResult(request, 0x4353)
            } catch (failure: Exception) {
                return startLocal("startActivity: " + failure.javaClass.simpleName)
            }
        }
        main.postDelayed({
            if (active && !ready && receiver === inbox) lost("听书服务连接超时")
        }, 10_000L)
        return true
    }

    // 仅在握手前切换。先撤销远端回信通道，避免迟到的 READY 把同一段再播放一次。
    private fun startLocal(reason: String): Boolean {
        val link = pendingLink ?: return false
        pendingLink = null
        main.removeCallbacksAndMessages(null)
        detachRemote()
        val output = ListeningPlayback(app, link) { event ->
            val current = local
            main.post { if (active && current != null && local === current) receive(event) }
        }
        local = output
        return try {
            output.start()
            ModuleFileLogger.i(TAG, "Listening in reader process: $reason")
            connected()
            active
        } catch (failure: Exception) {
            ModuleFileLogger.w(TAG, "Local playback unavailable: " + failure.javaClass.simpleName)
            startError = "无法初始化朗读，请检查系统语音引擎和音频权限"
            close()
            false
        }
    }

    private fun connected() {
        pendingLink = null
        ready = true
        main.removeCallbacksAndMessages(null)
        val waiting = pending
        pending = null
        waiting?.let(::send)
    }

    private fun startDirect(service: Intent, target: PendingIntent): Boolean {
        var stage = "startForegroundService"
        try {
            val started = app.startForegroundService(Intent(service).putExtra(Channel.RETURN_TO_HOST, target))
            if (started == null) {
                ModuleFileLogger.w(TAG, "$stage returned null")
                return false
            }
            stage = "bindService"
            bound = app.bindService(service, this, Context.BIND_AUTO_CREATE)
            if (bound) return true
            ModuleFileLogger.w(TAG, "$stage returned false")
        } catch (failure: Exception) {
            ModuleFileLogger.w(TAG, "$stage failed: ${failure.javaClass.simpleName}")
        }
        // 即便 bindService 返回 false，系统也可能已经登记 ServiceConnection。
        if (stage == "bindService") runCatching { app.unbindService(this) }
        return false
    }

    fun speak(
        book: String,
        chapter: String,
        text: String,
        voice: ListeningVoice,
        speed: Float,
        onRange: (Int, Int) -> Unit,
        onFinish: (String?) -> Unit,
    ) {
        if (!active) return onFinish("听书服务未连接")
        held = false
        range = onRange
        finish = onFinish
        submit(Channel.SPEAK, Bundle().apply {
            putString(Channel.BOOK, book)
            putString(Channel.CHAPTER, chapter)
            putString(Channel.TEXT, text)
            putString(Channel.ENGINE, voice.enginePackage)
            putString(Channel.VOICE, voice.voiceName)
            putString(Channel.SOURCE, voice.onlineJson)
            putFloat(Channel.SPEED, speed)
        })
    }

    fun preparing(book: String, chapter: String) {
        if (!active) return
        held = false
        range = null
        finish = null
        submit(Channel.PREPARING, Bundle().apply {
            putString(Channel.BOOK, book)
            putString(Channel.CHAPTER, chapter)
        })
    }

    fun silence(reason: String? = null) {
        if (!active) return
        held = false
        range = null
        finish = null
        val extras = if (reason == null) Bundle.EMPTY else Bundle().apply { putString(Channel.REASON, reason) }
        submit(Channel.SILENCE, extras)
    }

    // 暂停时保留同一片段的序号和回调。换段、换音色和结束时才丢弃。
    fun hold(interruption: Boolean) {
        if (!active) return
        if (!ready || finish == null) {
            if (!interruption) silence()
            return
        }
        held = true
        if (!interruption) send(Message.obtain(null, Channel.HOLD, sequence, 0))
    }

    fun resumeHeld(): Boolean {
        if (!held || !ready || finish == null) return false
        held = false
        send(Message.obtain(null, Channel.CONTINUE, sequence, 0))
        return true
    }

    private fun submit(what: Int, extras: Bundle) {
        val message = Message.obtain(null, what, ++sequence, 0).apply { data = extras }
        if (ready) send(message) else pending = message
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        if (!active || !bound || viaActivity) return
        endpoint = Messenger(service)
        send(Message.obtain(null, Channel.CONNECT))
    }

    override fun onNullBinding(name: ComponentName) { if (bound) lost("听书服务不可用") }
    override fun onBindingDied(name: ComponentName) { if (bound) lost("模块已更新，请重新开始听书") }
    override fun onServiceDisconnected(name: ComponentName) { if (bound) lost("听书服务已断开，请重新播放") }

    private fun send(message: Message) {
        message.replyTo = reply
        try {
            val output = local
            if (output == null) endpoint?.send(message) else output.receive(message)
        } catch (_: Exception) {
            lost("听书服务连接中断")
        }
    }

    private fun receive(message: Message) {
        if (!active) return
        when (message.what) {
            Channel.SERVICE_AVAILABLE -> {
                if (!viaActivity || endpoint != null) return
                val remote = message.replyTo ?: return lost("听书服务连接失败")
                val watcher = IBinder.DeathRecipient {
                    main.post { if (endpoint === remote) lost("听书服务已断开，请重新播放") }
                }
                try {
                    remote.binder.linkToDeath(watcher, 0)
                } catch (_: Exception) {
                    return lost("听书服务已断开，请重新播放")
                }
                death = watcher
                endpoint = remote
                send(Message.obtain(null, Channel.CONNECT))
            }
            Channel.START_FAILED -> if (!ready) lost("模块无法启动媒体服务，请检查后台播放权限")
            Channel.READY -> {
                if (endpoint == null || ready) return
                ModuleFileLogger.i(TAG, "Media service ready: viaActivity=$viaActivity")
                connected()
            }
            Channel.PLAY, Channel.PAUSE, Channel.NEXT, Channel.PREVIOUS, Channel.STOP,
            Channel.INTERRUPTED -> transport(message.what)
            Channel.RESUMED, Channel.REPLAY -> if (message.arg1 == sequence && !held) transport(message.what)
            Channel.RANGE -> if (message.arg1 == sequence && !held) range?.invoke(message.arg2, message.data.getInt(Channel.END))
            Channel.ERROR, Channel.DONE -> if (message.arg1 == sequence) {
                val complete = finish
                finish = null
                range = null
                if (!held) complete?.invoke(if (message.what == Channel.ERROR) message.data.getString(Channel.REASON) ?: "朗读失败" else null)
            }
        }
    }

    private fun lost(reason: String) {
        if (!active) return
        ModuleFileLogger.w(TAG, "Connection lost: viaActivity=$viaActivity ready=$ready $reason")
        if (!ready && pendingLink != null) {
            if (!startLocal(reason)) disconnected(startError)
            return
        }
        close()
        disconnected(reason)
    }

    fun close() {
        if (!active) return
        active = false
        main.removeCallbacksAndMessages(null)
        pendingLink = null
        pending = null
        ready = false
        held = false
        finish = null
        range = null
        try {
            detachRemote()
            local?.release()
            local = null
        } finally {
            ModuleLifetime.finishTask()
        }
    }

    private fun detachRemote() {
        endpoint?.let { remote ->
            val goodbye = Message.obtain(null, Channel.CLOSE).apply { replyTo = reply }
            runCatching { remote.send(goodbye) }
        }
        death?.let { listener -> runCatching { endpoint?.binder?.unlinkToDeath(listener, 0) } }
        death = null
        receiver = null
        reply = null
        viaActivity = false
        if (bound) runCatching { app.unbindService(this) }
        bound = false
        endpoint = null
        moduleUid = -1
    }

    private companion object {
        const val TAG = "CWMHook.SpeechClient"
        const val SERVICE_NAME = BuildConfig.APPLICATION_ID + ".feature.listening.playback.ListeningService"
        const val START_ACTIVITY_NAME = BuildConfig.APPLICATION_ID + ".feature.listening.playback.ListeningStartActivity"
        const val UNAVAILABLE = "无法连接听书服务，请重新打开阅读页后重试"
    }
}
