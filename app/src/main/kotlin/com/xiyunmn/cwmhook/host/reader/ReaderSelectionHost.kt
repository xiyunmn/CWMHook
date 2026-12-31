package com.xiyunmn.cwmhook.host.reader

import android.app.Activity
import android.content.Context
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.host.listening.ReaderCatalogHost
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost
import com.xiyunmn.cwmhook.host.listening.readerField

/** 坐标统一相对于窗口。仅在长按成立时取当前屏幕，不向选择层传递整章正文。 */
internal class ReaderSelectionHost(loader: ClassLoader) {
    private val pages = ReaderPageHost(loader, ReaderCatalogHost(loader))
    private val drawer = pages.reader.readerField("layout_root")
    private val catalog = pages.reader.readerField("catalogLay")
    private val drawerVisible = drawer.type.getMethod("isDrawerVisible", View::class.java)
    private val title = pages.reader.readerField("titleBar")
    private val footer = pages.reader.readerField("footerBar")
    private val comments = pages.reader.readerField("tsukkomiRootLay")
    private val settings = loader.loadClass("${CiweiMaoPackages.NOVEL}.common.Settings_My")
    private val instance = settings.getMethod("getInstance")
    private val style = settings.getMethod("getbarrageStyle", Context::class.java)
    private val util = loader.loadClass(CiweiMaoClasses.READER_PAGE_UTIL)
    private val getUtil = util.getMethod("getIns")
    private val textRight = util.getField("textRightMargin")
    private val leftMargin = util.getField("leftMargin")

    class Screen(val text: String, val rows: List<SelectionRow>, val current: () -> Boolean) {
        fun hit(x: Float, y: Float): SelectionRow? {
            val row = rows.minBy { it.distance(x, y) }
            return row.takeIf { it.distance(x, y) <= it.halfHeight * 1.2f }
        }
    }

    fun clear() = pages.forget()

    private fun available(owner: Activity): Boolean =
        !pages.busy(owner) && (title.get(owner) as? View)?.isShown != true &&
            (footer.get(owner) as? View)?.isShown != true && (comments.get(owner) as? View)?.isShown != true &&
            drawerVisible.invoke(drawer.get(owner), catalog.get(owner)) != true

    private fun offset(owner: Activity): Float {
        if (style.invoke(instance.invoke(null), owner) != "left") return 0f
        val layout = getUtil.invoke(null)
        return (textRight.get(layout) as Number).toFloat() - (leftMargin.get(layout) as Number).toFloat()
    }

    fun capture(owner: Activity): Screen? {
        if (!available(owner)) return null
        val account = pages.catalog.accountId()
        val here = pages.position(owner, account) ?: return null
        val layout = here.layout
        val page = pages.pageIndex(owner)
        val scrolling = pages.scrolling(owner)
        val screen = StringBuilder()
        val rows = ArrayList<SelectionRow>()
        var previousEnd = -1
        val location = IntArray(2)
        val clip = Rect()
        fun append(line: ReaderPageHost.Line, view: View, x: Float, y: Float, paint: Paint) {
            if (!view.isShown || !view.getLocalVisibleRect(clip)) return
            val half = minOf(paint.fontSpacing, view.height.toFloat()) / 2f
            if (y - half < clip.top - 1 || y + half > clip.bottom + 1) return
            view.getLocationInWindow(location)
            val value = layout.text.substring(line.start, line.end)
            val positions = FloatArray(value.length + 1)
            paint.getTextWidths(value, positions)
            var edge = location[0] + x
            for (index in value.indices) {
                val advance = positions[index]
                positions[index] = edge
                edge += advance
            }
            positions[value.length] = edge
            if (screen.isNotEmpty() && previousEnd != line.start) screen.append('\n')
            rows += SelectionRow(screen.length, value, location[1] + y, half, positions)
            screen.append(value)
            previousEnd = line.end
        }

        val anchor: View
        val pageObject = if (scrolling) null else layout.source.getOrNull(page) ?: return null
        if (scrolling) {
            val scroll = pages.scroll(owner) ?: return null
            val visible = pages.visibleRows(scroll, layout)
            anchor = visible.firstOrNull()?.second ?: return null
            for ((line, view) in visible) {
                val textLayout = view.layout ?: continue
                if (textLayout.lineCount != 1 || textLayout.getEllipsisCount(0) != 0) continue
                val center = (view.totalPaddingTop + view.height - view.totalPaddingBottom) / 2f
                append(line, view, view.totalPaddingLeft + textLayout.getLineLeft(0), center, view.paint)
            }
        } else {
            anchor = pages.page(owner) ?: return null
            // 取消翻页后 getPage() 可能仍是预览页，正文与 position() 共用宿主已确认的页号。
            val paint = pages.bodyPaint(anchor)
            val shift = offset(owner)
            for (line in layout.lines) {
                if (line.page != page) continue
                val rect = pages.rect(line)
                append(line, anchor, rect.left + shift, rect.exactCenterY(), paint)
            }
        }
        if (rows.isEmpty()) return null
        anchor.getLocationInWindow(location)
        val originalY = location[1]
        val book = here.bookId
        val chapter = here.chapter.id
        return Screen(screen.toString(), rows) {
            anchor.getLocationInWindow(location)
            val current = pages.position(owner, account)
            anchor.isShown && location[1] == originalY && available(owner) &&
                pages.scrolling(owner) == scrolling && pages.bookId(owner) == book &&
                pages.catalog.accountId() == account && current?.chapter?.id == chapter &&
                (scrolling || pages.pageIndex(owner) == page && current.layout.source.getOrNull(page) === pageObject)
        }
    }
}
