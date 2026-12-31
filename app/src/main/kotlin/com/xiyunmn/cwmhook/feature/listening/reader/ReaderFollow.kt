package com.xiyunmn.cwmhook.feature.listening.reader

import android.app.Activity
import android.os.PowerManager
import android.view.View
import com.xiyunmn.cwmhook.feature.reader.ReaderHighlight
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost.Layout
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost.PageState

/** 只在前台使用阅读器对象。高亮随页面移除，不写入宿主位图和原生听书状态。 */
internal class ReaderFollow(private val host: ReaderPageHost, private val books: ReaderBooks) {
    private class Target(val data: ReaderBooks.Loaded, val start: Int, val end: Int)
    private var target: Target? = null
    val hasTarget: Boolean get() = target != null
    private var browsing = false
    private var opening: String? = null
    private var applyingPages = false
    private val highlight = ReaderHighlight(host)
    val highlighted get() = highlight.highlighted

    fun follow(
        activity: Activity,
        anchor: ReaderAnchor,
        chapterId: String,
        start: Int,
        end: Int,
        force: Boolean,
    ): Boolean {
        if (applyingPages || browsing && !force) return false
        val data = books.loaded(anchor, chapterId) ?: return false
        val from = start.coerceIn(0, data.body.text.lastIndex)
        val next = Target(data, from, end.coerceIn(from + 1, data.body.text.length))
        return runCatching {
            // 371 在 onCreate 中 post 创建 PageView。首次 showPage 前只登记返回位置。
            if (force && host.launchPending(activity) && host.bookId(activity) == anchor.bookId) {
                browsing = false
                target = next
                return false
            }
            if (!visible(activity, next)) return false
            browsing = false
            highlight.clear()
            target = next
            if (opening == chapterId || host.busy(activity)) return false
            val state = host.layout(activity, chapterId)
            if (state === PageState.Locked || state === PageState.Empty) {
                hide()
                return false
            }
            if (host.chapterId(activity) != chapterId || state === PageState.Missing) {
                // 缓存页会同步调用 showPage，等待它返回再绘制。新排版由后续回调接手。
                applyingPages = true
                val opened = try {
                    host.open(activity, chapterId, anchor.readerId, data.raw, state, from)
                } finally {
                    applyingPages = false
                }
                if (!opened) {
                    hide()
                    return false
                }
                if (state === PageState.Missing) {
                    opening = chapterId
                    return false
                }
            }
            opening = null
            state is Layout && host.chapterId(activity) == chapterId && render(activity, next, state)
        }.getOrElse {
            hide()
            false
        }
    }

    private fun visible(activity: Activity, next: Target): Boolean {
        val anchor = next.data.anchor
        val decor = activity.window.decorView
        return !activity.isFinishing && !activity.isDestroyed && decor.isAttachedToWindow &&
            decor.windowVisibility == View.VISIBLE && activity.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            host.bookId(activity) == anchor.bookId && books.host.accountId() == anchor.readerId
    }

    // 原生排版异步完成，取最新语句，避免把最初的跳转位置覆盖到已经继续播放的句子上。
    fun refresh(activity: Activity) {
        if (applyingPages) return
        val next = target ?: return
        runCatching {
            val id = next.data.chapterId
            if (host.chapterId(activity) != id) return
            opening = null
            highlight.clear()
            if (!visible(activity, next) || host.busy(activity)) return
            val layout = host.layout(activity, id) as? Layout ?: return
            render(activity, next, layout)
        }.onFailure { hide() }
    }

    private fun render(activity: Activity, next: Target, layout: Layout) =
        highlight.render(activity, layout, next.start, next.end) { target === next && visible(activity, next) }

    fun hide() {
        highlight.clear()
        opening = null
        target = null
    }

    fun clear() {
        hide()
        browsing = false
    }

    fun browse() {
        if (target != null) browsing = true
        hide()
    }
}
