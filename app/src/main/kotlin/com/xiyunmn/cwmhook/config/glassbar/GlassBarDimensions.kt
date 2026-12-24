package com.xiyunmn.cwmhook.config.glassbar

/** 宽度 0 为按内容自动计算，底距 -1 为跟随导航区。 */
data class GlassBarDimensions(
    val heightDp: Int = DEFAULT_HEIGHT,
    val widthPercent: Int = DEFAULT_WIDTH,
    val bottomGapDp: Int = DEFAULT_GAP,
) {
    fun normalized() = copy(
        heightDp = heightDp.coerceIn(MIN_HEIGHT, MAX_HEIGHT),
        widthPercent = if (widthPercent == 0) 0 else widthPercent.coerceIn(MIN_WIDTH, MAX_WIDTH),
        bottomGapDp = bottomGapDp.coerceIn(-1, MAX_GAP),
    )

    companion object {
        const val DEFAULT_HEIGHT = 58
        const val DEFAULT_WIDTH = 90
        const val DEFAULT_GAP = 20
        const val MIN_HEIGHT = 48
        const val MAX_HEIGHT = 68
        const val MIN_WIDTH = 80
        const val MAX_WIDTH = 100
        const val AUTO_WIDTH_TICK = MIN_WIDTH - 1
        const val MAX_GAP = 40
    }
}
