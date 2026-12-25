package com.xiyunmn.cwmhook.host.popup

import android.content.Context
import android.view.View
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.host.HostSymbols
import java.lang.reflect.Method

internal class PopupHost(loader: ClassLoader) : HostSymbols(loader) {
    fun continueCard(): Method =
        method("${CiweiMaoPackages.NOVEL}.activity.frame.LastReadPop", "showLastRead", View::class.java)
            .apply { check(returnType == Void.TYPE) }

    // MainFrameActivity 已读取过同一份记录。未知类型和用户的 readHis 记录都按普通续读处理。
    fun isPromotion(context: Context): Boolean =
        context.getSharedPreferences("record", Context.MODE_PRIVATE).getString("type", null) == "ad"
}
