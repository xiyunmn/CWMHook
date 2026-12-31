package com.xiyunmn.cwmhook.feature.fulltextsearch

import com.xiyunmn.cwmhook.host.listening.ReaderCatalogHost.Chapter
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextTest {
    @Test fun historyIsScopedAndKeepsTenRecentDistinctTerms() {
        val key = BookSearchHistory.historyKey("12", "34")
        assertNotEquals(key, BookSearchHistory.historyKey("12", "35"))
        assertNotEquals(key, BookSearchHistory.historyKey("13", "34"))
        assertNotEquals(key, BookSearchHistory.historyKey("1", "234"))
        val terms = (1..11).map { "第${it}章" }
        val recent = BookSearchHistory.recent(terms, " 第3章 ")
        assertEquals(listOf("第3章", "第1章", "第2章") + terms.subList(3, 10), recent)
        val special = BookSearchHistory.recent(recent, "长安,洛阳，\"夜\"")
        assertEquals(special, BookSearchHistory.decode(JSONArray(special).toString()))
        assertTrue(BookSearchHistory.decode("bad json").isEmpty())
    }

    @Test fun bookmarkResolvesIndividualMatchesAndGapsFromPageBoundaries() {
        val matches = ChapterHits(Chapter("2", "第二章", false, true, false), before = 40, count = 3)
        val text = "甲长安乙长安丙\n无匹配\n长安"
        val second = matches.atPage(text, "长安", 4, 8)
        assertEquals(42, second.ordinal)
        assertEquals(1, second.match)
        assertEquals(41, second.adjacent(-1))
        assertEquals(43, second.adjacent(1))
        val gap = matches.atPage(text, "长安", 8, 12)
        assertNull(gap.row)
        assertEquals(42, gap.adjacent(-1))
        assertEquals(43, gap.adjacent(1))
        assertEquals(12, matches.match(text, "长安", 43)?.row?.offset)
        assertNull(matches.match(text, "长安", 44))
    }

    @Test fun catalogJumpAcrossEmptyChapterUsesAdjacentChaptersInCatalogOrder() {
        val chapter = Chapter("1", "无命中", false, true, false)
        val a = ChapterHits(Chapter("91", "前章", false, true, false), 0, 3)
        val b = ChapterHits(chapter, 3, 0)
        val c = ChapterHits(Chapter("24", "后章", false, true, false), 3, 2)
        val gap = b.atPage("正文", "长安", 0, 2)
        val entries = listOf(a, b, c)
        assertEquals(a, entries.single { it.contains(gap.adjacent(-1)) })
        assertEquals(c, entries.single { it.contains(gap.adjacent(1)) })
    }

    @Test fun countsWholeBookBeforePagingAndResumesAfterLastMergedMatch() = runBlocking {
        val chapters = listOf("甲长安长安乙\n".repeat(128), "无命中", "长安\n".repeat(33))
        val results = SearchResults("长安")
        chapters.forEachIndexed { index, body ->
            results.add(Chapter(index.toString(), "", false, true, false), body, 40)
        }
        assertEquals(289, results.hits)
        val rows = results.takeRows().toMutableList()
        assertEquals(40, rows.size)
        while (results.pending) {
            results.expand(rows.size + 40) { chapters[it.id.toInt()] }
            rows.addAll(results.takeRows())
        }
        assertEquals(161, rows.size)
        assertEquals(289, rows.sumOf { it.matches.size })
        assertEquals((0 until 128).map { it * 7 }, rows.take(128).map { it.offset })
        assertEquals("2", rows.last().chapterId)
    }

    @Test fun changedChapterStopsDeferredResults() {
        val results = SearchResults("甲")
        results.add(Chapter("1", "", false, true, false), "甲\n甲", 1)
        org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            runBlocking { results.expand(10) { "乙\n甲" } }
        }
    }

    @Test fun downloadsRequirePositiveAuthorizationBeforeAndAfterPreflight() {
        fun entry(id: String, paid: Boolean = true, locked: Boolean = false) =
            Chapter(id, id, paid, readable = !locked, needsSubscription = locked)
        val candidates = listOf(
            entry("free", paid = false), entry("owned"), entry("locked", locked = true),
            entry("revoked"), entry("missing"), entry("changed", paid = false),
            entry("mismatch"), entry("denied"), entry("cached"),
        )
        val result = confirmedDownloads(candidates, lookup = { id ->
            when (id) {
                "revoked" -> entry(id, locked = true)
                "missing" -> null
                "mismatch" -> entry("other")
                "free" -> entry(id, paid = false)
                else -> entry(id)
            }
        }, authorized = { it != "denied" }, cached = { it.id == "cached" })
        assertEquals(listOf("free", "owned"), result.map { it.id })
    }

    @Test fun inlineMediaKeepsSurroundingTextButDoesNotJoinIt() {
        val text = SearchText.body("前文<img src=\"a>b\" alt=\"题注\">后文\r\n<Book{\"book_name\":\"书卡\"}>\n末尾")
        assertEquals("前文\n后文\n末尾", text)
        assertTrue(SearchText.passages("1", "", text, "文后").none())
    }

    @Test fun repeatedMatchesKeepUtf16OffsetsAcrossReflowAndRejectAmbiguousContext() {
        val body = "😀甲长安乙长安丙"
        val row = SearchText.passages("1", "", body, "长安").single()
        assertEquals(3, row.locate(body, "长安", 0))
        assertEquals(6, row.locate(body, "长安", 1))
        assertEquals(9, row.locate("图注\n$body", "长安", 1))
        assertNull(row.locate("新\n$body\n$body", "长安", 1))
        assertNull(row.locate("甲长安乙", "长安", 1))
    }

    @Test fun denseMatchesStayOrderedAndCompleteAcrossBatches() {
        val body = "长安".repeat(1500)
        val rows = SearchText.passages("1", "", body, "长安").toList()
        assertTrue(rows.size > 40)
        val offsets = rows.flatMap { row -> row.matches.indices.map { row.locate(body, "长安", it) } }
        assertEquals((0 until 3000 step 2).toList(), offsets)
    }
}
