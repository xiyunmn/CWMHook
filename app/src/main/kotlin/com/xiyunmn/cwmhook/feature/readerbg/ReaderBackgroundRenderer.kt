package com.xiyunmn.cwmhook.feature.readerbg

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgScaleMode
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 屏幕级单槽位背景位图缓存：
 * 支持等比填满 / 纸纹平铺 + 可选柔焦模糊（blurRadius 0..18）+ 遮罩透明度，
 * 同时服务翻页模式与连续滚动模式，退役立即回收。
 */
internal object ReaderBackgroundRenderer {
    private const val TAG = "CWMHook.ReaderBg"

    private data class CacheKey(
        val path: String,
        val width: Int,
        val height: Int,
        val scaleMode: ReaderBgScaleMode,
        val overlayColor: Int,
        val overlayAlpha: Int,
        val blurRadius: Int,
    )

    private val lock = Any()
    private var cachedKey: CacheKey? = null
    private var cachedBitmap: Bitmap? = null

    fun resolveBitmap(preset: ReaderBgPreset, width: Int, height: Int): Bitmap? {
        if (preset.type != ReaderBgType.IMAGE || width <= 0 || height <= 0) return null
        val path = preset.imagePath?.takeIf { it.isNotBlank() } ?: return null
        val key = CacheKey(
            path, width, height, preset.scaleMode,
            preset.overlayColor, preset.overlayAlpha, preset.blurRadius.coerceIn(0, 18),
        )
        synchronized(lock) {
            val existing = cachedBitmap
            if (cachedKey == key && existing != null && !existing.isRecycled) {
                return existing
            }
        }
        val built = renderFresh(key) ?: return null
        synchronized(lock) {
            cachedBitmap?.takeIf { !it.isRecycled && it !== built }?.recycle()
            cachedKey = key
            cachedBitmap = built
        }
        return built
    }

    fun representativeColor(preset: ReaderBgPreset): Int {
        if (preset.type == ReaderBgType.COLOR) return preset.backgroundColor
        val a = (preset.overlayAlpha.coerceIn(0, 255)) / 255f
        val inv = 1f - a
        return Color.rgb(
            (inv * Color.red(preset.backgroundColor) + a * Color.red(preset.overlayColor)).roundToInt().coerceIn(0, 255),
            (inv * Color.green(preset.backgroundColor) + a * Color.green(preset.overlayColor)).roundToInt().coerceIn(0, 255),
            (inv * Color.blue(preset.backgroundColor) + a * Color.blue(preset.overlayColor)).roundToInt().coerceIn(0, 255),
        )
    }

    fun decodeThumbnail(path: String?, maxSidePx: Int, blurRadius: Int = 0): Bitmap? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!file.isFile) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSidePx) sample *= 2
            val bmp = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }) ?: return null
            if (blurRadius > 0) {
                val mutable = bmp.copy(Bitmap.Config.ARGB_8888, true)
                bmp.recycle()
                boxBlur2Passes(mutable, (blurRadius / 2).coerceIn(1, 8))
                mutable
            } else bmp
        }.getOrNull()
    }

    fun clear() {
        synchronized(lock) {
            cachedBitmap?.takeIf { !it.isRecycled }?.recycle()
            cachedBitmap = null
            cachedKey = null
        }
    }

    private fun renderFresh(key: CacheKey): Bitmap? {
        val file = File(key.path)
        if (!file.isFile) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(key.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val maxTarget = max(key.width, key.height)
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxTarget) sample *= 2
            val decoded = BitmapFactory.decodeFile(key.path, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }) ?: return null

            val out = Bitmap.createBitmap(key.width, key.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            try {
                if (key.blurRadius > 0) {
                    // 降采样到 220px 宽做两遍分离盒式模糊再平滑放大，耗时 < 2ms 且无色带
                    val sw = 220.coerceAtMost(key.width).coerceAtLeast(64)
                    val sh = ((sw.toFloat() * key.height) / key.width).roundToInt().coerceIn(64, 420)
                    val small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
                    val sc = Canvas(small)
                    drawScaled(sc, decoded, sw, sh, key.scaleMode, paint)
                    boxBlur2Passes(small, (key.blurRadius * sw / 220f).roundToInt().coerceIn(1, 14))
                    canvas.drawBitmap(small, null, Rect(0, 0, key.width, key.height), paint)
                    small.recycle()
                } else {
                    drawScaled(canvas, decoded, key.width, key.height, key.scaleMode, paint)
                }
            } finally {
                decoded.recycle()
            }

            if (key.overlayAlpha > 0) {
                canvas.drawColor(
                    Color.argb(
                        key.overlayAlpha.coerceIn(0, 240),
                        Color.red(key.overlayColor),
                        Color.green(key.overlayColor),
                        Color.blue(key.overlayColor),
                    ),
                )
            }
            out
        }.onFailure {
            ModuleFileLogger.w(TAG, "Cannot render background bitmap ${key.path}", it)
        }.getOrNull()
    }

    private fun drawScaled(
        canvas: Canvas,
        decoded: Bitmap,
        dstW: Int,
        dstH: Int,
        scaleMode: ReaderBgScaleMode,
        paint: Paint,
    ) {
        when (scaleMode) {
            ReaderBgScaleMode.CROP -> {
                val srcW = decoded.width.toFloat()
                val srcH = decoded.height.toFloat()
                val targetRatio = dstW.toFloat() / dstH.toFloat()
                val srcRatio = srcW / srcH
                val srcRect = if (srcRatio > targetRatio) {
                    val cropW = (srcH * targetRatio).roundToInt().coerceIn(1, decoded.width)
                    val left = ((decoded.width - cropW) / 2).coerceAtLeast(0)
                    Rect(left, 0, left + cropW, decoded.height)
                } else {
                    val cropH = (srcW / targetRatio).roundToInt().coerceIn(1, decoded.height)
                    val top = ((decoded.height - cropH) / 2).coerceAtLeast(0)
                    Rect(0, top, decoded.width, top + cropH)
                }
                canvas.drawBitmap(decoded, srcRect, Rect(0, 0, dstW, dstH), paint)
            }
            ReaderBgScaleMode.TILE -> {
                val shader = BitmapShader(decoded, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                val m = Matrix()
                val scale = (dstW.toFloat() / (decoded.width * 2f)).coerceIn(0.35f, 1.5f)
                m.setScale(scale, scale)
                shader.setLocalMatrix(m)
                paint.shader = shader
                canvas.drawRect(0f, 0f, dstW.toFloat(), dstH.toFloat(), paint)
                paint.shader = null
            }
        }
    }

    private fun boxBlur2Passes(bitmap: Bitmap, radius: Int) {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 2 || h <= 2 || radius <= 0) return
        val src = IntArray(w * h)
        val tmp = IntArray(w * h)
        bitmap.getPixels(src, 0, w, 0, 0, w, h)
        repeat(2) {
            blurH(src, tmp, w, h, radius)
            blurV(tmp, src, w, h, radius)
        }
        bitmap.setPixels(src, 0, w, 0, 0, w, h)
    }

    private fun blurH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var rS = 0; var gS = 0; var bS = 0
            for (k in -r..r) {
                val c = src[row + k.coerceIn(0, w - 1)]
                rS += (c ushr 16) and 0xFF; gS += (c ushr 8) and 0xFF; bS += c and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = (0xFF shl 24) or ((rS / div) shl 16) or ((gS / div) shl 8) or (bS / div)
                val o = src[row + (x - r).coerceIn(0, w - 1)]
                val n = src[row + (x + r + 1).coerceIn(0, w - 1)]
                rS += ((n ushr 16) and 0xFF) - ((o ushr 16) and 0xFF)
                gS += ((n ushr 8) and 0xFF) - ((o ushr 8) and 0xFF)
                bS += (n and 0xFF) - (o and 0xFF)
            }
        }
    }

    private fun blurV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (x in 0 until w) {
            var rS = 0; var gS = 0; var bS = 0
            for (k in -r..r) {
                val c = src[k.coerceIn(0, h - 1) * w + x]
                rS += (c ushr 16) and 0xFF; gS += (c ushr 8) and 0xFF; bS += c and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = (0xFF shl 24) or ((rS / div) shl 16) or ((gS / div) shl 8) or (bS / div)
                val o = src[(y - r).coerceIn(0, h - 1) * w + x]
                val n = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                rS += ((n ushr 16) and 0xFF) - ((o ushr 16) and 0xFF)
                gS += ((n ushr 8) and 0xFF) - ((o ushr 8) and 0xFF)
                bS += (n and 0xFF) - (o and 0xFF)
            }
        }
    }
}
