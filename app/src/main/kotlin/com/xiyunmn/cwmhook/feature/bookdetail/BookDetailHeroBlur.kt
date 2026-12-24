package com.xiyunmn.cwmhook.feature.bookdetail

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 起点风书籍详情头图生成器：
 * - 对原始封面执行等比 Center-Crop（轻微偏上构图，不拉伸、不畸变）；
 * - 降采样 + 三遍可分离盒式模糊（等效 ~30dp 高斯模糊，彻底消除人物杂乱轮廓，无 RenderScript 依赖）；
 * - 提取封面主氛围色并压暗降饱和，叠加三段纵向柔和渐变遮罩，保证顶部状态栏与白字高可读性。
 */
internal object BookDetailHeroBlur {

    /** 标记为模块已处理过的头图，避免重复二次模糊并供状态栏控制器识别无需再叠死黑遮罩。 */
    internal class EnhancedHeroDrawable(
        resources: Resources,
        bitmap: Bitmap,
        val atmosphereColor: Int,
        val statusBarInset: Int,
    ) : BitmapDrawable(resources, bitmap)

    fun build(
        resources: Resources,
        source: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
        statusBarInset: Int,
    ): EnhancedHeroDrawable? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        if (targetWidth <= 0 || targetHeight <= 0) return null

        val totalHeight = targetHeight + statusBarInset.coerceAtLeast(0)
        // 降采样到宽 160px 左右做模糊，耗时 ~1ms 且视觉极度柔和无色带
        val sampleWidth = min(targetWidth, 160).coerceAtLeast(48)
        val sampleHeight = ((sampleWidth.toFloat() * totalHeight) / targetWidth).roundToInt().coerceIn(48, 220)

        val work = Bitmap.createBitmap(sampleWidth, sampleHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(work)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // 等比 Center-Crop，垂直取 0.36 偏上位置，保留封面主体氛围色且绝不变形
        val srcW = source.width.toFloat()
        val srcH = source.height.toFloat()
        val targetRatio = sampleWidth.toFloat() / sampleHeight.toFloat()
        val srcRatio = srcW / srcH
        val srcRect = if (srcRatio > targetRatio) {
            val cropW = (srcH * targetRatio).roundToInt().coerceIn(1, source.width)
            val left = ((source.width - cropW) / 2).coerceAtLeast(0)
            Rect(left, 0, left + cropW, source.height)
        } else {
            val cropH = (srcW / targetRatio).roundToInt().coerceIn(1, source.height)
            val top = ((source.height - cropH) * 0.36f).roundToInt().coerceIn(0, source.height - cropH)
            Rect(0, top, source.width, top + cropH)
        }
        canvas.drawBitmap(source, srcRect, Rect(0, 0, sampleWidth, sampleHeight), paint)

        // 三遍分离式盒式模糊 ≈ 半径 ~30dp 的高质量高斯模糊
        val radius = (sampleWidth / 14).coerceIn(6, 14)
        boxBlur3Passes(work, radius)

        val atmosphere = extractAtmosphereColor(work)
        val gradient = LinearGradient(
            0f,
            0f,
            0f,
            sampleHeight.toFloat(),
            intArrayOf(
                withAlpha(atmosphere, 0xB8),
                withAlpha(atmosphere, 0x94),
                withAlpha(atmosphere, 0xCC),
            ),
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP,
        )
        val overlayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = gradient }
        canvas.drawRect(0f, 0f, sampleWidth.toFloat(), sampleHeight.toFloat(), overlayPaint)

        return EnhancedHeroDrawable(resources, work, atmosphere, statusBarInset.coerceAtLeast(0))
    }

    private fun extractAtmosphereColor(bitmap: Bitmap): Int {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0
        val step = max(1, pixels.size / 256)
        var i = 0
        while (i < pixels.size) {
            val c = pixels[i]
            rSum += Color.red(c)
            gSum += Color.green(c)
            bSum += Color.blue(c)
            count++
            i += step
        }
        if (count == 0) return 0xFF22252A.toInt()
        val avg = Color.rgb((rSum / count).toInt(), (gSum / count).toInt(), (bSum / count).toInt())
        val hsv = FloatArray(3)
        Color.colorToHSV(avg, hsv)
        // 压低饱和度与明度，形成高级耐看的暗调氛围色（接近起点详情页底色基调）
        hsv[1] = (hsv[1] * 0.55f).coerceIn(0.06f, 0.42f)
        hsv[2] = (hsv[2] * 0.36f).coerceIn(0.14f, 0.28f)
        return Color.HSVToColor(hsv)
    }

    private fun boxBlur3Passes(bitmap: Bitmap, radius: Int) {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 2 || h <= 2 || radius <= 0) return
        val src = IntArray(w * h)
        val tmp = IntArray(w * h)
        bitmap.getPixels(src, 0, w, 0, 0, w, h)
        repeat(3) {
            boxBlurHorizontal(src, tmp, w, h, radius)
            boxBlurVertical(tmp, src, w, h, radius)
        }
        bitmap.setPixels(src, 0, w, 0, 0, w, h)
    }

    private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (k in -r..r) {
                val c = src[row + k.coerceIn(0, w - 1)]
                rSum += (c ushr 16) and 0xFF
                gSum += (c ushr 8) and 0xFF
                bSum += c and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val outC = src[row + (x - r).coerceIn(0, w - 1)]
                val inC = src[row + (x + r + 1).coerceIn(0, w - 1)]
                rSum += ((inC ushr 16) and 0xFF) - ((outC ushr 16) and 0xFF)
                gSum += ((inC ushr 8) and 0xFF) - ((outC ushr 8) and 0xFF)
                bSum += (inC and 0xFF) - (outC and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (x in 0 until w) {
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (k in -r..r) {
                val c = src[k.coerceIn(0, h - 1) * w + x]
                rSum += (c ushr 16) and 0xFF
                gSum += (c ushr 8) and 0xFF
                bSum += c and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val outC = src[(y - r).coerceIn(0, h - 1) * w + x]
                val inC = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                rSum += ((inC ushr 16) and 0xFF) - ((outC ushr 16) and 0xFF)
                gSum += ((inC ushr 8) and 0xFF) - ((outC ushr 8) and 0xFF)
                bSum += (inC and 0xFF) - (outC and 0xFF)
            }
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}
