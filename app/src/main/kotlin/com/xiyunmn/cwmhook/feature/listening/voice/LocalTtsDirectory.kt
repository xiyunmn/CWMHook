package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer

/** tts-server-android 的系统 TTS 转发器。目录只接受本机根地址。 */
internal class LocalTtsDirectory(address: String) {
    val origin: String

    init {
        val base = address.trim()
        val endpoint = fixedEndpoint(base)
        if (endpoint.scheme != "http" || '?' in base || endpoint.rawPath !in listOf("", "/")) {
            invalid("请填写本机 HTTP 地址和端口，省略路径和参数")
        }
        origin = "http://" + endpoint.rawAuthority
    }

    fun url(engine: String?): URL {
        if (engine == null) return URL("$origin/api/engines")
        val encoded = URLEncoder.encode(engine, "UTF-8").replace("+", "%20")
        return URL("$origin/api/voices?engine=$encoded")
    }

    fun read(connection: HttpURLConnection): String {
        val max = 2 * 1024 * 1024
        if (connection.contentLengthLong > max) invalid("本机目录超过 2 MB")
        val bytes = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                if (Thread.currentThread().isInterrupted) invalid("已取消读取目录")
                val count = input.read(buffer)
                if (count < 0) break
                if (bytes.size() + count > max) invalid("本机目录超过 2 MB")
                bytes.write(buffer, 0, count)
            }
        }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    }

    class Entry(val name: String, val label: String, val locale: String, val number: Int, val gender: VoiceGender? = null)

    fun entries(raw: String, voices: Boolean): List<Entry> {
        val items = runCatching { parseVoiceJson(raw) as? JSONArray }.getOrNull()
            ?: invalid("目录格式不符，请检查系统 TTS 转发服务")
        val entries = buildList {
            for (index in 0 until items.length()) {
                val obj = items.optJSONObject(index) ?: continue
                val name = obj.field("name") ?: continue
                val locale = if (voices) obj.field("locale") ?: continue else ""
                val label = if (voices) obj.field("localeName") ?: locale else obj.field("label") ?: name
                val gender = if (voices) VoiceGender.parse(obj.field("gender")) ?: VoiceGender.fromId(name) else null
                add(Entry(name, label, locale, index + 1, gender))
            }
        }
        if (items.length() > 0 && entries.isEmpty()) invalid("目录中没有有效项目")
        if (!voices && entries.isEmpty()) invalid("本机服务未返回语音引擎")
        return entries.distinctBy { it.name to it.locale }
    }

    private fun JSONObject.field(key: String): String? = (opt(key) as? String)?.takeIf { field ->
        field.isNotBlank() && field.length <= 256 && "{{" !in field && "}}" !in field &&
            field.none { it.isISOControl() || it.category == CharCategory.FORMAT }
    }

    fun source(engine: Entry, voice: Entry?): JSONObject {
        // 转发器以 (speed + 100) / 100 计算倍率；使用 POST 使正文留在请求体内。
        val body = JSONObject().put("engine", engine.name)
            .put("voice", voice?.name.orEmpty()).put("locale", voice?.locale.orEmpty())
            .put("pitch", 100).put("text", "{{speakText}}")
        val template = body.toString().dropLast(1) + ""","speed":{{speakSpeed*10-100}}}"""
        // 导出的名称可见，避免把转发器返回的音色 ID 拼入名称。
        val tone = if (voice == null) "默认音色" else voice.label.take(24) + " " + voice.number
        val label = engine.label.take(26) + " · " + tone
        return JSONObject().put("name", label).put("url", "$origin/api/tts")
            .put("gender", voice?.gender?.name).put("method", "POST").put("body", template)
            .put("contentType", "audio/x-wav").put("concurrentRate", "100")
    }
}
