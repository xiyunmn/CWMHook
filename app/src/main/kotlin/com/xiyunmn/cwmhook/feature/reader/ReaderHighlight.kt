package com.xiyunmn.cwmhook.feature.reader

import android.app.Activity
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost.Layout
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost.Line
import kotlin.math.roundToInt

/** 每个功能持有自己的覆盖层，复用宿主行坐标与布局时序。 */
internal class ReaderHighlight(private val host: ReaderPageHost) {
    private class Target(val start: Int, val end: Int)
    private val marks = mutableListOf<Pair<View, GradientDrawable>>()
    private val location = IntArray(2)
    val highlighted = Rect()
    private var cancelLayout: (() -> Unit)? = null

    fun render(
        activity: Activity,
        layout: Layout,
        start: Int,
        end: Int,
        visible: () -> Boolean,
    ): Boolean {
        clear()
        val next = Target(start, end)
        if (host.scrolling(activity)) {
            val line = layout.lineAt(next.start)
            val scroll = host.scroll(activity) ?: return false
            val list = host.list(scroll)
            val position = host.rowOf(scroll, line)
            if (position < 0 || !list.isShown) return false
            host.showLine(activity, line)
            val row = host.row(scroll, position)
            val inView = row != null && row.isShown && row.height > 0 &&
                row.top >= list.paddingTop && row.bottom <= list.height - list.paddingBottom
            if (inView && !list.isLayoutRequested) {
                markScroll(scroll, layout, next)
                if (marks.isNotEmpty()) return true
            }
            if (!inView || !list.isLayoutRequested) host.scrollTo(scroll, position, list.height / 4)
            afterLayout(list) {
                if (visible()) markScroll(scroll, layout, next)
            }
            return false
        }
        val view = host.page(activity) ?: return false
        if (!view.isShown) return false
        if (!view.isLaidOut || view.isLayoutRequested || view.width == 0 || view.height == 0) {
            // 暂停时没有下一次语音进度，等这次布局完成后补画一次。
            afterLayout(view) {
                if (!visible() || host.busy(activity) ||
                    host.page(activity) !== view || host.scrolling(activity) ||
                    host.chapterId(activity) != layout.chapter
                ) return@afterLayout
                val current = host.layout(activity, layout.chapter) as? Layout ?: return@afterLayout
                markPage(activity, view, current, next)
            }
            return false
        }
        return markPage(activity, view, layout, next)
    }

    // 搜索时允许手动翻页。只重绘可见片段，不能把读者拉回命中首行。
    fun redraw(activity: Activity, layout: Layout, start: Int, end: Int) {
        clear()
        val next = Target(start, end)
        if (host.scrolling(activity)) {
            host.scroll(activity)?.let { markScroll(it, layout, next) }
        } else {
            val view = host.page(activity) ?: return
            val line = layout.lines.firstOrNull { it.page == host.pageIndex(activity) } ?: return
            if (host.displays(view, layout, line)) drawPage(view, layout, next, line.page)
        }
    }

    private fun markPage(activity: Activity, view: View, layout: Layout, next: Target): Boolean {
        if (!view.isShown || view.width == 0 || view.height == 0) return false
        val line = layout.lineAt(next.start)
        host.showLine(activity, line)
        if (!host.displays(view, layout, line)) return false
        drawPage(view, layout, next, line.page)
        return marks.isNotEmpty()
    }

    private fun drawPage(view: View, layout: Layout, next: Target, page: Int) {
        val paint = host.bodyPaint(view)
        for (part in layout.lines) {
            if (part.start >= next.end) break
            if (part.end <= next.start || part.page != page) continue
            mark(view, host.rect(part), paint, layout, part, next)
        }
    }

    private fun markScroll(scroll: Any, layout: Layout, next: Target) {
        for (line in layout.lines) {
            if (line.start >= next.end) break
            if (line.end <= next.start) continue
            val position = host.rowOf(scroll, line)
            if (position < 0) continue
            val row = host.row(scroll, position) ?: continue
            val text = findText(row, layout.text.substring(line.start, line.end)) ?: continue
            val rect = Rect(
                text.totalPaddingLeft, text.totalPaddingTop,
                text.width - text.totalPaddingRight, text.height - text.totalPaddingBottom,
            )
            mark(text, rect, text.paint, layout, line, next)
        }
    }

    private fun findText(view: View, value: String): TextView? {
        if (view is TextView && value.contentEquals(view.text)) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findText(view.getChildAt(i), value)?.let { return it }
        }
        return null
    }

    private fun mark(view: View, rect: Rect, paint: Paint, layout: Layout, line: Line, next: Target) {
        val start = next.start.coerceIn(line.start, line.end)
        val end = next.end.coerceIn(start, line.end)
        if (end == start || rect.height() <= 0) return
        val left = rect.left + paint.measureText(layout.text, line.start, start).roundToInt()
        val right = rect.left + paint.measureText(layout.text, line.start, end).roundToInt()
        if (right <= left || right <= 0 || left >= view.width) return
        // 阅读器的命中框包含行间距，整框上色会让相邻两行重叠变深。
        val height = minOf(rect.height(), (paint.fontSpacing * 1.08f).roundToInt().coerceAtLeast(1))
        val top = rect.top + (rect.height() - height) / 2
        if (top >= view.height || top + height <= 0) return
        val lightText = Color.luminance(paint.color) > 0.30f
        val mark = GradientDrawable().apply {
            setColor(if (lightText) 0x38FFD36B else 0x39F2AC1D)
            cornerRadius = view.resources.displayMetrics.density * 2
            setBounds(left, top, right, top + height)
        }
        view.overlay.add(mark)
        marks.add(view to mark)
        // 保存本段的实际屏幕范围，迷你播放器无需在每个动画帧重新遍历正文视图。
        view.getLocationOnScreen(location)
        highlighted.union(location[0] + left, location[1] + top, location[0] + right, location[1] + top + height)
    }

    private fun afterLayout(view: View, action: () -> Unit) {
        val observer = view.viewTreeObserver
        if (!observer.isAlive) return
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                cancelLayout?.invoke()
                cancelLayout = null
                runCatching(action)
                return true
            }
        }
        cancelLayout = { if (observer.isAlive) observer.removeOnPreDrawListener(listener) }
        observer.addOnPreDrawListener(listener)
        view.invalidate()
    }

    fun clear() {
        cancelLayout?.invoke()
        cancelLayout = null
        marks.forEach { (view, mark) -> view.overlay.remove(mark) }
        marks.clear()
        highlighted.setEmpty()
    }

}
