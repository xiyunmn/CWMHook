package com.xiyunmn.cwmhook.host.bookshelf

import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import org.json.JSONObject
import java.lang.reflect.Method

internal data class ShelfBook(
    val bookId: String,
    val title: String,
    val author: String?,
    val description: String?,
    val introduce: String?,
    val coverUrl: String?,
    val tags: Set<String>,
    val totalWordCount: Long = 0L,
    val lastReadChapter: String? = null,
    val latestChapter: String? = null,
    val updateLabel: String? = null,
)

/** 目录页也会直接传入 BookInfo。可选字段缺失不影响原有的章节导出。 */
internal class ShelfBookMapper(private val type: Class<*>) {
    private fun getter(name: String, owner: Class<*>? = type) = runCatching { owner?.getMethod(name) }.getOrNull()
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
    private val wordCount = getter("getTotal_word_count")
    private var tagName: Method? = null

    // 371 BookShelfListAdapter1 uses the latest chapter's uptime, independently of reading progress.
    private val lastChapter by lazy { getter("getLast_chapter_info") }
    private val chapterTitle by lazy { getter("getChapter_title", lastChapter?.returnType) }
    private val chapterUptime by lazy { getter("getUptime", lastChapter?.returnType) }
    private val friendlyTime by lazy {
        runCatching {
            Class.forName("com.kuangxiangciweimao.novel.utils.TimeUtils", false, type.classLoader)
                .getMethod("friendlyTime2", String::class.java)
        }.getOrNull()
    }

    fun requireSearchFields() {
        check(id != null && name != null && author != null) { "Missing BookInfo ID, title or author" }
    }

    fun read(
        info: Any,
        includeTags: Boolean = false,
        fallbackTags: Set<String> = emptySet(),
        lastReadChapter: String? = null,
    ): ShelfBook? {
        val bookId = id.string(info)?.takeIf { it.isNotBlank() } ?: return null
        val resolvedTags = if (includeTags) {
            readTags(info).ifEmpty { fallbackTags }
        } else {
            emptySet()
        }
        val words = runCatching { (wordCount?.invoke(info) as? Number)?.toLong() ?: 0L }.getOrDefault(0L)
        val latest = if (includeTags) runCatching { lastChapter?.invoke(info) }.getOrNull() else null
        return ShelfBook(
            bookId = bookId,
            title = name.string(info) ?: bookId,
            author = author.string(info),
            description = description.string(info),
            introduce = introduce.string(info),
            coverUrl = cover.string(info),
            tags = resolvedTags,
            totalWordCount = words,
            lastReadChapter = lastReadChapter?.trim()?.takeIf { it.isNotEmpty() },
            latestChapter = latest?.let { chapterTitle.string(it)?.trim()?.takeIf(String::isNotEmpty) },
            updateLabel = latest?.let { updateLabel(chapterUptime.string(it)) },
        )
    }

    private fun updateLabel(uptime: String?): String? {
        val time = uptime?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("0000-00-00") } ?: return null
        return runCatching { friendlyTime?.invoke(null, time) as? String }.getOrNull()?.trim()?.takeIf(String::isNotEmpty)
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
    private val daoFactoryClass = Class.forName(CiweiMaoClasses.DAO_FACTORY, false, loader)
    private val factory = daoFactoryClass.getMethod("getShelfBookInfoDao")
    private val bookInfoDaoFactory = runCatching { daoFactoryClass.getMethod("getBookInfoDao") }.getOrNull()
    val daoType: Class<*> = factory.returnType
    val rowType: Class<*> = Class.forName(ShelfHost.SHELF_BOOK_INFO, false, loader)
    private val info = rowType.getMethod("getBook_info")
    private val lastReadTitle = runCatching { rowType.getMethod("getLast_read_chapter_title") }.getOrNull()
    private val mapper = ShelfBookMapper(info.returnType)
    private val byShelf by lazy { daoType.getMethod("queryByAll", String::class.java) }

    fun dao(): Any = checkNotNull(factory.invoke(null)) { "Shelf book DAO unavailable" }

    fun requireSearchSupport() {
        check(List::class.java.isAssignableFrom(byShelf.returnType)) { "Unexpected queryByAll result type" }
        mapper.requireSearchFields()
    }

    /** 仅导出沿用原 queryAll 的范围、顺序和首次命中规则。 */
    fun allForExport(): List<ShelfBook> {
        val dao = factory.invoke(null) ?: return emptyList()
        val rows = daoType.getMethod("queryAll").invoke(dao) as? List<*> ?: return emptyList()
        return rows.mapNotNull { book(it, includeTags = false, fallbackTagsByBookId = emptyMap()) }
            .distinctBy { it.bookId }
    }

    /** 读取本地 book_info 缓存中的标签（部分书籍在 shelf_book_info JSON 中不含标签，仅详情缓存有）。 */
    fun loadCachedTagsByBookId(): Map<String, Set<String>> = runCatching {
        val dao = bookInfoDaoFactory?.invoke(null) ?: return emptyMap()
        val rows = dao.javaClass.getMethod("findAll").invoke(dao) as? List<*> ?: return emptyMap()
        if (rows.isEmpty()) return emptyMap()
        val map = HashMap<String, Set<String>>(rows.size)
        var getId: Method? = null
        var getJson: Method? = null
        for (row in rows) {
            if (row == null) continue
            if (getId == null) {
                getId = runCatching { row.javaClass.getMethod("getBookId") }.getOrNull()
                getJson = runCatching { row.javaClass.getMethod("getBookInfo") }.getOrNull()
            }
            val bookId = runCatching { getId?.invoke(row) as? String }.getOrNull()?.trim() ?: continue
            if (bookId.isEmpty()) continue
            val json = runCatching { getJson?.invoke(row) as? String }.getOrNull() ?: continue
            val parsed = parseTagsFromJson(json)
            if (parsed.isNotEmpty()) map[bookId] = parsed
        }
        map
    }.getOrDefault(emptyMap())

    // 371 的 queryByAll_all / queryByReadtime_all 会先 deleteSame，不能用于只读查询。
    fun inGroup(shelfId: String, fallbackTagsByBookId: Map<String, Set<String>> = emptyMap()): List<ShelfBook> {
        val rows = byShelf.invoke(dao(), shelfId) as? List<*> ?: error("queryByAll returned no list")
        val books = rows.mapNotNull { book(it, includeTags = true, fallbackTagsByBookId = fallbackTagsByBookId) }
        check(rows.isEmpty() || books.isNotEmpty()) { "No readable BookInfo in group" }
        return books
    }

    private fun book(
        row: Any?,
        includeTags: Boolean,
        fallbackTagsByBookId: Map<String, Set<String>>,
    ): ShelfBook? {
        val value = row?.let { info.invoke(it) } ?: return null
        val chapter = if (includeTags) {
            runCatching { lastReadTitle?.invoke(row) as? String }.getOrNull()
        } else {
            null
        }
        val preliminary = mapper.read(value, includeTags = includeTags, lastReadChapter = chapter) ?: return null
        if (!includeTags || preliminary.tags.isNotEmpty() || fallbackTagsByBookId.isEmpty()) return preliminary
        val extra = fallbackTagsByBookId[preliminary.bookId].orEmpty()
        return if (extra.isEmpty()) preliminary else preliminary.copy(tags = extra)
    }

    private fun parseTagsFromJson(raw: String): Set<String> {
        if (!raw.contains("tag")) return emptySet()
        return runCatching {
            val obj = JSONObject(raw)
            val result = linkedSetOf<String>()
            val list = obj.optJSONArray("tag_list")
            if (list != null) {
                for (i in 0 until list.length()) {
                    val name = list.optJSONObject(i)?.optString("tag_name")?.trim()
                    if (!name.isNullOrEmpty()) result.add(name)
                }
            }
            if (result.isEmpty()) {
                obj.optString("tag").split(',').map { it.trim() }.filterTo(result) { it.isNotEmpty() }
            }
            result
        }.getOrDefault(emptySet())
    }
}
