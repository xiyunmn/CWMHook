package com.xiyunmn.cwmhook.feature.listening.voice

/** Only the transmitted text changes. Chapter navigation and highlights keep their UTF-16 coordinates. */
internal object FishNarration {
    private val controlToken = Regex("""<\|[^<>]*\|>|</?(?:whisper|emphasis|soft|fast|slow|stress|forceful)>""", RegexOption.IGNORE_CASE)

    fun prepare(raw: String): String {
        val plain = if ('<' in raw) controlToken.replace(raw, " ") else raw
        var readable = false
        val result = StringBuilder(plain.length)
        var offset = 0
        while (offset < plain.length) {
            val point = plain.codePointAt(offset)
            offset += Character.charCount(point)
            val type = Character.getType(point)
            if (Character.isLetterOrDigit(point) || type == Character.LETTER_NUMBER.toInt() ||
                type == Character.OTHER_NUMBER.toInt()) readable = true
            when {
                // Fish interprets [words] as directions. A novel's bracketed dialogue is literal text.
                point == '['.code -> result.append('［')
                point == ']'.code -> result.append('］')
                Character.isISOControl(point) || type == Character.SURROGATE.toInt() ||
                    point == 0xFFFC || point == 0xFFFD -> result.append(' ')
                type != Character.FORMAT.toInt() -> result.appendCodePoint(point)
            }
        }
        return if (readable) result.toString().trim() else ""
    }
}
