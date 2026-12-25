package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption

internal object ProviderApi {
    fun models(kind: ProviderKind): List<String> = when (kind) {
        ProviderKind.AZURE, ProviderKind.INDEXTTS -> emptyList()
        ProviderKind.COSYVOICE, ProviderKind.DOUBAO -> ChinaSpeech.models(kind)
        else -> WesternSpeech.models(kind)
    }

    fun resource(kind: ProviderKind): String = ChinaSpeech.defaultResource(kind)

    fun validate(profile: ProviderProfile) {
        if (profile.name.isBlank() || profile.name.length > 64) invalid("请输入服务名称，最多 64 个字符")
        if (profile.token.length > 4096 || profile.token.any(Char::isISOControl)) invalid("API Key 格式有误")
        when (profile.kind) {
            ProviderKind.INDEXTTS -> IndexSpeech.validate(profile)
            ProviderKind.AZURE -> AzureSpeech.validate(profile)
            ProviderKind.COSYVOICE, ProviderKind.DOUBAO -> ChinaSpeech.validate(profile)
            else -> WesternSpeech.validate(profile)
        }
    }

    fun test(http: ProviderHttp, profile: ProviderProfile): String {
        validate(profile)
        return when (profile.kind) {
            ProviderKind.INDEXTTS -> IndexSpeech.test(http, profile)
            ProviderKind.AZURE -> AzureSpeech.test(http, profile)
            ProviderKind.MIMO -> OpenAiSpeech(profile).testConnection(http)
            ProviderKind.FISH -> {
                http.request("https://api.fish.audio/compat/v1/models")
                "已连接 Fish Audio，添加音色后可试听验证密钥和模型"
            }
            ProviderKind.OPENAI -> WesternSpeech.testOpenAi(http, profile)
            else -> {
                val first = list(http, profile, "", 1)
                when {
                    profile.kind == ProviderKind.MINIMAX ||
                        profile.model.startsWith("cosyvoice-v3.5") -> "已连接音色目录，试听可验证合成权限"
                    first.tones.isEmpty() -> "配置格式有效，请添加音色 ID 后试听验证"
                    else -> "已载入预置音色，试听可验证密钥和合成权限"
                }
            }
        }
    }

    fun list(http: ProviderHttp, profile: ProviderProfile, query: String, page: Int): ProviderPage {
        validate(profile)
        return when (profile.kind) {
            ProviderKind.INDEXTTS -> IndexSpeech.list(http, profile, query, page)
            ProviderKind.AZURE -> AzureSpeech.list(http, profile, query, page)
            ProviderKind.COSYVOICE, ProviderKind.DOUBAO -> ChinaSpeech.list(http, profile, query, page)
            else -> WesternSpeech.list(http, profile, query, page)
        }
    }

    fun resolve(http: ProviderHttp, profile: ProviderProfile, input: String): ProviderTone {
        validate(profile)
        if (input.isBlank() || input.length > 2048) invalid("请填写有效的音色 ID 或链接")
        return when (profile.kind) {
            ProviderKind.INDEXTTS -> IndexSpeech.resolve(http, profile, input)
            ProviderKind.AZURE -> AzureSpeech.resolve(http, profile, input)
            ProviderKind.COSYVOICE, ProviderKind.DOUBAO -> ChinaSpeech.resolve(http, profile, input)
            else -> WesternSpeech.resolve(http, profile, input)
        }
    }

    fun download(
        app: Context, voice: ListeningVoice, text: String, speed: Float, target: File, http: ProviderHttp,
        profile: ProviderProfile? = null,
    ): Float {
        http.checkActive()
        val sample = voice.sampleUrl
        val store = VoiceStore(app)
        // 正文使用队列私有快照。试听仍可在用户单独确认后合成，样音始终走无认证请求。
        if (profile != null) store.checkSnapshot(voice, profile)
        else if (sample != null && !store.matches(voice)) invalid("音色已更改，请重新选择")
        val audio = if (sample != null) {
            // 样音使用独立的无认证请求，不能携带合成服务的密钥。
            http.request(sample, maxBytes = MAX_AUDIO)
        } else {
            val active = profile ?: store.unlocked(voice)
            validate(active)
            http.checkActive()
            val id = voice.voiceName ?: invalid("请重新选择平台音色")
            when (active.kind) {
                ProviderKind.INDEXTTS -> IndexSpeech.synthesize(http, active, id, text)
                ProviderKind.AZURE -> AzureSpeech.synthesize(http, active, id, text)
                ProviderKind.MIMO -> MiMoSpeech.synthesize(app, http, active, voice, text)
                ProviderKind.COSYVOICE, ProviderKind.DOUBAO -> ChinaSpeech.synthesize(http, active, id, text)
                else -> WesternSpeech.synthesize(http, active, id, text)
            }
        }
        http.checkActive()
        if (audio.size !in 12..MAX_AUDIO) invalid("返回音频为空或超过 8 MB")
        val header = String(audio, 0, 12, Charsets.ISO_8859_1)
        if (!header.startsWith("ID3") && !header.startsWith("OggS") && !header.startsWith("fLaC") &&
            !header.startsWith("ftyp", 4) && !header.startsWith("RIFF") &&
            !(audio[0].toInt() == -1 && audio[1].toInt() and 0xe0 == 0xe0)
        ) invalid("语音服务返回了无法播放的音频")
        // 网络等待期间可能已切换来源、删除音色或撤回授权。过期结果不能进入队列。
        if (profile != null) store.checkSnapshot(voice, profile)
        else if (voice.profileId?.let(store::profile)?.revision != voice.revision ||
            sample != null && !store.matches(voice)
        ) invalid("音色已更改，请重新选择")
        http.checkActive()
        // 取消时播放器会删除预先创建的临时文件，迟到的请求没有重新创建文件的权限。
        Files.write(target.toPath(), audio, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
        return if (sample == null) speed else 1f
    }

    fun host(profile: ProviderProfile): String = when (profile.kind) {
        ProviderKind.INDEXTTS -> IndexSpeech.host(profile)
        ProviderKind.AZURE -> AzureSpeech.host(profile)
        ProviderKind.COSYVOICE, ProviderKind.DOUBAO -> ChinaSpeech.host(profile)
        else -> WesternSpeech.host(profile)
    }

    private const val MAX_AUDIO = 8 * 1024 * 1024
}
