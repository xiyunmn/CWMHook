package com.xiyunmn.cwmhook.feature.readerbg

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 屏幕级单槽位背景位图缓存：
 * 支持等比裁剪 + 可选柔焦模糊（blurRadius 0..18）+ 遮罩透明度，
 * 已发布的位图可能仍被页面和显示列表引用，替换时只释放缓存的强引用。
 */
internal object ReaderBackgroundRenderer {
    private const val TAG = "CWMHook.ReaderBg"

    private data class CacheKey(
        val path: String,
        val width: Int,
        val height: Int,
        val overlayColor: Int,
        val overlayAlpha: Int,
        val blurRadius: Int,
        val zoom: Int,
        val offsetX: Int,
        val offsetY: Int,
        val rotationDegrees: Int,
        val mirrored: Boolean,
    )

    private fun ReaderBgPreset.key(width: Int, height: Int): CacheKey? {
        if (type != ReaderBgType.IMAGE || width <= 0 || height <= 0) return null
        val path = imagePath?.takeIf { it.isNotBlank() } ?: return null
        return CacheKey(path, width, height, overlayColor, overlayAlpha,
            blurRadius.coerceIn(0, 18), zoom.coerceIn(100, 300), offsetX, offsetY, rotationDegrees, mirrored)
    }

    private val lock = Any()
    private var cachedKey: CacheKey? = null
    private var cachedBitmap: Bitmap? = null

    fun resolveBitmap(preset: ReaderBgPreset, width: Int, height: Int): Bitmap? {
        val key = preset.key(width, height) ?: return null
        synchronized(lock) {
            val existing = cachedBitmap
            if (cachedKey == key && existing != null && !existing.isRecycled) {
                return existing
            }
        }
        val built = renderFresh(key) ?: return null
        synchronized(lock) {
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

    private val main = Handler(Looper.getMainLooper())
    private val previews = ThreadPoolExecutor(
        0, 1, 5, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { task -> Thread(task, "CWMHook-BackgroundPreview") }

    // 只缓存小尺寸图。原图路径由导入器唯一生成，日夜、角度和裁剪参数各自参与成图缓存。
    private class BitmapCache<K : Any>(mib: Int) : LruCache<K, Bitmap>(mib * 1024 * 1024) {
        override fun sizeOf(key: K, value: Bitmap) = value.allocationByteCount
    }
    private val sources = BitmapCache<String>(8)
    private val previewFrames = BitmapCache<CacheKey>(6)

    private fun rememberSource(path: String, decoded: Bitmap): Bitmap {
        sources.get(path)?.let { return it }
        val ratio = min(1f, 896f / max(decoded.width, decoded.height))
        val small = Bitmap.createScaledBitmap(
            decoded, (decoded.width * ratio).roundToInt().coerceAtLeast(1),
            (decoded.height * ratio).roundToInt().coerceAtLeast(1), true,
        )
        sources.put(path, small)
        return small
    }

    fun warmPreview(path: String): Bitmap? {
        sources.get(path)?.let { return it }
        return runCatching {
            val decoded = decode(path, 896) ?: return null
            val source = rememberSource(path, decoded)
            if (source !== decoded) decoded.recycle()
            source
        }.getOrNull()
    }

    fun prepareThumbnail(preset: ReaderBgPreset, width: Int, height: Int) {
        val key = previewKey(preset, width, height, thumbnail = true) ?: return
        if (previewFrames.get(key) != null) return
        previewTask({ thumbnail(key) }) {}
    }

    private fun previewKey(preset: ReaderBgPreset, width: Int, height: Int, thumbnail: Boolean): CacheKey? {
        val limit = if (thumbnail && preset.blurRadius > 0) 160f else 640f
        val ratio = min(1f, limit / max(width, height))
        return preset.key((width * ratio).roundToInt(), (height * ratio).roundToInt())
    }

    private fun thumbnail(key: CacheKey): Bitmap? {
        previewFrames.get(key)?.let { return it }
        val raw = warmPreview(key.path) ?: return null
        return render(key, raw).also {
            it.prepareToDraw()
            previewFrames.put(key, it)
        }
    }

    fun reusePreview(path: String, savedPath: String) {
        sources.get(path)?.let { sources.put(savedPath, it) }
    }

    private fun previewTask(work: () -> Bitmap?, deliver: (Bitmap?) -> Unit) {
        if (!ModuleLifetime.beginTask()) return
        try {
            previews.execute {
                var posted = false
                try {
                    val image = runCatching(work).onFailure {
                        ModuleFileLogger.w(TAG, "Cannot render background preview", it)
                    }.getOrNull()
                    posted = main.post {
                        try {
                            deliver(image)
                        } finally {
                            ModuleLifetime.finishTask()
                        }
                    }
                } finally {
                    if (!posted) ModuleLifetime.finishTask()
                }
            }
        } catch (failure: RuntimeException) {
            ModuleLifetime.finishTask()
            ModuleFileLogger.w(TAG, "Cannot start background preview", failure)
        }
    }

    fun loadSource(path: String, deliver: (Bitmap?) -> Unit) {
        val source = sources.get(path)
        if (source != null) deliver(source) else previewTask({ warmPreview(path) }, deliver)
    }

    fun bindPreview(view: ImageView, preset: ReaderBgPreset, windowSize: Point? = null) {
        val binding = view.tag as? PreviewBinding ?: PreviewBinding(view).also {
            view.tag = it
            view.addOnLayoutChangeListener(it)
            view.addOnAttachStateChangeListener(it)
        }
        binding.windowSize = windowSize
        binding.bind(preset)
    }

    /** 手势、色调、缩放直接绘制缓存图。柔焦在后台完成，交付前保留上一帧。 */
    private class PreviewDrawable(private val source: Bitmap, private val key: CacheKey) : Drawable() {
        private val transform = ReaderImageTransform()
        private val frame = RectF()

        override fun getIntrinsicWidth() = key.width
        override fun getIntrinsicHeight() = key.height

        override fun draw(canvas: Canvas) {
            if (bounds.isEmpty) return
            frame.set(bounds)
            val save = canvas.save()
            canvas.clipRect(bounds)
            transform.draw(canvas, source, frame, key.zoom, key.offsetX, key.offsetY,
                key.rotationDegrees, key.mirrored)
            drawOverlay(canvas, key)
            canvas.restoreToCount(save)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private class PreviewBinding(private val view: ImageView) : View.OnLayoutChangeListener,
        View.OnAttachStateChangeListener, Runnable {
        var windowSize: Point? = null
        private lateinit var preset: ReaderBgPreset
        private var request: CacheKey? = null
        private var displayed: CacheKey? = null
        private var running = false

        fun bind(value: ReaderBgPreset) {
            preset = value
            if (view.width == 0 || view.height == 0) return
            val width = windowSize?.x ?: view.width
            val height = windowSize?.y ?: view.height
            val key = previewKey(value, width, height, thumbnail = windowSize == null)
            request = key
            view.removeCallbacks(this)
            if (key == displayed) return
            if (key == null) {
                displayed = null
                view.setImageDrawable(null)
                return
            }
            previewFrames.get(key)?.let {
                view.setImageBitmap(it)
                displayed = key
                return
            }
            // 速选条的多个缩略图会在弹窗入场时一起布局。即使已缓存原图，裁剪、模糊和遮罩也交给预览线程。
            if (windowSize == null) {
                if (view.isAttachedToWindow && !running) view.postOnAnimation(this)
                return
            }
            // 当前阅读图包含最终柔焦和遮罩，切入编辑样张时可直接取用。
            if (key.blurRadius > 0) {
                val frame = synchronized(lock) {
                    val active = cachedKey
                    if (active != null && active.copy(width = key.width, height = key.height) == key) cachedBitmap else null
                }
                if (frame != null) {
                    view.setImageBitmap(frame)
                    displayed = key
                    return
                }
            }
            val source = sources.get(key.path)
            if (source != null && key.blurRadius > 0 && displayed == null) {
                // 首帧也要带柔焦，直接展示原图再换成模糊图会造成一次明显的锐度跳变。
                val scale = min(1f, 160f / max(key.width, key.height))
                val first = key.copy(
                    width = (key.width * scale).roundToInt().coerceAtLeast(1),
                    height = (key.height * scale).roundToInt().coerceAtLeast(1),
                )
                val frame = previewFrames.get(first) ?: render(first, source).also { previewFrames.put(first, it) }
                view.setImageBitmap(frame)
                displayed = first
                if (first == key) return
            }
            if (source != null && key.blurRadius == 0) {
                view.setImageDrawable(PreviewDrawable(source, key))
                displayed = key
                return
            }
            if (view.isAttachedToWindow && !running) view.postOnAnimation(this)
        }

        override fun onLayoutChange(
            v: View, left: Int, top: Int, right: Int, bottom: Int,
            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
        ) = bind(preset)

        override fun onViewAttachedToWindow(v: View) = bind(preset)
        override fun onViewDetachedFromWindow(v: View) { view.removeCallbacks(this) }

        override fun run() {
            val key = request ?: return
            if (running || !view.isAttachedToWindow || key == displayed) return
            running = true
            val direct = windowSize != null && key.blurRadius == 0
            previewTask({
                if (direct) warmPreview(key.path) else thumbnail(key)
            }) { bitmap ->
                running = false
                if (!view.isAttachedToWindow) return@previewTask
                if (key != request) {
                    bind(preset)
                } else if (bitmap != null) {
                    if (direct) view.setImageDrawable(PreviewDrawable(bitmap, key))
                    else view.setImageBitmap(bitmap)
                    displayed = key
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            cachedBitmap = null
            cachedKey = null
        }
    }

    fun release() {
        clear()
        sources.evictAll()
        previewFrames.evictAll()
    }

    private fun decode(path: String, maxTarget: Int): Bitmap? {
        if (!File(path).isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxTarget) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    }

    private fun renderFresh(key: CacheKey): Bitmap? = runCatching {
        if (key.blurRadius > 0) sources.get(key.path)?.let { return render(key, it) }
        val target = if (key.blurRadius > 0) 896 else max(key.width, key.height)
        val decoded = decode(key.path, target) ?: return null
        val source = rememberSource(key.path, decoded)
        try {
            render(key, decoded)
        } finally {
            if (source !== decoded) decoded.recycle()
        }
    }.onFailure {
        ModuleFileLogger.w(TAG, "Cannot render reader background", it)
    }.getOrNull()

    private fun render(key: CacheKey, decoded: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(key.width, key.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val transform = ReaderImageTransform()
        fun draw(target: Canvas) {
            val frame = RectF(0f, 0f, target.width.toFloat(), target.height.toFloat())
            transform.draw(target, decoded, frame, key.zoom, key.offsetX, key.offsetY,
                key.rotationDegrees, key.mirrored)
        }
        if (key.blurRadius > 0) {
            val scale = min(1f, 480f / max(key.width, key.height))
            val sw = (key.width * scale).roundToInt().coerceAtLeast(1)
            val sh = (key.height * scale).roundToInt().coerceAtLeast(1)
            val small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
            try {
                draw(Canvas(small))
                boxBlur2Passes(small, (key.blurRadius * max(sw, sh) / 480f).roundToInt().coerceAtLeast(1))
                canvas.drawBitmap(small, null, Rect(0, 0, key.width, key.height), Paint(Paint.FILTER_BITMAP_FLAG))
            } finally {
                small.recycle()
            }
        } else {
            draw(canvas)
        }
        drawOverlay(canvas, key)
        return out
    }

    private fun drawOverlay(canvas: Canvas, key: CacheKey) {
        if (key.overlayAlpha > 0) {
            canvas.drawColor((key.overlayColor and 0xFFFFFF) or (key.overlayAlpha.coerceIn(0, 225) shl 24))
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
