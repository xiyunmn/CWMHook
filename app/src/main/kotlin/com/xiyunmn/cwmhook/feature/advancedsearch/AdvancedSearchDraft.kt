package com.xiyunmn.cwmhook.feature.advancedsearch

import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

internal enum class SearchGroup(val title: String) {
    SCOPE("范围"), CATEGORY("分类"), TAGS("标签"), FILTER("筛选"), ORDER("排序"),
}

internal fun Long.inTenThousands(): String = BigDecimal.valueOf(this, 4).stripTrailingZeros().toPlainString()

internal enum class FilterSection(val title: String) {
    BASIC("状态与字数"), DATE("更新时间"), METRIC("章节与热度"),
}

internal class MetricInput(range: MetricRange? = null) {
    var low = range?.min?.toString().orEmpty()
    var high = range?.max?.toString().orEmpty()
    val empty get() = low.isEmpty() && high.isEmpty()

    fun parse(): MetricRange? {
        val min = low.toLongOrNull()
        val max = high.toLongOrNull()
        if ((low.isNotEmpty() && min == null) || (high.isNotEmpty() && max == null)) return null
        return MetricRange(min, max)
    }
}

internal fun SearchMetric.rangeLabel(low: String, high: String): String = when {
    low.isEmpty() -> "$label ≤ $high"
    high.isEmpty() -> "$label ≥ $low"
    low == high -> "$label $low"
    else -> "$label $low～$high"
}

internal val LocalOrder.byMetric: Boolean
    get() = this == LocalOrder.METRIC_ASC || this == LocalOrder.METRIC_DESC

/** 同名的无类型记录只作补充。已确认的 IP、属性和作品印象分别保留。 */
internal fun Collection<SearchTag>.distinctTags(): Set<SearchTag> {
    val names = filter { it.type != TagType.UNKNOWN }.mapTo(hashSetOf()) { it.name }
    return filterNotTo(linkedSetOf()) { it.type == TagType.UNKNOWN && it.name in names }
}

private fun SearchTag.label(withType: Boolean) = if (withType) "$name · ${type.label}" else name

internal fun Collection<SearchTag>.tagLabels(included: Set<SearchTag>, preferred: Set<SearchTag> = emptySet()): List<String> {
    val tags = distinctTags()
    val counts = tags.groupingBy { it.name }.eachCount()
    // 列表只放一行，先展示这本书实际命中的标签。同名的作品印象和 IP 需明确区分。
    val (matched, rest) = tags.filterNot { it in preferred }.partition { tag ->
        included.any { it.name == tag.name && (it.type == TagType.UNKNOWN || it.type == tag.type) }
    }
    return preferred.map { "★ " + it.label(counts[it.name] != 1 || it.type == TagType.IMPRESSION) } +
        matched.map { "✓ " + it.label(counts[it.name] != 1 || it.type == TagType.IMPRESSION) } +
        rest.map { it.label(counts[it.name] != 1) }
}

/** 保留未输完的小数及分隔符，切换面板不会重写输入，也不会提前提交部分条件。 */
internal class AdvancedSearchDraft(var query: AdvancedSearchQuery) {
    var minimum = query.minWords?.inTenThousands().orEmpty()
    var maximum = query.maxWords?.inTenThousands().orEmpty()
    var omitted = query.excludedWords.joinToString(" ")
    var section = FilterSection.BASIC
    var days = ""
    var earlier = false
    val ranges = query.ranges.mapValuesTo(linkedMapOf()) { MetricInput(it.value) }
    var metric = ranges.keys.firstOrNull() ?: SearchMetric.CHAPTERS
    var tagText = ""
    var tagGroup = "全部"
    var tagMode = TagMode.INCLUDE

    fun toggleTag(tag: SearchTag, remove: Boolean = false, resolve: (SearchTag) -> SearchTag = { it }) {
        val key = resolve(tag)
        fun update(tags: Set<SearchTag>, mode: TagMode): Set<SearchTag> {
            val result = tags.filterNotTo(linkedSetOf()) { resolve(it) == key }
            if (!remove && mode == tagMode && result.size == tags.size) result.add(tag)
            return result.distinctTags()
        }
        query = query.copy(
            includeTags = update(query.includeTags, TagMode.INCLUDE),
            preferredTags = update(query.preferredTags, TagMode.PREFER),
            excludeTags = update(query.excludeTags, TagMode.EXCLUDE),
        )
    }

    fun reset(group: SearchGroup) {
        val defaults = AdvancedSearchQuery()
        query = when (group) {
            SearchGroup.SCOPE -> {
                omitted = ""
                query.copy(fields = defaults.fields, exact = false, excludedWords = emptyList(), bookId = "", chapterTitle = "")
            }
            SearchGroup.CATEGORY -> query.copy(
                category = null, comic = null, inShelf = null, bookSource = "", originalAuthor = null,
            )
            SearchGroup.TAGS -> {
                tagText = ""
                tagGroup = "全部"
                tagMode = TagMode.INCLUDE
                query.copy(includeTags = emptySet(), preferredTags = emptySet(), excludeTags = emptySet(), matchAllTags = true)
            }
            SearchGroup.FILTER -> {
                minimum = ""
                maximum = ""
                days = ""
                earlier = false
                ranges.clear()
                metric = SearchMetric.CHAPTERS
                query.copy(
                    finished = null, paid = null, minWords = null, maxWords = null,
                    updatedFrom = null, updatedTo = null, updatePreset = UpdatePreset.ANY, ranges = emptyMap(),
                )
            }
            SearchGroup.ORDER -> query.copy(
                order = defaults.order, localOrder = defaults.localOrder, sortMetric = defaults.sortMetric,
            )
        }
    }

    fun validated(
        today: LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai")),
        onError: (SearchGroup, String) -> Unit,
    ): AdvancedSearchQuery? {
        fun invalid(page: FilterSection, message: String): AdvancedSearchQuery? {
            section = page
            onError(SearchGroup.FILTER, message)
            return null
        }
        val min = minimum.toWordCount()
        val max = maximum.toWordCount()
        if ((minimum.isNotBlank() && min == null) || (maximum.isNotBlank() && max == null)) {
            return invalid(FilterSection.BASIC, "请输入有效万字数，最多保留四位小数")
        }
        val limits = linkedMapOf<SearchMetric, MetricRange>()
        for ((key, input) in ranges) {
            if (input.empty) continue
            val range = input.parse()
            if (range == null) {
                metric = key
                return invalid(FilterSection.METRIC, "请为${key.label}填写有效整数")
            }
            range.validationError()?.let {
                metric = key
                return invalid(FilterSection.METRIC, key.label + it)
            }
            limits[key] = range
        }
        val relative = if (days.isEmpty()) null else {
            days.toIntOrNull()?.takeIf { it > 0 }?.toLong()
                ?: return invalid(FilterSection.DATE, "天数须为正整数")
        }
        val result = query.copy(
            keyword = query.keyword.trim(),
            bookId = query.bookId.trim(),
            chapterTitle = query.chapterTitle.trim(),
            bookSource = normalizeBookSource(query.bookSource),
            excludedWords = omitted.split(Regex("[\\s,，]+")).filter(String::isNotBlank).distinct(),
            minWords = min, maxWords = max,
            ranges = limits,
            updatePreset = if (relative == null) query.updatePreset else UpdatePreset.ANY,
            updatedFrom = if (relative == null) query.updatedFrom else if (earlier) null else today.minusDays(relative - 1),
            updatedTo = if (relative == null) query.updatedTo else if (earlier) today.minusDays(relative) else null,
        )
        val error = result.validationError() ?: return result
        val comicPages = limits[SearchMetric.COMIC_PAGES]?.active == true
        val group = when {
            result.fields.isEmpty() && (result.keyword.isNotBlank() || result.excludedWords.isNotEmpty()) ->
                SearchGroup.SCOPE
            min != null && max != null && min > max -> return invalid(FilterSection.BASIC, error)
            (min != null || max != null) && (result.comic == true || comicPages) ->
                return invalid(FilterSection.BASIC, error)
            result.comic == false && comicPages -> {
                metric = SearchMetric.COMIC_PAGES
                return invalid(FilterSection.METRIC, error)
            }
            result.updatedFrom != null && result.updatedTo != null && result.updatedFrom > result.updatedTo ->
                return invalid(FilterSection.DATE, error)
            else -> SearchGroup.TAGS
        }
        onError(group, error)
        return null
    }

    private fun String.toWordCount(): Long? {
        if (length > 20 || !matches(Regex("[0-9]*([.][0-9]{0,4})?"))) return null
        return runCatching { toBigDecimalOrNull()?.movePointRight(4)?.longValueExact() }.getOrNull()
    }
}

internal data class SearchCondition(
    val label: String,
    val without: AdvancedSearchQuery,
    val mode: TagMode = TagMode.INCLUDE,
)

internal fun AdvancedSearchQuery.conditions(days: String = ""): List<SearchCondition> = buildList {
    val defaults = AdvancedSearchQuery()
    if (fields != defaults.fields) {
        val scope = SearchField.entries.filter { it in fields }.joinToString("、") { it.label }
        add(SearchCondition(scope.ifEmpty { "未选范围" }, copy(fields = defaults.fields)))
    }
    if (exact) add(SearchCondition("完全一致", copy(exact = false)))
    if (bookId.isNotEmpty()) add(SearchCondition("已查作品 ID $bookId", copy(bookId = "")))
    if (chapterTitle.isNotEmpty()) add(SearchCondition("最新章含 $chapterTitle", copy(chapterTitle = "")))
    for (word in excludedWords) add(SearchCondition("排除 $word", copy(excludedWords = excludedWords - word), TagMode.EXCLUDE))
    category?.let { add(SearchCondition(it.name, copy(category = null))) }
    comic?.let { add(SearchCondition(if (it) "漫画" else "小说", copy(comic = null))) }
    inShelf?.let { add(SearchCondition(if (it) "已在架" else "未在架", copy(inShelf = null))) }
    originalAuthor?.let { add(SearchCondition(if (it) "原创作者" else "UP主", copy(originalAuthor = null))) }
    if (bookSource.isNotEmpty()) add(SearchCondition("来源 $bookSource", copy(bookSource = "")))
    if (!matchAllTags && includeTags.size > 1) add(SearchCondition("任一符合", copy(matchAllTags = true)))
    val selected = selectedTags
    val counts = selected.groupingBy { it.name }.eachCount()
    for (tag in selected) {
        val label = tag.label(counts[tag.name] != 1 || tag.type == TagType.IMPRESSION)
        when (tag) {
            in excludeTags -> add(SearchCondition("排除 $label", copy(excludeTags = excludeTags - tag), TagMode.EXCLUDE))
            in preferredTags -> add(SearchCondition("★ $label", copy(preferredTags = preferredTags - tag), TagMode.PREFER))
            else -> add(SearchCondition(label, copy(includeTags = includeTags - tag)))
        }
    }
    finished?.let { add(SearchCondition(if (it) "已完结" else "连载中", copy(finished = null))) }
    paid?.let { add(SearchCondition(if (it) "VIP" else "免费", copy(paid = null))) }
    if (minWords != null || maxWords != null) {
        val count = when {
            minWords == null -> "至多 ${maxWords?.inTenThousands()}"
            maxWords == null -> "至少 ${minWords.inTenThousands()}"
            minWords == maxWords -> minWords.inTenThousands()
            else -> "${minWords.inTenThousands()}～${maxWords.inTenThousands()}"
        }
        add(SearchCondition("${count}万字", copy(minWords = null, maxWords = null)))
    }
    if (updatePreset != UpdatePreset.ANY) {
        add(SearchCondition("${updatePreset.label}更新", copy(updatePreset = UpdatePreset.ANY)))
    }
    updatedFrom?.let {
        add(SearchCondition(if (days.isEmpty()) "自 $it" else "最近 $days 天", copy(updatedFrom = null)))
    }
    updatedTo?.let {
        add(SearchCondition(if (days.isEmpty()) "至 $it" else "$days 天前及更早", copy(updatedTo = null)))
    }
    for ((metric, range) in ranges) {
        val label = metric.rangeLabel(range.min?.toString().orEmpty(), range.max?.toString().orEmpty())
        add(SearchCondition(label, copy(ranges = ranges - metric)))
    }
    if (order != defaults.order) add(SearchCondition(order.label, copy(order = defaults.order)))
    if (localOrder != defaults.localOrder) {
        val label = when (localOrder) {
            LocalOrder.METRIC_ASC -> sortMetric.label + " ↑"
            LocalOrder.METRIC_DESC -> sortMetric.label + " ↓"
            else -> localOrder.label
        }
        add(SearchCondition(label, copy(localOrder = defaults.localOrder, sortMetric = defaults.sortMetric)))
    }
}
