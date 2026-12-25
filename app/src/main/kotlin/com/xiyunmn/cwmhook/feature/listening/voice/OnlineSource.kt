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
    val gender: VoiceGender?,
) {
    val isLocal: Boolean get() = domain.startsWith("http://")

    fun voice(id: String) = ListeningVoice(id, name, onlineJson = json, gender = gender)

    fun exported(): JSONObject = Rule(parseVoiceJson(json) as JSONObject).exported()

    companion object {
        const val MAX_BYTES = 512 * 1024
        const val MAX_COUNT = 100

        fun parse(obj: JSONObject): OnlineSource {
            val rule = Rule(obj)
            rule.render("文", 1f)
            return OnlineSource(rule.name, rule.origin, obj.toString(), VoiceGender.parse(obj.optString("gender")))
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
    if (input.length > OnlineSource.MAX_BYTES || input.toByteArray().size > OnlineSource.MAX_BYTES) {
        invalid("文件不能超过 512 KB")
    }
    val items = voiceItems(input)
    if (items.size !in 1..OnlineSource.MAX_COUNT) invalid("一次可导入 1～100 个朗读源")
    return items.map { raw ->
        var obj: JSONObject? = null
        try {
            obj = parseVoiceJson(raw) as? JSONObject ?: invalid("此项不是 JSON 对象")
            VoiceCandidate(OnlineSource.parse(obj), null, obj)
        } catch (error: Exception) {
            VoiceCandidate(null, (error as? VoiceProblem)?.message ?: "请求格式错误", obj)
        }
    }
}

private val optionsSeparator = Regex(""",\s*(?=\{(?!\{))""")
private val headerKeys = listOf("header", "headers")

/** 请求选项既可按 Legado 格式附在地址末尾，也可放在顶层。 */
private class SourceAddress(source: JSONObject) {
    private val url = source.string("url").trim()
    private val split = optionsSeparator.find(url)?.range?.first ?: url.length
    val address = url.take(split).trim()
    val suffix = url.substring(split)
    val options = if (suffix.isEmpty()) source else {
        parseOptions(suffix.drop(1)) as? JSONObject ?: invalid("地址后的请求选项应为对象")
    }
}

/** 只改表单中实际改动的键，保留原始选项位置、字段类型和未知元数据。 */
internal class SourceForm(private val original: JSONObject) {
    private val request = SourceAddress(original)
    private val options = request.options
    val name = original.string("name")
    val address = request.address
    val response = original.string("contentType")
    val body = when (val value = options.opt("body")) {
        null, JSONObject.NULL -> ""
        is String -> value
        else -> SpeechTemplate.restoreNumbers(value.toString())
    }
    val method = options.string("method").uppercase().ifBlank { if (body.isEmpty()) "GET" else "POST" }

    class Header(val inline: Boolean, val key: String, val text: String)

    val headers = buildList {
        fun fields(obj: JSONObject, inline: Boolean) {
            for (key in headerKeys) {
                if (!obj.isNull(key)) add(Header(inline, key, obj.get(key).toString()))
            }
        }
        fields(original, false)
        if (options !== original) fields(options, true)
        if (isEmpty()) add(Header(false, "header", ""))
    }

    init {
        if (method != "GET" && method != "POST") invalid("请在原始 JSON 中修正请求方式")
        if (name.length > 64 || name.any(Char::isISOControl)) invalid("请在原始 JSON 中修正名称")
    }

    fun assemble(
        name: String,
        address: String,
        method: String,
        body: String,
        headerValues: List<String>,
        response: String,
    ): JSONObject {
        if (optionsSeparator.containsMatchIn(address)) invalid("地址附带请求选项，请使用原始 JSON")
        val result = JSONObject(original.toString())
        val target = if (options === original) result else JSONObject(options.toString())
        if (name != this.name) result.put("name", name.trim())
        if (response != this.response) result.put("contentType", response.trim())
        if (method != this.method || body != this.body) target.put("method", method)
        if (body != this.body) {
            val old = options.opt("body")
            when {
                body.isBlank() -> target.remove("body")
                old !is JSONObject && old !is JSONArray -> target.put("body", body)
                body.trimStart().first() !in "[{" -> target.put("body", body)
                target === result -> target.put("body", parseVoiceJson(body))
                else -> target.put("body", parseOptions(body))
            }
        }
        for ((index, header) in headers.withIndex()) {
            val value = headerValues[index]
            if (value == header.text) continue
            val owner = if (header.inline) target else result
            when {
                value.isBlank() -> owner.remove(header.key)
                owner.opt(header.key) is String -> owner.put(header.key, value)
                else -> owner.put(header.key, parseVoiceJson(value) as? JSONObject ?: invalid("请求头需要 JSON 对象"))
            }
        }
        val changedOptions = target !== result && target.toString() != options.toString()
        if (address != this.address || changedOptions) {
            val suffix = if (changedOptions) "," + SpeechTemplate.restoreNumbers(target.toString()) else request.suffix
            result.put("url", address.trim() + suffix)
        }
        return result
    }
}

private val loopbackAuthority = Regex("""(?:127\.0\.0\.1|\[::1\]):[0-9]{1,5}""")

internal fun fixedEndpoint(address: String): URI {
    if ('#' in address || '\\' in address || address.any(Char::isISOControl)) invalid("地址含非法字符或片段")
    val base = address.substringBefore('?')
    val scheme = base.substringBefore("://", "").lowercase()
    val authority = base.substringAfter("://", "").substringBefore('/')
    if (scheme != "https" && scheme != "http") invalid("请使用 HTTPS 或本机 HTTP 地址")
    if ('@' in authority) invalid("地址中禁止嵌入账号或密码")
    if (scheme == "http" && !loopbackAuthority.matches(authority)) {
        invalid("HTTP 仅限 127.0.0.1 或 [::1]，须指定端口")
    }
    val endpoint = try {
        URI(scheme + base.substring(scheme.length))
    } catch (_: Exception) {
        invalid("域名和路径必须固定，变量请放入参数值")
    }
    if (endpoint.host.isNullOrEmpty() || endpoint.rawAuthority != authority || endpoint.rawUserInfo != null) {
        invalid("服务地址无效")
    }
    val defaultHttps = scheme == "https" && endpoint.port == -1
    if (authority.endsWith(':') || (!defaultHttps && endpoint.port !in 1..65535)) {
        invalid("端口须为 1～65535")
    }
    return endpoint
}

private class Rule(private val source: JSONObject) {
    val name = source.string("name").trim()
    private val endpoint: URI
    val origin get() = endpoint.scheme + "://" + endpoint.rawAuthority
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
            invalid("名称需要 1～64 个可见字符")
        }
        if (listOf("loginUrl", "loginUi", "loginCheckJs", "login", "cookieJar", "enabledCookieJar").any(source::active)) {
            invalid("不支持登录或 Cookie 会话")
        }
        if (listOf("jsLib", "webView", "js").any(source::active) || script.containsMatchIn(raw)) {
            invalid("不支持脚本、登录函数或动态请求")
        }
        if (SpeechTemplate.REDACTED in raw) invalid("含脱敏占位符，请编辑后补齐")
        if (response.isNotEmpty() && !mime.matches(response)) invalid("返回类型需为音频或二进制流")
        interval = parseRate(rate)
        val request = SourceAddress(source)
        val options = request.options
        if (source.active("proxy") || options.active("proxy")) invalid("朗读源禁止使用代理")
        if (options !== source && options.keys().asSequence().any { it !in supported && options.active(it) }) {
            invalid("地址含不支持的请求选项")
        }
        endpoint = fixedEndpoint(request.address)
        query = request.address.substringAfter('?', "").takeIf(String::isNotEmpty)
        addHeaders(source)
        if (options !== source) addHeaders(options)
        val headerCharset = headers["Content-Type"]?.substringAfter("charset=", "")?.trim().orEmpty()
        charset = when (options.string("charset").ifBlank { source.string("charset") }.ifBlank { headerCharset }.uppercase()) {
            "", "UTF-8", "UTF8" -> Charsets.UTF_8
            "GBK", "GB2312" -> Charset.forName("GBK")
            "GB18030" -> Charset.forName("GB18030")
            else -> invalid("编码仅支持 UTF-8、GBK 和 GB18030")
        }
        val rawBody = options.opt("body")?.takeUnless { it == JSONObject.NULL || it == "" }
        val method = options.string("method").uppercase().ifBlank { if (rawBody == null) "GET" else "POST" }
        if (method !in listOf("POST", "GET")) invalid("仅支持 GET 和 POST")
        if ((method == "POST") != (rawBody != null)) invalid("POST 需要正文模板，GET 请清空正文模板")
        val type = headers["Content-Type"]?.substringBefore(';')?.trim()?.lowercase()
        jsonBody = when (type) {
            null -> rawBody !is String || rawBody.trimStart().firstOrNull() in listOf('{', '[')
            "application/json" -> true
            "application/x-www-form-urlencoded" -> false
            else -> if (rawBody != null) invalid("正文模板仅支持 JSON 或表单") else false
        }
        body = when {
            rawBody == null -> null
            jsonBody && rawBody is String -> parseOptions(rawBody)
            jsonBody && (rawBody is JSONObject || rawBody is JSONArray) -> rawBody
            !jsonBody && (rawBody is String || rawBody is JSONObject) -> rawBody
            else -> invalid("正文模板与请求类型不匹配")
        }
        if (body != null) {
            val contentType = if (jsonBody) "application/json" else "application/x-www-form-urlencoded"
            headers["Content-Type"] = contentType + "; charset=" + charset.name()
        }
    }

    private fun addHeaders(config: JSONObject) {
        for (field in headerKeys) {
            val input = config.opt(field)
            if (input == null || input == JSONObject.NULL || input == "") continue
            val data = if (input is String) parseVoiceJson(input) else input
            val obj = data as? JSONObject ?: invalid("请求头需要静态 JSON 对象")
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
        if (target.protocol != endpoint.scheme || target.authority != endpoint.rawAuthority || target.userInfo != null) {
            invalid("请求地址与配置不符")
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
        val url = origin + path + (query?.let { "?" + template.params(it) } ?: "")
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
            "accept-encoding", "upgrade", "te", "trailer", "expect", "forwarded", "x-forwarded-host", "proxy",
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
        invalid("请求间隔应为毫秒或次数/毫秒")
    }
    return (millis + count - 1) / count
}
