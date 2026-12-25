package com.xiyunmn.cwmhook.feature.advancedsearch

/** 同一本书的不同返回可以补齐字段。保留每个来源的完整性，避免把部分标签简单并集当成全量。 */
internal enum class TagSource { STANDARD, HONOR, IMPRESSION }

internal data class TagEvidence(
    val source: TagSource,
    val tags: Set<SearchTag>,
    val complete: Boolean,
)

internal data class SearchCandidate(
    val book: SearchBook,
    val evidence: Set<TagEvidence> = emptySet(),
    val sources: Set<String> = setOfNotNull(normalizeBookSource(book.bookSource).takeIf(String::isNotEmpty)),
    private val authorTypes: Set<Boolean> = setOfNotNull(book.originalAuthor),
) {
    fun merge(newer: SearchCandidate): SearchCandidate {
        val next = newer.book
        // 缺字段可以补齐，同书出现互相矛盾的明确值时不能按到达顺序选一种。
        val mergedSources = sources + newer.sources
        val mergedAuthors = authorTypes + newer.authorTypes
        val typeChanged = next.comic != null && book.comic != null && next.comic != book.comic
        val hasCount = typeChanged || next.words != null || next.pages != null
        val priorMetrics = if (typeChanged) book.metrics - SearchMetric.COMIC_PAGES else book.metrics
        // 不把一个来源里的旧章标题拼到另一来源已更新的章节时间上。
        val chapter = when {
            next.updatedAt == null -> book
            book.updatedAt == null || next.updatedAt >= book.updatedAt -> next
            else -> book
        }
        val sameChapter = next.updatedAt == book.updatedAt
        return SearchCandidate(
            next.copy(
                title = next.title.ifBlank { book.title },
                author = next.author.ifBlank { book.author },
                bookSource = mergedSources.singleOrNull().orEmpty(),
                originalAuthor = mergedAuthors.singleOrNull(),
                description = next.description.ifBlank { book.description },
                cover = next.cover.ifBlank { book.cover },
                words = if (hasCount) next.words else book.words,
                pages = if (hasCount) next.pages else book.pages,
                updated = chapter.updatedAt?.toLocalDate() ?: next.updated ?: book.updated,
                updatedAt = chapter.updatedAt,
                chapterTitle = if (sameChapter) next.chapterTitle.ifBlank { book.chapterTitle } else chapter.chapterTitle,
                inShelf = next.inShelf ?: book.inShelf,
                comic = next.comic ?: book.comic,
                metrics = priorMetrics + next.metrics,
                finished = next.finished ?: book.finished,
                paid = next.paid ?: book.paid,
                category = next.category ?: book.category,
            ),
            evidence + newer.evidence,
            mergedSources,
            mergedAuthors,
        )
    }
}

internal data class SearchMatches(val books: List<SearchBook>, val pending: List<SearchBook>)

internal class AdvancedSearchFilter(
    private val query: AdvancedSearchQuery,
    catalog: Collection<SearchTag>,
    categories: List<SearchCategory>,
) {
    private val types = catalog.filter { it.type != TagType.UNKNOWN }.distinct().groupBy { it.name }
    private val categoryNames = categories.associateBy { it.id }
    private val keyword = query.keyword.trim()
    private val source = normalizeBookSource(query.bookSource)
    private val excluded = query.excludedWords.map(String::trim).filter(String::isNotEmpty)
    private val includes = query.includeTags.map(::resolve)
    private val preferred = query.preferredTags.map(::resolve).distinct()
    private val excludes = query.excludeTags.map(::resolve)

    // 目录只能消歧已经在单书中出现的名称，不能为作品添加标签。
    private fun resolve(tag: SearchTag): SearchTag {
        if (tag.type != TagType.UNKNOWN) return tag
        return types[tag.name]?.singleOrNull() ?: tag
    }

    // 书内 tag 的同名文本不能补出作品印象或荣誉。二者必须有对应字段或明确类型。
    private fun resolveEvidence(tag: SearchTag): SearchTag {
        if (tag.type != TagType.UNKNOWN) return tag
        val standard = types[tag.name].orEmpty().filter { it.type == TagType.IP || it.type == TagType.ATTRIBUTE }
        return standard.singleOrNull() ?: tag
    }

    private enum class Match { YES, NO, UNKNOWN }

    private fun checkTag(target: SearchTag, evidence: Set<TagEvidence>, exclusion: Boolean): Match {
        var found = false
        var absent = false
        var ambiguous = false
        val source = when (target.type) {
            TagType.HONOR -> TagSource.HONOR
            TagType.IMPRESSION -> TagSource.IMPRESSION
            TagType.ATTRIBUTE, TagType.IP -> TagSource.STANDARD
            TagType.UNKNOWN -> null
        }
        for (row in evidence) {
            var here = false
            for (value in row.tags) {
                if (value.name != target.name) continue
                val actual = resolveEvidence(value)
                when {
                    target.type == TagType.UNKNOWN && !types[target.name].isNullOrEmpty() -> ambiguous = true
                    target.type == TagType.UNKNOWN || actual.type == target.type -> here = true
                    actual.type == TagType.UNKNOWN && row.source == source -> ambiguous = true
                }
            }
            if (here) found = true
            if (!here && row.complete && row.source == source) absent = true
        }
        if (found && exclusion) return Match.YES
        if (found && !absent) return Match.YES
        if (found || ambiguous) return Match.UNKNOWN
        if (absent) return Match.NO
        if (source == null && TagSource.entries.all { kind -> evidence.any { it.source == kind && it.complete } }) {
            return Match.NO
        }
        return Match.UNKNOWN
    }

    private fun checkTags(evidence: Set<TagEvidence>): Match {
        if (includes.isEmpty() && excludes.isEmpty()) return Match.YES
        val negative = excludes.map { checkTag(it, evidence, exclusion = true) }
        if (Match.YES in negative) return Match.NO
        val positive = includes.map { checkTag(it, evidence, exclusion = false) }
        val required = when {
            positive.isEmpty() -> Match.YES
            query.matchAllTags && Match.NO in positive -> Match.NO
            !query.matchAllTags && Match.YES in positive -> Match.YES
            Match.UNKNOWN in positive -> Match.UNKNOWN
            else -> positive.first()
        }
        if (required == Match.NO) return Match.NO
        return if (Match.UNKNOWN in negative) Match.UNKNOWN else required
    }

    private fun SearchBook.satisfiesFilters(): Boolean {
        if (query.bookId.isNotEmpty() && id != query.bookId) return false
        if (source.isNotEmpty() && normalizeBookSource(bookSource) != source) return false
        if (query.originalAuthor != null && originalAuthor != query.originalAuthor) return false
        if (query.chapterTitle.isNotEmpty() && !chapterTitle.contains(query.chapterTitle, ignoreCase = true)) return false
        if (query.inShelf != null && inShelf != query.inShelf) return false
        if (query.comic != null && comic != query.comic) return false
        for ((metric, range) in query.ranges) {
            if (!range.accepts(metrics[metric])) return false
        }
        if (query.category != null && category?.id != query.category.id) return false
        if (query.finished != null && finished != query.finished) return false
        if (query.paid != null && paid != query.paid) return false
        if (query.minWords != null && (words == null || words < query.minWords)) return false
        if (query.maxWords != null && (words == null || words > query.maxWords)) return false
        val date = updatedAt?.toLocalDate() ?: updated
        if (query.updatedFrom != null && (date == null || date < query.updatedFrom)) return false
        if (query.updatedTo != null && (date == null || date > query.updatedTo)) return false
        return true
    }

    private fun SearchBook.matchingFields(): Set<SearchField>? {
        val hits = linkedSetOf<SearchField>()
        for (field in query.fields) {
            val text = when (field) {
                SearchField.TITLE -> title
                SearchField.AUTHOR -> author
                SearchField.DESCRIPTION -> description
            }.trim()
            if (excluded.isNotEmpty() && (text.isEmpty() || excluded.any { text.contains(it, true) })) return null
            if (keyword.isEmpty()) continue
            val match = if (query.exact) text.equals(keyword, true) else text.contains(keyword, true)
            if (match) hits += field
        }
        return hits.takeIf { keyword.isEmpty() || hits.isNotEmpty() }
    }

    private fun relevance(book: SearchBook): Int = when {
        SearchField.TITLE in book.matchedFields -> when {
            book.title.trim().equals(keyword, true) -> 0
            book.title.trim().startsWith(keyword, true) -> 1
            else -> 2
        }
        SearchField.AUTHOR in book.matchedFields -> if (book.author.trim().equals(keyword, true)) 3 else 4
        else -> 5
    }

    // 匹配程度优先比较确认命中的偏好数。指定数值或日期顺序时，仅用偏好打破并列。
    private fun sort(books: List<SearchBook>): List<SearchBook> {
        val primary: Comparator<SearchBook> = when (query.localOrder) {
            LocalOrder.ORIGINAL -> return books
            LocalOrder.RELEVANCE -> {
                if (preferred.isEmpty()) return if (keyword.isEmpty()) books else books.sortedBy(::relevance)
                return books.sortedWith(compareByDescending<SearchBook> { it.preferredHits.size }.thenBy(::relevance))
            }
            LocalOrder.WORDS_DESC -> compareByDescending { it.words }
            LocalOrder.WORDS_ASC -> compareBy(nullsLast<Long>()) { it.words }
            LocalOrder.UPDATED_DESC -> compareByDescending { it.updatedAt }
            LocalOrder.UPDATED_ASC -> compareBy(nullsLast()) { it.updatedAt }
            LocalOrder.METRIC_DESC -> compareByDescending { it.metrics[query.sortMetric] }
            LocalOrder.METRIC_ASC -> compareBy(nullsLast<Long>()) { it.metrics[query.sortMetric] }
        }
        return books.sortedWith(if (preferred.isEmpty()) primary else primary.thenByDescending { it.preferredHits.size })
    }

    private fun displayTags(evidence: Set<TagEvidence>): Set<SearchTag> {
        val tags = evidence.flatMapTo(linkedSetOf()) { row -> row.tags.map(::resolveEvidence) }
        val typedNames = tags.filter { it.type != TagType.UNKNOWN }.mapTo(hashSetOf()) { it.name }
        tags.removeAll { it.type == TagType.UNKNOWN && it.name in typedNames }
        return tags
    }

    fun filter(candidates: Collection<SearchCandidate>): SearchMatches {
        val books = mutableListOf<SearchBook>()
        val pending = mutableListOf<SearchBook>()
        for ((book, evidence) in candidates) {
            if (book.title.isBlank() || !book.satisfiesFilters()) continue
            val fields = book.matchingFields() ?: continue
            val destination = when (checkTags(evidence)) {
                Match.YES -> books
                Match.UNKNOWN -> pending
                Match.NO -> continue
            }
            destination += book.copy(
                matchedFields = fields,
                preferredHits = if (preferred.isEmpty()) emptySet() else preferred.filterTo(linkedSetOf()) {
                    checkTag(it, evidence, exclusion = false) == Match.YES
                },
                tags = displayTags(evidence),
                category = categoryNames[book.category?.id] ?: query.category,
            )
        }
        return SearchMatches(sort(books), sort(pending))
    }
}
