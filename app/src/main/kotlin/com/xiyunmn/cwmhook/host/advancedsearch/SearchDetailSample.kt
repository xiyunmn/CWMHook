package com.xiyunmn.cwmhook.host.advancedsearch

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchTag
import com.xiyunmn.cwmhook.feature.advancedsearch.TagEvidence
import com.xiyunmn.cwmhook.feature.advancedsearch.TagSource
import com.xiyunmn.cwmhook.feature.advancedsearch.TagType
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL

/**
 * 用户从搜索结果打开一本书后，观察同一任务内的详情和作品印象页，直到返回搜索窗口。
 * 两个页面都只读取宿主已经加载的数据，按 Intent 和页面实际持有的书籍 ID 双重核对。
 */
internal class SearchDetailSample(loader: ClassLoader) : Application.ActivityLifecycleCallbacks {
    private val detail = loader.loadClass(CiweiMaoClasses.BOOK_DETAIL_ACTIVITY)
    private val info = detail.getDeclaredField("bookInfo").apply { isAccessible = true }
    private val id = info.type.getMethod("getBook_id")
    private val tagText = info.type.getMethod("getTag")
    private val tags = info.type.getMethod("getTag_list")
    private val impressions = info.type.getMethod("getImpression_list")
    private val showImpressions = info.type.getMethod("getShow_impression_list")
    private val glory = info.type.getMethod("getGlory_tag")
    private val honors = info.type.getMethod("getGlory_tag_list")
    private val tag = loader.loadClass("$NOVEL.activity.booktag.task.TagNewData")
    private val name = tag.getMethod("getTag_name")
    private val type = tag.getMethod("getTag_type")
    private val honor = loader.loadClass("$NOVEL.task.data.bookshelf.Glory_tag")
    private val earned = honor.getMethod("getIs_got")
    private val honorName = honor.getMethod("getTag_name")

    // 371 的 BookTagActivity 用 impression_only=1 查询，把 book_tag_list 加到 list。
    private class ImpressionPage(loader: ClassLoader) {
        val activityClass = loader.loadClass("$NOVEL.activity.booktag.BookTagActivity")
        val bookId = activityClass.getDeclaredField("bookid").apply { isAccessible = true }
        val list = activityClass.getDeclaredField("list").apply { isAccessible = true }
    }

    private val impressionPage = runCatching { ImpressionPage(loader) }.getOrNull()
    private val delivered = mutableSetOf<TagEvidence>()
    private var owner: Activity? = null
    private var expected: String? = null
    private var receive: ((Set<TagEvidence>) -> Unit)? = null

    fun watch(activity: Activity, bookId: String, callback: (Set<TagEvidence>) -> Unit) {
        close()
        owner = activity
        expected = bookId
        receive = callback
        activity.application.registerActivityLifecycleCallbacks(this)
    }

    fun close() {
        owner?.application?.unregisterActivityLifecycleCallbacks(this)
        owner = null
        expected = null
        receive = null
        delivered.clear()
    }

    override fun onActivityPaused(activity: Activity) {
        val callback = receive ?: return
        val bookId = expected ?: return
        val page = impressionPage
        if (activity.javaClass != detail && activity.javaClass != page?.activityClass) return
        if (activity.taskId != owner?.taskId) return
        val evidence = runCatching {
            if (activity.javaClass == detail) {
                if (activity.intent?.getStringExtra("book_id") != bookId) return
                val book = info.get(activity) ?: return
                if (id.invoke(book) != bookId) return
                read(book)
            } else {
                if (activity.intent?.getStringExtra("bookid") != bookId) return
                if (page == null || page.bookId.get(activity) != bookId) return
                setOfNotNull(readList(page.list.get(activity), TagSource.IMPRESSION))
            }
        }.getOrNull() ?: return
        // 从详情进入作品印象也会暂停详情，继续使用同一个观察器收集后续补证。
        val added = evidence.filterTo(linkedSetOf(), delivered::add)
        if (added.isNotEmpty()) callback(added)
    }

    private fun read(book: Any): Set<TagEvidence> = buildSet {
        SearchResponse.textEvidence(tagText.invoke(book) as? String)?.let(::add)
        readList(tags.invoke(book), TagSource.STANDARD)?.let(::add)
        if (showImpressions.invoke(book) == 1) {
            readList(impressions.invoke(book), TagSource.IMPRESSION)?.let(::add)
        }
        readList(honors.invoke(book), TagSource.HONOR)?.let(::add)
        glory.invoke(book)?.let { badge ->
            readList(listOf(badge), TagSource.HONOR)?.let(::add)
        }
    }

    private fun readList(value: Any?, source: TagSource): TagEvidence? {
        val list = value as? List<*> ?: return null
        val names = list.mapNotNullTo(linkedSetOf()) { item ->
            runCatching { readTag(item, source) }.getOrNull()
        }
        // 详情请求失败时宿主会回填缓存，印象页也没有全集保证。只采信明确出现的标签。
        return if (names.isEmpty()) null else TagEvidence(source, names, complete = false)
    }

    private fun readTag(item: Any?, source: TagSource): SearchTag? {
        if (item == null) return null
        if (source == TagSource.HONOR) {
            if (earned.invoke(item) != 1) return null
            val label = SearchResponse.tagName(honorName.invoke(item) as? String) ?: return null
            return SearchTag(label, TagType.HONOR)
        }
        val label = SearchResponse.tagName(name.invoke(item) as? String) ?: return null
        val kind = if (source == TagSource.IMPRESSION) TagType.IMPRESSION
            else SearchResponse.tagType(type.invoke(item) as? String)
        return SearchTag(label, kind)
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity === owner) close()
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (activity === owner) close()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
