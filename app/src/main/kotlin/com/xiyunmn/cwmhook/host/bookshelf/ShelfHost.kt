package com.xiyunmn.cwmhook.host.bookshelf

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.lang.reflect.Method

internal data class ShelfGroup(val id: String, val name: String)

internal data class ShelfTitle(
    val fragment: Any,
    val activity: Activity,
    val bar: RelativeLayout,
    val groupName: TextView,
    val contentParent: RelativeLayout,
    val filterRow: RelativeLayout,
    val listView: View,
    val unread: TextView,
    val unreadChapters: TextView,
    val moreFilters: TextView,
    val appliedFilters: LinearLayout,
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
    private val root = field("v")
    private val titleBar = field("titleLay")
    private val groupName = field("shelfNameTv")
    private val filterRoot = field("filterRoot")
    private val list = field("listView")
    private val unread = field("filtertv1")
    private val unreadChapters = field("filtertv2")
    private val moreFilters = field("filtertv3")
    private val appliedFilters = field("filterLay1")

    fun title(instance: Any): ShelfTitle {
        // 371 assigns v before returning from onCreateView and reuses it on later attachments.
        // Fragment.getView() can still be null when the first after-hook runs.
        val title = ShelfTitle(
            fragment = instance,
            activity = activity.get(instance) as Activity,
            bar = titleBar.get(instance) as RelativeLayout,
            groupName = groupName.get(instance) as TextView,
            contentParent = root.get(instance) as RelativeLayout,
            filterRow = filterRoot.get(instance) as RelativeLayout,
            listView = list.get(instance) as View,
            unread = unread.get(instance) as TextView,
            unreadChapters = unreadChapters.get(instance) as TextView,
            moreFilters = moreFilters.get(instance) as TextView,
            appliedFilters = appliedFilters.get(instance) as LinearLayout,
        )
        with(title) {
            check(bar.parent === contentParent && (groupName.parent as? View)?.parent === bar &&
                filterRow.parent === contentParent && listView.parent === contentParent && filterRow.id > 0 &&
                (listView.layoutParams as? RelativeLayout.LayoutParams)?.getRule(RelativeLayout.BELOW) == filterRow.id
            ) { "Unexpected bookshelf content layout" }
            check(unread.parent === filterRow && unreadChapters.parent === filterRow &&
                moreFilters.parent === filterRow && appliedFilters.parent === filterRow &&
                unread.id > 0 && moreFilters.id > 0 && appliedFilters.id > 0 &&
                (unreadChapters.layoutParams as? RelativeLayout.LayoutParams)?.getRule(RelativeLayout.RIGHT_OF) == unread.id
            ) { "Unexpected bookshelf filter row" }
        }
        return title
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
            "书架置顶变更" to { dao.getDeclaredMethod("setTop", string, Int::class.javaPrimitiveType, Context::class.java) },
            "清空书架" to { dao.getDeclaredMethod("clearAll") },
        )
    }
}
