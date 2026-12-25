package com.xiyunmn.cwmhook.feature.advancedsearch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AdvancedSearchPlanTest {
    private val ip = SearchTag("崩坏", TagType.IP)
    private val blocked = SearchTag("后宫", TagType.ATTRIBUTE)
    private val catalog = listOf(ip, blocked)

    @Test
    fun partialEvidenceCannotProveExclusionAndHardFailuresNeverReachPending() {
        val query = AdvancedSearchQuery(includeTags = setOf(ip), excludeTags = setOf(blocked), minWords = 5)
        val partial = TagEvidence(TagSource.STANDARD, setOf(ip), false)
        val full = partial.copy(complete = true)
        val denied = partial.copy(tags = setOf(blocked))
        val other = TagEvidence(TagSource.IMPRESSION, setOf(SearchTag(ip.name, TagType.IMPRESSION)), true)
        fun candidate(id: String, vararg evidence: TagEvidence) =
            SearchCandidate(SearchBook(id, "书", words = 5), evidence.toSet())

        val candidates = listOf(
            candidate("ok", full),
            candidate("partial", partial),
            candidate("conflict", partial, full.copy(tags = emptySet())),
            candidate("blocked", denied, full),
            candidate("other", other, full.copy(tags = emptySet())),
            SearchCandidate(SearchBook("missing", "字数未知")),
        )
        val matches = AdvancedSearchFilter(query, catalog, emptyList()).filter(candidates)
        assertEquals(listOf("ok"), matches.books.map { it.id })
        assertEquals(listOf("partial", "conflict"), matches.pending.map { it.id })
    }

    @Test
    fun outOfOrderRepliesCommitOnlyTheSuccessfulPrefixAndRetryTheGap() {
        val plan = AdvancedSearchPlan()
        plan.applyQuery(AdvancedSearchQuery(localOrder = LocalOrder.ORIGINAL))
        val keys = (0..2).map { SearchPageKey(plan.path, it) }
        fun reply(page: Int) = Result.success(SearchPage(listOf(SearchCandidate(SearchBook("$page", "书"))), emptyList()))

        val replies = mutableMapOf(keys[2] to reply(2), keys[1] to Result.failure(IllegalStateException()))
        assertEquals(0, plan.acceptBatch(keys, replies))
        replies[keys[0]] = reply(0)
        val working = plan.copyForUpdate()
        assertThrows(IllegalStateException::class.java) { working.acceptBatch(keys, replies) }
        assertEquals(0, plan.page)
        assertEquals(listOf("0"), working.state(AdvancedSearchState(), catalog).books.map { it.id })

        working.beginRound()
        val retry = working.nextBatch()
        assertEquals(keys[1], retry.first())
        working.acceptBatch(retry, retry.reversed().associateWith { reply(it.page) })
        val result = working.state(AdvancedSearchState(), catalog)
        assertEquals(listOf("0") + retry.map { it.page.toString() }, result.books.map { it.id })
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
