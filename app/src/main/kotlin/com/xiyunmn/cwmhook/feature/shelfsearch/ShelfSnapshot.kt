package com.xiyunmn.cwmhook.feature.shelfsearch

import com.xiyunmn.cwmhook.host.bookshelf.ShelfBook
import com.xiyunmn.cwmhook.host.bookshelf.ShelfGroup
import com.xiyunmn.cwmhook.host.bookshelf.ShelfHost

internal data class ShelfMatch(
    val book: ShelfBook,
    val groups: MutableSet<ShelfGroup> = linkedSetOf(),
    val tags: MutableSet<String> = linkedSetOf(),
) {
    fun matches(keyword: String, selected: Set<ShelfGroup>, required: Set<String>): Boolean =
        (selected.isEmpty() || groups.any { it in selected }) && tags.containsAll(required) &&
            (keyword.isEmpty() || book.title.contains(keyword, true) || book.author?.contains(keyword, true) == true)
}

internal data class ShelfSnapshot(val groups: List<ShelfGroup>, val matches: List<ShelfMatch>) {
    val tags = matches.flatMap { it.tags }.distinct().sorted()
    val withoutTags = matches.count { it.tags.isEmpty() }

    companion object {
        fun read(host: ShelfHost, reader: String, stale: () -> Boolean): ShelfSnapshot? {
            if (stale() || host.currentReader() != reader) return null
            val groups = host.groups(reader)
            val cachedTags = host.books.loadCachedTagsByBookId()
            val byId = linkedMapOf<String, ShelfMatch>()
            for (group in groups) {
                if (stale() || host.currentReader() != reader) return null
                for (book in host.books.inGroup(group.id, cachedTags)) {
                    val match = byId.getOrPut(book.bookId) { ShelfMatch(book) }
                    match.groups.add(group)
                    match.tags.addAll(book.tags)
                }
            }
            return if (stale() || host.currentReader() != reader) null else ShelfSnapshot(groups, byId.values.toList())
        }
    }
}
