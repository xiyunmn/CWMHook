package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabSpec
import com.xiyunmn.cwmhook.ui.common.dp
import com.xiyunmn.cwmhook.ui.icons.IconType
import com.xiyunmn.cwmhook.ui.icons.InlineIconView

internal class ModuleSettingsTabIconFactory(private val activity: Activity) {
    /** 从阅读器打开设置时，主界面的 Tab 控件可能尚未创建。 */
    fun previewFallback(spec: BottomTabSpec, colors: ColorStateList): Drawable {
        val size = dp(activity, 24)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        InlineIconView(activity, fallbackTabIcon(spec.key), Color.WHITE).apply {
            layout(0, 0, size, size)
            draw(Canvas(bitmap))
        }
        return BitmapDrawable(activity.resources, bitmap).apply { setTintList(colors) }
    }

    private fun fallbackTabIcon(key: String): IconType {
        return when (key) {
            "store" -> IconType.HOME
            "rank" -> IconType.RANK
            "shelf" -> IconType.BOOK
            "find" -> IconType.COMPASS
            "mine" -> IconType.USER
            else -> IconType.TAB
        }
    }
}
