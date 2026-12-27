package com.xiyunmn.cwmhook.feature.bookshield

import com.xiyunmn.cwmhook.config.bookshield.BookShieldConfig
import com.xiyunmn.cwmhook.config.bookshield.RuleKind
import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.config.bookshield.ShieldMatch
import com.xiyunmn.cwmhook.feature.advancedsearch.TagEvidence
import com.xiyunmn.cwmhook.feature.advancedsearch.TagType

internal val TagType.shieldKind: RuleKind
    get() = when (this) {
        TagType.ATTRIBUTE -> RuleKind.ATTRIBUTE
        TagType.IP -> RuleKind.IP
        TagType.HONOR -> RuleKind.HONOR
        TagType.IMPRESSION -> RuleKind.IMPRESSION
        TagType.UNKNOWN -> RuleKind.TAG
    }

internal fun Set<TagEvidence>.shieldTags() = buildSet {
    for (row in this@shieldTags) for (tag in row.tags) {
        add(tag.type.shieldKind to tag.name)
    }
}

internal data class ShieldBook(
    val id: String,
    val title: String,
    val author: String,
    val category: String? = null,
    val tags: Set<Pair<RuleKind, String>> = emptySet(),
    val words: Long? = null,
)

internal data class ShieldHit(val book: ShieldBook, val reason: ShieldMatch)

internal class ShieldRules(val config: BookShieldConfig) {
    private val ids = config[RuleKind.ID]
    private val authors = config[RuleKind.AUTHOR]
    private val titles = config[RuleKind.TITLE]
    private val keywords = config[RuleKind.KEYWORD]
    private val categories = config[RuleKind.CATEGORY]
    private val standardTags = config[RuleKind.IP] + config[RuleKind.ATTRIBUTE] + config[RuleKind.TAG]
    val needsTags = config.rules.keys.any { it >= RuleKind.TAG }
    val needsWords = config.low != null || config.high != null
    val needsCategory = categories.isNotEmpty()
    val needsTitle = titles.isNotEmpty() || keywords.isNotEmpty()
    val needsAuthor = authors.isNotEmpty()
    val onlyIds = config.rules.size == 1 && ids.isNotEmpty() && !needsWords

    fun applies(area: ShieldArea) = config.active && area in config.areas

    fun matchId(id: String) = if (id in ids) ShieldMatch(RuleKind.ID, id) else null

    fun needsTagLookup(book: ShieldBook): Boolean {
        if (standardTags.isNotEmpty() && book.tags.none { (kind, _) ->
                kind == RuleKind.TAG || kind == RuleKind.IP || kind == RuleKind.ATTRIBUTE
            }) return true
        return config[RuleKind.HONOR].isNotEmpty() && book.tags.none { it.first == RuleKind.HONOR } ||
            config[RuleKind.IMPRESSION].isNotEmpty() && book.tags.none { it.first == RuleKind.IMPRESSION }
    }

    fun missingEvidence(book: ShieldBook) =
        needsTitle && book.title.isBlank() || needsAuthor && book.author.isBlank() ||
            needsTags && book.tags.isEmpty() || needsCategory && book.category.isNullOrBlank() ||
            needsWords && (book.words ?: 0) <= 0

    fun match(book: ShieldBook): ShieldMatch? {
        matchId(book.id)?.let { return it }
        if (needsAuthor) {
            val author = BookShieldConfig.normalized(book.author)
            if (author in authors) return ShieldMatch(RuleKind.AUTHOR, author)
        }
        if (needsTitle) {
            val title = BookShieldConfig.normalized(book.title)
            if (title in titles) return ShieldMatch(RuleKind.TITLE, title)
            keywords.firstOrNull { title.contains(it) }?.let { return ShieldMatch(RuleKind.KEYWORD, it) }
        }
        if (book.category != null && book.category in categories) {
            return ShieldMatch(RuleKind.CATEGORY, book.category, categoryName = config.categoryNames[book.category])
        }
        for ((kind, name) in book.tags) {
            val normalized = BookShieldConfig.normalized(name)
            if (normalized in config[kind]) return ShieldMatch(kind, normalized)
            // 部分作品列表只下发逗号分隔的 tag。仅匹配完整的普通标签名，明确类型优先。
            if (kind == RuleKind.TAG && normalized in standardTags && book.tags.none {
                    it.first != RuleKind.TAG && BookShieldConfig.normalized(it.second) == normalized
                }) {
                val selected = if (normalized in config[RuleKind.IP]) RuleKind.IP else RuleKind.ATTRIBUTE
                return ShieldMatch(selected, normalized)
            }
        }
        val words = book.words?.takeIf { it > 0 } ?: return null
        config.low?.let { if (words <= it) return ShieldMatch(null, it.toString()) }
        config.high?.let { if (words >= it) return ShieldMatch(null, it.toString(), upper = true) }
        return null
    }
}

internal object ShieldHistory {
    data class Entry(val area: ShieldArea, val hit: ShieldHit)
    data class Snapshot(val hidden: Int, val protectedPages: Int, val missing: Int, val entries: List<Entry>)

    private val entries = ArrayDeque<Entry>()
    private var hidden = 0
    private var protectedPages = 0
    private var missing = 0

    @Synchronized
    fun record(area: ShieldArea, hits: Collection<ShieldHit>, protected: Int = 0, incomplete: Int = 0) {
        protectedPages += protected
        missing += incomplete
        for (hit in hits) {
            hidden++
            if (entries.size == 400) entries.removeLast()
            entries.addFirst(Entry(area, hit))
        }
    }

    @Synchronized
    fun snapshot() = Snapshot(hidden, protectedPages, missing, entries.toList())

    @Synchronized
    fun clear() {
        entries.clear()
        hidden = 0
        protectedPages = 0
        missing = 0
    }
}
