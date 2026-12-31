package com.xiyunmn.cwmhook.host.readtime

import com.xiyunmn.cwmhook.core.logging.LogPrivacy
import org.json.JSONObject
import org.json.JSONTokener
import java.lang.reflect.Method

internal data class ReportReceipt(val code: Int?, val tip: String) {
    companion object {
        private val unknown = ReportReceipt(null, "")
        private val sensitive = Regex("""\S+@\S+|\d{5,}|[a-zA-Z0-9_+/=-]{16,}""")
        private val controls = Regex("""[\p{Cc}\p{Cf}]""")
        @Volatile private var message: Method? = null

        fun parse(result: Any?): ReportReceipt {
            if (result == null) return unknown
            return runCatching {
                val getter = message?.takeIf { it.declaringClass.isInstance(result) }
                    ?: result.javaClass.getMethod("getMessage").also { message = it }
                val raw = getter.invoke(result) as? String ?: return unknown
                val input = JSONTokener(raw)
                val body = input.nextValue() as? JSONObject ?: return unknown
                if (input.nextClean() != '\u0000') return unknown
                // optInt 会截断小数或溢出，不能据此确认一次业务成功。
                val code = when (val value = body.opt("code")) {
                    is Number -> value.toString().toBigDecimalOrNull()?.intValueExact()
                    is String -> value.trim().toIntOrNull()
                    else -> null
                }
                ReportReceipt(code, safeTip(body.opt("tip") as? String))
            }.getOrDefault(unknown)
        }

        private fun safeTip(value: String?): String {
            val line = value?.take(256)?.lineSequence()?.first()?.trim() ?: return ""
            val text = LogPrivacy.redact(controls.replace(line, ""))
            return sensitive.replace(text, "[已隐藏]").take(80)
        }
    }
}
