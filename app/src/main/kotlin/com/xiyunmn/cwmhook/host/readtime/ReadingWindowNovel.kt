package com.xiyunmn.cwmhook.host.readtime

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.listening.readerField
import java.lang.reflect.Proxy

internal class ReadingWindowNovel(loader: ClassLoader) : ReadingWindowHost(
    loader, CiweiMaoClasses.READER_ACTIVITY, "tsukkomiRootLay", "addBook_Lay", "recommentLayout", "readerGuideLayout",
) {
    val showPage = type.getDeclaredMethod("showPage", List::class.java, Integer.TYPE, java.lang.Boolean.TYPE)
    val rebuild = listOf(
        type.getDeclaredMethod("reloadViewData"),
        type.getDeclaredMethod("getNewChapter", String::class.java, Integer.TYPE),
    )
    override val changes = listOf(
        type.getDeclaredMethod("nextPage"), type.getDeclaredMethod("prePage"),
        type.getDeclaredMethod("getCurchapter"), type.getDeclaredMethod("reloadPage"),
        type.getDeclaredMethod("reloadPage", Integer.TYPE), type.getDeclaredMethod("resetView"),
    )

    private val drawer = type.readerField("layout_root").type
    private val catalog = type.readerField("catalogLay")
    private val listener = loader.loadClass(drawer.name + "\$DrawerListener")
    private val add = drawer.getMethod("addDrawerListener", listener)
    private val remove = drawer.getMethod("removeDrawerListener", listener)
    private val visible = drawer.getMethod("isDrawerVisible", View::class.java)

    private val pageView = type.readerField("pageView")
    private val displayed = pageView.type.getMethod("getPage")
    private val pages = type.readerField("pageList")
    private val index = type.readerField("pageIndex")
    private val current = type.readerField("curChapterId")
    private val chapter = displayed.returnType.readerField("chapterInfo")
    private val chapterId = chapter.type.getMethod("getChapter_id")
    private val chapterBook = chapter.type.getMethod("getBook_id")
    private val valid = chapter.type.getMethod("getIs_valid")
    private val access = chapter.type.getMethod("getAuth_access")
    private val rows = displayed.returnType.readerField("itemList")
    private val mode = type.readerField("scrollMode")
    private val scroll = type.readerField("pageScrollView")
    private val recycler = scroll.type.readerField("lv")
    private val list = scroll.type.readerField("list")
    private val chapters = scroll.type.readerField("chapterInfoList")
    private val itemPackage = CiweiMaoClasses.READER_PAGE_UTIL.substringBeforeLast('.')
    private val chapterIndex = loader.loadClass("$itemPackage.Item").readerField("chapterListIndex")
    private val text = loader.loadClass("$itemPackage.TextItem")
    private val content = text.readerField("content")
    private val image = loader.loadClass("$itemPackage.ImgItem")
    private val buy = loader.loadClass("$itemPackage.BuyItem")

    override fun bind(activity: Activity): Body = Novel(activity)

    private inner class Novel(owner: Activity) : Body(owner) {
        private var covered = false

        // 抽屉滑动只改变位置。目录在 onCreate 已挂载，layout_root 字段要到 initCatalog 才赋值。
        override fun observe(changed: () -> Unit): AutoCloseable {
            val panel = catalog.get(owner) as View
            val parent = drawer.cast(panel.parent)
            covered = visible.invoke(parent, panel) == true
            val observer = Proxy.newProxyInstance(listener.classLoader, arrayOf(listener)) { proxy, method, args ->
                val next = when (method.name) {
                    "equals" -> return@newProxyInstance proxy === args?.firstOrNull()
                    "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
                    "toString" -> return@newProxyInstance "ReadingWindowDrawer"
                    "onDrawerSlide" -> (args?.get(1) as Float) > 0f
                    "onDrawerOpened" -> true
                    "onDrawerClosed" -> false
                    else -> return@newProxyInstance null
                }
                if (args?.get(0) === panel && next != covered) {
                    covered = next
                    changed()
                }
                null
            }
            add.invoke(parent, observer)
            return AutoCloseable { remove.invoke(parent, observer) }
        }

        override fun readable(id: String): Boolean {
            if (covered) return false
            if (mode.get(owner) == "6") return scrolling(id)
            val view = pageView.get(owner) as? View ?: return false
            if (!view.visibleOnScreen() || displayed.invoke(view) == null) return false
            // 取消仿真翻页后 getPage() 仍可能指向预览页，按宿主已恢复的页号核实当前页。
            val page = (pages.get(owner) as? List<*>)?.getOrNull(index.getInt(owner)) ?: return false
            val info = chapter.get(page) ?: return false
            val expected = current.get(owner) as? String
            if (expected.isNullOrBlank() || chapterId.invoke(info) != expected || !allowed(info, id)) return false
            val groups = rows.get(page) as? List<*> ?: return false
            return hasBody(groups, groups.indices) { true }
        }

        private fun allowed(info: Any?, id: String) = info != null && chapterBook.invoke(info) == id &&
            valid.invoke(info) == 1 && access.invoke(info) == 1

        // 滚动列表可以同时挂载相邻章。仅检查屏内行，购买项进入可见区时暂停。
        private fun scrolling(id: String): Boolean {
            val view = scroll.get(owner) ?: return false
            val items = list.get(view) as? List<*> ?: return false
            val shown = recycler.get(view) as? ViewGroup ?: return false
            if (!shown.visibleOnScreen()) return false
            val catalog = chapters.get(view) as? List<*> ?: return false
            return hasBody(items, positions(shown)) { item ->
                allowed(catalog.getOrNull(chapterIndex.getInt(item)), id)
            }
        }

        private inline fun hasBody(groups: List<*>, range: IntRange, canRead: (Any) -> Boolean): Boolean {
            var readable = false
            for (position in range) {
                val group = groups.getOrNull(position) as? List<*> ?: continue
                for (item in group) {
                    if (buy.isInstance(item)) return false
                    if (readable || item == null) continue
                    val hasText = text.isInstance(item) && !(content.get(item) as? String).isNullOrBlank()
                    if (hasText || image.isInstance(item)) readable = canRead(item)
                }
            }
            return readable
        }
    }
}
