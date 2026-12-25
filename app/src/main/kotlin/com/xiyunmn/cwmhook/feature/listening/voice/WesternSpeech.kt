package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

internal object WesternSpeech {
    private const val MAX_AUDIO = 8 * 1024 * 1024
    private const val PAGE_SIZE = 30
    private const val FISH_API = "https://api.fish.audio"
    private const val MINIMAX_API = "https://api.minimax.cn/v1"
    private val fishId = Regex("[0-9a-fA-F]{32}")

    private class MiniMaxDirectory(
        val profileId: String,
        val revision: String,
        val fingerprint: ByteArray,
        val tones: List<ProviderTone>,
        val fetchedAt: Long = System.nanoTime(),
    )

    @Volatile private var miniMaxDirectory: MiniMaxDirectory? = null

    fun clearDirectory() { miniMaxDirectory = null }

    fun host(profile: ProviderProfile): String = when (profile.kind) {
        ProviderKind.FISH -> URI(FISH_API).host
        ProviderKind.MINIMAX -> URI(MINIMAX_API).host
        ProviderKind.MIMO, ProviderKind.OPENAI -> OpenAiSpeech(profile).host
        else -> invalid("不支持该语音平台")
    }

    fun models(kind: ProviderKind): List<String> = when (kind) {
        ProviderKind.MIMO -> listOf(MiMoSpeech.MODEL)
        ProviderKind.FISH -> listOf("s3-pro-free", "s3-pro", "s2.1-pro", "s2-pro", "drama-3")
        ProviderKind.MINIMAX -> listOf(
            "speech-2.8-turbo", "speech-2.8-hd", "speech-2.6-turbo", "speech-2.6-hd",
            "speech-02-turbo", "speech-02-hd", "speech-01-turbo", "speech-01-hd",
        )
        ProviderKind.OPENAI -> listOf("gpt-4o-mini-tts", "tts-1", "tts-1-hd", "gpt-audio", "mimo-v2.5-tts")
        else -> invalid("不支持该语音平台")
    }

    fun validate(profile: ProviderProfile) {
        if (profile.kind != ProviderKind.OPENAI && profile.token.isBlank()) invalid("请填写 API Key")
        if (profile.token.any { it !in '!'..'~' }) invalid("API Key 格式有误")
        if (profile.model.isBlank() || profile.model.any(Char::isISOControl)) invalid("请填写模型名称")
        // Fish 对未知的模型头会按付费模型处理，必须在发出请求前拒绝。
        if (profile.kind != ProviderKind.OPENAI && profile.model !in models(profile.kind)) {
            invalid("请选择支持的语音模型")
        }
        if (profile.kind == ProviderKind.OPENAI || profile.kind == ProviderKind.MIMO) OpenAiSpeech(profile).validate()
    }

    fun testOpenAi(http: ProviderHttp, profile: ProviderProfile): String {
        if (profile.kind != ProviderKind.OPENAI) invalid("请选择 OpenAI 兼容来源")
        validate(profile)
        return OpenAiSpeech(profile).testConnection(http)
    }

    fun list(http: ProviderHttp, profile: ProviderProfile, query: String, page: Int): ProviderPage {
        validate(profile)
        http.checkActive()
        if (page < 1) invalid("音色页码有误")
        val term = query.trim()
        val tones = when (profile.kind) {
            ProviderKind.FISH -> return ProviderPage(emptyList())
            ProviderKind.MINIMAX -> miniMaxVoices(http, profile)
            ProviderKind.OPENAI, ProviderKind.MIMO -> OpenAiSpeech(profile).voices(http)
            else -> invalid("不支持该语音平台")
        }
        val matches = tones.filter {
            it.name.contains(term, true) || it.id.contains(term, true) || it.language.contains(term, true) ||
                it.gender?.label?.contains(term) == true
        }
        val start = ((page - 1L) * PAGE_SIZE).coerceAtMost(matches.size.toLong()).toInt()
        val end = minOf(start + PAGE_SIZE, matches.size)
        return ProviderPage(matches.subList(start, end).toList(), end < matches.size)
    }

    fun resolve(http: ProviderHttp, profile: ProviderProfile, input: String): ProviderTone {
        validate(profile)
        http.checkActive()
        val id = input.trim()
        if (profile.kind == ProviderKind.MIMO) {
            return MiMoSpeech.presets.firstOrNull { it.id == id } ?: invalid("请从 MiMo 音色库选择预置音色")
        }
        if (profile.kind == ProviderKind.FISH || profile.fishAudio && "://" in id) {
            val reference = fishReference(id)
            return ProviderTone(reference, reference)
        }
        checkVoiceId(id)
        return ProviderTone(id, id)
    }

    fun synthesize(http: ProviderHttp, profile: ProviderProfile, voiceId: String, text: String): ByteArray {
        validate(profile)
        http.checkActive()
        if (text.isBlank()) invalid("朗读片段为空")
        val id = voiceId.trim()
        checkVoiceId(id)
        val audio = when (profile.kind) {
            ProviderKind.FISH -> {
                if (!fishId.matches(id)) invalid("Fish 音色 ID 格式有误")
                val body = JSONObject().put("text", text).put("reference_id", id).put("format", "mp3")
                val headers = auth(profile) + ("model" to profile.model)
                http.request("$FISH_API/v1/tts", headers, body.toString().toByteArray(), MAX_AUDIO)
            }
            ProviderKind.MINIMAX -> miniMaxAudio(http, profile, id, text)
            ProviderKind.OPENAI -> OpenAiSpeech(profile).synthesize(http, id, text, MAX_AUDIO)
            else -> invalid("不支持该语音平台")
        }
        http.checkActive()
        if (audio.isEmpty() || audio.size > MAX_AUDIO) invalid("音频为空或超过 8 MB")
        return audio
    }

    private fun checkVoiceId(id: String) {
        if (id.isBlank() || id.any(Char::isISOControl) || "://" in id) invalid("请填写有效的音色 ID")
    }

    private fun auth(profile: ProviderProfile) = mapOf("Authorization" to "Bearer ${profile.token}")

    private fun response(bytes: ByteArray): JSONObject = try {
        parseVoiceJson(bytes.toString(Charsets.UTF_8)) as? JSONObject ?: invalid("语音服务响应格式有误")
    } catch (_: VoiceProblem) {
        invalid("语音服务响应格式有误")
    }

    private fun JSONObject.string(key: String) = (opt(key) as? String).orEmpty().trim()

    private fun fishReference(input: String): String {
        if (fishId.matches(input)) return input.lowercase()
        val uri = runCatching { URI(input) }.getOrNull()
        if (uri == null || !uri.scheme.equals("https", true) || uri.rawUserInfo != null ||
            uri.host?.lowercase() !in setOf("fish.audio", "www.fish.audio", "api.fish.audio") ||
            (uri.port != -1 && uri.port != 443)
        ) invalid("请填写 Fish 官方音色链接或 ID")
        // 手动添加只解析 ID，无需目录读取权限。
        val path = uri.rawPath.removeSuffix("/").split('/')
        val valid = if (uri.host.equals("api.fish.audio", true)) {
            path.size == 3 && path[1] == "model"
        } else {
            path.size == 3 && path[1] == "m" ||
                path.size == 4 && path[1].matches(Regex("[a-zA-Z]{2}(-[a-zA-Z]{2,4})?")) && path[2] == "m"
        }
        if (!valid || !fishId.matches(path.last())) invalid("请填写 Fish 官方音色链接或 ID")
        return path.last().lowercase()
    }

    fun searchFish(http: ProviderHttp, profile: ProviderProfile, term: String, page: Int): ProviderPage {
        if (profile.kind != ProviderKind.FISH || term.isBlank() || page < 1) invalid("请填写音色名或语言")
        validate(profile)
        val language = when (val code = term.lowercase()) {
            "中文", "汉语", "普通话", "zh-cn" -> "zh"
            "英语", "英文" -> "en"
            "日语", "日文" -> "ja"
            "韩语", "韩文" -> "ko"
            "粤语" -> "yue"
            else -> code.takeIf { it.length == 2 && it in Locale.getISOLanguages() }
        }
        val filter = when {
            language != null -> "&language=$language"
            else -> "&title=" + URLEncoder.encode(term, "UTF-8")
        }
        val sort = if (language != null) "&sort_by=task_count" else ""
        val url = "$FISH_API/model?page_number=$page&page_size=$PAGE_SIZE$filter$sort"
        val result = response(http.request(url, auth(profile)))
        val items = result.optJSONArray("items") ?: invalid("Fish 音色目录格式有误")
        val tones = buildList {
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                fishTone(item)?.let { add(it) }
            }
        }
        val next = page.toLong() * PAGE_SIZE
        val bound = minOf(result.optLong("accessible_upper_bound", Long.MAX_VALUE), result.optLong("total", 0))
        val more = result.opt("has_more") as? Boolean ?: (next < bound)
        return ProviderPage(tones, more)
    }

    private fun fishTone(model: JSONObject): ProviderTone? {
        val id = model.string("_id")
        if (!fishId.matches(id) || model.string("type") != "tts" || model.string("state") != "trained" ||
            model.optBoolean("dmca_taken_down") || !model.isNull("takedown_category")
        ) return null
        val languages = model.optJSONArray("languages")
        val language = if (languages == null) "" else (0 until languages.length())
            .mapNotNull { languages.opt(it) as? String }.joinToString("、")
        val samples = model.optJSONArray("samples")
        var sample = ""
        if (samples != null) {
            for (index in 0 until samples.length()) {
                val url = samples.optJSONObject(index)?.string("audio") ?: continue
                val uri = runCatching { URI(url) }.getOrNull() ?: continue
                val host = uri.host?.lowercase() ?: continue
                if (uri.scheme.equals("https", true) && uri.rawUserInfo == null && uri.fragment == null &&
                    (uri.port == -1 || uri.port == 443) &&
                    (host.endsWith(".fish.audio") || host.endsWith(".r2.cloudflarestorage.com"))
                ) {
                    sample = url
                    break
                }
            }
        }
        val gender = VoiceGender.parse(model.string("gender")) ?: VoiceGender.fromTags(model.optJSONArray("tags"))
        return ProviderTone(id, model.string("title").ifBlank { id }, language, sample, gender)
    }

    private fun miniMaxResult(bytes: ByteArray): JSONObject {
        val result = response(bytes)
        when (result.optJSONObject("base_resp")?.optInt("status_code", -1)) {
            0 -> return result
            1004, 2049 -> invalid("MiniMax 认证失败，请检查 API Key")
            1002, 1045, 2045 -> invalid("MiniMax 请求过于频繁")
            1008, 2053 -> invalid("MiniMax 余额或积分不足")
            2013, 20132, 2054 -> invalid("请检查 MiniMax 模型和音色 ID")
            2022, 2061, 2068, 2069 -> invalid("MiniMax 模型不可用，请更换模型")
            2042 -> invalid("无权使用此 MiniMax 音色")
            2043 -> invalid("当前模型不支持此音色")
            else -> invalid("MiniMax 请求失败")
        }
    }

    private fun miniMaxVoices(http: ProviderHttp, profile: ProviderProfile): List<ProviderTone> {
        // all 只能全量查询。搜索和翻页复用最近一份清单，缓存不保留密钥。
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(profile.token.toByteArray())
        val cached = miniMaxDirectory
        if (cached != null && cached.profileId == profile.id && cached.revision == profile.revision &&
            cached.fingerprint.contentEquals(fingerprint) && System.nanoTime() - cached.fetchedAt < TimeUnit.MINUTES.toNanos(5)
        ) return cached.tones

        val body = JSONObject().put("voice_type", "all")
        val url = "$MINIMAX_API/get_voice"
        val result = miniMaxResult(http.request(url, auth(profile), body.toString().toByteArray(), 4 * 1024 * 1024))
        val groups = mapOf("voice_cloning" to "个人复刻", "voice_generation" to "个人设计", "system_voice" to "系统")
        if (groups.keys.none { result.optJSONArray(it) != null }) invalid("MiniMax 音色目录格式有误")
        val tones = linkedMapOf<String, ProviderTone>()
        for ((key, category) in groups) {
            val voices = result.optJSONArray(key) ?: continue
            for (i in 0 until voices.length()) {
                val voice = voices.optJSONObject(i) ?: continue
                val id = voice.string("voice_id")
                if (id.isEmpty()) continue
                val name = voice.string("voice_name").ifBlank { id }
                val language = voice.string("language").ifEmpty {
                    if (key == "system_voice") miniMaxLanguage(id) else ""
                }
                val desc = voice.optJSONArray("description")
                val gender = VoiceGender.parse(voice.string("gender")) ?: VoiceGender.fromTags(desc)
                val info = buildList {
                    add(category)
                    if (language.isNotEmpty()) add(language)
                    if (desc != null) {
                        for (j in 0 until desc.length()) {
                            val tag = desc.opt(j) as? String ?: continue
                            if (gender == null || VoiceGender.parse(tag) == null) add(tag)
                        }
                    }
                }
                tones[id] = ProviderTone(id, name, info.joinToString(" · "), gender = gender)
            }
        }
        http.checkActive()
        val directory = MiniMaxDirectory(profile.id, profile.revision, fingerprint, tones.values.toList())
        miniMaxDirectory = directory
        return directory.tones
    }

    private fun miniMaxLanguage(id: String): String = when {
        id.startsWith("Chinese (Mandarin)") || id.startsWith("male-qn-") || id.startsWith("female-") -> "中文普通话"
        id.startsWith("Cantonese_") -> "中文粤语"
        id.startsWith("English_") -> "英语"
        id.startsWith("Japanese_") -> "日语"
        id.startsWith("Korean_") -> "韩语"
        else -> ""
    }

    private fun miniMaxAudio(http: ProviderHttp, profile: ProviderProfile, id: String, text: String): ByteArray {
        val body = JSONObject().put("model", profile.model).put("text", text)
            .put("stream", false).put("output_format", "hex")
            .put("voice_setting", JSONObject().put("voice_id", id))
            .put("audio_setting", JSONObject().put("format", "mp3"))
        val url = "$MINIMAX_API/t2a_v2"
        // 每个音频字节对应两个十六进制字符，另留响应元数据空间。
        val raw = http.request(url, auth(profile), body.toString().toByteArray(), MAX_AUDIO * 2 + 65536)
        val data = miniMaxResult(raw).optJSONObject("data") ?: invalid("MiniMax 未返回音频")
        if (data.optInt("status") != 2) invalid("MiniMax 音频尚未合成完毕")
        val hex = data.opt("audio") as? String ?: invalid("MiniMax 未返回音频")
        if (hex.length > MAX_AUDIO * 2) invalid("音频超过 8 MB")
        if (hex.isEmpty() || hex.length % 2 != 0) invalid("MiniMax 音频不完整")
        return ByteArray(hex.length / 2) { i ->
            if (i % 16384 == 0) http.checkActive()
            val high = hex[i * 2].digitToIntOrNull(16) ?: invalid("MiniMax 音频编码有误")
            val low = hex[i * 2 + 1].digitToIntOrNull(16) ?: invalid("MiniMax 音频编码有误")
            ((high shl 4) or low).toByte()
        }
    }
}
