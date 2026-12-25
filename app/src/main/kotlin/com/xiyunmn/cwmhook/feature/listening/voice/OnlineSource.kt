package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URL
import java.nio.charset.Charset
import java.util.TreeMap

internal class SpeechPayload(
    val url: URL,
    val headers: Map<String, String>,
    val body: ByteArray?,
    val intervalMillis: Long,
    val responseType: String,
    val usesSpeed: Boolean,
)

internal class OnlineSource private constructor(
    val name: String,
    val domain: String,
    val json: String,
) {
    fun voice(id: String) = ListeningVoice(id, name, onlineJson = json)

    fun exported(): JSONObject = Rule(parseVoiceJson(json) as JSONObject).exported()

    companion object {
        const val MAX_BYTES = 512 * 1024
        const val MAX_COUNT = 100

        fun parse(obj: JSONObject): OnlineSource {
            val rule = Rule(obj)
            rule.render("文", 1f)
            return OnlineSource(rule.name, rule.endpoint.rawAuthority, obj.toString())
        }

        fun render(json: String, text: String, speed: Float): SpeechPayload {
            if (json.length > 32768) invalid("朗读源配置过大")
            val obj = parseVoiceJson(json) as? JSONObject ?: invalid("请选择一个朗读源")
            return Rule(obj).render(text, speed)
        }
    }
}

internal class VoiceCandidate(val source: OnlineSource?, val error: String?, val original: JSONObject?)

internal fun importVoices(input: String): List<VoiceCandidate> {
    if (input.toByteArray().size > OnlineSource.MAX_BYTES) invalid("文件不能超过 512 KB")
    val json = parseVoiceJson(input)
    val items = if (json is JSONArray) json else JSONArray().put(json)
    if (items.length() !in 1..OnlineSource.MAX_COUNT) invalid("一次可导入 1～100 个朗读源")
    return List(items.length()) { index ->
        val obj = items.optJSONObject(index)
        try {
            if (obj == null) invalid("此项不是 JSON 对象")
            VoiceCandidate(OnlineSource.parse(obj), null, obj)
        } catch (error: Exception) {
            VoiceCandidate(null, (error as? VoiceProblem)?.message ?: "请求格式错误", obj)
        }
    }
}

private class Rule(private val source: JSONObject) {
    val name = source.string("name").trim()
    val endpoint: URI
    private val query: String?
    private val headers = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
    private val body: Any?
    private val charset: Charset
    private val response = source.string("contentType").substringBefore(';').trim().lowercase()
    private val rate = source.opt("concurrentRate")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
    private val interval: Long
    private val jsonBody: Boolean

    init {
        val raw = source.toString()
        if (raw.length > 32768) invalid("单个朗读源不能超过 32768 字符")
        if (name.length !in 1..64 || name.any { it.isISOControl() || it.category == CharCategory.FORMAT }) {
            invalid("name 需要 1～64 个可见字符")
        }
        if (listOf("loginUrl", "loginUi", "loginCheckJs", "login", "cookieJar", "enabledCookieJar").any(source::active)) {
            invalid("需要登录或 Cookie 会话")
        }
        if (listOf("jsLib", "webView", "js", "proxy").any(source::active) || script.containsMatchIn(raw)) {
            invalid("不支持脚本、登录函数或动态请求")
        }
        if (SpeechTemplate.REDACTED in raw) invalid("含脱敏占位符，请编辑后补齐")
        if (response.isNotEmpty() && !mime.matches(response)) invalid("contentType 需为直接音频类型")
        interval = parseRate(rate)
        val url = source.string("url").trim()
        val split = optionsSeparator.find(url)?.range?.first ?: url.length
        val address = url.take(split).trim()
        val options = if (split == url.length) source else {
            val obj = parseOptions(url.substring(split + 1)) as? JSONObject ?: invalid("url 请求选项应为对象")
            if (obj.keys().asSequence().any { it !in supported && obj.active(it) }) {
                invalid("url 含不支持的请求选项")
            }
            obj
        }
        if (!address.startsWith("https://", true)) invalid("url 仅允许固定 HTTPS 地址")
        if ('#' in address || '\\' in address || address.any(Char::isISOControl)) invalid("url 包含非法字符或片段")
        endpoint = try {
            URI(address.substringBefore('?'))
        } catch (_: Exception) {
            invalid("域名和路径必须固定，变量请放入参数值")
        }
        if (endpoint.host.isNullOrEmpty() || endpoint.rawUserInfo != null ||
            endpoint.port !in -1..65535 || endpoint.port == 0 || endpoint.rawAuthority.endsWith(':')
        ) invalid("HTTPS 域名或端口无效，禁止嵌入账号")
        query = address.substringAfter('?', "").takeIf(String::isNotEmpty)
        addHeaders(source)
        if (options !== source) addHeaders(options)
        val headerCharset = headers["Content-Type"]?.substringAfter("charset=", "")?.trim().orEmpty()
        charset = when (options.string("charset").ifBlank { source.string("charset") }.ifBlank { headerCharset }.uppercase()) {
            "", "UTF-8", "UTF8" -> Charsets.UTF_8
            "GBK", "GB2312" -> Charset.forName("GBK")
            "GB18030" -> Charset.forName("GB18030")
            else -> invalid("charset 仅支持 UTF-8、GBK 和 GB18030")
        }
        val rawBody = options.opt("body")?.takeUnless { it == JSONObject.NULL || it == "" }
        val method = options.string("method").uppercase().ifBlank { if (rawBody == null) "GET" else "POST" }
        if (method !in listOf("POST", "GET")) invalid("method 仅支持 GET 和 POST")
        if ((method == "POST") != (rawBody != null)) invalid("POST 需要 body，GET 不能包含 body")
        val type = headers["Content-Type"]?.substringBefore(';')?.trim()?.lowercase()
        jsonBody = when (type) {
            null -> rawBody !is String || rawBody.trimStart().firstOrNull() in listOf('{', '[')
            "application/json" -> true
            "application/x-www-form-urlencoded" -> false
            else -> if (rawBody != null) invalid("body 仅支持 JSON 或表单") else false
        }
        body = when {
            rawBody == null -> null
            jsonBody && rawBody is String -> parseOptions(rawBody)
            jsonBody && (rawBody is JSONObject || rawBody is JSONArray) -> rawBody
            !jsonBody && (rawBody is String || rawBody is JSONObject) -> rawBody
            else -> invalid("body 与 Content-Type 不匹配")
        }
        if (body != null) {
            val contentType = if (jsonBody) "application/json" else "application/x-www-form-urlencoded"
            headers["Content-Type"] = contentType + "; charset=" + charset.name()
        }
    }

    private fun addHeaders(config: JSONObject) {
        for (field in listOf("header", "headers")) {
            val input = config.opt(field)
            if (input == null || input == JSONObject.NULL || input == "") continue
            val data = if (input is String) parseVoiceJson(input) else input
            val obj = data as? JSONObject ?: invalid("header 需要静态 JSON 对象")
            for (key in obj.keys()) {
                val value = obj.opt(key) as? String ?: invalid("请求头必须是静态字符串")
                if (!headerName.matches(key) || key.lowercase() in protectedHeaders || key.startsWith("proxy-", true)) {
                    invalid("请求头含受限字段或 Cookie")
                }
                if (value.any { it.code !in 32..126 } || "{{" in value || script.containsMatchIn(value)) {
                    invalid("请求头含变量、脚本或非法字符")
                }
                headers[key] = value
            }
        }
    }

    fun render(text: String, speed: Float): SpeechPayload {
        val template = SpeechTemplate(text, speed, charset, false)
        val url = endpoint.toASCIIString() + (query?.let { "?" + template.params(it) } ?: "")
        val content = renderBody(template)?.toString()
        if (!template.usesText) invalid("缺少正文变量 {{speakText}}")
        if (url.length > 65536 || (content?.length ?: 0) > 262144) invalid("朗读请求过长，请缩短片段")
        val target = try {
            URI(url).toURL()
        } catch (_: Exception) {
            invalid("URL 参数格式错误，请对静态特殊字符进行编码")
        }
        return SpeechPayload(target, headers, content?.toByteArray(charset), interval, response, template.usesSpeed)
    }

    private fun renderBody(template: SpeechTemplate): Any? = when {
        body == null -> null
        jsonBody -> template.json(body)
        body is JSONObject -> template.form(body)
        else -> template.params(body as String)
    }

    /** Rebuild supported fields only. Opaque metadata may contain credentials, too. */
    fun exported(): JSONObject {
        val template = SpeechTemplate("", 1f, charset, true)
        val path = endpoint.rawPath.split('/').joinToString("/") {
            if (safePath.matches(it)) it else SpeechTemplate.REDACTED
        }
        val url = "https://" + endpoint.rawAuthority + path + (query?.let { "?" + template.params(it) } ?: "")
        val cleanHeaders = JSONObject()
        for ((key, value) in headers) {
            val safe = key.equals("Content-Type", true) && body != null
            cleanHeaders.put(key, if (safe) value else SpeechTemplate.REDACTED)
        }
        val opts = JSONObject().put("method", if (body == null) "GET" else "POST")
            .put("charset", charset.name()).put("headers", cleanHeaders)
        if (body != null) opts.put("body", renderBody(template))
        return JSONObject().put("name", name).put("url", url + "," + SpeechTemplate.restoreNumbers(opts.toString()))
            .put("concurrentRate", rate).put("contentType", response)
    }

    companion object {
        private val optionsSeparator = Regex(""",\s*(?=\{(?!\{))""")
        private val script = Regex("""@js:|<js>|javascript:|source\.getLogin|java\.ajax|<webview>""", RegexOption.IGNORE_CASE)
        private val supported = setOf("method", "body", "charset", "header", "headers")
        private val headerName = Regex("[a-zA-Z0-9_-]{1,80}")
        private val mime = Regex("audio/[a-z0-9.+*-]+|application/octet-stream")
        private val safePath = Regex(
            "(?:|api|v[0-9]+|audio|voice|speech|speak|synthesize|synthesis|tts|text2audio|stream|text-to-speech|openai)",
            RegexOption.IGNORE_CASE,
        )
        private val protectedHeaders = setOf(
            "host", "cookie", "cookie2", "set-cookie", "connection", "transfer-encoding", "content-length",
            "accept-encoding", "upgrade", "te", "trailer", "expect", "forwarded", "x-forwarded-host",
        )
    }
}

private fun JSONObject.string(key: String): String =
    if (isNull(key)) "" else opt(key) as? String ?: invalid("字段需要字符串")

private fun JSONObject.active(key: String): Boolean {
    val value = opt(key)
    return value != null && value != JSONObject.NULL && value != false &&
        value.toString().trim() !in listOf("", "false", "0", "[]", "{}")
}

private fun parseRate(value: String): Long {
    val rule = value.trim()
    if (rule == "" || rule == "0") return 0
    val count = if ('/' in rule) rule.substringBefore('/').toLongOrNull() else 1L
    val millis = rule.substringAfter('/').toLongOrNull()
    if (millis == null || count == null || count !in 1..100000 || millis !in 1..86400000) {
        invalid("concurrentRate 应为毫秒或次数/毫秒")
    }
    return (millis + count - 1) / count
}
