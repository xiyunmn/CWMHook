package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.Context
import java.io.File
import java.util.Base64
import java.util.UUID

/** 同一个小米账号下，按音色来源选择预置、文字设计或参考音频模型。 */
internal object MiMoSpeech {
    const val API = "https://api.xiaomimimo.com/v1"
    const val MODEL = "mimo-v2.5-tts"
    const val DESIGN = "$MODEL-voicedesign"
    const val CLONE = "$MODEL-voiceclone"
    const val MAX_REFERENCE = 4 * 1024 * 1024
    private val sampleId = Regex("clone:[a-f0-9-]{36}[.](wav|mp3)")

    val presets = listOf(ProviderTone("mimo_default", "MiMo 默认", "预置音色")) +
        listOf("冰糖", "茉莉", "苏打", "白桦").map { ProviderTone(it, it, "中文") } +
        listOf("Mia", "Chloe", "Milo", "Dean").map { ProviderTone(it, it, "英语") }

    fun design(source: ProviderProfile, label: String, description: String, previous: ListeningVoice?): ListeningVoice {
        if (label.isBlank()) invalid("请填写音色名称")
        if (description.isBlank()) invalid("请描述想要的音色")
        val id = previous?.voiceName ?: "design:" + UUID.randomUUID()
        return source.voice(ProviderTone(id, label, "文字设计")).copy(design = description)
    }

    fun reference(source: ProviderProfile, name: String, extension: String): ListeningVoice {
        val id = "clone:" + UUID.randomUUID() + ".$extension"
        return source.voice(ProviderTone(id, name.ifBlank { "参考音色" }, "参考音频"))
    }

    fun isReference(voice: ListeningVoice) = sampleId.matches(voice.voiceName.orEmpty())

    fun referenceFile(app: Context, voice: ListeningVoice): File {
        if (!isReference(voice)) invalid("MiMo 参考音频标识有误")
        return File(app.noBackupFilesDir, "cwmhook/mimo/" + checkNotNull(voice.voiceName).substringAfter(':'))
    }

    fun synthesize(app: Context, http: ProviderHttp, profile: ProviderProfile, voice: ListeningVoice, text: String): ByteArray {
        val id = checkNotNull(voice.voiceName)
        val (params, speaker) = when {
            voice.design.isNotBlank() -> profile.copy(model = DESIGN, instructions = voice.design) to ""
            isReference(voice) -> {
                val file = referenceFile(app, voice)
                if (file.length() !in 1L..MAX_REFERENCE.toLong()) invalid("请重新导入 MiMo 参考音频")
                val mime = if (file.extension == "wav") "audio/wav" else "audio/mpeg"
                val data = Base64.getEncoder().encodeToString(file.readBytes())
                profile.copy(model = CLONE) to "data:$mime;base64,$data"
            }
            presets.any { it.id == id } -> profile to id
            else -> invalid("请重新选择 MiMo 音色")
        }
        http.checkActive()
        return OpenAiSpeech(params).synthesize(http, speaker, text, 8 * 1024 * 1024)
    }
}
