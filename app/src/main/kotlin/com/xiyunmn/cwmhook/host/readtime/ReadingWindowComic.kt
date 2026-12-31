package com.xiyunmn.cwmhook.host.readtime

import android.app.Activity
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupWindow
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.listening.readerField

internal class ReadingWindowComic(loader: ClassLoader) : ReadingWindowHost(
    loader, "$NOVEL.activity.bookshelf.reader.comic.ComicReadActivity", "guideImg", "sendDanmuLay",
) {
    override val changes = listOf(type.getDeclaredMethod("showDanmulist"), type.getDeclaredMethod("danmulistDismiss"))
    private val comments = type.readerField("danmuListPop")
    private val images = type.readerField("imgList")
    private val list = type.readerField("lv")
    private val pager = type.readerField("mViewpager")
    private val adapter = type.readerField("pagerAdapter")
    private val current = adapter.type.getMethod("getCurrentView")
    private val currentIndex = pager.type.getMethod("getCurrentItem")
    private val data = loader.loadClass("$NOVEL.activity.bookshelf.reader.comic.data.ImageData")
    private val access = data.getMethod("getAuth")
    private val book = data.getMethod("getBook_id")
    private val request = loader.loadClass("com.bumptech.glide.request.Request")
    private val complete = request.getMethod("isComplete")
    private val target = loader.loadClass("com.bumptech.glide.request.target.ImageViewTarget")
    private val view = target.getMethod("getView")
    val imageReady = target.getDeclaredMethod(
        "onResourceReady", Any::class.java, loader.loadClass("com.bumptech.glide.request.transition.Transition"),
    )
    val pageChanged = adapter.type.getDeclaredMethod("setPrimaryItem", ViewGroup::class.java, Integer.TYPE, Any::class.java)

    fun delivered(target: Any?) = view.invoke(target) as? ImageView
    override fun bind(activity: Activity) = Comic(activity)

    inner class Comic(owner: Activity) : Body(owner) {
        private fun resource(name: String, type: String = "id"): Int =
            owner.resources.getIdentifier(name, type, NOVEL).also { check(it != 0) }

        private val rowImage = resource("pv_comic")
        private val pageImage = resource("pv_comic1")
        private val requestTag = resource("glide_custom_view_target_tag")
        private val placeholder = (owner.getDrawable(resource("comic_default", "drawable")) as BitmapDrawable).bitmap

        override fun popup() = (comments.get(owner) as? PopupWindow)?.takeIf { it.isShowing }?.contentView

        fun owns(image: ImageView) = (image.id == rowImage || image.id == pageImage) &&
            image.rootView === owner.window.decorView

        override fun readable(id: String): Boolean {
            val items = images.get(owner) as? List<*> ?: return false
            val pages = pager.get(owner) as ViewGroup
            if (pages.isShown) {
                track(pages)
                val page = current.invoke(adapter.get(owner) ?: return false) as? View ?: return false
                val index = currentIndex.invoke(pages) as Int
                if (page.parent !== pages || page.tag != index || !allowed(items.getOrNull(index), id)) return false
                return loaded(page.findViewById<ImageView>(pageImage))
            }

            val rows = list.get(owner) as ViewGroup
            if (!rows.isShown) return false
            track(rows)
            for (i in 0 until rows.childCount) {
                val row = rows.getChildAt(i)
                if (row.bottom <= rows.paddingTop || row.top >= rows.height - rows.paddingBottom) continue
                if (!allowed(items.getOrNull(positionOf(rows, row)), id)) continue
                if (loaded(row.findViewById<ImageView>(rowImage))) return true
            }
            return false
        }

        private fun allowed(item: Any?, id: String) =
            item != null && access.invoke(item) == "1" && book.invoke(item) == id

        // 两种布局都带占位图。列表回收时只重设图片，旧的 Glide 完成标记可能仍留在控件上。
        private fun loaded(image: ImageView?): Boolean {
            if (image == null || !image.visibleOnScreen()) return false
            val drawable = image.drawable ?: return false
            if ((drawable as? BitmapDrawable)?.bitmap === placeholder) return false
            val tag = image.getTag(requestTag)
            return request.isInstance(tag) && complete.invoke(tag) == true
        }
    }
}
