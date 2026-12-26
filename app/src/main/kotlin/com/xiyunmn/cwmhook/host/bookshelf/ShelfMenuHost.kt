package com.xiyunmn.cwmhook.host.bookshelf

import android.content.DialogInterface
import android.view.View
import android.widget.AdapterView
import android.widget.PopupWindow
import com.xiyunmn.cwmhook.host.HostCallbacks
import java.lang.reflect.Field

/** 371 的书架菜单由 Fragment 持有。只有部分按钮捕获书籍，另一些在点击时才按位置取书。 */
internal class ShelfMenuHost(private val fragment: Class<*>, private val books: ShelfBooks) {
    private val int = Int::class.javaPrimitiveType!!
    private val string = String::class.java
    private val list = field(fragment, "bookList", List::class.java)
    private val filtered = field(fragment, "isFilter", Boolean::class.javaPrimitiveType!!)
    private val popup = field(fragment, "bookPop", PopupWindow::class.java)
    private val itemLongClick = fragment.getDeclaredMethod("itemLongClick", int)
    private val query = books.daoType.getMethod("query", string, string)
    private val rowId = books.rowType.getMethod("getBook_Id")
    private val bookInfo = books.rowType.getMethod("getBook_info")
    private val setGroup = bookInfo.returnType.getMethod("setShelf_id", string)

    val moveClick = indexedClick("shelf.move")
    val topClick = HostCallbacks.role(fragment, "showBookPop", "shelf.top", "onClick", View::class.java).method
    val detailClick = indexedClick("shelf.detail")
    val deleteClick = indexedClick("shelf.delete")
    val topActions = listOf("setTop", "cancelTop").map { fragment.getDeclaredMethod(it, List::class.java, string) }
    val updateViews = fragment.getDeclaredMethod("updateViews")
    val deleteRow = books.daoType.getDeclaredMethod("deleteByID", string, books.rowType)

    private val confirmation = HostCallbacks.resolve(
        fragment, "onDelete", "onClick", DialogInterface::class.java, int,
    ) { type -> type.declaredFields.any { it.name == "val\$bookInfo" && it.type == books.rowType } }
    val confirmDelete = confirmation.method
    private val deleteBook = field(confirmation.type, "val\$bookInfo", books.rowType)
    private val deleteOwner = confirmation.owner
    private val move = HostCallbacks.resolve(
        fragment, "moveTo", "onItemClick", AdapterView::class.java, View::class.java, int, java.lang.Long.TYPE,
    )
    private val moved = HostCallbacks.task(move.type, "onItemClick", "successCallback")
    private val moveListener = moved.owner
    private val moveOwner = move.owner
    private val moveBook = field(move.type, "val\$bookInfo", books.rowType)
    val moveSuccess = moved.method

    private fun indexedClick(role: String) =
        HostCallbacks.role(fragment, "showBookPop", role, "onClick", View::class.java).also {
            check(View.OnClickListener::class.java.isAssignableFrom(it.type))
            it.type.getDeclaredConstructor(fragment, int)
            field(it.type, "val\$position", int)
        }.method

    private fun field(type: Class<*>, name: String, expected: Class<*>): Field = type.getDeclaredField(name).apply {
        check(this.type == expected) { "Unexpected field: $name" }
        isAccessible = true
    }

    // 单独查一条，避免持有整架的业务对象。缓存 JSON 中的分组可能早于最近一次移动。
    fun readRow(groupId: String, bookId: String): Any? {
        val row = query.invoke(books.dao(), groupId, bookId) ?: return null
        check(books.rowType.isInstance(row) && rowId.invoke(row) == bookId)
        setGroup.invoke(bookInfo.invoke(row), groupId)
        return row
    }

    fun show(owner: Any, row: Any): PopupWindow? {
        if ((popup.get(owner) as? PopupWindow)?.isShowing == true) return null
        withRow(owner, row) { itemLongClick.invoke(owner, 0) }
        return (popup.get(owner) as? PopupWindow)?.takeIf { it.isShowing }
    }

    // 仅在主线程原生方法同步取值时提供位置 0，绝不改写适配器持有的原列表。
    fun <T> withRow(owner: Any, row: Any, action: () -> T): T {
        val original = list.get(owner)
        list.set(owner, arrayListOf(row))
        return try {
            action()
        } finally {
            list.set(owner, original)
        }
    }

    // 宿主的筛选分支使用书籍本身的分组，普通分支则使用当前页面的分组。
    fun isFiltered(owner: Any) = filtered.getBoolean(owner)

    fun <T> withFilter(owner: Any, enabled: Boolean, action: () -> T): T {
        val original = isFiltered(owner)
        if (original == enabled) return action()
        filtered.setBoolean(owner, enabled)
        return try {
            action()
        } finally {
            filtered.setBoolean(owner, original)
        }
    }

    fun deleteTarget(listener: Any): Pair<Any, Any> = deleteOwner.get(listener) to deleteBook.get(listener)

    fun filteredMoveTarget(callback: Any): Pair<Any, Any>? {
        val listener = moveListener.get(callback)
        val owner = moveOwner.get(listener)
        if (!filtered.getBoolean(owner)) return null
        return owner to moveBook.get(listener)
    }
}
