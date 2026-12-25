package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Azure Speech 区域 REST 端点，订阅密钥只发往由区域标识生成的微软域名。 */
internal object AzureSpeech {
    private const val PAGE_SIZE = 30
    private const val MAX_AUDIO = 8 * 1024 * 1024
    private val regionId = Regex("[a-z][a-z0-9]{1,62}")
    private val shortName = Regex("[a-zA-Z]{2,3}-[a-zA-Z0-9]{2,4}-[a-zA-Z0-9][a-zA-Z0-9_.:-]{0,200}")

    private class Directory(
        val host: String,
        val fingerprint: ByteArray,
        val tones: List<ProviderTone>,
        val fetchedAt: Long = System.nanoTime(),
    )

    @Volatile private var cached: Directory? = null

    fun clearDirectory() { cached = null }

    fun host(profile: ProviderProfile): String {
        val region = profile.resource.trim().lowercase()
        if (!regionId.matches(region)) invalid("请填写 Azure 服务区域，例如 eastasia")
        val domain = when (region) {
            "chinaeast2", "chinanorth2", "chinanorth3" -> "azure.cn"
            "usgovarizona", "usgovvirginia" -> "azure.us"
            else -> "microsoft.com"
        }
        return "$region.tts.speech.$domain"
    }

    fun validate(profile: ProviderProfile) {
        if (profile.kind != ProviderKind.AZURE) invalid("请选择 Azure Speech 服务")
        host(profile)
        if (profile.token.isBlank()) invalid("请填写 Azure 订阅密钥")
        if (profile.token.any { it !in '!'..'~' }) invalid("Azure 订阅密钥格式有误")
        outputFormat(profile.format)
    }

    private fun auth(profile: ProviderProfile) = mapOf(
        "Ocp-Apim-Subscription-Key" to profile.token,
        "User-Agent" to "CWMHook",
    )

    fun test(http: ProviderHttp, profile: ProviderProfile): String {
        val tones = directory(http, profile, refresh = true)
        return "Azure 已连接，${tones.size} 个可用音色"
    }

    fun list(http: ProviderHttp, profile: ProviderProfile, query: String, page: Int): ProviderPage {
        if (page < 1) invalid("音色页码有误")
        val keyword = query.trim()
        val matches = directory(http, profile, refresh = false).filter {
            it.name.contains(keyword, true) || it.id.contains(keyword, true) || it.language.contains(keyword, true)
        }
        val start = ((page - 1L) * PAGE_SIZE).coerceAtMost(matches.size.toLong()).toInt()
        val end = minOf(start + PAGE_SIZE, matches.size)
        return ProviderPage(matches.subList(start, end).toList(), end < matches.size)
    }

    private fun directory(http: ProviderHttp, profile: ProviderProfile, refresh: Boolean): List<ProviderTone> {
        validate(profile)
        http.checkActive()
        val host = host(profile)
        // 区域接口只返回全量列表。翻页和搜索共用短期缓存，测试连接始终重新鉴权。
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(profile.token.toByteArray())
        val previous = cached
        if (!refresh && previous != null && previous.host == host && previous.fingerprint.contentEquals(fingerprint) &&
            System.nanoTime() - previous.fetchedAt < TimeUnit.MINUTES.toNanos(5)
        ) return previous.tones

        val bytes = http.request("https://$host/cognitiveservices/voices/list", auth(profile), maxBytes = 4 * 1024 * 1024)
        val tones = parseDirectory(bytes.toString(Charsets.UTF_8))
        http.checkActive()
        cached = Directory(host, fingerprint, tones)
        return tones
    }

    internal fun parseDirectory(raw: String): List<ProviderTone> {
        val rows = parseVoiceJson(raw) as? JSONArray ?: invalid("Azure 音色目录格式有误")
        val tones = linkedMapOf<String, ProviderTone>()
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val id = row.string("ShortName")
            if (!shortName.matches(id)) continue
            val name = row.string("LocalName").ifBlank { row.string("DisplayName") }.ifBlank { id }
            val locale = row.string("Locale").ifBlank { localeOf(id) }
            val gender = when (row.string("Gender")) {
                "Female" -> "女声"
                "Male" -> "男声"
                else -> ""
            }
            val info = listOf(language(locale), gender, id.substringAfter(':', ""))
            tones[id] = ProviderTone(id, name, info.filter(String::isNotBlank).joinToString(" · "))
        }
        if (tones.isEmpty()) invalid("当前 Azure 区域未返回可用音色")
        return tones.values.sortedBy { !it.id.startsWith("zh-", ignoreCase = true) }
    }

    private fun JSONObject.string(key: String): String = (opt(key) as? String).orEmpty().trim()

    // 保留 zh-CN-liaoning 等方言区域，先去掉含连字符的模型后缀，如 :MAI-Voice-2。
    private fun localeOf(id: String): String = id.substringBefore(':').substringBeforeLast('-')

    private fun language(locale: String): String {
        val label = Locale.forLanguageTag(locale).getDisplayLanguage(Locale.SIMPLIFIED_CHINESE)
        return if (label.isBlank()) locale else "$label $locale"
    }

    fun resolve(http: ProviderHttp, profile: ProviderProfile, input: String): ProviderTone {
        validate(profile)
        http.checkActive()
        val id = input.trim()
        if (!shortName.matches(id)) invalid("请填写 Azure 音色短名称，例如 zh-CN-XiaoxiaoNeural")
        return ProviderTone(id, id, language(localeOf(id)))
    }

    fun synthesize(http: ProviderHttp, profile: ProviderProfile, voiceId: String, text: String): ByteArray {
        validate(profile)
        http.checkActive()
        val headers = auth(profile) + mapOf(
            "Content-Type" to "application/ssml+xml",
            "X-Microsoft-OutputFormat" to outputFormat(profile.format),
        )
        return http.request(
            "https://${host(profile)}/cognitiveservices/v1", headers, ssml(voiceId, text).toByteArray(), MAX_AUDIO,
        )
    }

    internal fun outputFormat(format: String): String = when (format) {
        "mp3" -> "audio-24khz-48kbitrate-mono-mp3"
        "wav" -> "riff-24khz-16bit-mono-pcm"
        else -> invalid("Azure 音频格式请选择 WAV 或 MP3")
    }

    internal fun ssml(voiceId: String, text: String): String {
        if (!shortName.matches(voiceId)) invalid("Azure 音色短名称有误")
        val escaped = buildString {
            var offset = 0
            while (offset < text.length) {
                val code = text.codePointAt(offset)
                offset += Character.charCount(code)
                when (code) {
                    '&'.code -> append("&amp;")
                    '<'.code -> append("&lt;")
                    '>'.code -> append("&gt;")
                    9, 10, 13, in 0x20..0xd7ff, in 0xe000..0xfffd, in 0x10000..0x10ffff -> appendCodePoint(code)
                }
            }
        }
        if (escaped.isBlank()) invalid("朗读片段为空")
        return "<speak version=\"1.0\" xmlns=\"http://www.w3.org/2001/10/synthesis\" xml:lang=\"${localeOf(voiceId)}\">" +
            "<voice name=\"$voiceId\">$escaped</voice></speak>"
    }
}
