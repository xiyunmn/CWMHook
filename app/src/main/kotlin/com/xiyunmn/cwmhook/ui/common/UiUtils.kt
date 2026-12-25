package com.xiyunmn.cwmhook.ui.common

import android.content.Context

fun dp(context: Context, value: Int): Int {
    return (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
