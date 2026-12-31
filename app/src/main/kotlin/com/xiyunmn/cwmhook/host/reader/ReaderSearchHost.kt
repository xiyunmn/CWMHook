package com.xiyunmn.cwmhook.host.reader

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.PopupWindow
import android.widget.RelativeLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoIds
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.host.listening.ReaderCatalogHost
import com.xiyunmn.cwmhook.host.listening.ReaderEvents
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost
import com.xiyunmn.cwmhook.host.listening.readerField
import java.lang.reflect.Proxy

internal class ReaderSearchHost(loader: ClassLoader) {
    val pages = ReaderPageHost(loader, ReaderCatalogHost(loader))
    val events = ReaderEvents(loader)
    val exit = pages.reader.getDeclaredMethod("exit")
    private val drawer = pages.reader.readerField("layout_root")
    private val catalog = pages.reader.readerField("catalogLay")
    private val chapterTitle = pages.reader.readerField("curChapterTitle")
    private val listener = loader.loadClass(drawer.type.name + "\$DrawerListener")
    private val addListener = drawer.type.getMethod("addDrawerListener", listener)
    private val removeListener = drawer.type.getMethod("removeDrawerListener", listener)
    private val drawerVisible = drawer.type.getMethod("isDrawerVisible", View::class.java)
    private val closeDrawer = drawer.type.getMethod("closeDrawer", View::class.java)
    val saveState = pages.reader.getDeclaredMethod("onSaveInstanceState", Bundle::class.java)
    val create = pages.reader.getDeclaredMethod("onCreate", Bundle::class.java)
    private val body = pages.reader.readerField("readViewLay")
    private val title = pages.reader.readerField("titleBar")
    private val footer = pages.reader.readerField("footerBar")
    private val more = pages.reader.readerField("morepop")
    private val util = loader.loadClass(CiweiMaoClasses.READER_PAGE_UTIL)
    val setColorStyle = util.getDeclaredMethod("setColorStyle", Activity::class.java, Integer.TYPE)
    private val instance = util.getMethod("getIns")
    private val paper = util.getField("backgroundColor")
    private val topMargin = util.getField("topMargin")
    private val lineMargin = util.getField("textMargin")
    private val bottomMargin = util.getField("bottomMargin")
    private val popup = loader.loadClass("${CiweiMaoPackages.NOVEL}.widgets.popupwindow.ReadMorePop")
        .asSubclass(PopupWindow::class.java)
    val bindMenu = popup.getDeclaredMethod("configDown", View.OnClickListener::class.java)
    private val owner = popup.readerField("con")
    private val download = popup.readerField("downTV")

    fun activity(menu: PopupWindow) = owner.get(menu) as? Activity
    fun anchor(menu: PopupWindow) = download.get(menu) as? TextView
    fun chapterTitle(activity: Activity) = chapterTitle.get(activity) as? String ?: ""

    fun searchIcon(activity: Activity) =
        activity.resources.getIdentifier("search12", "drawable", CiweiMaoPackages.NOVEL)

    fun paperColor() = paper.getInt(instance.invoke(null))

    // 371 的普通页在页眉后留两次行距，末行矩形包含一行下边距。
    fun pageMargins(): Pair<Int, Int> {
        val layout = instance.invoke(null)
        val spacing = lineMargin.getInt(layout)
        return (topMargin.getFloat(layout).toInt() + 2 * spacing) to
            (bottomMargin.getFloat(layout).toInt() + spacing)
    }

    // activity_read4 内层正文容器在购买页、上下菜单和目录抽屉下方。
    fun surface(activity: Activity): RelativeLayout {
        val parent = (body.get(activity) as View).parent as RelativeLayout
        check(parent.parent === (title.get(activity) as View).parent)
        return parent
    }

    fun menuVisible(activity: Activity) =
        (title.get(activity) as View).isShown || (footer.get(activity) as View).isShown

    // 371 的目录与书签共用同一个 DrawerLayout，滑动时只改变位置，不一定触发布局。
    fun observeDrawer(activity: Activity, changed: (Boolean) -> Unit): AutoCloseable {
        val parent = drawer.get(activity)
        val panel = catalog.get(activity)
        var moving = false
        var covered = drawerVisible.invoke(parent, panel) == true
        fun publish(value: Boolean) {
            if (covered == value) return
            covered = value
            changed(value)
        }
        val observer = Proxy.newProxyInstance(listener.classLoader, arrayOf(listener)) { proxy, method, args ->
            when (method.name) {
                "equals" -> return@newProxyInstance proxy === args?.firstOrNull()
                "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
                "toString" -> return@newProxyInstance "ReaderSearchDrawer"
                "onDrawerStateChanged" -> {
                    moving = args?.firstOrNull() != 0
                    publish(moving || drawerVisible.invoke(parent, panel) == true)
                }
                "onDrawerSlide" -> if (args != null && args[0] === panel) publish(moving || (args[1] as Float) > 0f)
                "onDrawerOpened" -> if (args?.get(0) === panel) publish(true)
                "onDrawerClosed" -> if (args?.get(0) === panel) publish(moving)
            }
            null
        }
        addListener.invoke(parent, observer)
        changed(covered)
        return AutoCloseable { removeListener.invoke(parent, observer) }
    }

    fun dismissMenu(activity: Activity): Boolean {
        val parent = drawer.get(activity)
        val panel = catalog.get(activity)
        if (drawerVisible.invoke(parent, panel) == true) {
            closeDrawer.invoke(parent, panel)
            return true
        }
        val popup = more.get(activity) as? PopupWindow
        if (popup?.isShowing == true) {
            popup.dismiss()
            return true
        }
        if (!menuVisible(activity)) return false
        pages.closeMenu.invoke(activity)
        return true
    }

    fun panels(activity: Activity): List<View> {
        val root = activity.window.decorView
        return listOf(CiweiMaoIds.READER_COMMENT, CiweiMaoIds.READER_ADD_BOOK,
            "recommentLayout", "buyLay").mapNotNull { name ->
            val id = activity.resources.getIdentifier(name, "id", CiweiMaoPackages.NOVEL)
            if (id == 0) null else root.findViewById<View>(id)
        }
    }
}
