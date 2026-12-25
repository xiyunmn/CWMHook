package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

internal class OpenAiSpeech(private val profile: ProviderProfile) {
    private val uri = serverUri(if (profile.kind == ProviderKind.MIMO) MiMoSpeech.API
        else profile.endpoint.trim().ifEmpty { "https://api.openai.com/v1" })
    val host: String = uri.host.lowercase()
    val fish = host == "api.fish.audio"
    private val official = host == "api.openai.com"
    private val localHttp = uri.scheme.equals("http", true)
    private val chat = profile.kind == ProviderKind.MIMO || profile.protocol == "chat"
    private val mimo = chat && (host == "api.xiaomimimo.com" ||
        profile.model.substringAfterLast('/').startsWith("mimo-", true) && profile.model.contains("tts", true))

    // 旧版把用户指定的非空路径视为 API 前缀，反向代理不一定使用 /v1。
    private val base = run {
        val path = uri.rawPath.trimEnd('/')
        val prefix = when {
            path.endsWith("/audio/speech") -> path.removeSuffix("/audio/speech")
            else -> path.removeSuffix("/chat/completions")
        }
        val root = when {
            fish && prefix in listOf("", "/v1", "/compat") -> "/compat/v1"
            path.isEmpty() -> "/v1"
            else -> prefix
        }
        "${uri.scheme}://${uri.rawAuthority}$root"
    }
    val endpoint = if (chat) "$base/chat/completions" else "$base/audio/speech"
    private val headers = when {
        profile.token.isEmpty() -> emptyMap()
        mimo && host == "api.xiaomimimo.com" -> mapOf("api-key" to profile.token)
        else -> mapOf("Authorization" to "Bearer ${profile.token}")
    }

    fun validate() {
        if (profile.protocol != "speech" && !chat) invalid("请选择标准语音或对话语音")
        if (profile.format != "mp3" && profile.format != "wav") invalid("请选择 MP3 或 WAV")
        if (official && chat && (legacyModel || profile.model == "gpt-4o-mini-tts")) invalid("此模型请使用标准语音接口")
        if (host == "api.xiaomimimo.com" && !chat) invalid("小米 MiMo 请使用对话语音接口")
        if (fish && profile.model in WesternSpeech.models(ProviderKind.OPENAI)) {
            invalid("请在常用模型中选择 Fish Audio 的模型")
        }
        if (profile.instructions.isNotBlank()) {
            if (fish) invalid("Fish 兼容接口仅朗读正文，请清空语气指令")
            if (!chat && official && legacyModel) invalid("此模型不支持语气指令，请清空该项或更换模型")
        }
    }

    private val legacyModel get() = profile.model == "tts-1" || profile.model == "tts-1-hd"

    fun voices(http: ProviderHttp): List<ProviderTone> {
        if (mimo && profile.model == MiMoSpeech.MODEL) return MiMoSpeech.presets
        if (fish) return emptyList()
        if (!official) return remoteVoices(http).orEmpty()
        val voices = when {
            chat -> listOf("alloy", "ash", "ballad", "coral", "echo", "sage", "shimmer", "verse", "marin", "cedar")
            legacyModel -> standardVoices
            else -> standardVoices + listOf("ballad", "verse", "marin", "cedar")
        }
        return voices.map { ProviderTone(it, it, "多语言") }
    }

    // 只读目录。仅将明确缺失的接口视为可选项，保留认证、限流和网络错误。
    private fun catalog(http: ProviderHttp, path: String): Any? {
        val bytes = try {
            // Fish 的模型目录公开可读，查询时无需发送密钥。
            http.request("$base/$path", if (fish) emptyMap() else headers, allowLocal = localHttp)
        } catch (error: VoiceProblem) {
            http.checkActive()
            if (missingEndpoint.containsMatchIn(error.message.orEmpty())) return null
            throw error
        }
        http.checkActive()
        return json(bytes, "目录响应格式有误，请检查服务地址")
    }

    private fun remoteVoices(http: ProviderHttp): List<ProviderTone>? {
        // audio.cpp 多模型服务需要指定模型才会列出对应音色。
        val model = URLEncoder.encode(profile.model, "UTF-8")
        val result = catalog(http, "audio/voices?model=$model") ?: return null
        return parseVoices(result)
    }

    fun testConnection(http: ProviderHttp): String {
        val result = catalog(http, "models")
        if (result != null) {
            val models = when (result) {
                is JSONArray -> result
                is JSONObject -> result.optJSONArray("data") ?: result.optJSONArray("models")
                else -> null
            } ?: invalid("模型目录格式有误，请检查服务地址")
            var found = false
            for (i in 0 until models.length()) {
                val item = models.opt(i)
                val id = if (item is JSONObject) item.opt("id") else item
                if (id == profile.model || fish && id == "fish-audio/${profile.model}") {
                    found = true
                    break
                }
            }
            if (!found) return "已连接，目录未列出当前模型，请核对模型名称或别名"
            return if (fish) "已连接 Fish 公开模型目录，尚未验证密钥和合成权限"
            else "已连接，已找到当前模型，尚未验证合成"
        }
        if (profile.kind == ProviderKind.MIMO) return "未找到模型目录，请保存后用预置音色试听验证"
        val voices = if (official || fish) null else remoteVoices(http)
        return when {
            voices == null -> "服务器有响应，未找到目录接口。请核对地址后手动添加音色"
            voices.isEmpty() -> "已连接，音色目录为空，可手动添加音色"
            else -> "已连接，读取到 ${voices.size} 个音色，尚未验证合成"
        }
    }

    fun synthesize(http: ProviderHttp, id: String, text: String, maxAudio: Int): ByteArray {
        val body = requestBody(id, text).toString().toByteArray()
        val limit = if (chat) (maxAudio + 2) / 3 * 4 + 65536 else maxAudio
        val bytes = http.request(endpoint, headers, body, limit, allowLocal = localHttp)
        http.checkActive()
        val audio = if (chat) decodeChat(bytes, maxAudio) else bytes
        if (profile.format == "wav") fixWaveLength(audio)
        return audio
    }

    fun requestBody(id: String, text: String): JSONObject {
        val voice: Any = if (official && id.startsWith("voice_")) JSONObject().put("id", id) else id
        val body = JSONObject().put("model", profile.model)
        val instructions = profile.instructions.trim()
        if (!chat) {
            if (instructions.isNotEmpty()) body.put("instructions", instructions)
            return body.put("input", text).put("voice", voice).put("response_format", profile.format)
        }

        val messages = JSONArray()
        fun message(role: String, content: String) {
            messages.put(JSONObject().put("role", role).put("content", content))
        }
        if (mimo) {
            // MiMo 的 assistant 消息才是待朗读的正文。
            if (instructions.isNotEmpty() || profile.model == MiMoSpeech.CLONE) message("user", instructions)
            message("assistant", text)
        } else {
            if (!fish) {
                message("system", "请逐字朗读用户提供的原文，勿回答、改写或添加内容。$instructions")
            }
            message("user", text)
            body.put("modalities", JSONArray().put("text").put("audio"))
        }
        val audio = JSONObject().put("format", profile.format)
        if (profile.model != MiMoSpeech.DESIGN) audio.put("voice", voice)
        return body.put("messages", messages).put("audio", audio)
    }

    companion object {
        private val standardVoices = listOf("alloy", "ash", "coral", "echo", "fable", "nova", "onyx", "sage", "shimmer")
        private val missingEndpoint = Regex("""HTTP (404|405|501)\b""")

        // Fish 和部分流式服务会保留未知长度的 WAV 头。下载完成后按实际长度修正播放器时长。
        fun fixWaveLength(audio: ByteArray) {
            if (audio.size < 44) return
            val buffer = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN)
            fun tag(offset: Int) = String(audio, offset, 4, Charsets.US_ASCII)
            if (tag(0) != "RIFF" || tag(8) != "WAVE" || buffer.getInt(4) > 0) return
            var offset = 12
            while (offset <= audio.size - 8) {
                val size = buffer.getInt(offset + 4)
                if (tag(offset) == "data") {
                    if (size <= 0) buffer.putInt(offset + 4, audio.size - offset - 8)
                    buffer.putInt(4, audio.size - 8)
                    return
                }
                if (size < 0 || size > audio.size - offset - 8) return
                offset += 8 + size + (size and 1)
            }
        }

        private fun json(bytes: ByteArray, error: String): Any {
            val result = try {
                parseVoiceJson(bytes.toString(Charsets.UTF_8))
            } catch (_: VoiceProblem) {
                invalid(error)
            }
            if (result is JSONObject && !result.isNull("error")) invalid("服务返回错误，请检查地址、密钥和模型")
            return result
        }

        fun decodeChat(bytes: ByteArray, maxAudio: Int): ByteArray {
            val result = json(bytes, "对话语音响应格式有误") as? JSONObject
            val choice = result?.optJSONArray("choices")?.optJSONObject(0) ?: invalid("对话语音缺少回复")
            if (choice.optString("finish_reason") == "length") invalid("对话语音被截断")
            val data = choice.optJSONObject("message")?.optJSONObject("audio")?.opt("data") as? String
            if (data.isNullOrBlank()) invalid("对话未返回音频，请检查模型是否支持语音输出")
            if (data.length > (maxAudio + 2) / 3 * 4) invalid("音频超过 8 MB")
            val audio = try {
                Base64.getDecoder().decode(data)
            } catch (_: IllegalArgumentException) {
                invalid("对话语音编码有误")
            }
            if (audio.isEmpty() || audio.size > maxAudio) invalid("音频为空或超过 8 MB")
            return audio
        }

        fun parseVoices(result: Any): List<ProviderTone> {
            val items = when (result) {
                is JSONArray -> result
                is JSONObject -> result.optJSONArray("voices") ?: result.optJSONArray("data")
                    ?: result.optJSONObject("data")?.optJSONArray("voices") ?: result.optJSONArray("items")
                    ?: result.optJSONArray("available_voices")
                else -> null
            } ?: invalid("音色目录格式有误，可手动添加音色")
            val tones = linkedMapOf<String, ProviderTone>()
            for (i in 0 until items.length()) {
                val item = items.opt(i)
                if (item !is String && item !is JSONObject) continue
                fun field(vararg names: String): String = names.firstNotNullOfOrNull {
                    ((item as? JSONObject)?.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty)
                }.orEmpty()
                val id = if (item is String) item.trim() else field("id", "voice_id", "voiceId", "voice", "name")
                if (id.isEmpty() || id.any(Char::isISOControl) || "://" in id) continue
                val name = field("display_name", "displayName", "name", "voice_name", "voiceName").ifEmpty { id }
                val gender = VoiceGender.parse(field("gender", "Gender", "sex"))
                tones.putIfAbsent(id, ProviderTone(id, name, field("language", "locale", "lang"), gender = gender))
            }
            if (items.length() > 0 && tones.isEmpty()) invalid("目录中没有有效的音色 ID，可手动添加音色")
            return tones.values.toList()
        }
    }
}
