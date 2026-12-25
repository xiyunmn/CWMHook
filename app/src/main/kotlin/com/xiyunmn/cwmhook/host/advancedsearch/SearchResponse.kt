package com.xiyunmn.cwmhook.host.advancedsearch

import com.xiyunmn.cwmhook.feature.advancedsearch.SearchBook
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchCandidate
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchCategory
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchMetric
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchPage
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchTag
import com.xiyunmn.cwmhook.feature.advancedsearch.TagEvidence
import com.xiyunmn.cwmhook.feature.advancedsearch.TagSource
import com.xiyunmn.cwmhook.feature.advancedsearch.TagType
import com.xiyunmn.cwmhook.feature.advancedsearch.normalizeBookSource
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

internal data class SearchCatalog(val tags: List<SearchTag>, val hot: List<SearchTag>)

internal object SearchResponse {
    private val timestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
        .withResolverStyle(ResolverStyle.STRICT)

    fun catalog(raw: String, kind: SearchTaskKind): SearchCatalog {
        val data = JSONObject(raw).getJSONObject("data")
        val official = kind == SearchTaskKind.OFFICIAL
        val array = data.optJSONArray(if (official) "official_tag_list" else "all_tags")
        val tags = array?.readTags().orEmpty().toMutableSet()
        if (official) data.optJSONArray("glory_tag_list")?.let { tags += it.readTags(TagType.HONOR) }
        val hot = if (official) emptySet() else data.optJSONArray("hot_tags")?.readTags().orEmpty()
        check(tags.isNotEmpty() || hot.isNotEmpty())
        return SearchCatalog(tags.toList(), hot.toList())
    }

    fun page(raw: String): SearchPage {
        val data = JSONObject(raw).getJSONObject("data")
        val list = data.getJSONArray("book_list")
        val books = buildList<SearchCandidate> {
            for (index in 0 until list.length()) {
                val row = list.optJSONObject(index) ?: continue
                candidate(row)?.let(::add)
            }
        }
        check(list.length() == 0 || books.isNotEmpty())
        return SearchPage(books, data.optJSONArray("tag_list")?.readTags()?.toList().orEmpty())
    }

    private fun candidate(data: JSONObject): SearchCandidate? {
        val id = data.scalar("book_id")?.takeUnless { it == "0" } ?: return null
        val count = data.count("total_word_count")
        val comic = when (data.scalar("book_type")) {
            "1" -> false
            "2" -> true
            else -> null // 4 走宿主听书播放器，不能据此当成小说。
        }
        val chapter = data.optJSONObject("last_chapter_info")
        val updatedAt = chapter?.scalar("uptime")?.let(::chapterTime)
        val category = data.scalar("category_index")?.takeUnless { it == "0" }
        val book = SearchBook(
            id = id,
            title = data.scalar("book_name").orEmpty(),
            author = data.scalar("author_name").orEmpty(),
            bookSource = normalizeBookSource(data.scalar("book_src")),
            // 详情页按 1 展示原创作者。只接受原始响应中明确的标志值，缺字段时不能套用 int 默认值。
            originalAuthor = data.flag("is_original"),
            description = data.scalar("description").orEmpty(),
            cover = data.scalar("cover").orEmpty(),
            words = count.takeIf { comic == false },
            pages = count.takeIf { comic == true },
            updated = updatedAt?.toLocalDate(),
            updatedAt = updatedAt,
            chapterTitle = chapter?.scalar("chapter_title").orEmpty(),
            inShelf = data.flag("is_inshelf"),
            comic = comic,
            metrics = buildMap {
                for (metric in SearchMetric.entries) {
                    if (metric == SearchMetric.COMIC_PAGES && comic != true) continue
                    data.count(metric.fieldName())?.let { put(metric, it) }
                }
            },
            finished = data.flag("up_status"),
            paid = data.flag("is_paid"),
            category = category?.let { SearchCategory(it, "") },
        )
        return SearchCandidate(book, evidence(data))
    }

    // 371 最新章节时间是上海当地时间的无时区字符串，直接取当地日，避免按设备时区换日。
    private fun chapterTime(text: String): LocalDateTime? = runCatching {
        LocalDateTime.parse(text, timestamp).takeIf { it.year > 0 }
    }.getOrNull()

    // 371 RankAdapter 的周/月点击走 no_vip 字段。点击与打赏只在宿主绘制时转“万”。
    private fun SearchMetric.fieldName(): String = when (this) {
        SearchMetric.CHAPTERS -> "chapter_amount"
        SearchMetric.COMIC_PAGES -> "total_word_count"
        SearchMetric.TOTAL_CLICK -> "total_click"
        SearchMetric.TOTAL_FAVOR -> "total_favor"
        SearchMetric.TOTAL_RECOMMEND -> "total_recommend"
        SearchMetric.TOTAL_YP -> "total_yp"
        SearchMetric.TOTAL_BLADE -> "total_blade"
        SearchMetric.REVIEWS -> "review_amount"
        SearchMetric.REWARD -> "reward_amount"
        SearchMetric.WEEK_CLICK -> "week_no_vip_click"
        SearchMetric.MONTH_CLICK -> "month_no_vip_click"
        SearchMetric.WEEK_FAVOR -> "week_favor"
        SearchMetric.MONTH_FAVOR -> "month_favor"
        SearchMetric.WEEK_RECOMMEND -> "week_recommend"
        SearchMetric.MONTH_RECOMMEND -> "month_recommend"
        SearchMetric.CURRENT_BLADE -> "current_blade"
        SearchMetric.CURRENT_YP -> "current_yp"
    }

    private fun JSONObject.count(key: String): Long? = scalar(key)?.toLongOrNull()?.takeIf { it >= 0L }

    private fun JSONObject.flag(key: String): Boolean? = when (scalar(key)) {
        "1" -> true
        "0" -> false
        else -> null
    }

    private fun JSONObject.scalar(key: String): String? = when (val value = opt(key)) {
        is String -> value.trim().takeUnless { it.isEmpty() || it == "null" }
        is Number -> value.toString()
        else -> null
    }

    fun tagName(value: String?): String? = value?.trim()?.takeUnless {
        it.isEmpty() || it == "[]" || it.endsWith("…") || it.endsWith("...")
    }

    fun tagType(type: String?): TagType = when (type) {
        "1", "6" -> TagType.ATTRIBUTE
        "2" -> TagType.IP
        "5" -> TagType.HONOR
        else -> TagType.UNKNOWN
    }

    private fun JSONObject.tag(forced: TagType?): SearchTag? {
        val name = tagName(scalar("tag_name")) ?: return null
        return SearchTag(name, forced ?: tagType(scalar("tag_type")))
    }

    private fun JSONArray.readTags(forced: TagType? = null, earnedOnly: Boolean = false): Set<SearchTag> = buildSet {
        for (index in 0 until length()) {
            val entry = optJSONObject(index) ?: continue
            if (earnedOnly && entry.flag("is_got") != true) continue
            entry.tag(forced)?.let(::add)
        }
    }

    // 搜索和详情的 tag 都是英文逗号分隔的展示文本，只能证明普通标签出现过。
    fun textEvidence(value: String?): TagEvidence? {
        if (value == null || value.trim() == "null") return null
        val names = value.split(',').mapNotNull(::tagName)
        if (names.isEmpty()) return null
        return TagEvidence(TagSource.STANDARD, names.mapTo(linkedSetOf()) { SearchTag(it) }, false)
    }

    private fun evidence(data: JSONObject): Set<TagEvidence> = buildSet {
        fun list(key: String, source: TagSource, forced: TagType? = null) {
            val rows = data.optJSONArray(key) ?: return
            // 列表页可能只有用于绘制的 tag。空数组不覆盖它，也不能单独证明某标签不存在。
            if (rows.length() == 0) return
            val tags = rows.readTags(forced, earnedOnly = source == TagSource.HONOR)
            // 印象可能只返回部分条目，即使逐项解析成功也不能据此判定缺失。
            val complete = source != TagSource.IMPRESSION && rows.length() == tags.size
            if (tags.isNotEmpty()) add(TagEvidence(source, tags, complete))
        }
        list("tag_list", TagSource.STANDARD)
        list("glory_tag_list", TagSource.HONOR, TagType.HONOR)
        if (data.flag("show_impression_list") != false) {
            list("impression_list", TagSource.IMPRESSION, TagType.IMPRESSION)
        }
        val glory = data.optJSONObject("glory_tag")
        if (glory != null && glory.flag("is_got") != false) {
            glory.tag(TagType.HONOR)?.let { add(TagEvidence(TagSource.HONOR, setOf(it), false)) }
        }
        textEvidence(data.scalar("tag"))?.let(::add)
    }
}
