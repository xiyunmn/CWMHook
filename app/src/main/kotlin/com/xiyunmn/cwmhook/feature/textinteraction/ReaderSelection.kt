package com.xiyunmn.cwmhook.feature.textinteraction

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.compose.bindModuleOverlay
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.moduleComposeView
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.feature.fulltextsearch.FullTextSearchFeature
import com.xiyunmn.cwmhook.host.reader.ReaderSelectionHost.Screen
import com.xiyunmn.cwmhook.host.reader.SelectionRow
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.FloatingToolbar
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.abs
import kotlin.math.roundToInt

/** 临时挂到阅读窗口。拖动只更新两个边界，不改宿主页、滚动位置或跟读标记。 */
internal class ReaderSelection(
    val owner: Activity,
    private val screen: Screen,
    private val onClose: () -> Unit,
) : FrameLayout(owner) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (density * value).roundToInt()
    private val text = screen.text
    private val rows = screen.rows
    private val accent = HostSkinPalette.from(owner).accent
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG)
    private lateinit var menu: ComposeView
    private val radius = density * 8f
    private var first = 0
    private var last = 0
    private var dragStart = false
    private var dragRow: SelectionRow? = null
    private var deltaX = 0f
    private var deltaY = 0f
    private var back: AutoCloseable? = null
    private val sizeChanged = OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
        if (r - l != oldR - oldL || b - t != oldB - oldT) onClose()
    }

    private fun startRow() = rows.first { it.end > first }
    private fun endRow() = rows.last { it.start < last }

    fun show(x: Float, y: Float): Boolean {
        val word = screen.hit(x, y)?.word(x) ?: return false
        val copy = LibraryToolsConfigStore.readLocal(owner).canCopyBody
        val search = FullTextSearchFeature.canSearchSelection(owner)
        if (!copy && !search) return false
        first = word.first
        last = word.last + 1
        setWillNotDraw(false)
        isFocusableInTouchMode = true
        isClickable = true
        clipChildren = false
        menu = moduleComposeView(owner, scaffold = false) {
            FloatingToolbar(outSidePadding = PaddingValues(0.dp), color = COUITheme.colorScheme.surface) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (copy) SelectionAction("复制") {
                        if (copyText(owner, text.substring(first, last))) onClose()
                    }
                    if (copy && search) {
                        Box(Modifier.width(1.dp).height(16.dp).background(COUITheme.colorScheme.divider))
                    }
                    if (search) SelectionAction("全文搜索", ::searchWord)
                }
            }
        }
        menu.bindModuleOverlay()
        addView(menu, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        val root = owner.window.decorView as ViewGroup
        root.addView(this, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        root.addOnLayoutChangeListener(sizeChanged)
        requestFocus()
        if (Build.VERSION.SDK_INT >= 33) {
            val dispatcher = owner.onBackInvokedDispatcher
            val callback = OnBackInvokedCallback { onClose() }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
            back = AutoCloseable { dispatcher.unregisterOnBackInvokedCallback(callback) }
        }
        return true
    }

    @Composable
    private fun SelectionAction(label: String, clicked: () -> Unit) {
        TextButton(
            text = label,
            onClick = { if (current()) clicked() else onClose() },
            modifier = Modifier.cancelMovedTaps(),
            minWidth = 0.dp, minHeight = 44.dp,
            insideMargin = PaddingValues(horizontal = 18.dp),
            colors = ButtonDefaults.textButtonColorsBorderless(textColor = COUITheme.colorScheme.labelPrimary),
        )
    }

    private fun searchWord() {
        val query = text.substring(first, last).trim()
        val message = when {
            query.isEmpty() -> "请选择文字"
            '\n' in query || '\r' in query -> "请选择同一段内的文字"
            query.codePointCount(0, query.length) > 64 -> "请选择不超过 64 个字"
            else -> null
        }
        if (message != null) {
            Toast.makeText(owner, message, Toast.LENGTH_SHORT).show()
        } else {
            onClose()
            FullTextSearchFeature.searchSelection(owner, query)
        }
    }

    private fun current() = runCatching {
        owner.hasWindowFocus() && owner.allowsSelection() && screen.current()
    }.getOrDefault(false)

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        positionMenu()
    }

    private fun positionMenu() {
        val start = startRow()
        val end = endRow()
        val center = if (start === end) (start.x(first) + end.x(last)) / 2 else width / 2f
        val gap = dp(12)
        val insets = rootWindowInsets
        @Suppress("DEPRECATION")
        val low = gap + (insets?.systemWindowInsetTop ?: 0)
        @Suppress("DEPRECATION")
        val high = height - gap - menu.height - (insets?.systemWindowInsetBottom ?: 0)
        val above = start.top - menu.height - gap
        val below = end.bottom + 2 * radius + gap
        menu.x = (center - menu.width / 2).coerceIn(gap.toFloat(), maxOf(gap, width - menu.width - gap).toFloat())
        menu.y = when {
            above >= low -> above
            below <= high -> below
            else -> low.toFloat()
        }
    }

    override fun onDraw(canvas: Canvas) {
        marker.color = (accent and 0x00ffffff) or 0x56000000
        for (row in rows) {
            if (row.start >= last) break
            if (row.end > first) canvas.drawRect(row.x(first), row.top, row.x(last), row.bottom, marker)
        }
        marker.color = accent
        fun handle(row: SelectionRow, offset: Int, direction: Int) {
            val x = row.x(offset)
            canvas.drawRect(x - density, row.top, x + density, row.bottom + radius, marker)
            canvas.drawCircle(x + direction * radius, row.bottom + radius, radius, marker)
        }
        handle(startRow(), first, -1)
        handle(endRow(), last, 1)
    }

    private fun handleAt(x: Float, y: Float): Boolean? {
        fun distance(row: SelectionRow, center: Float): Float {
            if (y < row.bottom - dp(2)) return Float.POSITIVE_INFINITY
            val dx = x - center
            val dy = y - row.bottom - radius
            return dx * dx + dy * dy
        }
        val start = startRow()
        val end = endRow()
        val a = distance(start, start.x(first) - radius)
        val b = distance(end, end.x(last) + radius)
        if (minOf(a, b) > dp(21) * dp(21)) return null
        return a <= b
    }

    fun ownsTouch(x: Float, y: Float): Boolean {
        if (!isAttachedToWindow || !current()) return false
        val inMenu = menu.isShown && x in menu.x..(menu.x + menu.width) && y in menu.y..(menu.y + menu.height)
        return inMenu || handleAt(x, y) != null
    }

    private fun finishDrag() {
        dragRow = null
        menu.visibility = VISIBLE
        positionMenu()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStart = handleAt(event.x, event.y) ?: return true
                val row = if (dragStart) startRow() else endRow()
                deltaX = row.x(if (dragStart) first else last) - event.x
                deltaY = (row.top + row.bottom) * .5f - event.y
                dragRow = row
                menu.visibility = INVISIBLE
            }
            MotionEvent.ACTION_MOVE -> {
                val previous = dragRow ?: return true
                val y = event.y + deltaY
                val x = event.x + deltaX
                // 靠近两行中线时保留当前行，横向拖过短行末尾也不能跳到相邻长行。
                val nearest = rows.minBy { abs(it.center - y) }
                val keepLine = abs(y - previous.center) <= abs(y - nearest.center) + previous.halfHeight * .4f
                val center = if (keepLine) previous.center else nearest.center
                val row = rows.asSequence().filter { it.center == center }
                    .minBy { abs(x - x.coerceIn(it.x(it.start), it.x(it.end))) }
                dragRow = row
                val point = row.cursor(x)
                if (dragStart && point < last) {
                    first = if (text[point] == '\n' && point + 1 < last) point + 1 else point
                } else if (!dragStart && point > first) {
                    last = if (text[point - 1] == '\n' && point - 1 > first) point - 1 else point
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> finishDrag()
        }
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) onClose()
        return true
    }

    fun remove() {
        runCatching { back?.close() }
        back = null
        val root = parent as? ViewGroup ?: return
        root.removeOnLayoutChangeListener(sizeChanged)
        root.removeView(this)
    }
}
