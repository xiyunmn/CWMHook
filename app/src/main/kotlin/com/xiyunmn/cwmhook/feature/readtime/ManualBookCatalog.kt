package com.xiyunmn.cwmhook.feature.readtime

import android.content.Context
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.feature.advancedsearch.AdvancedSearchQuery
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchPath
import com.xiyunmn.cwmhook.host.advancedsearch.SearchResponse
import com.xiyunmn.cwmhook.host.advancedsearch.SearchTaskKind
import com.xiyunmn.cwmhook.host.advancedsearch.SearchTasks
import com.xiyunmn.cwmhook.host.readtime.ManualBookHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

internal data class ManualNovel(
    val id: String,
    val title: String,
    val author: String = "",
    val cover: String = "",
) {
    fun matches(term: String) = title.contains(term, true) || author.contains(term, true) || id.contains(term)
}

internal data class ReportLibrary(
    val books: List<ManualNovel> = emptyList(),
    val lastId: String = "",
    val query: String = "",
) {
    val selected get() = books.firstOrNull { it.id == lastId }

    fun add(book: ManualNovel, term: String): ReportLibrary {
        if (books.size >= LIMIT || book.id.isBlank() || books.any { it.id == book.id }) return this
        return copy(books = books + book, query = term)
    }

    fun remove(id: String) = copy(
        books = books.filterNot { it.id == id },
        lastId = if (id == lastId) "" else lastId,
    )

    fun move(from: Int, to: Int): ReportLibrary {
        if (from !in books.indices || to !in books.indices || from == to) return this
        val order = books.toMutableList()
        order.add(to, order.removeAt(from))
        return copy(books = order)
    }

    // 保留旧版自动补足的优先顺序，再追加常用和上次单选的书。合并超过上限时只限制新增。
    fun mergeLegacy(automatic: List<String>, title: (String) -> String): ReportLibrary {
        val known = books.associateBy { it.id }
        val order = (automatic + known.keys + lastId).filter { it.isNotBlank() }.distinct()
        return copy(books = order.map { id -> known[id] ?: ManualNovel(id, title(id)) })
    }

    fun encode(): String {
        val entries = JSONArray()
        for (book in books) {
            entries.put(JSONObject().put("id", book.id).put("title", book.title)
                .put("author", book.author).put("cover", book.cover))
        }
        return JSONObject().put("books", entries).put("last", lastId).put("query", query).toString()
    }

    companion object {
        const val LIMIT = 20

        fun decode(raw: String?): ReportLibrary {
            if (raw.isNullOrBlank()) return ReportLibrary()
            val data = runCatching { JSONObject(raw) }.getOrNull() ?: return ReportLibrary()
            val entries = data.optJSONArray("books") ?: JSONArray()
            val books = buildList {
                for (index in 0 until entries.length()) {
                    val row = entries.optJSONObject(index) ?: continue
                    val id = row.optString("id")
                    if (id.isNotBlank()) {
                        add(ManualNovel(id, row.optString("title"), row.optString("author"), row.optString("cover")))
                    }
                }
            }.distinctBy { it.id }
            return ReportLibrary(books, data.optString("last"), data.optString("query"))
        }
    }
}

internal data class ManualSearchResult(val books: List<ManualNovel>, val more: Boolean)

/** 进入书库后创建，检索请求仅在显式搜索、按书号查找或翻页时发起。 */
internal class ManualBookCatalog(private val context: Context, private val account: String) {
    private val host = ManualBookHost(context.classLoader)
    private val tasks by lazy { SearchTasks(context.classLoader) }

    private fun current() = !XposedCompat.isRetiring() &&
        account == ReadTimeFeature.account()

    suspend fun local(): List<ManualNovel> {
        if (!current()) return emptyList()
        val items = withContext(Dispatchers.IO) {
            val alive = { isActive && !XposedCompat.isRetiring() }
            val history = runCatching { host.recent(account, alive) }.getOrDefault(emptyList())
            val shelf = runCatching { host.shelf(account, alive) }.getOrDefault(emptyList())
            (history + shelf).distinctBy { it.bookId }.map { ManualNovel(it.bookId, it.title, it.author.orEmpty(), it.coverUrl.orEmpty()) }
        }
        return if (current()) items else emptyList()
    }

    suspend fun search(keyword: String, page: Int, byNumber: Boolean): ManualSearchResult? {
        if (!current() || keyword.isBlank()) return null
        val raw = withTimeoutOrNull(20_000L) {
            suspendCancellableCoroutine<String?> { continuation ->
                val deliver: (String?) -> Unit = { if (continuation.isActive) continuation.resume(it) }
                val request = if (byNumber) host.byId(context, deliver)
                    else tasks.request(context, SearchTaskKind.BOOKS, deliver)
                continuation.invokeOnCancellation { request.stop() }
                val args = if (byNumber) arrayOf<Any>(keyword)
                    else tasks.arguments(AdvancedSearchQuery(keyword), SearchPath(keyword), page)
                request.start(args)
            }
        } ?: return null
        val result = withContext(Dispatchers.Default) {
            if (byNumber) detail(raw, keyword) else {
                val candidates = SearchResponse.page(raw).books
                val books = candidates.mapNotNull { candidate ->
                    val book = candidate.book
                    if (book.comic == false) ManualNovel(book.id, book.title, book.author, book.cover) else null
                }
                ManualSearchResult(books.distinctBy { it.id }, candidates.isNotEmpty())
            }
        }
        return result.takeIf { current() }
    }

    private fun detail(raw: String, id: String): ManualSearchResult {
        val book = JSONObject(raw).optJSONObject("data")?.optJSONObject("book_info")
        if (book == null || book.optString("book_id") != id || book.optString("book_type") != "1") {
            return ManualSearchResult(emptyList(), false)
        }
        val novel = ManualNovel(id, book.optString("book_name"), book.optString("author_name"), book.optString("cover"))
        return ManualSearchResult(listOf(novel), false)
    }
}
