package com.xiyunmn.cwmhook.host.listening

import android.graphics.Bitmap
import android.graphics.Color

/** 复用宿主的 AndroidX Palette。每本书在后台从媒体会话的封面提取一次。 */
internal object ArtworkPalette {
    fun accent(loader: ClassLoader, cover: Bitmap): Int? {
        val palette = loader.loadClass("androidx.palette.graphics.Palette")
        val from = palette.getMethod("from", Bitmap::class.java)
        val generate = from.returnType.getMethod("generate")
        val dominant = palette.getMethod("getDominantColor", Int::class.javaPrimitiveType)

        // 与 ColorOS 17 流体云 ArtWorkOption 一致，按比例缩至最长边 36 像素。
        val scale = minOf(1f, 36f / maxOf(cover.width, cover.height))
        val sample = Bitmap.createScaledBitmap(
            cover, (cover.width * scale).toInt().coerceAtLeast(1),
            (cover.height * scale).toInt().coerceAtLeast(1), true,
        )
        val rgb = try {
            val colors = generate.invoke(from.invoke(null, sample))
            dominant.invoke(colors, Color.TRANSPARENT) as Int
        } finally {
            if (sample !== cover) sample.recycle()
        }
        if (Color.alpha(rgb) == 0) return null
        val hsv = FloatArray(3)
        Color.colorToHSV(rgb, hsv)
        if (hsv[1] < .05f) return null
        hsv[1] = maxOf(hsv[1], .6f)
        hsv[2] = .8f
        // 流体云给背景加透明度。这里只绘制细线和图标，用不透明的同色强调色。
        return Color.HSVToColor(hsv)
    }
}
