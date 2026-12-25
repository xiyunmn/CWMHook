package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONObject

/** Error responses can echo input or credentials. Only these local descriptions leave the HTTP layer. */
internal enum class ProviderFailure(val hint: String) {
    NO_SPEECH("这段文字没有可朗读的内容"),
    TEXT_LIMIT("文字超过服务的单次合成限制"),
    REFERENCE("服务找不到这个音色，请检查音色 ID 和访问权限"),
    MODEL("服务不支持当前模型，请核对来源的模型设置"),
    FORMAT("服务无法解析请求，请检查输入和输出格式"),
    MISSING_KEY("缺少 API Key，请检查认证设置"),
    INVALID_KEY("API Key 无效，请更新密钥"),
    AUTH("认证失败，请检查服务地址和凭据"),
    CREDIT("服务余额不足，请检查 API 可用额度"),
    QUOTA("已达到服务额度上限，请检查用量或密钥限额"),
    READ_SCOPE("缺少音色目录读取权限 models:read"),
    WRITE_SCOPE("缺少朗读合成权限 tts:write"),
    FORBIDDEN("无权访问此资源，请检查凭据或音色授权"),
    CONCURRENCY("已达到同时合成的请求上限，请稍后继续"),
    RATE("服务请求过于频繁，请稍后继续"),
    GENERATION("服务未能生成音频，请稍后重试"),
    INVALID("服务未接受本次请求，请检查参数或重试当前片段"),
    MISSING("服务地址或资源不存在"),
    REDIRECT("服务返回了重定向，请检查地址"),
    UNAVAILABLE("语音服务暂不可用，请稍后重试");

    companion object {
        fun classify(status: Int, header: String?, scope: String?, payload: String): ProviderFailure {
            val json = runCatching { parseVoiceJson(payload) as? JSONObject }.getOrNull()
            val detail = json?.optJSONObject("error") ?: json
            val code = header?.takeIf { it.isNotBlank() } ?: detail?.optString("code").orEmpty()
            val message = (detail?.opt("message") as? String ?: detail?.opt("detail") as? String
                ?: detail?.optJSONArray("detail")?.optJSONObject(0)?.optString("msg")
                ?: detail?.opt("error") as? String ?: if (json == null) payload else "").lowercase()
            return when {
                status == 401 -> when (code) {
                    "missing_api_key" -> MISSING_KEY
                    "invalid_api_key" -> INVALID_KEY
                    else -> AUTH
                }
                status == 403 -> when (scope) {
                    "models:read" -> READ_SCOPE
                    "tts:write" -> WRITE_SCOPE
                    else -> FORBIDDEN
                }
                code == "api_key_spend_limit_exceeded" || code == "insufficient_quota" ||
                    "quota exceeded" in message || "spend limit" in message -> QUOTA
                status == 402 || code == "insufficient_balance" || "insufficient credit" in message -> CREDIT
                code == "concurrency_exceeded" -> CONCURRENCY
                status == 429 || code == "rate_limit_exceeded" -> RATE
                status == 413 -> TEXT_LIMIT
                status == 404 -> MISSING
                status in 300..399 -> REDIRECT
                status >= 500 -> UNAVAILABLE
                "no speakable content" in message || "text is empty" in message -> NO_SPEECH
                "reference not found" in message || "voice not found" in message ||
                    code == "voice_not_found" -> REFERENCE
                "text too long" in message || "text is too long" in message ||
                    "maximum text length" in message || code == "text_too_long" -> TEXT_LIMIT
                code == "invalid_model" || code == "model_not_found" || "invalid model" in message -> MODEL
                "failed to parse" in message || "invalid json" in message || "unsupported format" in message -> FORMAT
                "generation failed" in message || "failed to generate" in message || "synthesis failed" in message -> GENERATION
                status == 400 || status == 422 -> INVALID
                else -> UNAVAILABLE
            }
        }
    }
}
