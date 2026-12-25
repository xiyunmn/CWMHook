package com.xiyunmn.cwmhook.feature.advancedsearch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AdvancedSearchPlanTest {
    private val ip = SearchTag("崩坏", TagType.IP)
    private val blocked = SearchTag("后宫", TagType.ATTRIBUTE)
    private val catalog = listOf(ip, blocked)
    private val plan = AdvancedSearchPlan()

    private fun candidate(id: String, title: String, vararg evidence: TagEvidence) =
        SearchCandidate(SearchBook(id, title, author = "作者"), evidence.toSet())

    private fun page(vararg books: SearchCandidate): AdvancedSearchState {
        plan.accept(SearchPage(books.toList(), emptyList()))
        return plan.state(AdvancedSearchState(), catalog)
    }

    @Test
    fun keywordThenTagSupplementRechecksKeywordAndMergesByBookId() {
        plan.applyQuery(AdvancedSearchQuery(keyword = "mod", includeTags = setOf(ip)))
        assertEquals(SearchPath(keyword = "mod"), plan.path)
        val text = TagEvidence(TagSource.STANDARD, setOf(SearchTag("崩坏")), false)
        val first = page(candidate("1", "我的MOD", text), candidate("2", "mod"))
        assertEquals(listOf("1"), first.books.map { it.id })
        assertEquals(listOf("2"), first.pending.map { it.id })
        assertEquals(SearchPath(tags = listOf("崩坏")), plan.path)
        val next = page(candidate("2", "mod", text), candidate("3", "其他书", text))
        assertEquals(listOf("2", "1"), next.books.map { it.id })
        assertTrue(next.pending.isEmpty())
        assertEquals(3, next.candidates)
        assertEquals(1, plan.page)
    }

    @Test
    fun partialEvidenceCannotProveExclusionAndHardFailuresNeverReachPending() {
        val query = AdvancedSearchQuery(includeTags = setOf(ip), excludeTags = setOf(blocked), minWords = 5)
        val partial = TagEvidence(TagSource.STANDARD, setOf(ip), false)
        val full = partial.copy(complete = true)
        val denied = partial.copy(tags = setOf(blocked))
        val other = TagEvidence(TagSource.IMPRESSION, setOf(SearchTag(ip.name, TagType.IMPRESSION)), true)
        val list = listOf(
            candidate("ok", "a", full),
            candidate("partial", "b", partial),
            candidate("conflict", "c", partial, full.copy(tags = emptySet())),
            candidate("blocked", "d", denied, full),
            candidate("other", "e", other, full.copy(tags = emptySet())),
        ).map { it.copy(book = it.book.copy(words = 5)) } + candidate("missing", "f")
        val matches = AdvancedSearchFilter(query, catalog, emptyList()).filter(list)
        assertEquals(listOf("ok"), matches.books.map { it.id })
        assertEquals(listOf("partial", "conflict"), matches.pending.map { it.id })
    }

    @Test
    fun sharedPageBudgetContinuesFilteredShortPagesAndStopsRepeats() {
        plan.applyQuery(AdvancedSearchQuery(keyword = "abc", includeTags = setOf(ip)))
        repeat(300) {
            assertTrue(plan.shouldContinue)
            page(candidate(it.toString(), "无关"))
        }
        assertFalse(plan.shouldContinue)
        assertTrue(plan.hasMore)
        plan.beginRound()
        assertEquals(150, plan.page)
        repeat(48) {
            assertTrue(plan.shouldContinue)
            page(candidate("续$it", "无关"))
        }
        assertFalse(plan.shouldContinue)
        plan.beginRound()
        assertEquals(174, plan.page)
        page(candidate("0", "无关"))
        page()
        assertFalse(plan.hasMore)
    }

    @Test
    fun addingATagAfterBrowsingKeywordResultsChecksTheNewPathFirst() {
        val keyword = AdvancedSearchQuery(keyword = "崩坏")
        val tag = SearchTag("多女主", TagType.ATTRIBUTE)
        plan.applyQuery(keyword)
        page(*(1..30).map { candidate(it.toString(), "崩坏$it") }.toTypedArray())
        val first = page(*(31..40).map { candidate(it.toString(), "崩坏$it") }.toTypedArray())
        assertTrue(plan.shouldContinue)
        plan.applyQuery(keyword.copy(includeTags = setOf(tag)))
        val filtered = plan.state(first, listOf(tag))
        assertEquals(40, filtered.pending.size)
        assertEquals(SearchPath(tags = listOf(tag.name)), plan.path)
        assertEquals(0, plan.page)
        page(candidate("1", "崩坏1", TagEvidence(TagSource.STANDARD, setOf(tag), true)))
        assertEquals(SearchPath(keyword = keyword.keyword), plan.path)
        assertEquals(2, plan.page)
    }

    @Test
    fun tenConfirmedBooksKeepSearchingAndLocalRangeChangesReuseCandidates() {
        val date = LocalDate.of(2026, 12, 24)
        val query = AdvancedSearchQuery(minWords = 451234, maxWords = 451234, updatedFrom = date, updatedTo = date)
        plan.applyQuery(query)
        val matches = (0..9).map { SearchCandidate(SearchBook("$it", "a+", words = 451234, updated = date)) }
        val comic = SearchCandidate(SearchBook("漫画", "a+", pages = 451234, updated = date))
        val first = page(*matches.toTypedArray(), comic)
        assertEquals(10, first.books.size)
        assertTrue(plan.shouldContinue)
        plan.applyQuery(query.copy(minWords = null, maxWords = 451233))
        val second = plan.state(first, catalog)
        assertEquals(11, second.candidates)
        assertTrue(second.books.isEmpty())
        assertEquals(1, plan.page)
        assertTrue(plan.shouldContinue)
    }

    @Test
    fun firstRoundCountsUniqueCandidatesAndKeepsTheRestOfTheLastPage() {
        val query = AdvancedSearchQuery(keyword = "书", includeTags = setOf(ip))
        plan.applyQuery(query)
        fun rows(ids: IntRange) = ids.map { candidate("$it", if (it % 2 == 0) "书" else "其他") }
        repeat(100) { index ->
            val first = index * 10
            plan.accept(SearchPage(rows(first until first + 10).map {
                if (it.book.id == "999") candidate("1", "其他") else it
            }, emptyList()))
        }
        val near = plan.state(AdvancedSearchState(), catalog)
        assertEquals(999, near.candidates)
        assertEquals(1, plan.nextBatch().size)
        val batch = page(*rows(999..1008).toTypedArray())
        assertEquals(1000, batch.candidates)
        assertEquals(500, batch.pending.size)
        assertTrue(batch.books.isEmpty())
        assertFalse(plan.shouldContinue)
        assertTrue(batch.hasMore)
        val next = plan.copyForUpdate()
        next.applyQuery(query.copy(preferredTags = setOf(blocked)))
        assertEquals(1000, next.state(batch, catalog).candidates)
        assertFalse(next.shouldContinue)
        next.beginRound()
        val more = next.state(batch, catalog)
        assertEquals(1009, more.candidates)
        assertEquals("1008", more.pending.last().id)
        assertEquals(batch.pages, more.pages)
    }

    @Test
    fun onlyNewConfirmedIdsCountOnScrollAndContinuousStopsAtTheExactRequestLimit() {
        plan.applyQuery(AdvancedSearchQuery(includeTags = setOf(ip)))
        val evidence = TagEvidence(TagSource.STANDARD, setOf(ip), true)
        fun confirmed(ids: IntRange) = ids.map { candidate("$it", "书", evidence) }.toTypedArray()
        page(*confirmed(1..30))
        page(*confirmed(30..39), candidate("40", "书"))
        assertTrue(plan.shouldContinue)
        page(*confirmed(40..41))
        assertTrue(plan.shouldContinue)
        plan.beginRound()
        page(*confirmed(41..65))
        page(*confirmed(66..90))
        assertTrue(plan.shouldContinue)
        assertEquals(91, page(*confirmed(91..91)).books.size)
        assertFalse(plan.shouldContinue)

        plan.beginRound(continuous = true)
        page(*confirmed(92..121))
        page(*confirmed(122..151))
        assertTrue(plan.shouldContinue)
        repeat(496) { plan.accept(SearchPage(listOf(candidate("新$it", "书")), emptyList())) }
        val last = plan.nextBatch()
        assertEquals(2, last.size)
        plan.acceptBatch(last, last.associateWith {
            Result.success(SearchPage(listOf(candidate("末${it.page}", "书")), emptyList()))
        })
        assertFalse(plan.shouldContinue)
        assertTrue(plan.nextBatch().isEmpty())
        assertTrue(plan.hasMore)
    }

    @Test
    fun outOfOrderRepliesCommitOnlyTheSuccessfulPrefixAndRetryTheGap() {
        plan.applyQuery(AdvancedSearchQuery(localOrder = LocalOrder.ORIGINAL))
        val keys = plan.nextBatch()
        assertEquals(listOf(0, 1, 2, 3), keys.map { it.page })
        fun reply(page: Int) = Result.success(SearchPage(listOf(candidate("$page", "书")), emptyList()))
        val replies = linkedMapOf(keys[2] to reply(2), keys[1] to Result.failure(IllegalStateException()))
        assertEquals(0, plan.acceptBatch(keys, replies))
        replies[keys[0]] = reply(0)
        val working = plan.copyForUpdate()
        assertTrue(runCatching { working.acceptBatch(keys, replies) }.exceptionOrNull() is IllegalStateException)
        assertEquals(0, plan.page)
        assertEquals(1, working.page)
        assertEquals(listOf("0"), working.state(AdvancedSearchState(), catalog).books.map { it.id })
        working.beginRound()
        val retry = working.nextBatch()
        assertEquals(listOf(1, 2, 3, 4), retry.map { it.page })
        working.acceptBatch(retry, retry.reversed().associateWith { reply(it.page) })
        assertEquals(listOf("0", "1", "2", "3", "4"), working.state(AdvancedSearchState(), catalog).books.map { it.id })
    }

    @Test
    fun endedPathDiscardsSpeculativeSuccessOrFailureButKeepsTheOtherPath() {
        plan.applyQuery(AdvancedSearchQuery(keyword = "书", includeTags = setOf(ip)))
        val keys = plan.nextBatch()
        assertEquals(listOf(0, 0, 1, 1), keys.map { it.page })
        assertEquals(keys[0].path, keys[2].path)
        val empty = Result.success(SearchPage(emptyList(), emptyList()))
        val hit = Result.success(SearchPage(listOf(candidate("1", "书")), emptyList()))
        val replies = mapOf(keys[0] to empty, keys[1] to hit, keys[2] to Result.failure(IllegalStateException()))
        assertEquals(3, plan.acceptBatch(keys, replies))
        assertEquals(2, plan.state(AdvancedSearchState(), catalog).pages)
        val next = plan.nextBatch()
        assertTrue(next.all { it.path == keys[1].path })
        assertEquals(listOf(1, 2, 3, 4), next.map { it.page })
        assertEquals(keys.last(), next.first())
        val late = Result.success(SearchPage(listOf(candidate("2", "书")), emptyList()))
        assertFalse(plan.endsEarly(next, mapOf(next[0] to late)))
        assertTrue(plan.endsEarly(next, mapOf(next[0] to late, next[1] to late)))
        plan.acceptBatch(next, mapOf(next[0] to hit, next[1] to late))
        val ended = plan.state(AdvancedSearchState(), catalog)
        assertEquals(3, ended.pages)
        assertEquals(1, ended.candidates)
        assertFalse(ended.hasMore)
    }

    @Test
    fun wordBandSupplementSharesBudgetAndDoesNotReplaceExactChecksOrCrossRangeCursor() {
        val query = AdvancedSearchQuery(keyword = "mod", minWords = 451_234L, maxWords = 500_000L)
        plan.applyQuery(query)
        assertEquals(SearchPath(keyword = "mod"), plan.path)
        fun entry(id: String, count: Long) = SearchCandidate(SearchBook(id, "Mod", words = count))
        page(entry("edge", 500_000L))
        assertEquals(SearchPath(keyword = "mod", wordBand = WordBand.MEDIUM), plan.path)
        val result = page(entry("too-short", 451_233L), entry("exact", 451_234L), entry("edge", 500_000L))
        assertEquals(listOf("edge", "exact"), result.books.map { it.id })
        assertEquals(3, result.candidates)
        assertEquals(2, result.pages)
        plan.applyQuery(query.copy(maxWords = 800_000L))
        val widened = plan.state(result, catalog)
        assertEquals(listOf("作品 1 页", "字数 1 页"), widened.pathProgress)
        assertEquals(listOf("edge", "exact"), widened.books.map { it.id })
        assertEquals(1, plan.page)
        page(entry("new", 620_000L))
        assertEquals(SearchPath(keyword = "mod"), plan.path)
        assertEquals(2, plan.page)
        assertTrue(WordBand.SHORT.covers(null, 299_999L))
        assertTrue(WordBand.EPIC.covers(2_000_001L, null))
        assertFalse(WordBand.entries.any { it.covers(null, null) })
    }

    @Test
    fun sameNamedImpressionRequiresItsOwnEvidenceAndAnyDoesNotRequestIntersection() {
        val impression = SearchTag(ip.name, TagType.IMPRESSION)
        assertEquals(listOf("崩坏 · 作品印象", "后宫", "崩坏 · IP"),
            listOf(blocked, ip, impression).tagLabels(setOf(impression)))
        val condition = AdvancedSearchQuery(includeTags = setOf(impression)).conditions().single()
        assertEquals("崩坏 · 作品印象", condition.label)
        val query = AdvancedSearchQuery(includeTags = setOf(impression, blocked), matchAllTags = false)
        plan.applyQuery(query)
        assertEquals(SearchPath(tags = listOf(ip.name)), plan.path)
        val flat = TagEvidence(TagSource.STANDARD, setOf(SearchTag(ip.name)), false)
        val first = page(candidate("1", "书", flat))
        assertTrue(first.books.isEmpty())
        assertEquals(1, first.pending.size)
        page()
        assertTrue(plan.path.legacy)
        val confirmed = TagEvidence(TagSource.IMPRESSION, setOf(impression), true)
        val next = page(candidate("1", "书", confirmed))
        assertEquals(listOf("1"), next.books.map { it.id })
        assertTrue(next.pending.isEmpty())
    }

    @Test
    fun optionalTagsRankConfirmedEvidenceWithoutFilteringOrAddingRemoteConditions() {
        val impression = SearchTag(ip.name, TagType.IMPRESSION)
        val query = AdvancedSearchQuery(keyword = "书", preferredTags = setOf(ip, impression))
        plan.applyQuery(query)
        assertTrue(plan.nextBatch().all { it.path == SearchPath(keyword = "书") })
        val typed = TagEvidence(TagSource.STANDARD, setOf(ip), true)
        val extra = TagEvidence(TagSource.IMPRESSION, setOf(impression), false)
        val conflict = typed.copy(tags = setOf(blocked))
        val ranked = page(candidate("none", "书"), candidate("one", "书一", typed),
            candidate("both", "一本书", typed, extra), candidate("conflict", "书二", typed, conflict))
        assertEquals(listOf("both", "one", "none", "conflict"), ranked.books.map { it.id })
        assertTrue(ranked.pending.isEmpty())
        assertTrue(ranked.books.last().preferredHits.isEmpty())
        plan.applyQuery(query.copy(includeTags = setOf(blocked), preferredTags = setOf(ip)))
        val strict = plan.state(ranked, catalog)
        assertTrue(strict.books.isEmpty())
        assertEquals(listOf("none", "conflict"), strict.pending.map { it.id })
        val manual = query.copy(localOrder = LocalOrder.WORDS_DESC)
        val candidates = listOf(candidate("a", "书"), candidate("b", "书", typed), candidate("c", "书"))
            .map { it.copy(book = it.book.copy(words = if (it.book.id == "c") 100L else 10L)) }
        val sorted = AdvancedSearchFilter(manual, catalog, emptyList()).filter(candidates)
        assertEquals(listOf("c", "b", "a"), sorted.books.map { it.id })
    }

    @Test
    fun tagModeMovesOneTagAndLeavesSameNamedImpressionsIndependent() {
        val impression = SearchTag(ip.name, TagType.IMPRESSION)
        val draft = AdvancedSearchDraft(AdvancedSearchQuery(includeTags = setOf(ip, impression)))
        draft.tagMode = TagMode.PREFER
        draft.toggleTag(ip)
        assertEquals(setOf(impression), draft.query.includeTags)
        assertEquals(setOf(ip), draft.query.preferredTags)
        val removed = draft.query.conditions().single { it.mode == TagMode.PREFER }.without
        assertEquals(setOf(impression), removed.selectedTags)
        draft.tagMode = TagMode.EXCLUDE
        draft.toggleTag(ip)
        assertTrue(draft.query.preferredTags.isEmpty())
        assertEquals(setOf(ip), draft.query.excludeTags)
        draft.toggleTag(ip)
        assertEquals(removed, draft.query)
        draft.reset(SearchGroup.TAGS)
        assertEquals(AdvancedSearchQuery(), draft.query)
        assertEquals(TagMode.INCLUDE, draft.tagMode)
    }

    @Test
    fun changingTagsKeepsOnlySharedKeywordPagesAndChangingWordsDiscardsThem() {
        val query = AdvancedSearchQuery(keyword = "a+[", includeTags = setOf(ip), exact = true)
        plan.applyQuery(query)
        val full = TagEvidence(TagSource.STANDARD, setOf(ip, blocked), true)
        page(candidate("1", "A+[", full), candidate("2", "A+[续", full))
        page(candidate("3", "a+[", full))
        plan.applyQuery(query.copy(includeTags = setOf(blocked)))
        val changed = plan.state(AdvancedSearchState(), catalog)
        assertEquals(1, changed.pages)
        assertEquals(2, changed.candidates)
        assertEquals(listOf("1"), changed.books.map { it.id })
        plan.applyQuery(query.copy(keyword = "新词"))
        val fresh = plan.state(changed, catalog)
        assertEquals(0, fresh.pages)
        assertEquals(0, fresh.candidates)
        assertTrue(fresh.books.isEmpty())
    }

    @Test
    fun detailEvidenceOnlyUpdatesTheOpenedIdWithoutSpendingAPage() {
        plan.applyQuery(AdvancedSearchQuery(includeTags = setOf(ip), excludeTags = setOf(blocked)))
        val text = TagEvidence(TagSource.STANDARD, setOf(SearchTag(ip.name)), false)
        val first = page(candidate("1", "同名", text), candidate("2", "同名", text))
        assertEquals(2, first.pending.size)
        val full = TagEvidence(TagSource.STANDARD, setOf(ip), true)
        plan.supplement("3", setOf(full))
        plan.supplement("2", setOf(full))
        val resolved = plan.state(first, catalog)
        assertEquals(listOf("2"), resolved.books.map { it.id })
        assertEquals(listOf("1"), resolved.pending.map { it.id })
        assertEquals(1, resolved.pages)
        assertEquals(2, resolved.candidates)
        assertEquals(1, plan.page)
    }

    @Test
    fun localFiltersReusePagesAndRejectMissingValuesBeforeTagClassification() {
        val metrics = mapOf(SearchMetric.CHAPTERS to 42L, SearchMetric.TOTAL_CLICK to 5_000_000_000L,
            SearchMetric.REVIEWS to 0L)
        val book = SearchBook("001", "书", comic = false, inShelf = false, chapterTitle = "新章 Mod+[", metrics = metrics)
        plan.applyQuery(AdvancedSearchQuery(includeTags = setOf(ip)))
        val first = page(
            SearchCandidate(book),
            SearchCandidate(book.copy(id = "1")),
            SearchCandidate(book.copy(id = "2", metrics = metrics - SearchMetric.REVIEWS)),
            SearchCandidate(book.copy(id = "3", inShelf = null)),
            SearchCandidate(book.copy(id = "4", comic = true)),
            SearchCandidate(book.copy(id = "5", chapterTitle = "另一章")),
        )
        val query = first.query.copy(
            inShelf = false, comic = false, chapterTitle = " mod+[ ",
            ranges = mapOf(
                SearchMetric.CHAPTERS to MetricRange(42, 42),
                SearchMetric.TOTAL_CLICK to MetricRange(min = 5_000_000_000L),
                SearchMetric.REVIEWS to MetricRange(max = 0),
            ),
        ).snapshot()
        plan.applyQuery(query)
        val refined = plan.state(first, catalog)
        assertTrue(refined.books.isEmpty())
        assertEquals(listOf("001", "1"), refined.pending.map { it.id })
        plan.applyQuery(query.copy(bookId = " 001 ").snapshot())
        val exact = plan.state(refined, catalog)
        assertEquals(listOf("001"), exact.pending.map { it.id })
        assertEquals(1, exact.pages)
        assertEquals(6, exact.candidates)
    }

    @Test
    fun metricAndTimestampSortKeepTiesStableAndUnknownLastInBothDirections() {
        val day = LocalDate.of(2026, 12, 24)
        val metric = SearchMetric.TOTAL_FAVOR
        val base = SearchBook("1", "书", updatedAt = day.atTime(12, 0, 1), metrics = mapOf(metric to Long.MAX_VALUE))
        val candidates = listOf(
            base, SearchBook("2", "书"), base.copy(id = "3"),
            base.copy(id = "4", updatedAt = day.atTime(12, 0, 0), metrics = mapOf(metric to 0L)),
        ).map { SearchCandidate(it) }
        fun sorted(order: LocalOrder): List<String> {
            val query = AdvancedSearchQuery(localOrder = order, sortMetric = metric)
            return AdvancedSearchFilter(query, catalog, emptyList()).filter(candidates).books.map { it.id }
        }
        assertEquals(listOf("1", "3", "4", "2"), sorted(LocalOrder.METRIC_DESC))
        assertEquals(listOf("4", "1", "3", "2"), sorted(LocalOrder.METRIC_ASC))
        assertEquals(listOf("1", "3", "4", "2"), sorted(LocalOrder.UPDATED_DESC))
        assertEquals(listOf("4", "1", "3", "2"), sorted(LocalOrder.UPDATED_ASC))
    }

    @Test
    fun comicPagesHaveTheirOwnUnitAndMetricsMergeAcrossSources() {
        val range = mapOf(SearchMetric.COMIC_PAGES to MetricRange(10, 20))
        val query = AdvancedSearchQuery(comic = true, ranges = range)
        assertTrue(query.validationError() == null)
        assertTrue(query.copy(minWords = 1).validationError() != null)
        assertTrue(query.copy(comic = false).validationError() != null)
        assertTrue(MetricRange(-1, 5).validationError() != null)
        assertTrue(MetricRange(10, 5).validationError() != null)
        val first = SearchBook("1", "漫画", comic = true, pages = 20, metrics = mapOf(SearchMetric.COMIC_PAGES to 20L))
        val second = SearchBook("1", "漫画", metrics = mapOf(SearchMetric.WEEK_CLICK to 23L))
        val merged = SearchCandidate(first).merge(SearchCandidate(second))
        val result = AdvancedSearchFilter(query, catalog, emptyList()).filter(listOf(merged)).books.single()
        assertEquals(23L, result.metrics[SearchMetric.WEEK_CLICK])
        assertEquals(20L, result.pages)
        assertTrue(result.words == null)
    }

    @Test
    fun untypedDisplayNamesCollapseWithoutCollapsingDistinctSources() {
        val plain = SearchTag(ip.name)
        val impression = SearchTag(ip.name, TagType.IMPRESSION)
        val text = TagEvidence(TagSource.STANDARD, setOf(plain), false)
        val typed = TagEvidence(TagSource.STANDARD, setOf(ip), true)
        val custom = TagEvidence(TagSource.IMPRESSION, setOf(impression), true)
        plan.applyQuery(AdvancedSearchQuery(includeTags = setOf(ip)))
        plan.accept(SearchPage(listOf(candidate("1", "书", text, typed)), listOf(plain)))
        val first = plan.state(AdvancedSearchState(hotTags = listOf(plain)), catalog)
        assertEquals(listOf(ip), first.relatedTags)
        assertEquals(listOf(ip), first.hotTags)
        assertEquals(setOf(ip), first.books.single().tags)
        plan.supplement("1", setOf(custom))
        val next = plan.state(first, catalog)
        assertEquals(setOf(ip, impression), next.books.single().tags)
        assertFalse(plain in next.tags)
    }

    @Test
    fun publicationFiltersUseWholeValuesAndKeepAllChoicesUntilTheKeywordChanges() {
        val query = AdvancedSearchQuery(keyword = "书", bookSource = " 1 ", originalAuthor = true).snapshot()
        assertEquals("本站首发", query.bookSource)
        assertEquals("", normalizeBookSource(null))
        assertEquals("", normalizeBookSource("　 \t"))
        plan.applyQuery(query)
        fun entry(id: String, source: String, original: Boolean?) = SearchCandidate(
            SearchBook(id, "书", bookSource = normalizeBookSource(source), originalAuthor = original),
        )
        val first = page(
            entry("1", "本站首发", true), entry("2", "1", null), entry("3", "2", false),
            entry("4", "  甲站 首发 ", false), entry("5", "甲站 首发专区", true), entry("6", "  ", false),
        )
        assertEquals(listOf("1"), first.books.map { it.id })
        assertEquals(listOf("本站首发", "其他网站首发", "甲站 首发", "甲站 首发专区"), first.bookSources)
        plan.applyQuery(query.copy(bookSource = " 甲站 首发 ", originalAuthor = false).snapshot())
        val custom = plan.state(first, catalog)
        assertEquals(listOf("4"), custom.books.map { it.id })
        assertEquals(first.bookSources, custom.bookSources)
        plan.applyQuery(query.copy(bookSource = "2", originalAuthor = false).snapshot())
        assertEquals(listOf("3"), plan.state(custom, catalog).books.map { it.id })
        plan.applyQuery(AdvancedSearchQuery(keyword = "书"))
        val reset = plan.state(custom, catalog)
        assertEquals(6, reset.books.size)
        assertEquals(1, reset.pages)
        plan.applyQuery(AdvancedSearchQuery(keyword = "别的词"))
        assertEquals(listOf("本站首发"), plan.state(reset, catalog).bookSources)
    }

    @Test
    fun duplicateBooksFillMissingPublicationFieldsAndKeepConflictsOutOfPending() {
        val query = AdvancedSearchQuery(
            keyword = "书", bookSource = "本站首发", originalAuthor = false, includeTags = setOf(ip),
        )
        plan.applyQuery(query)
        val book = SearchBook("1", "书", bookSource = "本站首发")
        val missing = page(SearchCandidate(book))
        assertTrue(missing.pending.isEmpty())
        val filled = page(SearchCandidate(book.copy(bookSource = "", originalAuthor = false)))
        assertEquals(listOf("1"), filled.pending.map { it.id })
        assertEquals(1, filled.candidates)
        val conflict = page(SearchCandidate(book.copy(bookSource = "其他网站首发", originalAuthor = true)))
        assertTrue(conflict.pending.isEmpty())
        assertTrue(conflict.books.isEmpty())
        assertEquals(listOf("本站首发", "其他网站首发"), conflict.bookSources)
    }

    @Test
    fun removingTagRestoresNativeKeywordOrderEvenForBooksFirstSeenOnTheTagPage() {
        val query = AdvancedSearchQuery(keyword = "书", includeTags = setOf(ip), localOrder = LocalOrder.ORIGINAL)
        plan.applyQuery(query)
        page(candidate("A", "书"))
        page(candidate("X", "书"), candidate("tag-only", "书"))
        page(candidate("B", "书"), candidate("X", "书"))
        plan.supplement("X", setOf(TagEvidence(TagSource.STANDARD, setOf(ip), true)))
        plan.applyQuery(query.copy(includeTags = emptySet()))
        val remaining = plan.state(AdvancedSearchState(), catalog)
        assertEquals(listOf("A", "B", "X"), remaining.books.map { it.id })
        assertEquals(setOf(ip), remaining.books.last().tags)
        assertEquals(2, plan.page)
        assertEquals(2, remaining.pages)
    }

    @Test
    fun removingOneOfThreePathsReplaysSharedFieldsInResponseOrder() {
        val metric = SearchMetric.WEEK_CLICK
        val query = AdvancedSearchQuery(
            keyword = "书", includeTags = setOf(ip, blocked), matchAllTags = false,
            localOrder = LocalOrder.METRIC_DESC, sortMetric = metric,
        )
        fun hit(id: String, clicks: Long) = SearchCandidate(
            SearchBook(id, "书", metrics = mapOf(metric to clicks)),
            setOf(TagEvidence(TagSource.STANDARD, setOf(ip), true)),
        )
        plan.applyQuery(query)
        page(hit("A", 7)) // 关键词，第 0 页
        page(hit("X", 5)) // 保留的标签
        page(hit("Y", 12)) // 即将移除的标签
        page(hit("X", 9)) // 关键词，第 1 页
        plan.applyQuery(query.copy(includeTags = setOf(ip)))
        val result = plan.state(AdvancedSearchState(), catalog)
        assertEquals(listOf("X", "A"), result.books.map { it.id })
        assertEquals(9L, result.books.first().metrics[metric])
        assertEquals(3, result.pages)
    }

    @Test
    fun explicitImpressionReopensSkippedLegacyPathButNeverReopensAnExhaustedPage() {
        val inferred = AdvancedSearchQuery(includeTags = setOf(SearchTag(ip.name)))
        val explicit = inferred.copy(includeTags = setOf(SearchTag(ip.name, TagType.IMPRESSION)))
        plan.applyQuery(inferred)
        val initial = plan.state(AdvancedSearchState(), catalog)
        assertFalse(plan.path.legacy)
        assertFalse(page().hasMore)
        plan.applyQuery(explicit)
        assertTrue(plan.state(initial, catalog).hasMore)
        assertTrue(plan.path.legacy)
        assertEquals(0, plan.page)
        val exhausted = page()
        assertFalse(exhausted.hasMore)
        plan.applyQuery(inferred)
        plan.state(exhausted, catalog)
        plan.applyQuery(explicit)
        assertFalse(plan.state(exhausted, catalog).hasMore)
    }

    @Test
    fun accountChangeKeepsOnlyTheSubmittedQueryOrTheLastAppliedQueryForManualRetry() {
        val old = AdvancedSearchQuery(keyword = "旧", inShelf = true)
        val submitted = AdvancedSearchQuery(keyword = "新", inShelf = false)
        val previous = AdvancedSearchState(
            query = old, books = listOf(SearchBook("1", "旧", inShelf = true)),
            pending = listOf(SearchBook("2", "旧")), tags = catalog, candidates = 2, pages = 1,
            loading = true, continuous = true,
        )
        val changed = previous.forNewReader(submitted)
        assertEquals(AdvancedSearchState(query = submitted), changed)
        val resumed = previous.forNewReader(null)
        assertTrue(resumed.error != null)
        assertEquals(AdvancedSearchState(query = old, error = resumed.error), resumed)
        val metadata = AdvancedSearchPlan().state(resumed, catalog)
        assertEquals(old, metadata.query)
        assertTrue(metadata.books.isEmpty())
        assertTrue(AdvancedSearchState().forNewReader(null).error == null)
    }
}
