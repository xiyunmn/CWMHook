package com.xiyunmn.cwmhook.host.bookshelf

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import android.view.View
import android.widget.ImageView
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.io.File
import java.lang.reflect.Modifier
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** 复用 371 宿主的 Glide 实例。控件绑定在主线程，原文件读取在工作线程。 */
internal class ShelfCoverLoader(loader: ClassLoader) {
    private class Host(loader: ClassLoader) {
        val load = Class.forName("com.kuangxiangciweimao.novel.utils.img.IMageLoader", false, loader)
            .getMethod("loaderImgBook", Context::class.java, ImageView::class.java, String::class.java)
        val withContext = Class.forName("com.bumptech.glide.Glide", false, loader)
            .getMethod("with", Context::class.java)
        val clear = withContext.returnType.getMethod("clear", View::class.java)

        init {
            check(Modifier.isStatic(load.modifiers) && load.returnType == Void.TYPE)
            check(Modifier.isStatic(withContext.modifiers))
            check(!Modifier.isStatic(clear.modifiers) && clear.returnType == Void.TYPE)
        }
    }

    private val host = runCatching { Host(loader) }.onFailure { report("resolve", it) }.getOrNull()

    fun bind(view: ImageView, url: String?) {
        val api = host
        val activity = view.context.activity()
        val cover = url?.trim()
        if (api == null || cover.isNullOrEmpty() || activity == null || activity.isDestroyed || activity.isFinishing) {
            clear(view)
            return
        }
        // into(ImageView) cancels a different request on this view and reuses an equivalent one.
        runCatching { api.load.invoke(null, activity, view, cover) }.onFailure {
            clear(view)
            report("bind", it)
        }
    }

    /** 371 的 loaderImgBook 会按原格式交付动图。媒体卡片需要独立于 Activity 的静态帧。 */
    fun bindMediaCover(view: ImageView, url: String?) {
        val api = host ?: return
        val cover = url?.trim()?.takeIf(String::isNotEmpty) ?: return
        val context = view.context.applicationContext
        runCatching {
            val type = context.classLoader.loadClass(CiweiMaoClasses.SETTINGS_MY)
            val settings = type.getMethod("getInstance").invoke(null)
            if (type.getMethod("isShowPic", Context::class.java).invoke(settings, context) != true) return
            val manager = api.withContext.invoke(null, context)
            val asBitmap = api.withContext.returnType.getMethod("asBitmap")
            val builder = asBitmap.invoke(manager)
            val request = asBitmap.returnType.getMethod("load", String::class.java).invoke(builder, cover)
            asBitmap.returnType.getMethod("into", ImageView::class.java).invoke(request, view)
        }.onFailure { report("media", it) }
    }

    /** 用户主动查看封面时读取 Glide 的原始缓存文件，避开 ImageView 缩放、角标和重编码。 */
    fun originalBytes(context: Context, url: String): ByteArray {
        val api = checkNotNull(host)
        val manager = api.withContext.invoke(null, context.applicationContext)
        val download = api.withContext.returnType.getMethod("downloadOnly")
        val builder = download.returnType
        val request = builder.getMethod("load", String::class.java).invoke(download.invoke(manager), url)
        val targetType = context.classLoader.loadClass("com.bumptech.glide.request.target.Target")
        val release = api.withContext.returnType.getMethod("clear", targetType)
        val target = builder.getMethod("submit").invoke(request) as Future<*>
        try {
            val file = target.get(30, TimeUnit.SECONDS) as File
            check(file.length() in 1L..(32L * 1024 * 1024))
            return file.readBytes()
        } finally {
            if (!target.isDone) target.cancel(true)
            release.invoke(manager, target)
        }
    }

    fun clear(view: ImageView) {
        host?.let { api ->
            // RequestManager delegates to the owning manager even after the row has detached.
            runCatching {
                val manager = api.withContext.invoke(null, view.context.applicationContext)
                api.clear.invoke(manager, view)
            }.onFailure { report("clear", it) }
        }
        view.setImageDrawable(null)
    }

    // The native loader silently skips non-Activity contexts, including theme wrappers.
    private fun Context.activity(): Activity? {
        var current = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            val base = current.baseContext ?: return null
            if (base === current) return null
            current = base
        }
        return null
    }

    private fun report(operation: String, error: Throwable) {
        val reason = (error.cause ?: error).javaClass.simpleName
        ModuleFileLogger.throttled("shelf-cover-$operation", 60_000L, Log.WARN,
            "CWMHook.ShelfSearch", "Host cover $operation failed: $reason")
    }
}
