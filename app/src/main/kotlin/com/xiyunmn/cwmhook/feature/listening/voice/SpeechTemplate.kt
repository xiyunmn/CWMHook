package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URLEncoder
import java.nio.charset.Charset
import kotlin.math.roundToInt

/** Only messages constructed here or in the transport may be shown to users. */
internal class VoiceProblem(message: String) : Exception(message)
internal fun invalid(message: String): Nothing = throw VoiceProblem(message)

internal fun parseVoiceJson(raw: String): Any {
    val input = raw.removePrefix("\uFEFF").trim()
    checkDepth(input)
    return try {
        val reader = JSONTokener(input)
        val value = reader.nextValue()
        if (reader.nextClean() != '\u0000' || value !is JSONObject && value !is JSONArray) {
            invalid("需要 JSON 对象或数组")
        }
        value
    } catch (_: org.json.JSONException) {
        invalid("JSON 格式错误，请检查引号、逗号与括号")
    }
}

/** 先定位数组的项边界，再逐项校验深度和语法。字符串中的逗号属于模板。 */
internal fun voiceItems(input: String): List<String> {
    val raw = input.removePrefix("\uFEFF").trim()
    if (!raw.startsWith('[') || !raw.endsWith(']')) return listOf(raw)
    val items = mutableListOf<String>()
    val content = raw.substring(1, raw.lastIndex)
    if (content.isBlank()) return emptyList()
    var start = 0
    checkDepth(content) { index ->
        if (items.size >= OnlineSource.MAX_COUNT) invalid("一次最多导入 100 个朗读源")
        items.add(content.substring(start, index))
        start = index + 1
    }
    items.add(content.substring(start))
    return items
}

private fun checkDepth(input: String, separator: ((Int) -> Unit)? = null) {
    var depth = 0
    var quote: Char? = null
    var escape = false
    for ((index, c) in input.withIndex()) {
        when {
            escape -> escape = false
            quote != null && c == '\\' -> escape = true
            quote != null -> if (c == quote) quote = null
            c == '"' || c == '\'' -> quote = c
            c == ',' && depth == 0 -> separator?.invoke(index)
            c == '{' || c == '[' -> if (++depth > 24 && separator == null) invalid("JSON 嵌套超过 24 层")
            c == '}' || c == ']' -> if (--depth < 0) invalid("JSON 括号不匹配")
        }
    }
    if (quote != null || depth != 0 || '\u0000' in input) invalid("JSON 未闭合或含无效字符")
}

// Android 的 ICU 正则要求成对转义表达式两侧的花括号。
private val expression = Regex("""\{\{([^{}]{1,160})\}\}""")
private const val NUMBER = "__cwm_number__"

/** Legado options may have a bare {{speakSpeed / 10}} in a JSON value position. */
internal fun parseOptions(raw: String): Any {
    if (NUMBER in raw) invalid("请求模板含保留标记")
    val result = StringBuilder()
    var quoted = false
    var escaped = false
    var index = 0
    while (index < raw.length) {
        val c = raw[index]
        if (!quoted && raw.startsWith("{{", index)) {
            val token = expression.matchAt(raw, index) ?: invalid("变量格式错误")
            val code = token.groupValues[1].filterNot(Char::isWhitespace)
            val string = code == "JSON.stringify(speakText)" || code == "speakText" || code == "text"
            result.append(JSONObject.quote(if (string) token.value else NUMBER + token.value))
            index = token.range.last + 1
            continue
        }
        if (escaped) escaped = false
        else if (c == '\\' && quoted) escaped = true
        else if (c == '"') quoted = !quoted
        result.append(c)
        index++
    }
    return parseVoiceJson(result.toString())
}

internal class SpeechTemplate(
    private val text: String,
    private val speed: Float,
    private val charset: Charset,
    private val export: Boolean,
) {
    private var textSlots = 0
    val usesText get() = textSlots > 0
    var usesSpeed = false
        private set

    private fun encode(value: String): String =
        URLEncoder.encode(value, charset.name()).replace("+", "%20")
            .replace("*", "%2A").replace("%7E", "~")

    private fun substitute(value: String, encoded: Boolean): String {
        val remainder = expression.replace(value, "")
        if ("{{" in remainder || "}}" in remainder) invalid("变量格式错误")
        return expression.replace(value) { match ->
            val code = match.groupValues[1].filterNot(Char::isWhitespace)
            val count = when (code) {
                "speakText", "text", "JSON.stringify(speakText)" -> 0
                "java.encodeURI(speakText)", "java.encodeURIComponent(speakText)",
                "encodeURIComponent(speakText)", "encodeURI(speakText)" -> 1
                "java.encodeURI(java.encodeURI(speakText))", "encodeURIComponent(encodeURIComponent(speakText))" -> 2
                else -> -1
            }
            val replacement = if (count >= 0) {
                if (++textSlots > 8) invalid("正文变量重复超过 8 次")
                var result = text
                repeat(maxOf(count, if (encoded) 1 else 0)) { result = encode(result) }
                result
            } else {
                val rate = rate(code)
                usesSpeed = true
                if (encoded) encode(rate) else rate
            }
            if (export) match.value else replacement
        }
    }

    private fun rate(code: String): String {
        val step = (speed * 10).roundToInt()
        val rule = if (code.startsWith("String(") && code.endsWith(")")) code.drop(7).dropLast(1) else code
        val value = when (rule.replace("(speakSpeed)", "speakSpeed")) {
            "speakSpeed" -> step.toDouble()
            "speed", "rate" -> return speed.toString().removeSuffix(".0")
            "speakSpeed/10", "speakSpeed/10.0" -> step / 10.0
            "(speakSpeed+5)/10+4" -> (step + 5) / 10.0 + 4
            "speakSpeed*20-400" -> step * 20.0 - 400
            "speakSpeed*2" -> step * 2.0
            "speakSpeed*10" -> step * 10.0
            "(speakSpeed-10)*10", "speakSpeed*10-100" -> step * 10.0 - 100
            else -> invalid("不支持此变量或语速表达式，无法运行脚本")
        }
        return value.toString().removeSuffix(".0")
    }

    fun form(obj: JSONObject): String = obj.keys().asSequence().joinToString("&") { key ->
        val value = obj.get(key)
        if ("{{" in key || value is JSONArray || value is JSONObject) invalid("表单仅支持固定名称和简单值")
        val field = value.toString().removePrefix(NUMBER)
        if (export) encode(key) + "=" + scrub(key, substitute(field, true))
        else {
            var offset = 0
            val result = StringBuilder()
            for (token in expression.findAll(field)) {
                result.append(encode(field.substring(offset, token.range.first)))
                result.append(substitute(token.value, true))
                offset = token.range.last + 1
            }
            val tail = field.substring(offset)
            if ("{{" in tail || "}}" in tail) invalid("表单变量格式错误")
            encode(key) + "=" + result.append(encode(tail))
        }
    }

    fun params(raw: String): String = raw.trimEnd('&').split('&').joinToString("&") { pair ->
        val key = pair.substringBefore('=')
        if ('{' in key || '}' in key || key.isBlank() || '=' !in pair) invalid("查询或表单需使用固定参数名和等号")
        val value = pair.substringAfter('=')
        val rendered = substitute(value, true)
        "$key=" + if (export) scrub(key, rendered) else rendered
    }

    fun json(value: Any, field: String = ""): Any = when (value) {
        is JSONObject -> JSONObject().apply {
            for (key in value.keys()) {
                if ("{{" in key) invalid("JSON 字段名不能含变量")
                put(key, json(value.get(key), key))
            }
        }
        is JSONArray -> JSONArray().apply {
            for (index in 0 until value.length()) put(json(value.get(index), field))
        }
        is String -> {
            val number = value.startsWith(NUMBER)
            val rendered = substitute(value.removePrefix(NUMBER), false)
            when {
                export && number -> NUMBER + rendered
                export -> scrub(field, rendered)
                number -> rendered.toDoubleOrNull() ?: invalid("JSON 数值变量格式错误")
                else -> rendered
            }
        }
        else -> if (export && value is Number && !safeNumericValue(field, value.toString())) REDACTED else value
    }

    private fun scrub(key: String, value: String): String {
        if (expression.matches(value)) return value
        if (safeNumericValue(key, value)) return value
        if ((key.equals("format", true) || key.equals("codec", true)) && value.lowercase() in audioFormats) return value
        return REDACTED
    }

    private fun safeNumericValue(key: String, value: String) = safeNumber.matches(key) && numericValue.matches(value)

    companion object {
        const val REDACTED = "__REDACTED__"
        private val numericSlot = Regex(""""__cwm_number__(\{\{[^{}"]+\}\})"""")
        // Android 的 JSONObject 会转义斜杠，裸语速表达式需还原除号。
        fun restoreNumbers(raw: String): String = numericSlot.replace(raw) { it.groupValues[1].replace("\\/", "/") }
        private val safeNumber = Regex("volume|pitch|speed|rate|sample_rate", RegexOption.IGNORE_CASE)
        private val numericValue = Regex("""[+-]?[0-9]{1,6}(?:\.[0-9]{1,4})?""")
        private val audioFormats = setOf("mp3", "wav", "ogg", "opus", "aac", "flac", "m4a", "amr")
    }
}
