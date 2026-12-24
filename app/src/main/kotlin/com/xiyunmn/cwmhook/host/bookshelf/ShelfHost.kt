package com.xiyunmn.cwmhook.host.bookshelf

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.RelativeLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.lang.reflect.Method

internal data class ShelfGroup(val id: String, val name: String)

internal data class ShelfTitle(
    val activity: Activity,
    val bar: RelativeLayout,
    val globalSearch: RelativeLayout,
    val groupMenu: RelativeLayout,
    val groupName: TextView,
)

internal class ShelfHost(private val fragment: Class<*>, private val loader: ClassLoader) {
    companion object {
        const val SHELF_BOOK_INFO = "com.kuangxiangciweimao.novel.task.data.common.ShelfBookInfo"
        private const val EDIT_MODEL = "com.kuangxiangciweimao.novel.activity.bookshelf.BookShelfEditViewModel"
    }

    val create = fragment.getDeclaredMethod(
        "onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java,
    )
    val destroy = fragment.getDeclaredMethod("onDestroyView")
    val pause = fragment.getDeclaredMethod("onPause")
    private fun field(name: String) = fragment.getDeclaredField(name).apply { isAccessible = true }
    private val activity = field("act")
    private val search = field("searchLay")
    private val groupMenu = field("shelfNameLay")
    private val groupName = field("shelfNameTv")

    fun title(instance: Any): ShelfTitle {
        val global = search.get(instance) as RelativeLayout
        val menu = groupMenu.get(instance) as RelativeLayout
        val bar = global.parent as RelativeLayout
        check(menu.parent === bar && global.id > 0) { "Unexpected bookshelf title layout" }
        return ShelfTitle(activity.get(instance) as Activity, bar, global, menu, groupName.get(instance) as TextView)
    }

    private val userType = Class.forName(CiweiMaoClasses.LOGINED_USER, false, loader)
    private val cachedUser = userType.getDeclaredField("loginedUser").apply { isAccessible = true }
    private val reader = userType.getMethod("getReaderInfo")
    private val readerId = reader.returnType.getMethod("getReader_id")
    private val loadGroups = fragment.getMethod("loadCacheShelfInfos")
    private val groupArray = loadGroups.returnType
    private val groupType = checkNotNull(groupArray.componentType)
    private val owner = groupType.getMethod("getReader_id")
    private val shelfId = groupType.getMethod("getShelf_id")
    private val shelfName = groupType.getMethod("getShelf_name")
    val books = ShelfBooks(loader).apply { requireSearchSupport() }

    // getLoginedUser() 可能读文件。窗口回调只核对宿主已加载的账号。
    fun currentReader(): String? {
        val user = cachedUser.get(null) ?: return null
        val info = reader.invoke(user) ?: return null
        return (readerId.invoke(info) as? String)?.takeIf { it.isNotBlank() && it != "0" }
    }

    // 371 的书架和分组编辑页均写入 shelf-<reader_id>，书架菜单也从此处取分组。
    fun groups(expectedReader: String): List<ShelfGroup> {
        val groups = loadGroups.invoke(null) as? Array<*> ?: return emptyList()
        return groups.map { group ->
            val account = owner.invoke(group) as? String
            check(account.isNullOrBlank() || account == expectedReader) { "Shelf owner mismatch" }
            val id = shelfId.invoke(group) as? String
            check(!id.isNullOrBlank()) { "Missing shelf ID" }
            ShelfGroup(id, (shelfName.invoke(group) as? String)?.takeIf { it.isNotBlank() } ?: "未命名分组")
        }.distinctBy { it.id }
    }

    fun openDetail(activity: Activity, bookId: String) {
        activity.startActivity(
            Intent().setClassName(activity, CiweiMaoClasses.BOOK_DETAIL_ACTIVITY).putExtra("book_id", bookId),
        )
    }

    fun changeNotifications(): Map<String, () -> Method> {
        val dao = books.daoType
        val row = books.rowType
        val rows = java.lang.reflect.Array.newInstance(row, 0).javaClass
        val string = String::class.java
        return mapOf(
            "退出登录" to { userType.getDeclaredMethod("clearLoginedUser", Context::class.java) },
            "读者切换" to { userType.getDeclaredMethod("setReaderInfo", reader.returnType) },
            "分组同步" to { fragment.getDeclaredMethod("cacheShelfInfos", groupArray) },
            "分组编辑" to { Class.forName(EDIT_MODEL, false, loader).getDeclaredMethod("cacheShelfInfos", groupArray) },
            "书架同步" to { dao.getDeclaredMethod("add", string, rows, Context::class.java) },
            "加入书架" to { dao.getDeclaredMethod("insert", string, row) },
            "书架条目更新" to { dao.getDeclaredMethod("updateInfo", string, row) },
            "书籍信息更新" to { dao.getDeclaredMethod("updateBookInfo", row.getMethod("getBook_info").returnType) },
            "单本移除" to { dao.getDeclaredMethod("deleteByID", string, row) },
            "批量移除" to { dao.getDeclaredMethod("deleteByID", string, List::class.java) },
            "分组移除" to { dao.getDeclaredMethod("deleteShelfBook", string) },
            "单本移动" to { dao.getDeclaredMethod("move", string, string) },
            "批量移动" to { dao.getDeclaredMethod("move", List::class.java, string) },
            "清空书架" to { dao.getDeclaredMethod("clearAll") },
        )
    }
}
