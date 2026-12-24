package com.xiyunmn.cwmhook.host.bookshelf

import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.lang.reflect.Method

internal data class ShelfBook(
    val bookId: String,
    val title: String,
    val author: String?,
    val description: String?,
    val introduce: String?,
    val coverUrl: String?,
    val tags: Set<String>,
)

/** 目录页也会直接传入 BookInfo。可选字段缺失不影响原有的章节导出。 */
internal class ShelfBookMapper(private val type: Class<*>) {
    private fun getter(name: String) = runCatching { type.getMethod(name) }.getOrNull()
    private fun Method?.string(info: Any): String? {
        val method = this ?: return null
        return runCatching { method.invoke(info) as? String }.getOrNull()
    }

    private val id = getter("getBook_id")
    private val name = getter("getBook_name")
    private val author = getter("getAuthor_name")
    private val description = getter("getDescription")
    private val introduce = getter("getIntroduce")
    private val cover = getter("getCover")
    private val tags = getter("getTag_list")
    private val tag = getter("getTag")
    private var tagName: Method? = null

    fun requireSearchFields() {
        check(id != null && name != null && author != null) { "Missing BookInfo ID, title or author" }
    }

    fun read(info: Any, includeTags: Boolean = false): ShelfBook? {
        val bookId = id.string(info)?.takeIf { it.isNotBlank() } ?: return null
        return ShelfBook(
            bookId, name.string(info) ?: bookId, author.string(info),
            description.string(info), introduce.string(info), cover.string(info),
            if (includeTags) readTags(info) else emptySet(),
        )
    }

    private fun readTags(info: Any): Set<String> {
        val names = linkedSetOf<String>()
        val items = runCatching { tags?.invoke(info) as? List<*> }.getOrNull()
        for (item in items.orEmpty()) {
            if (item == null) continue
            if (tagName == null) {
                tagName = runCatching { item.javaClass.getMethod("getTag_name") }.getOrNull()
            }
            tagName.string(item)?.trim()?.takeIf { it.isNotEmpty() }?.let(names::add)
        }
        if (names.isEmpty()) {
            tag.string(info)?.split(',')?.map { it.trim() }?.filterTo(names) { it.isNotEmpty() }
        }
        return names
    }
}

internal class ShelfBooks(loader: ClassLoader) {
    private val factory = Class.forName(CiweiMaoClasses.DAO_FACTORY, false, loader)
        .getMethod("getShelfBookInfoDao")
    val daoType: Class<*> = factory.returnType
    val rowType: Class<*> = Class.forName(ShelfHost.SHELF_BOOK_INFO, false, loader)
    private val info = rowType.getMethod("getBook_info")
    private val mapper = ShelfBookMapper(info.returnType)
    private val byShelf by lazy { daoType.getMethod("queryByAll", String::class.java) }

    fun requireSearchSupport() {
        check(List::class.java.isAssignableFrom(byShelf.returnType)) { "Unexpected queryByAll result type" }
        mapper.requireSearchFields()
    }

    /** 仅导出沿用原 queryAll 的范围、顺序和首次命中规则。 */
    fun allForExport(): List<ShelfBook> {
        val dao = factory.invoke(null) ?: return emptyList()
        val rows = daoType.getMethod("queryAll").invoke(dao) as? List<*> ?: return emptyList()
        return rows.mapNotNull { book(it, includeTags = false) }.distinctBy { it.bookId }
    }

    // 371 的 queryByAll_all / queryByReadtime_all 会先 deleteSame，不能用于只读查询。
    fun inGroup(shelfId: String): List<ShelfBook> {
        val dao = checkNotNull(factory.invoke(null)) { "Shelf book DAO unavailable" }
        val rows = byShelf.invoke(dao, shelfId) as? List<*> ?: error("queryByAll returned no list")
        val books = rows.mapNotNull { book(it, includeTags = true) }
        check(rows.isEmpty() || books.isNotEmpty()) { "No readable BookInfo in group" }
        return books
    }

    private fun book(row: Any?, includeTags: Boolean): ShelfBook? {
        val value = row?.let { info.invoke(it) } ?: return null
        return mapper.read(value, includeTags)
    }
}
