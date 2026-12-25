package com.xiyunmn.cwmhook.host.advancedsearch

import android.app.Activity
import android.content.Intent
import android.widget.TextView
import com.xiyunmn.cwmhook.feature.advancedsearch.AdvancedSearchQuery
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchCategory
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchOrder
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchTag
import com.xiyunmn.cwmhook.feature.advancedsearch.TagType
import com.xiyunmn.cwmhook.feature.advancedsearch.UpdatePreset
import com.xiyunmn.cwmhook.feature.advancedsearch.WordBand
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost
import org.json.JSONArray

internal object AdvancedSearchHost {
    const val SEARCH_HOME = "$NOVEL.activity.search.SearchActivity"
    const val SEARCH_BL = LibraryActionsHost.SEARCH_BL
    const val SEARCH_RESULT = LibraryActionsHost.SEARCH_RESULT
    const val SEARCH_FRAGMENT = "$NOVEL.activity.search.SearchBookFrag"
    const val TAG_DETAIL = LibraryActionsHost.TAG_DETAIL
    const val TAG_RANK = LibraryActionsHost.TAG_RANK

    private fun Any.field(name: String): Any? = runCatching {
        javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
    }.getOrNull()

    // 点击入口才读取当前输入和已提交的 tags。tagList 是弹窗草稿，单数 tag 可能被“更多”写成 []。
    fun initialQuery(activity: Activity, fragment: Any? = null): AdvancedSearchQuery {
        val page = activity.javaClass.name
        val source = if (page == SEARCH_BL) {
            (fragment ?: activity.field("bookFrag"))?.takeIf { it.javaClass.name == SEARCH_FRAGMENT } ?: activity
        } else activity
        val input = (activity.field(LibraryActionsHost.SEARCH_INPUT) as? TextView)?.text?.toString()
        val keyword = input ?: source.field("key") as? String ?: activity.intent?.getStringExtra("key").orEmpty()
        val tags = linkedSetOf<SearchTag>()
        fun addTag(name: String?, type: TagType = TagType.UNKNOWN) {
            val trimmed = name?.trim().orEmpty()
            if (trimmed.isNotEmpty() && trimmed != "[]") tags += SearchTag(trimmed, type)
        }
        when (page) {
            TAG_RANK -> addTag(LibraryActionsHost.tagName(activity), TagType.IMPRESSION)
            TAG_DETAIL -> {
                val type = if (activity.intent?.getStringExtra("from") == "icon") TagType.HONOR else TagType.UNKNOWN
                addTag(source.field("tagName_title") as? String ?: LibraryActionsHost.tagName(activity), type)
                (source.field("tagSelectedList") as? List<*>)?.forEach { addTag(it as? String) }
            }
            SEARCH_RESULT, SEARCH_BL -> {
                val submitted = (source.field("tags") as? String)?.let { runCatching { JSONArray(it) }.getOrNull() }
                if (submitted != null) {
                    for (index in 0 until submitted.length()) {
                        addTag(submitted.optJSONObject(index)?.opt("tag") as? String)
                    }
                } else if (page == SEARCH_BL) {
                    addTag(LibraryActionsHost.tagName(activity))
                } else {
                    addTag(activity.intent?.getStringExtra("tag"))
                }
            }
        }
        val index = source.field(if (page == TAG_DETAIL) "category_index" else "feileiIndex") as? Int
        val category = index?.takeIf { it > 0 }?.let {
            val name = (source.field("category_name") as? String)?.takeIf { name -> name.isNotBlank() }
            SearchCategory(it.toString(), name ?: "分类 $it")
        }
        val wordKey = source.field("filter_word")
        val band = WordBand.entries.find { it.key == wordKey }
        val legacyType = if (page == TAG_RANK) source.field("type") else null
        val orderKey = source.field("order")
        val timeKey = source.field("filter_uptime")
        return AdvancedSearchQuery(
            keyword = keyword.trim(),
            includeTags = tags,
            category = category,
            finished = if (legacyType == 3) true else flag(source.field("up_status")),
            paid = if (legacyType == 4) false else flag(source.field("is_paid")),
            minWords = band?.min,
            maxWords = band?.max,
            updatePreset = UpdatePreset.entries.find { it.key == timeKey } ?: UpdatePreset.ANY,
            order = if (legacyType == 2) SearchOrder.UPDATED
                else SearchOrder.entries.find { it.key == orderKey } ?: SearchOrder.DEFAULT,
        )
    }

    private fun flag(value: Any?): Boolean? = when (value) {
        "1" -> true
        "0" -> false
        else -> null
    }

    fun openBook(activity: Activity, id: String): Boolean {
        if (id.isBlank() || activity.isFinishing || activity.isDestroyed) return false
        return runCatching {
            activity.startActivity(Intent().setClassName(activity, CiweiMaoClasses.BOOK_DETAIL_ACTIVITY)
                .putExtra("book_id", id)
                .putExtra("from", "搜索结果")
                .putExtra("from_page_name", "搜索结果_作品"))
        }.isSuccess
    }

    // GetMetaData.getInstance 在冷启动时可能读 assets，放在工作线程。
    fun categories(loader: ClassLoader): List<SearchCategory> {
        val metadata = loader.loadClass("$NOVEL.task.data.meta.GetMetaData")
        val instance = metadata.getMethod("getInstance").invoke(null)
        val groups = metadata.getMethod("getCategory_list").invoke(instance) as Array<*>
        val details = groups.javaClass.componentType!!.getMethod("getCategory_detail")
        val detail = details.returnType.componentType!!
        val getIndex = detail.getMethod("getCategory_index")
        val getName = detail.getMethod("getCategory_name")
        return buildList {
            for (group in groups.filterNotNull()) {
                val entries = details.invoke(group) as? Array<*> ?: continue
                for (entry in entries.filterNotNull()) {
                    val id = getIndex.invoke(entry) as Int
                    val name = (getName.invoke(entry) as? String)?.trim().orEmpty()
                    if (id > 0 && name.isNotEmpty()) add(SearchCategory(id.toString(), name))
                }
            }
        }.distinctBy { it.id }
    }
}

internal class SearchAccount(loader: ClassLoader) {
    private val user = loader.loadClass(CiweiMaoClasses.LOGINED_USER)
    private val cached = user.getDeclaredField("loginedUser").apply { isAccessible = true }
    private val reader = user.getMethod("getReaderInfo")
    private val readerId = reader.returnType.getMethod("getReader_id")

    fun current(): String? {
        val info = reader.invoke(cached.get(null) ?: return null) ?: return null
        return (readerId.invoke(info) as? String)?.takeUnless { it.isBlank() || it == "0" }
    }
}
