package com.xiyunmn.cwmhook.core.logging

/** 同一套规则用于后台落盘和旧日志导出。请求体按整条记录过滤，避免多行内容泄漏。 */
internal object LogPrivacy {
    private const val HIDDEN = "[已隐藏]"
    private val header = Regex("""^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} \d+/\d+ \w/([^:]+): """)
    private val field = Regex(
        """(?i)\b(?:authorization|(?:set-)?cookie|(?:access|refresh|session|auth)?[_-]?token|api[_-]?key|password|secret|session[_-]?id|reader[_-]?id|user[_-]?id|book[_-]?id|chapter[_-]?id|keyword|query|requestBody|responseBody|body|output|path|uri|url)["']?\s*[:=]\s*""",
    )
    private val location = Regex("""(?i)(?:\b(?:https?|file|content)://|/(?:data|storage|sdcard|mnt|system|apex|vendor)/|\bBearer\s+).*$""")
    private val legacyId = Regex("""(?i)\b(book|chapter|reader)=[*\d]+""")
    private val oldCatalogFailure = Regex("""(Load chapter export candidates failed: ).+""")

    fun redact(line: String): String {
        val start = field.find(line)
        val safe = if (start == null) line else line.take(start.range.last + 1) + HIDDEN
        val masked = legacyId.replace(location.replace(safe, HIDDEN), "$1=$HIDDEN")
        return oldCatalogFailure.replace(masked, "$1$HIDDEN")
    }

    class Records {
        private var hidden = false

        fun filter(line: String): String? {
            val match = header.find(line)
            if (match != null) {
                val tag = match.groupValues[1]
                hidden = tag == "CWMHook.RewardNetCap" || tag == "CWMHook.RewardAdProbe" ||
                    (tag == "CWMHook.LibraryActions" && "Enforced tag_and=1 for key=" in line)
                if (hidden) return match.value + "[已隐藏请求内容]"
            }
            if (hidden) return null
            val safe = redact(line)
            if (safe != line && field.containsMatchIn(line)) hidden = true
            return safe
        }
    }
}
