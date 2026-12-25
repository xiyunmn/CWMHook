package com.xiyunmn.cwmhook.feature.bookdetail

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.xiyunmn.cwmhook.host.bookdetail.BookCoverHost
import com.xiyunmn.cwmhook.host.bookshelf.ShelfCoverLoader
import java.io.File
import java.nio.ByteBuffer

/** 缩放只影响预览，保存时直接写入下载的原始字节。 */
internal class OriginalCover private constructor(
    val preview: Drawable,
    private val bytes: ByteArray,
    private val mime: String,
) {
    companion object {
        fun load(context: Context, source: BookCoverHost.Original): OriginalCover {
            val bytes = ShelfCoverLoader(context.classLoader).originalBytes(context, source.url)
            var mime = ""
            val sourceData = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            val preview = ImageDecoder.decodeDrawable(sourceData) { decoder, info, _ ->
                mime = info.mimeType
                val size = info.size
                val longest = maxOf(size.width, size.height)
                if (longest > 4096) {
                    val ratio = 4096f / longest
                    decoder.setTargetSize(
                        (size.width * ratio).toInt().coerceAtLeast(1),
                        (size.height * ratio).toInt().coerceAtLeast(1),
                    )
                }
            }
            return OriginalCover(preview, bytes, mime)
        }
    }

    @Suppress("DEPRECATION")
    fun save(context: Context, bookId: String) {
        val extension = checkNotNull(MimeTypeMap.getSingleton().getExtensionFromMimeType(mime))
        val filename = "book_cover_${bookId}_${System.currentTimeMillis()}.$extension"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/CWMHook")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            } else {
                val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "CWMHook")
                check(folder.isDirectory || folder.mkdirs())
                put(MediaStore.Images.Media.DATA, File(folder, filename).absolutePath)
            }
        }
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        var published = false
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
            if (Build.VERSION.SDK_INT >= 29) {
                val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                check(resolver.update(uri, ready, null, null) == 1)
            }
            published = true
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
    }
}
