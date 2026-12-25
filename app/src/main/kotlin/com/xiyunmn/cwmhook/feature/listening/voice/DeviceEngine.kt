package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/** 目录和播放共用同一套引擎身份与音色选择规则。 */
internal object DeviceEngine {
    const val ACCESSIBILITY_SOURCE = "engine:com.oplus.ttsaccessibilityengine:"

    /** Android 的系统连接可能在首次 shutdown 之后才收到服务会话，此时需要释放迟到的绑定。 */
    class Connection(context: Context, pkg: String?, onInit: (Int) -> Unit) : AutoCloseable {
        @Volatile private var listener: ((Int) -> Unit)? = onInit
        @Volatile private var closed = false
        val tts = TextToSpeech(context, ::initialized, pkg)

        private fun initialized(status: Int) {
            val callback = listener
            listener = null
            if (callback != null) callback(status)
            else if (closed && status == TextToSpeech.SUCCESS) {
                // 原音频线程和界面都可能已经结束，不能在持有框架连接锁的回调里等待 Binder。
                Thread({ close() }, "CWMHook-TtsDisconnect").start()
            }
        }

        override fun close() {
            closed = true
            listener = null
            runCatching { tts.shutdown() }
        }
    }

    // TtsEngines.getEngineInfo 按包名匹配唯一的 DEFAULT 服务。
    fun services(context: Context, pkg: String? = null): List<ServiceInfo> {
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(pkg)
        return context.packageManager.queryIntentServices(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.serviceInfo }
            .groupBy { it.packageName }.values
            .mapNotNull { it.singleOrNull() }
            .filter { it.exported && (pkg == null || it.packageName == pkg) }
    }

    // defaultEngine 是系统偏好。构造失败、Binder 重连时 Android 可能自动改连其他引擎。
    private val currentEngine by lazy {
        runCatching { TextToSpeech::class.java.getMethod("getCurrentEngine") }.getOrNull()
    }

    fun problem(tts: TextToSpeech, pkg: String?): String? {
        if (pkg == null) return null
        val connected = runCatching { currentEngine?.invoke(tts) as? String }.getOrNull()
            ?: return "无法确认当前语音引擎，请重新连接或选择系统默认"
        return if (connected == pkg) null else "未连接到所选语音应用，请检查应用状态"
    }

    // Android 按 name 加载音色。同名的多条语言记录必须在展示、播放时选中同一条。
    fun voices(tts: TextToSpeech): List<Voice> {
        val language = Locale.getDefault().language
        return tts.voices.orEmpty().filterNotNull()
            .filter { !it.name.isNullOrBlank() && it.locale != null }
            .sortedWith(compareBy({ it.locale.language != language }, { it.locale.toLanguageTag() }, { it.name }))
            .distinctBy { it.name }
    }
}
