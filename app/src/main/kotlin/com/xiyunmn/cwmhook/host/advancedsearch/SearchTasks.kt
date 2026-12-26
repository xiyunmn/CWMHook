package com.xiyunmn.cwmhook.host.advancedsearch

import android.content.Context
import com.xiyunmn.cwmhook.feature.advancedsearch.AdvancedSearchQuery
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchOrder
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchPath
import com.xiyunmn.cwmhook.host.HostBookTasks
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost
import org.json.JSONArray
import org.json.JSONObject

internal enum class SearchTaskKind(val className: String) {
    BOOKS(LibraryActionsHost.CATEGORY_BOOK_LIST_TASK),
    LEGACY("$NOVEL.task.task.bookcity.GetSimilarBookListTask"),
    OFFICIAL("$NOVEL.activity.booktag.task.GetAllTagTask"),
    ALL("$NOVEL.task.task.bookcity.GetTotalTagTask"),
}

internal class SearchTasks(private val loader: ClassLoader) {
    private val tasks = HostBookTasks(loader)

    fun request(context: Context, kind: SearchTaskKind, deliver: (String?) -> Unit) =
        tasks.Request(context, loader.loadClass(kind.className)) { deliver(tasks.raw(it)) }

    fun arguments(query: AdvancedSearchQuery, path: SearchPath, page: Int): Array<Any> {
        if (path.legacy) {
            val type = when {
                query.order == SearchOrder.UPDATED -> 2
                query.finished == true -> 3
                query.paid == false -> 4
                else -> 1
            }
            return arrayOf(path.tags.single(), type, PAGE_SIZE, page)
        }
        val tags = JSONArray()
        for (name in path.tags) {
            tags.put(JSONObject().put("tag", name).put("filter", "1"))
        }
        // 41 的空标签与原生作品页相同。有标签时显式传 11 项，不触发旧补丁对 10 项的改写。
        val params = arrayOf<Any>(
            page, PAGE_SIZE, path.keyword, query.category?.id ?: "0", tags.toString(),
            path.wordBand?.key.orEmpty(), query.updatePreset.key, query.paid.flag(), query.order.key, query.finished.flag(),
        )
        return if (path.tags.isEmpty()) params else params + 1
    }

    private fun Boolean?.flag(): String = when (this) {
        true -> "1"
        false -> "0"
        null -> ""
    }

    private companion object {
        // 41、42 都按调用方传入的 count 分页。整条路径固定步长，短页仍按原页号递增。
        const val PAGE_SIZE = 30
    }
}
