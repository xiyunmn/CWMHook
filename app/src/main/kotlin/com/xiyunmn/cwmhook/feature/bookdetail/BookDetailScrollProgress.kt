package com.xiyunmn.cwmhook.feature.bookdetail

import android.content.Context

/** 书籍详情页下滑渐进过渡进度（与状态栏共享同一区间与缓动曲线，确保零割裂感）。 */
internal object BookDetailScrollProgress {
    private const val START_DP = 16f
    private const val END_DP = 135f

    fun compute(context: Context, scrollY: Int): Float {
        val density = context.resources.displayMetrics.density
        val start = START_DP * density
        val end = END_DP * density
        val raw = ((scrollY - start) / (end - start)).coerceIn(0f, 1f)
        // Smoothstep 缓动：起步柔和、收尾平稳
        return raw * raw * (3f - 2f * raw)
    }
}
