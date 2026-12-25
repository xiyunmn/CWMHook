package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID

internal object ChinaSpeech {
    private const val PAGE_SIZE = 30
    private const val MAX_AUDIO = 8 * 1024 * 1024
    // 包含逐块 Base64 编码、句子信息和 SSE 帧头。
    private const val MAX_STREAM = 16 * 1024 * 1024
    private const val DOUBAO_2 = "seed-tts-2.0"
    private const val DOUBAO_1 = "seed-tts-1.0"
    private const val DASHSCOPE = "dashscope.aliyuncs.com"
    private val beijingHost = Regex("""[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.cn-beijing\.maas\.aliyuncs\.com""")
    private val voiceIdPattern = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,255}")

    fun models(kind: ProviderKind): List<String> = when (kind) {
        ProviderKind.COSYVOICE -> listOf(
            "cosyvoice-v3-flash", "cosyvoice-v3-plus", "cosyvoice-v2",
            "cosyvoice-v3.5-flash", "cosyvoice-v3.5-plus",
        )
        ProviderKind.DOUBAO -> listOf(DOUBAO_2, DOUBAO_1)
        else -> invalid("不支持的语音平台")
    }

    fun defaultResource(kind: ProviderKind): String = if (kind == ProviderKind.DOUBAO) DOUBAO_2 else ""

    fun host(profile: ProviderProfile): String = when (profile.kind) {
        ProviderKind.COSYVOICE -> {
            val host = profile.endpoint.trim().removePrefix("https://").removeSuffix("/").lowercase()
            when {
                profile.endpoint.isBlank() || host == DASHSCOPE -> DASHSCOPE
                beijingHost.matches(host) -> host
                else -> invalid("请填写百炼北京业务空间的 API Host")
            }
        }
        ProviderKind.DOUBAO -> "openspeech.bytedance.com"
        else -> invalid("不支持的语音平台")
    }

    fun validate(profile: ProviderProfile) {
        if (profile.token.isBlank()) invalid("请填写 API Key")
        if (profile.token.any { it !in '!'..'~' }) invalid("API Key 格式有误")
        if (profile.model !in models(profile.kind)) invalid("请选择支持的语音模型")
        if (profile.kind == ProviderKind.COSYVOICE) {
            host(profile)
        } else {
            val resources = when (profile.model) {
                DOUBAO_2 -> listOf(DOUBAO_2, "seed-icl-2.0")
                else -> listOf(DOUBAO_1, "seed-tts-1.0-concurr", "seed-icl-1.0", "seed-icl-1.0-concurr")
            }
            if (profile.resource.isBlank()) invalid("请填写豆包资源 ID")
            if (profile.resource !in resources) invalid("请检查豆包资源 ID 与模型版本")
        }
    }

    private fun presets(profile: ProviderProfile): List<ProviderTone> = when (profile.model) {
        "cosyvoice-v3-flash" -> CosyVoiceTones.flash
        "cosyvoice-v3-plus" -> CosyVoiceTones.plus
        "cosyvoice-v2" -> CosyVoiceTones.v2
        DOUBAO_2 -> if (profile.resource == DOUBAO_2) VolcanoTones.v2 else emptyList()
        DOUBAO_1 -> if (profile.resource.startsWith(DOUBAO_1)) VolcanoTones.v1 else emptyList()
        else -> emptyList()
    }

    fun list(http: ProviderHttp, profile: ProviderProfile, query: String, page: Int): ProviderPage {
        http.checkActive()
        validate(profile)
        if (page < 1) invalid("音色页码有误")
        val keyword = query.trim()
        if (profile.model.startsWith("cosyvoice-v3.5-")) {
            return customVoices(http, profile, keyword, page)
        }
        val matches = presets(profile).filter { tone ->
            tone.name.contains(keyword, ignoreCase = true) ||
                tone.language.contains(keyword, ignoreCase = true) ||
                tone.id.contains(keyword, ignoreCase = true)
        }
        val start = ((page - 1L) * PAGE_SIZE).coerceAtMost(matches.size.toLong()).toInt()
        val end = minOf(start + PAGE_SIZE, matches.size)
        return ProviderPage(matches.subList(start, end).toList(), more = end < matches.size)
    }

    // v3.5 只有用户创建的音色。百炼按账号从第 0 页返回，设计音色可能仅在 ID 中标注模型。
    private fun customVoices(http: ProviderHttp, profile: ProviderProfile, keyword: String, page: Int): ProviderPage {
        val input = JSONObject().put("action", "list_voice").put("page_size", PAGE_SIZE).put("page_index", page - 1)
        val body = JSONObject().put("model", "voice-enrollment").put("input", input)
        val response = http.request(
            "https://${host(profile)}/api/v1/services/audio/tts/customization",
            mapOf("Authorization" to "Bearer ${profile.token}"),
            body.toString().toByteArray(),
        )
        http.checkActive()
        val voices = responseObject(response.toString(Charsets.UTF_8))
            .optJSONObject("output")?.optJSONArray("voice_list") ?: invalid("百炼音色目录读取失败")
        val tones = mutableListOf<ProviderTone>()
        for (index in 0 until voices.length()) {
            val voice = voices.optJSONObject(index) ?: continue
            val id = voice.opt("voice_id") as? String ?: continue
            if (voice.optString("status") != "OK" || !voiceIdPattern.matches(id)) continue
            val model = voice.opt("target_model") as? String
            if (model != null && model != profile.model) continue
            if (model == null && !id.startsWith("${profile.model}-")) continue
            if (id.contains(keyword, ignoreCase = true)) tones.add(ProviderTone(id, id))
        }
        return ProviderPage(tones, more = voices.length() >= PAGE_SIZE)
    }

    fun resolve(http: ProviderHttp, profile: ProviderProfile, input: String): ProviderTone {
        http.checkActive()
        validate(profile)
        val value = input.trim()
        val tones = presets(profile)
        if (value.startsWith("https://")) {
            return tones.singleOrNull { it.sample == value }
                ?: invalid("请直接填写当前模型的音色 ID")
        }
        if (!voiceIdPattern.matches(value)) invalid("音色 ID 格式有误")
        tones.firstOrNull { it.id == value }?.let { return it }
        when (profile.kind) {
            ProviderKind.COSYVOICE -> {
                if (value.startsWith("cosyvoice-") && !value.startsWith("${profile.model}-")) {
                    invalid("音色与百炼模型不匹配")
                }
                if (CosyVoiceTones.flash.any { it.id == value } || CosyVoiceTones.v2.any { it.id == value }) {
                    invalid("请选择当前百炼模型的音色")
                }
            }
            ProviderKind.DOUBAO -> {
                val clone = value.startsWith("S_") || value.startsWith("icl_")
                if (clone && !profile.resource.startsWith("seed-icl-")) invalid("复刻音色需要使用复刻资源 ID")
                if (VolcanoTones.v2.any { it.id == value } || VolcanoTones.v1.any { it.id == value }) {
                    invalid("请选择当前豆包模型的音色")
                }
            }
            else -> invalid("不支持的语音平台")
        }
        return ProviderTone(value, value)
    }

    fun synthesize(http: ProviderHttp, profile: ProviderProfile, voiceId: String, text: String): ByteArray {
        val id = resolve(http, profile, voiceId).id
        if (text.isBlank()) invalid("朗读内容为空")
        val base = "https://${host(profile)}"
        val response = when (profile.kind) {
            ProviderKind.COSYVOICE -> {
                val input = JSONObject().put("text", text).put("voice", id)
                    .put("format", "mp3").put("sample_rate", 24000)
                val body = JSONObject().put("model", profile.model).put("input", input)
                http.request(
                    "$base/api/v1/services/audio/tts/SpeechSynthesizer",
                    mapOf("Authorization" to "Bearer ${profile.token}", "X-DashScope-SSE" to "enable"),
                    body.toString().toByteArray(), maxBytes = MAX_STREAM,
                )
            }
            ProviderKind.DOUBAO -> {
                val audio = JSONObject().put("format", "mp3").put("sample_rate", 24000)
                val params = JSONObject().put("text", text).put("speaker", id).put("audio_params", audio)
                val body = JSONObject().put("user", JSONObject().put("uid", "cwmhook")).put("req_params", params)
                http.request(
                    "$base/api/v3/tts/unidirectional/sse",
                    mapOf(
                        "X-Api-Key" to profile.token,
                        "X-Api-Resource-Id" to profile.resource,
                        "X-Api-Request-Id" to UUID.randomUUID().toString(),
                    ),
                    body.toString().toByteArray(), maxBytes = MAX_STREAM,
                )
            }
            else -> invalid("不支持的语音平台")
        }
        return decodeStream(http, profile.kind, response)
    }

    private fun responseObject(raw: String): JSONObject {
        val value = try {
            parseVoiceJson(raw)
        } catch (_: VoiceProblem) {
            null
        }
        return value as? JSONObject ?: invalid("语音服务响应格式有误")
    }

    private fun decodeStream(http: ProviderHttp, kind: ProviderKind, response: ByteArray): ByteArray {
        val audio = ByteArrayOutputStream()
        var finished = false
        response.inputStream().bufferedReader().useLines { lines ->
            for (line in lines) {
                http.checkActive()
                if (!line.startsWith("data:")) continue
                if (finished) invalid("语音服务响应异常")
                val event = responseObject(line.substring(5))
                if (kind == ProviderKind.COSYVOICE) {
                    val output = event.optJSONObject("output") ?: invalid("百炼合成失败，请检查模型与音色")
                    if (output.optString("type") == "sentence-synthesis") {
                        audio.appendChunk(output.optJSONObject("audio")?.opt("data"))
                    }
                    finished = output.optString("finish_reason") == "stop"
                } else {
                    when (event.optInt("code", -1)) {
                        0 -> if (!event.isNull("data")) audio.appendChunk(event.opt("data"))
                        20000000 -> finished = true
                        40402003 -> invalid("朗读内容过长")
                        45000000 -> invalid("请检查豆包音色授权或并发额度")
                        else -> invalid("豆包合成失败，请检查资源与音色")
                    }
                }
            }
        }
        http.checkActive()
        if (!finished) invalid("语音合成响应不完整")
        if (audio.size() == 0) invalid("语音服务未返回音频")
        return audio.toByteArray()
    }

    private fun ByteArrayOutputStream.appendChunk(data: Any?) {
        if (data !is String || data.isEmpty()) invalid("音频分片为空")
        val chunk = try {
            Base64.getDecoder().decode(data)
        } catch (_: IllegalArgumentException) {
            invalid("音频分片格式有误")
        }
        if (chunk.size > MAX_AUDIO - size()) invalid("音频超过 8 MB")
        write(chunk, 0, chunk.size)
    }
}
