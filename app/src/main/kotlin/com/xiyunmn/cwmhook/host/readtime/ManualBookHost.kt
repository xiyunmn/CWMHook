package com.xiyunmn.cwmhook.host.readtime

import android.content.Context
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.HostBookTasks
import com.xiyunmn.cwmhook.host.bookshelf.ShelfBook
import com.xiyunmn.cwmhook.host.bookshelf.ShelfBookMapper
import com.xiyunmn.cwmhook.host.bookshelf.ShelfHost

/** 书架和阅读历史只提供候选书目。这里不读取或生成任何上报区间。 */
internal class ManualBookHost(private val loader: ClassLoader) {
    private val shelf by lazy { ShelfHost(loader.loadClass(CiweiMaoClasses.BOOK_SHELF_FRAGMENT), loader) }
    private val tasks by lazy { HostBookTasks(loader) }

    fun shelf(account: String, current: () -> Boolean): List<ShelfBook> {
        check(shelf.currentReader() == account)
        val books = mutableListOf<ShelfBook>()
        for (group in shelf.groups(account)) {
            if (!current() || shelf.currentReader() != account) return emptyList()
            books += shelf.books.novelsInGroup(group.id)
        }
        return if (current() && shelf.currentReader() == account) books else emptyList()
    }

    fun recent(account: String, current: () -> Boolean): List<ShelfBook> {
        val history = loader.loadClass("$NOVEL.entity.ReadHistory")
        val owner = history.getMethod("getReaderId")
        val info = history.getMethod("getBookInfo")
        val type = info.returnType.getMethod("getBook_type")
        val mapper = ShelfBookMapper(info.returnType)
        val dao = loader.loadClass(CiweiMaoClasses.DAO_FACTORY).getMethod("getReadHistoryDao")
        val rows = dao.returnType.getMethod("findAll").invoke(dao.invoke(null)) as? List<*> ?: return emptyList()
        return rows.mapNotNull { row ->
            if (!current()) return emptyList()
            if (row == null || owner.invoke(row) != account) return@mapNotNull null
            val book = runCatching { info.invoke(row) }.getOrNull() ?: return@mapNotNull null
            if (type.invoke(book) == "1") mapper.read(book) else null
        }
    }

    fun byId(context: Context, deliver: (String?) -> Unit): HostBookTasks.Request {
        val detail = loader.loadClass("$NOVEL.task.task.bookcity.GetBookDetailTask")
        return tasks.Request(context, detail) { deliver(tasks.raw(it)) }
    }
}
