package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONObject
import java.util.UUID

/** sipeter/IndexTTS-Server 的原生 /v1/tts 接口，音色 ID 是服务端参考文件的主名。 */
internal object IndexSpeech {
    private const val PAGE_SIZE = 30
    private const val MAX_PAYLOAD = 20 * 1024 * 1024
    private const val MAX_AUDIO = 8 * 1024 * 1024

    fun validate(profile: ProviderProfile) {
        if (profile.kind != ProviderKind.INDEXTTS) invalid("请选择 IndexTTS 服务")
        host(profile)
        if (profile.token.any { it !in '!'..'~' }) invalid("IndexTTS 访问令牌格式有误")
    }

    fun host(profile: ProviderProfile): String = serverUri(profile.endpoint.trim()).host

    private fun base(profile: ProviderProfile): String {
        val url = serverUri(profile.endpoint.trim()).toASCIIString().trimEnd('/')
        return when {
            url.endsWith("/v1/tts") -> url.removeSuffix("/tts")
            url.endsWith("/v1") -> url
            else -> "$url/v1"
        }
    }

    private fun auth(profile: ProviderProfile): Map<String, String> {
        if (profile.token.isEmpty()) return emptyMap()
        return mapOf("Authorization" to "Bearer ${profile.token}")
    }

    private fun response(bytes: ByteArray): JSONObject =
        parseVoiceJson(bytes.toString(Charsets.UTF_8)) as? JSONObject ?: invalid("IndexTTS 响应格式有误")

    fun test(http: ProviderHttp, profile: ProviderProfile): String {
        validate(profile)
        val status = response(http.request("${base(profile)}/health", auth(profile), allowLocal = true))
        if (status.optString("status") != "ok") invalid("IndexTTS 健康检查失败，请检查服务地址")
        if (!status.optBoolean("engine_ready")) invalid("IndexTTS 引擎尚未就绪")
        return "IndexTTS 已连接，引擎已就绪"
    }

    fun list(http: ProviderHttp, profile: ProviderProfile, query: String, page: Int): ProviderPage {
        validate(profile)
        if (page < 1) invalid("音色页码有误")
        val data = http.request("${base(profile)}/tts/refs", auth(profile), allowLocal = true)
        http.checkActive()
        return parseDirectory(data, query, page)
    }

    internal fun parseDirectory(data: ByteArray, query: String, page: Int): ProviderPage {
        val refs = response(data).optJSONArray("refs") ?: invalid("IndexTTS 音色目录格式有误")
        val keyword = query.trim()
        val tones = linkedMapOf<String, ProviderTone>()
        for (index in 0 until refs.length()) {
            val ref = refs.optJSONObject(index) ?: continue
            val id = ref.opt("id") as? String ?: continue
            if (!validId(id)) continue
            val filename = ref.optString("filename")
            val extension = filename.substringAfterLast('.', "").lowercase()
            if (extension.isNotEmpty() && extension != "mp3" && extension != "wav") continue
            if (id.contains(keyword, true) || filename.contains(keyword, true)) {
                tones[id] = ProviderTone(id, id)
            }
        }
        if (keyword.isEmpty() && refs.length() > 0 && tones.isEmpty()) {
            invalid("IndexTTS 目录中没有可用的 WAV 或 MP3 参考音频")
        }
        val offset = ((page - 1L) * PAGE_SIZE).coerceAtMost(tones.size.toLong()).toInt()
        val result = tones.values.asSequence().drop(offset).take(PAGE_SIZE).toList()
        return ProviderPage(result, offset + PAGE_SIZE < tones.size)
    }

    private fun validId(id: String): Boolean = id.isNotBlank() && id != "." && id != ".." &&
        id.none { it.isISOControl() || it == '/' || it == '\\' }

    fun resolve(http: ProviderHttp, profile: ProviderProfile, input: String): ProviderTone {
        validate(profile)
        http.checkActive()
        val id = input.trim()
        if (!validId(id)) invalid("请填写 IndexTTS 音色 ID，例如不含扩展名的参考文件名")
        return ProviderTone(id, id)
    }

    fun synthesize(http: ProviderHttp, profile: ProviderProfile, voiceId: String, text: String): ByteArray {
        validate(profile)
        if (!validId(voiceId)) invalid("IndexTTS 音色 ID 有误")
        if (text.isBlank()) invalid("朗读片段为空")
        if (text.toByteArray().size > 16 * 1024) invalid("IndexTTS 单次朗读文本超过 16 KiB")
        // 原生接口的 format=json 只返回统计信息，音频响应固定为 24 kHz WAV。
        val body = JSONObject().put("text", text).put("ref_audio", voiceId).put("format", "wav")
        return http.request(
            "${base(profile)}/tts/synthesize", auth(profile), body.toString().toByteArray(), MAX_AUDIO,
            allowLocal = true,
        )
    }

    fun upload(
        http: ProviderHttp, profile: ProviderProfile, name: String, extension: String, data: ByteArray,
    ): ProviderTone {
        validate(profile)
        http.checkActive()
        val label = name.trim()
        if (label.any(Char::isISOControl)) invalid("请检查音色名称")
        val (contentType, body) = uploadBody(extension, data)
        val headers = auth(profile) + ("Content-Type" to contentType)
        val raw = try {
            http.request("${base(profile)}/tts/upload_ref", headers, body, allowLocal = true)
        } catch (problem: VoiceProblem) {
            val message = problem.message.orEmpty()
            when {
                "HTTP 400" in message -> invalid("上传被拒绝，请检查参考音频及服务端参考目录模式（HTTP 400）")
                "HTTP 404" in message -> invalid("此服务未提供参考音频上传接口（HTTP 404）")
                "HTTP 413" in message -> invalid("参考音频超过服务端上传限制（HTTP 413）")
                else -> throw problem
            }
        }
        http.checkActive()
        val id = response(raw).opt("ref_id") as? String
        if (id == null || !validId(id)) invalid("IndexTTS 未返回有效的音色 ID")
        return ProviderTone(id, label.ifEmpty { id })
    }

    internal fun uploadBody(extension: String, data: ByteArray): Pair<String, ByteArray> {
        // upload_ref 放行的扩展名多于 mel_extractor 实际能解码的格式。
        val ext = extension.trim().removePrefix(".").lowercase()
        val type = when (ext) {
            "wav" -> "audio/wav"
            "mp3" -> "audio/mpeg"
            else -> invalid("IndexTTS 参考音频请选择 WAV 或 MP3 文件")
        }
        if (data.isEmpty()) invalid("参考音频为空")
        val boundary = "CWMHook-${UUID.randomUUID()}"
        val head = ("--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"audio\"; filename=\"reference.$ext\"\r\n" +
            "Content-Type: $type\r\n\r\n").toByteArray()
        val tail = "\r\n--$boundary--\r\n".toByteArray()
        if (data.size > MAX_PAYLOAD - head.size - tail.size) invalid("参考音频连同表单须在 20 MiB 以内")
        val body = ByteArray(head.size + data.size + tail.size)
        head.copyInto(body)
        data.copyInto(body, head.size)
        tail.copyInto(body, head.size + data.size)
        return "multipart/form-data; boundary=$boundary" to body
    }
}
