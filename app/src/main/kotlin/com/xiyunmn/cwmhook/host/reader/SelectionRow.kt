package com.xiyunmn.cwmhook.host.reader

import java.text.BreakIterator
import kotlin.math.abs

/** 每行独立保存字素边界。屏幕文本偏移只在对外返回时使用。 */
internal class SelectionRow(
    val start: Int,
    private val value: String,
    val center: Float,
    val halfHeight: Float,
    private val positions: FloatArray,
) {
    val end = start + value.length
    val top get() = center - halfHeight
    val bottom get() = center + halfHeight
    private val breaks = BreakIterator.getCharacterInstance().apply { setText(value) }

    fun x(offset: Int) = positions[offset.coerceIn(start, end) - start]

    fun distance(x: Float, y: Float): Float {
        if (x < positions.first() || x >= positions.last()) return Float.POSITIVE_INFINITY
        return abs(y - center)
    }

    private fun character(x: Float): Int {
        val index = positions.binarySearch(x)
        val point = (if (index < 0) -index - 2 else index).coerceIn(0, value.lastIndex)
        return if (breaks.isBoundary(point)) point else breaks.preceding(point)
    }

    fun cursor(x: Float): Int {
        if (x <= positions.first()) return start
        if (x >= positions.last()) return end
        val left = character(x)
        val right = breaks.following(left)
        return start + if (x < (positions[left] + positions[right]) / 2) left else right
    }

    fun word(x: Float): IntRange? {
        val point = character(x)
        if (value[point].isWhitespace()) return null
        val next = breaks.following(point)
        val words = BreakIterator.getWordInstance().apply { setText(value) }
        val left = if (words.isBoundary(point)) point else words.preceding(point)
        val right = words.following(point)
        // 某些系统词典将连续汉字合并成整句。边界异常时仅选中触点所在的字素。
        if (left !in 0..point || right !in next..value.length ||
            !breaks.isBoundary(left) || !breaks.isBoundary(right) ||
            (right - left > 8 && Character.isIdeographic(value.codePointAt(point)))
        ) return start + point until start + next
        return start + left until start + right
    }
}
