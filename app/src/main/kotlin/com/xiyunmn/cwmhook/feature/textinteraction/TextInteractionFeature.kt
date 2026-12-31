package com.xiyunmn.cwmhook.feature.textinteraction

import android.app.Activity
import android.app.Dialog
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.reader.ReaderSelectionHost
import com.xiyunmn.cwmhook.host.textinteraction.TextTargets
import com.xiyunmn.cwmhook.host.textinteraction.TextTargets.Page
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference

internal object TextInteractionFeature {
    private const val TAG = "CWMHook.TextInteraction"
    private var reader: ReaderSelectionHost? = null
    private var pending: Press? = null
    private var layer: ReaderSelection? = null
    private var dialog: Dialog? = null
    private var menuEntry = WeakReference<View>(null)

    fun install(module: XposedModule, classLoader: ClassLoader) = retryDeferredHooks(module, classLoader, "install")

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        fun target(name: String, install: () -> Unit) {
            runCatching(install).onSuccess { HookDiagnostics.resolved(name) }
                .onFailure { HookDiagnostics.unavailable(name, "$reason · ${HookDiagnostics.failure(it)}") }
        }
        target("阅读页文字坐标") {
            if (reader == null) reader = ReaderSelectionHost(classLoader)
        }
        target("正文、简介与评论长按") {
            val pause = Activity::class.java.getDeclaredMethod("onPause")
            check(XposedCompat.hookAfter(module, pause, "$TAG.pause") {
                val owner = it.thisObject
                if (pending?.owner === owner || layer?.owner === owner || dialog?.ownerActivity === owner) close()
            })
            val touch = Activity::class.java.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
            check(XposedCompat.interceptProtective(module, touch, "$TAG.touch") { chain ->
                val owner = chain.thisObject as Activity
                val event = chain.getArg(0) as MotionEvent
                if (dispatch(owner, event)) true else chain.proceed()
            })
        }
        target("书单评语菜单") {
            val menu = TextTargets.BookListMenu(classLoader)
            check(XposedCompat.hookAfter(module, menu.show, "$TAG.bookList") { chain ->
                val listener = chain.thisObject ?: return@hookAfter
                val row = chain.getArg(1) as? View ?: return@hookAfter
                addReviewAction(menu, listener, row)
            })
        }
    }

    private fun dispatch(owner: Activity, event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelPending()
            if (dialog?.isShowing == true) return false
            val previous = layer
            if (previous != null) {
                if (previous.owner === owner && previous.ownsTouch(event.x, event.y)) return false
                clearSelection()
            }
            val page = TextTargets.page(owner) ?: return false
            val config = LibraryToolsConfigStore.readLocal(owner)
            val source = when {
                page != Page.READER -> page
                !config.canSelectBody && !config.canCopyParagraph -> return false
                TextTargets.paragraphOpen(owner) -> Page.PARAGRAPH
                else -> Page.READER
            }
            val enabled = when (source) {
                Page.BOOK_DETAIL, Page.BOOK_LIST -> config.canCopyIntro || config.canCopyReview
                Page.READER -> config.canSelectBody && reader != null
                Page.PARAGRAPH -> config.canCopyParagraph
                Page.REVIEW_LIST, Page.COMMENT -> config.canCopyReview
            }
            if (!enabled || !owner.allowsSelection()) return false
            val view = if (source == Page.READER) null else {
                TextTargets.target(owner, source, event.rawX.toInt(), event.rawY.toInt()) ?: return false
            }
            if ((source == Page.BOOK_DETAIL || source == Page.BOOK_LIST) && view != null) {
                val enabledForView = if (TextTargets.isIntro(view)) config.canCopyIntro else config.canCopyReview
                if (!enabledForView) return false
            }
            // 已有选区时，轻点只撤销，按住同一次手势即可重新选词。整次事件都留在选择层。
            val press = Press(owner, source, event, view, previous?.owner === owner && source == Page.READER)
            pending = press
            owner.window.decorView.handler.postAtTime(press, event.downTime + ViewConfiguration.getLongPressTimeout())
            return press.claimed
        }
        val press = pending ?: return false
        if (press.owner !== owner) return false
        val handled = press.claimed
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (press.moved(event)) press.disarm()
            MotionEvent.ACTION_POINTER_DOWN -> press.disarm()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> cancelPending()
        }
        return handled
    }

    private class Press(
        val owner: Activity,
        val page: Page,
        event: MotionEvent,
        val view: TextView?,
        var claimed: Boolean,
    ) : Runnable {
        val down = MotionEvent.obtain(event)
        private val slop = ViewConfiguration.get(owner).scaledTouchSlop
        private val original = view?.text
        private var armed = true

        fun disarm() {
            if (!armed) return
            armed = false
            owner.window.decorView.removeCallbacks(this)
        }

        fun moved(event: MotionEvent): Boolean {
            val dx = event.x - down.x
            val dy = event.y - down.y
            return dx * dx + dy * dy > slop * slop
        }

        override fun run() {
            if (!armed || pending !== this || !owner.hasWindowFocus() || !owner.allowsSelection()) return
            armed = false
            runCatching {
                if (page == Page.READER) {
                    val host = reader ?: return
                    val screen = try {
                        host.capture(owner)
                    } finally {
                        host.clear()
                    } ?: return
                    val selection = ReaderSelection(owner, screen, ::clearSelection)
                    layer = selection
                    if (!selection.show(down.x, down.y)) {
                        clearSelection()
                        return
                    }
                } else {
                    val current = TextTargets.target(owner, page, down.rawX.toInt(), down.rawY.toInt()) ?: return
                    if (current !== view || current.text !== original) return
                }
                // 长按前让宿主正常接收滑动。成功接管时取消原手势，再消费余下的移动和抬起。
                if (!claimed) {
                    claimed = true
                    val cancel = MotionEvent.obtain(down)
                    try {
                        cancel.action = MotionEvent.ACTION_CANCEL
                        owner.window.superDispatchTouchEvent(cancel)
                    } finally {
                        cancel.recycle()
                    }
                }
                owner.window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if (view != null) showText(owner, page, view)
                else HookDiagnostics.recordResult("textinteraction", "已选择正文")
            }.onFailure {
                clearSelection()
                HookDiagnostics.recordResult("textinteraction", "选择失败 · ${it.javaClass.simpleName}")
            }
        }
    }

    private fun showText(owner: Activity, page: Page, view: TextView) {
        val title = when (page) {
            Page.BOOK_DETAIL -> if (TextTargets.isIntro(view)) "书籍简介" else "书评"
            Page.BOOK_LIST -> if (TextTargets.isIntro(view)) "书单简介" else "评论与回复"
            Page.REVIEW_LIST -> "评论与回复"
            Page.PARAGRAPH -> "间帖"
            else -> "评论与回复"
        }
        val prompt = copyDialog(owner, title, TextTargets.content(page, view))
        prompt.setOwnerActivity(owner)
        prompt.setOnDismissListener { if (dialog === prompt) dialog = null }
        prompt.show()
        dialog = prompt
        HookDiagnostics.recordResult("textinteraction", "已打开$title")
    }

    private fun addReviewAction(menu: TextTargets.BookListMenu, listener: Any, row: View) {
        val owner = menu.owner(listener) ?: return
        if (!LibraryToolsConfigStore.readLocal(owner).canCopyReview || !owner.allowsSelection()) return
        val review = menu.review(row) ?: return
        if (!review.isShown || review.text.isBlank()) return
        val popup = menu.popup(listener)?.takeIf { it.isShowing } ?: return
        val template = menu.template(popup.contentView) ?: return
        val group = template.parent as? LinearLayout ?: return
        if (group.orientation != LinearLayout.VERTICAL || group.findViewWithTag<View>(TAG) != null) return
        val source = review.text
        val action = TextView(owner).apply {
            tag = TAG
            text = "复制评语"
            gravity = template.gravity
            setTextColor(template.textColors)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, template.textSize)
            typeface = template.typeface
            background = template.background?.constantState?.newDrawable()?.mutate()
            setOnClickListener {
                if (review.isShown && review.text === source && LibraryToolsConfigStore.readLocal(owner).canCopyReview &&
                    copyText(owner, source.toString())) popup.dismiss()
            }
        }
        group.addView(action, group.indexOfChild(template) + 1, LinearLayout.LayoutParams(template.layoutParams))
        menuEntry = WeakReference(action)
    }

    private fun cancelPending() {
        val press = pending ?: return
        pending = null
        press.disarm()
        press.down.recycle()
    }

    private fun clearSelection() {
        val previous = layer
        layer = null
        previous?.remove()
        reader?.clear()
    }

    fun close() {
        cancelPending()
        clearSelection()
        dialog?.dismiss()
        dialog = null
        menuEntry.get()?.let { (it.parent as? ViewGroup)?.removeView(it) }
        menuEntry.clear()
    }
}
