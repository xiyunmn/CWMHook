package com.xiyunmn.cwmhook.feature.advancedsearch

import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.feature.bookshield.BookShieldFeature
import com.xiyunmn.cwmhook.feature.bookshield.ShieldBook
import com.xiyunmn.cwmhook.feature.bookshield.ShieldHit
import com.xiyunmn.cwmhook.feature.bookshield.ShieldHistory
import com.xiyunmn.cwmhook.feature.bookshield.ShieldRules
import com.xiyunmn.cwmhook.feature.bookshield.shieldTags

/** 搜索计划始终按完整命中集控制请求。展示投影只在工作线程重建。 */
internal class SearchShield private constructor(
    val rules: ShieldRules,
    val visible: SearchMatches,
    val hidden: Map<String, ShieldHit>,
    private val checked: Map<String, SearchCandidate>,
    private val additions: List<ShieldHit>,
) {
    fun committed() {
        if (rules !== active()) return
        ShieldHistory.record(ShieldArea.ADVANCED, additions)
    }

    companion object {
        fun active() = BookShieldFeature.rules.takeIf { it.applies(ShieldArea.ADVANCED) && !BookShieldFeature.showSearch }

        fun project(matches: SearchMatches, candidates: Map<String, SearchCandidate>, last: SearchShield?): SearchShield? {
            val rules = active() ?: return null
            val previous = last?.takeIf { it.rules === rules }
            val checked = HashMap<String, SearchCandidate>()
            val hidden = linkedMapOf<String, ShieldHit>()
            val additions = mutableListOf<ShieldHit>()
            fun allowed(book: SearchBook): Boolean {
                val source = candidates[book.id] ?: return true
                checked[book.id] = source
                val hit = if (previous?.checked?.get(book.id) === source) {
                    previous.hidden[book.id]
                } else {
                    val data = source.book
                    val facts = ShieldBook(data.id, data.title, data.author,
                        data.category?.id.takeIf { data.comic == false },
                        if (rules.needsTags) source.evidence.shieldTags() else emptySet(),
                        data.words.takeIf { data.comic == false })
                    rules.match(facts)?.let { ShieldHit(facts, it) }
                }
                if (hit != null) {
                    hidden[book.id] = hit
                    if (previous?.hidden?.containsKey(book.id) != true) additions += hit
                }
                return hit == null
            }
            val books = matches.books.filter(::allowed)
            val pending = matches.pending.filter(::allowed)
            val visible = SearchMatches(
                if (previous != null && previous.visible.books == books) previous.visible.books else books,
                if (previous != null && previous.visible.pending == pending) previous.visible.pending else pending,
            )
            return SearchShield(rules, visible, hidden, checked, additions)
        }
    }
}
