package com.xiyunmn.cwmhook.feature.advancedsearch

import java.time.LocalDate
import java.time.LocalDateTime

internal enum class SearchField(val label: String) {
    TITLE("书名"), AUTHOR("作者"), DESCRIPTION("简介"),
}

internal enum class TagType(val label: String) {
    ATTRIBUTE("属性"), IP("IP"), HONOR("荣誉"), IMPRESSION("作品印象"), UNKNOWN("其他"),
}

internal data class SearchTag(val name: String, val type: TagType = TagType.UNKNOWN)
internal enum class TagMode(val label: String, val symbol: String) {
    INCLUDE("包含", "✓"), PREFER("可包含", "★"), EXCLUDE("排除", "−"),
}

internal data class SearchCategory(val id: String, val name: String)

internal enum class WordBand(val key: String, val min: Long?, val max: Long?, val label: String) {
    SHORT("1", null, 300_000L, "30 万以下"),
    MEDIUM("2", 300_000L, 500_000L, "30～50 万"),
    LONG("3", 500_000L, 1_000_000L, "50～100 万"),
    VERY_LONG("4", 1_000_000L, 2_000_000L, "100～200 万"),
    EPIC("5", 2_000_000L, null, "200 万以上");

    fun covers(lower: Long?, upper: Long?): Boolean =
        (min == null || lower != null && lower >= min) && (max == null || upper != null && upper <= max)
}

internal const val SITE_FIRST = "本站首发"

/** 371 读者端直接返回来源文字，数字编码仅转换已核实的两项。 */
internal fun normalizeBookSource(value: String?): String = when (val text = value.orEmpty().trim()) {
    "1" -> SITE_FIRST
    "2" -> "其他网站首发"
    else -> text
}

internal enum class UpdatePreset(val label: String, val key: String) {
    ANY("不限", ""), THREE_DAYS("三日内", "1"), WEEK("七日内", "2"), HALF_MONTH("半月内", "3"), MONTH("一月内", "4"),
}

internal enum class SearchOrder(val label: String, val key: String) {
    DEFAULT("默认", ""),
    POPULAR("人气", "week_click"),
    UPDATED("更新时间", "uptime"),
    RECOMMEND("总推荐", "total_recommend"),
    FAVORITE("总收藏", "total_favor"),
    MONTHLY_TICKET("总月票", "total_yp"),
    WEEK_CLICK("周点击", "week_no_vip_click"),
    MONTH_CLICK("月点击", "month_no_vip_click"),
    TOTAL_CLICK("总点击", "total_click"),
    COMMENTS("总吐槽", "total_tsukkomi"),
    SUBSCRIPTIONS("均订", "average_buy"),
    WORDS("字数", "total_word_count"),
}

internal enum class LocalOrder(val label: String) {
    ORIGINAL("原顺序"), RELEVANCE("匹配程度"), WORDS_DESC("字数从多到少"), WORDS_ASC("字数从少到多"),
    UPDATED_DESC("更新从新到旧"), UPDATED_ASC("更新从旧到新"),
    METRIC_DESC("指标从高到低"), METRIC_ASC("指标从低到高"),
}

internal enum class SearchMetric(val label: String) {
    CHAPTERS("章节数"),
    COMIC_PAGES("漫画页数"),
    TOTAL_CLICK("总点击"),
    TOTAL_FAVOR("总收藏"),
    TOTAL_RECOMMEND("总推荐"),
    TOTAL_YP("总月票"),
    TOTAL_BLADE("总刀片"),
    REVIEWS("书评数"),
    REWARD("打赏总量"),
    WEEK_CLICK("周点击"),
    MONTH_CLICK("月点击"),
    WEEK_FAVOR("周收藏"),
    MONTH_FAVOR("月收藏"),
    WEEK_RECOMMEND("周推荐"),
    MONTH_RECOMMEND("月推荐"),
    CURRENT_BLADE("当期刀片"),
    CURRENT_YP("当期月票"),
}

internal data class MetricRange(val min: Long? = null, val max: Long? = null) {
    val active: Boolean get() = min != null || max != null

    fun validationError(): String? = when {
        (min ?: 0) < 0 || (max ?: 0) < 0 -> "不能为负数"
        min != null && max != null && min > max -> "上限不能小于下限"
        else -> null
    }

    fun accepts(value: Long?): Boolean {
        if (!active) return true
        return value != null && (min == null || value >= min) && (max == null || value <= max)
    }
}

/** 字数用字，日期为上海当地日。自由区间含两端，填日期时停用原生时间档。 */
internal data class AdvancedSearchQuery(
    val keyword: String = "",
    val fields: Set<SearchField> = setOf(SearchField.TITLE, SearchField.AUTHOR),
    val exact: Boolean = false,
    val excludedWords: List<String> = emptyList(),
    val category: SearchCategory? = null,
    val includeTags: Set<SearchTag> = emptySet(),
    val preferredTags: Set<SearchTag> = emptySet(),
    val excludeTags: Set<SearchTag> = emptySet(),
    val matchAllTags: Boolean = true,
    val finished: Boolean? = null,
    val paid: Boolean? = null,
    val minWords: Long? = null,
    val maxWords: Long? = null,
    val updatedFrom: LocalDate? = null,
    val updatedTo: LocalDate? = null,
    val updatePreset: UpdatePreset = UpdatePreset.ANY,
    val order: SearchOrder = SearchOrder.DEFAULT,
    val localOrder: LocalOrder = LocalOrder.RELEVANCE,
    val bookId: String = "",
    val chapterTitle: String = "",
    val inShelf: Boolean? = null,
    val comic: Boolean? = null,
    val ranges: Map<SearchMetric, MetricRange> = emptyMap(),
    val sortMetric: SearchMetric = SearchMetric.CHAPTERS,
    val bookSource: String = "",
    val originalAuthor: Boolean? = null,
) {
    val selectedTags get() = includeTags + preferredTags + excludeTags

    fun modeOf(tag: SearchTag): TagMode? = when (tag) {
        in excludeTags -> TagMode.EXCLUDE
        in preferredTags -> TagMode.PREFER
        in includeTags -> TagMode.INCLUDE
        else -> null
    }

    fun validationError(): String? = when {
        fields.isEmpty() && (keyword.isNotBlank() || excludedWords.any { it.isNotBlank() }) -> "请至少选择一个搜索范围"
        (minWords ?: 0) < 0 || (maxWords ?: 0) < 0 -> "字数不能为负数"
        minWords != null && maxWords != null && minWords > maxWords -> "字数上限不能小于下限"
        (minWords != null || maxWords != null) && (comic == true || ranges[SearchMetric.COMIC_PAGES]?.active == true) ->
            "漫画按页数筛选，请先清空字数范围"
        comic == false && ranges[SearchMetric.COMIC_PAGES]?.active == true -> "小说按字数筛选，请先清空漫画页数"
        updatedFrom != null && updatedTo != null && updatedFrom > updatedTo -> "结束日期不能早于起始日期"
        selectedTags.any { it.name.isBlank() || it.name.trim() == "[]" } -> "标签名称无效"
        includeTags.any { it in excludeTags || it in preferredTags } || preferredTags.any { it in excludeTags } ->
            "同一标签只能选择一种匹配方式"
        else -> ranges.firstNotNullOfOrNull { (metric, range) ->
            range.validationError()?.let { metric.label + it }
        }
    }
}

internal data class SearchBook(
    val id: String,
    val title: String,
    val author: String = "",
    val description: String = "",
    val cover: String = "",
    val tags: Set<SearchTag> = emptySet(),
    val words: Long? = null,
    val pages: Long? = null,
    val updated: LocalDate? = null,
    val finished: Boolean? = null,
    val paid: Boolean? = null,
    val category: SearchCategory? = null,
    val matchedFields: Set<SearchField> = emptySet(),
    val preferredHits: Set<SearchTag> = emptySet(),
    val inShelf: Boolean? = null,
    val comic: Boolean? = null,
    val chapterTitle: String = "",
    val updatedAt: LocalDateTime? = null,
    val metrics: Map<SearchMetric, Long> = emptyMap(),
    val bookSource: String = "",
    val originalAuthor: Boolean? = null,
)

/** 会话只在主线程交付快照。pages 为成功读取的原始页数，candidates 按作品 ID 去重。 */
internal data class AdvancedSearchState(
    val shield: SearchShield? = null,
    val query: AdvancedSearchQuery = AdvancedSearchQuery(),
    val books: List<SearchBook> = emptyList(),
    val pending: List<SearchBook> = emptyList(),
    val categories: List<SearchCategory> = emptyList(),
    val tags: List<SearchTag> = emptyList(),
    val relatedTags: List<SearchTag> = emptyList(),
    val hotTags: List<SearchTag> = emptyList(),
    val pages: Int = 0,
    val candidates: Int = 0,
    val loading: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null,
    val metadataLoading: Boolean = false,
    val metadataError: String? = null,
    val pathProgress: List<String> = emptyList(),
    val bookSources: List<String> = listOf(SITE_FIRST),
    val continuous: Boolean = false,
)
