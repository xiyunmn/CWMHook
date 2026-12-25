package com.xiyunmn.cwmhook.host.bookdetail

import android.app.Activity
import android.net.Uri
import android.view.View
import com.xiyunmn.cwmhook.host.CiweiMaoClasses

/** 371 的 picImg 是封面容器，photoIv 是铺满顶部的背景图。 */
internal class BookCoverHost(detail: Class<*>) {
    private val top = detail.getDeclaredField("bookInfoTop").apply {
        check(type.name == CiweiMaoClasses.BOOK_INFO_TOP_LAYOUT)
        isAccessible = true
    }
    private val picture = top.type.getDeclaredField("picImg").apply {
        check(View::class.java.isAssignableFrom(type))
        isAccessible = true
    }
    private val info = top.type.getDeclaredField("bookInfo").apply { isAccessible = true }
    private val id = info.type.getMethod("getBook_id")
    private val cover = info.type.getMethod("getCover")

    class Original(val bookId: String, val url: String)

    fun target(activity: Activity): View? {
        val header = top.get(activity) ?: return null
        return picture.get(header) as? View
    }

    // 详情页可能换书或先展示缓存。点击时从同一张封面的当前绑定读取 ID 和地址。
    fun original(activity: Activity, target: View): Original? {
        val header = top.get(activity) ?: return null
        if (picture.get(header) !== target) return null
        val book = info.get(header) ?: return null
        val bookId = (id.invoke(book) as? String)?.trim()?.takeIf { it.toLongOrNull() != null } ?: return null
        val url = (cover.invoke(book) as? String)?.trim() ?: return null
        val uri = Uri.parse(url)
        if (uri.scheme !in listOf("https", "http") || uri.host.isNullOrBlank()) return null
        return Original(bookId, url)
    }
}
