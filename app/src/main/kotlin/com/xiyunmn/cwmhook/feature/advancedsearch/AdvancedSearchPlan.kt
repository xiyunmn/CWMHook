package com.xiyunmn.cwmhook.feature.advancedsearch

internal data class SearchPage(
    val books: List<SearchCandidate>,
    val related: List<SearchTag>,
)

internal data class SearchPageKey(val path: SearchPath, val page: Int)

internal data class SearchPath(
    val keyword: String = "",
    val tags: List<String> = emptyList(),
    val legacy: Boolean = false,
    val wordBand: WordBand? = null,
) {
    val label: String get() = when {
        wordBand != null -> "字数"
        legacy -> "旧标签"
        keyword.isNotEmpty() -> "作品"
        tags.isNotEmpty() -> "标签"
        else -> "书库"
    }
}

internal fun AdvancedSearchQuery.snapshot(): AdvancedSearchQuery {
    fun Set<SearchTag>.clean() = mapTo(linkedSetOf()) { it.copy(name = it.name.trim()) }
    return copy(
        keyword = keyword.trim(),
        bookId = bookId.trim(),
        bookSource = normalizeBookSource(bookSource),
        chapterTitle = chapterTitle.trim(),
        ranges = ranges.filterValues { it.active },
        fields = fields.toSet(),
        excludedWords = excludedWords.map(String::trim).filter(String::isNotEmpty).distinct(),
        includeTags = includeTags.clean(),
        preferredTags = preferredTags.clean(),
        excludeTags = excludeTags.clean(),
        updatePreset = if (updatedFrom != null || updatedTo != null) UpdatePreset.ANY else updatePreset,
    )
}

/** 切号时仅保留已提交条件。主动搜索采用本次提交，恢复窗口时清空结果并等待读者重查。 */
internal fun AdvancedSearchState.forNewReader(submitted: AdvancedSearchQuery?): AdvancedSearchState {
    val hadSearch = loading || hasMore || pages > 0 || error != null
    return AdvancedSearchState(
        query = submitted ?: query,
        error = if (submitted == null && hadSearch) "账号已切换，请重新搜索" else null,
    )
}

private fun AdvancedSearchQuery.paths(): List<SearchPath> = buildList {
    // 371 同时提交关键词和标签可能漏掉单查可见的书。任一标签拆成单项，避开旧补丁自动补交集。
    if (keyword.isNotEmpty()) add(SearchPath(keyword))
    val names = includeTags.map { it.name }.distinct()
    if ((keyword.isEmpty() && names.isEmpty()) || (matchAllTags && names.size > 1)) {
        add(SearchPath(tags = names))
    }
    for (name in names) add(SearchPath(tags = listOf(name)))
    // 42 不接受时间档或其他原生排序，无法保持这两类约束时只用 41。
    if (updatePreset == UpdatePreset.ANY && (order == SearchOrder.DEFAULT || order == SearchOrder.UPDATED)) {
        includeTags.filter { it.type == TagType.IMPRESSION || it.type == TagType.UNKNOWN }
            .map { it.name }.distinct().forEach { add(SearchPath(tags = listOf(it), legacy = true)) }
    }
    // 371 的五档字数只用于补查。原路径保留精确端点，跨档时也能在已查结果中逐字筛选。
    if (keyword.isNotEmpty() || matchAllTags || names.size <= 1) {
        val band = WordBand.entries.firstOrNull { it.covers(minWords, maxWords) }
        if (band != null) add(first().copy(wordBand = band))
    }
}

/** 每条路径独立判断重复页。同页全被本地筛掉、别的路径已见过这些书，都不等于该路径结束。 */
internal class AdvancedSearchPlan {
    private companion object {
        const val INITIAL_BOOKS = 1_000
        const val INITIAL_PAGE_LIMIT = 300
        const val SHIELD_EXTRA_PAGES = 8
        const val IN_FLIGHT = 4
    }

    private class Cursor(val path: SearchPath, source: Cursor? = null) {
        val seen: HashSet<String> = HashSet(source?.seen.orEmpty())
        val related: LinkedHashSet<SearchTag> = LinkedHashSet(source?.related.orEmpty())
        var page: Int = source?.page ?: 0
        var endReason: String? = source?.endReason
        var received: Int = source?.received ?: 0
        var peakPageSize: Int = source?.peakPageSize ?: 0
        var suppressed: Boolean = source?.suppressed ?: false
        val canLoad get() = endReason == null && !suppressed
    }

    // 保留已解析的单页记录。删除渠道时只重放其余响应，既保留首见顺序，也保留同书各字段的更新顺序。
    private data class ReceivedPage(val path: SearchPath, val books: List<SearchCandidate>)

    private val history = mutableListOf<ReceivedPage>()
    private val details = mutableMapOf<String, Set<TagEvidence>>()
    private val candidates = linkedMapOf<String, SearchCandidate>()
    private var cursors = emptyList<Cursor>()
    private var next = 0
    private var remaining = 0
    private var initialRound = false
    private var target: Int? = null
    private var reachedTarget = false
    private var previousIds = emptySet<String>()
    private var query = AdvancedSearchQuery()
    private var matches = SearchMatches(emptyList(), emptyList())

    val hasMore: Boolean get() = cursors.any { it.canLoad }
    val hasQuery: Boolean get() = cursors.isNotEmpty()
    val shouldContinue: Boolean get() = remaining > 0 && hasMore && !reachedTarget
    val path: SearchPath get() = cursors[next].path
    val page: Int get() = cursors[next].page

    // 只记请求范围、已查页、返回条数、最大单页和终止原因。关键词、标签名和书籍 ID 均留在会话内。
    fun pathSummary(): String = cursors.joinToString(",", limit = 16) { cursor ->
        val path = cursor.path
        val source = when {
            path.legacy -> "legacy"
            path.keyword.isNotEmpty() -> "keyword"
            path.tags.isNotEmpty() -> "tag"
            query.category != null || query.finished != null || query.paid != null ||
                query.updatePreset != UpdatePreset.ANY || path.wordBand != null -> "filteredLibrary"
            else -> "library"
        }
        val band = if (path.wordBand == null) "" else "+words"
        val status = cursor.endReason ?: if (cursor.suppressed) "skipped" else "open"
        "$source$band:${cursor.page}/${cursor.received}/${cursor.peakPageSize}/$status"
    }

    private fun enoughNewMatches(books: List<SearchBook>): Boolean {
        var needed = target ?: return false
        for (book in books) {
            if (book.id in previousIds) continue
            needed--
            if (needed == 0) return true
        }
        return false
    }

    // 已交付的计划只读。工作线程在副本上合并和筛选，主线程校验会话后一次替换计划和快照。
    // 书、单页记录和证据均按值复用，取消中的批次不会改变下次重试的起点。
    fun copyForUpdate() = AdvancedSearchPlan().also { copy ->
        copy.history.addAll(history)
        copy.details.putAll(details)
        copy.candidates.putAll(candidates)
        copy.cursors = cursors.map { Cursor(it.path, it) }
        copy.next = next
        copy.remaining = remaining
        copy.initialRound = initialRound
        copy.target = target
        copy.reachedTarget = reachedTarget
        copy.previousIds = previousIds
        copy.query = query
        copy.matches = matches
    }

    fun applyQuery(value: AdvancedSearchQuery) {
        val compatible = query.keyword == value.keyword && query.category?.id == value.category?.id &&
            query.order == value.order && query.paid == value.paid && query.finished == value.finished &&
            query.updatePreset == value.updatePreset
        val reusable = if (compatible) cursors.associateBy { it.path } else emptyMap()
        query = value
        val paths = value.paths().toMutableList()
        // 放宽字数后，补查找到的书仍是原路径的有效候选。保留已查页，停止翻旧档位。
        for ((path, cursor) in reusable) {
            if (path.wordBand == null) continue
            cursor.suppressed = path !in paths
            if (cursor.suppressed && cursor.page > 0 && path.copy(wordBand = null) in paths) paths += path
        }
        if (!compatible) {
            history.clear()
            details.clear()
            candidates.clear()
            matches = SearchMatches(emptyList(), emptyList())
        } else if (reusable.keys.any { it !in paths }) {
            val retained = paths.toSet()
            history.removeAll { it.path !in retained }
            candidates.clear()
            for (response in history) response.books.forEach(::merge)
            details.keys.retainAll(candidates.keys)
            for ((id, evidence) in details) applyDetail(id, evidence)
        }
        cursors = paths.map { reusable[it] ?: Cursor(it) }
        // 修改标签或范围时，优先给新增路径一个取样机会，避免高命中关键词一直占用下一轮。
        next = cursors.indexOfFirst { it.canLoad && it.page == 0 }
        if (next < 0) next = cursors.indexOfFirst { it.canLoad }.coerceAtLeast(0)
        // 已经翻过首轮后，切换本地排序、偏好等只重排已有结果。新增路径仍可取样。
        if (candidates.size >= INITIAL_BOOKS && cursors.any { it.canLoad && it.page == 0 }) {
            beginRound()
        } else {
            initialRound = initialRound || candidates.size < INITIAL_BOOKS
            remaining = if (initialRound) INITIAL_PAGE_LIMIT else 0
            reachedTarget = candidates.size >= INITIAL_BOOKS
            target = null
            previousIds = emptySet()
        }
    }

    fun beginRound(continuous: Boolean = false) {
        initialRound = false
        reachedTarget = false
        remaining = if (continuous) 500 else 48
        target = if (continuous) null else 50
        previousIds = if (continuous) emptySet() else matches.books.mapTo(hashSetOf()) { it.id }
    }

    // 仅预排，不提前移动游标。接近首轮上限时按实际页容量收窄并发窗口。
    // 目录未齐时在首个旧标签前截断，不能越过尚待消歧的路径。
    fun nextBatch(waitForCatalog: Boolean = false): List<SearchPageKey> = buildList {
        if (!shouldContinue) return@buildList
        var index = next
        var room = if (initialRound) INITIAL_BOOKS - candidates.size else Int.MAX_VALUE
        while (size < minOf(IN_FLIGHT, remaining) && room > 0) {
            val cursor = cursors[index]
            if (waitForCatalog && cursor.path.legacy) break
            val offset = count { it.path == cursor.path }
            add(SearchPageKey(cursor.path, cursor.page + offset))
            room -= cursor.peakPageSize
            index = nextAvailable(index)
        }
    }

    // 只查看已就绪的连续前缀。检测同一批内的重复页，避免等待无效预取超时。
    fun endsEarly(keys: Collection<SearchPageKey>, replies: Map<SearchPageKey, Result<SearchPage>>): Boolean {
        val batchIds = mutableMapOf<SearchPath, MutableSet<String>>()
        for (key in keys) {
            val cursor = cursors.first { it.path == key.path }
            if (!cursor.canLoad) return true
            val reply = replies[key] ?: break
            val result = reply.getOrNull() ?: return true
            val ids = batchIds.getOrPut(key.path) { hashSetOf() }
            val previousSize = ids.size
            for (row in result.books) {
                if (row.book.id !in cursor.seen) ids.add(row.book.id)
            }
            if (ids.size == previousSize) return true
        }
        return false
    }

    private fun nextAvailable(after: Int): Int {
        var index = after
        do {
            index = (index + 1) % cursors.size
        } while (!cursors[index].canLoad)
        return index
    }

    // 只提交连续成功的前缀。空页或重复页之后的同路径预取仍占额度，失败也无需再重试。
    fun acceptBatch(keys: List<SearchPageKey>, replies: Map<SearchPageKey, Result<SearchPage>>): Int {
        for ((index, key) in keys.withIndex()) {
            if (!hasMore || key.path != path || key.page != page) {
                remaining--
                continue
            }
            val result = replies[key] ?: return index
            accept(result.getOrThrow())
        }
        return keys.size
    }

    fun accept(result: SearchPage) {
        val cursor = cursors[next]
        val oldSize = cursor.seen.size
        if (result.books.isNotEmpty()) history += ReceivedPage(cursor.path, result.books)
        for (candidate in result.books) {
            cursor.seen += candidate.book.id
            merge(candidate)
        }
        cursor.related += result.related
        cursor.received += result.books.size
        cursor.peakPageSize = maxOf(cursor.peakPageSize, result.books.size)
        cursor.endReason = when {
            result.books.isEmpty() -> "empty"
            cursor.seen.size == oldSize -> "repeat"
            else -> null
        }
        cursor.page++
        remaining--
        if (initialRound && candidates.size >= INITIAL_BOOKS) reachedTarget = true
        if (hasMore) next = nextAvailable(next)
    }

    private fun merge(candidate: SearchCandidate) {
        val id = candidate.book.id
        candidates[id] = candidates[id]?.merge(candidate) ?: candidate
    }

    fun supplement(id: String, evidence: Set<TagEvidence>): Boolean {
        if (evidence.isEmpty() || id !in candidates) return false
        details[id] = details[id].orEmpty() + evidence
        return applyDetail(id, evidence)
    }

    private fun applyDetail(id: String, evidence: Set<TagEvidence>): Boolean {
        val previous = candidates.getValue(id)
        if (previous.evidence.containsAll(evidence)) return false
        candidates[id] = previous.copy(evidence = previous.evidence + evidence)
        return true
    }

    fun state(base: AdvancedSearchState, catalog: Collection<SearchTag>): AdvancedSearchState {
        // 目录只决定是否暂时跳过未查的旧标签。手动改为同名作品印象时仍可从第 0 页查起。
        for (cursor in cursors) {
            if (!cursor.path.legacy || cursor.page > 0) continue
            val name = cursor.path.tags.single()
            val known = catalog.filter { it.name == name && it.type != TagType.UNKNOWN }
            cursor.suppressed = known.isNotEmpty() && known.none { it.type == TagType.IMPRESSION } &&
                query.includeTags.none { it.name == name && it.type == TagType.IMPRESSION }
        }
        if (hasMore && !cursors[next].canLoad) next = cursors.indexOfFirst { it.canLoad }
        val related = cursors.flatMapTo(linkedSetOf()) { it.related }
        val tags = linkedSetOf<SearchTag>()
        tags += catalog
        tags += related
        // 最后一页可能跨过第 1000 本。整页留在计划里，续查时一并展示，避免跳过页尾。
        val overflow = initialRound && candidates.size > INITIAL_BOOKS
        val visible = if (overflow) candidates.values.take(INITIAL_BOOKS) else candidates.values
        val sources = linkedSetOf(SITE_FIRST)
        for (candidate in visible) {
            sources += candidate.sources
            for (row in candidate.evidence) tags += row.tags
        }
        val typed = tags.filter { it.type != TagType.UNKNOWN }.groupBy { it.name }
        fun displayTags(values: Collection<SearchTag>): List<SearchTag> = values.mapNotNull { tag ->
            if (tag.type != TagType.UNKNOWN || tag.name !in typed) tag else typed[tag.name]?.singleOrNull()
        }.distinct()
        val options = displayTags(tags)
        val filtered = AdvancedSearchFilter(query, options, base.categories).filter(visible)
        // 稀疏检索常常只改变页数或待核实列表。在工作线程比较，沿用未变化的列表引用。
        matches = SearchMatches(
            if (filtered.books == base.books) base.books else filtered.books,
            if (filtered.pending == base.pending) base.pending else filtered.pending,
        )
        val shield = SearchShield.project(matches, candidates, base.shield)
        val shown = shield?.visible?.books ?: matches.books
        reachedTarget = if (initialRound) candidates.size >= INITIAL_BOOKS else enoughNewMatches(shown)
        // 首轮先按原来的 1000 本得出无屏蔽时的匹配数。沿同一计划补齐差额，
        // 不开启第二个会话，不重查已经收到的页，也不扩展持续查找的预算。
        if (initialRound && reachedTarget && shown.size < matches.books.size && hasMore) {
            initialRound = false
            target = matches.books.size
            remaining = minOf(remaining, SHIELD_EXTRA_PAGES)
            reachedTarget = false
        }
        return base.copy(
            shield = shield,
            query = if (hasQuery) query else base.query,
            books = matches.books,
            pending = matches.pending,
            tags = options,
            relatedTags = displayTags(related),
            hotTags = displayTags(base.hotTags),
            bookSources = sources.toList(),
            pages = cursors.sumOf { it.page },
            candidates = visible.size,
            hasMore = hasMore || overflow,
            pathProgress = cursors.filter { it.page > 0 || !it.suppressed }.groupBy { it.path.label }.map { (label, paths) ->
                "$label ${paths.sumOf { it.page }} 页"
            },
        )
    }
}
