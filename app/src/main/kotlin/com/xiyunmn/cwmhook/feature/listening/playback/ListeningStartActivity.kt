package com.xiyunmn.cwmhook.feature.listening.playback

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.os.Messenger
import android.util.Log
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.feature.listening.playback.SpeechChannel as Channel

/** 仅处理用户在宿主前台发起的播放。正文和语音配置仍走服务的双向身份校验。 */
class ListeningStartActivity : Activity() {
    private var started = false

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null || callingPackage != CiweiMaoPackages.NOVEL) {
            finish()
            return
        }
        window.setWindowAnimations(0)
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else overridePendingTransition(0, 0)
    }

    override fun onPostResume() {
        super.onPostResume()
        if (isFinishing || started) return
        started = true
        var callback: Messenger? = null
        try {
            val target = verifiedLink(intent) ?: return
            @Suppress("DEPRECATION")
            val destination = intent.getParcelableExtra<Messenger>(Channel.CALLBACK) ?: return
            callback = destination
            val request = Intent(this, ListeningService::class.java)
                .putExtra(Channel.RETURN_TO_HOST, target)
                .putExtra(Channel.CALLBACK, destination)
            if (startForegroundService(request) == null) notifyStartFailure(destination, "startForegroundService=null")
        } catch (error: Exception) {
            notifyStartFailure(callback, "startForegroundService: " + error.javaClass.simpleName)
        } finally {
            finish()
        }
    }
}

internal fun notifyStartFailure(destination: Messenger?, stage: String) {
    Log.w("CWMHook.Listening", stage)
    runCatching { destination?.send(Message.obtain(null, Channel.START_FAILED)) }
}
