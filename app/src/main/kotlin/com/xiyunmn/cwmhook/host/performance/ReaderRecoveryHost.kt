package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import com.xiyunmn.cwmhook.host.HostCallbacks
import android.content.Context
import android.view.View
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import java.io.IOException
import java.lang.ref.WeakReference
import java.lang.reflect.Method

internal class ReaderRecoveryHost(private val host: PerformanceHost) {
    private companion object {
        const val READER = CiweiMaoClasses.READER_ACTIVITY
        const val TASK = CiweiMaoClasses.BASE_TASK_NEW
        const val COMMON = "$NOVEL.task.data.common"
        const val CHAPTER = "$COMMON.ChapterInfo"
        const val PAGE = "$NOVEL.activity.bookshelf.reader.page.Page"
        const val SCROLL = "$NOVEL.activity.bookshelf.reader.page2.views.PageScrollView"
    }

    val getCurrent = host.method(READER, "getCurchapter")
    val setList = host.method(READER, "setList")
    val reflow = host.method(READER, "reloadViewData")
    val initData = host.method(READER, "initData")
    val destroy = host.method(READER, "onDestroy")
    val showPage = host.method(READER, "showPage", List::class.java, Integer.TYPE, java.lang.Boolean.TYPE)
    val purchase = host.method(
        READER, "autoBuyAndRead", Context::class.java, String::class.java, String::class.java, String::class.java,
    )
    val showPurchase = host.method(READER, "showBuyLay")
    val dismiss = host.method(READER, "dismissProgress")
    val checkAuth = host.method(READER, "checkAuth", String::class.java, java.lang.Boolean.TYPE)
    val download = host.method(READER, "downChapter", String::class.java, java.lang.Boolean.TYPE)

    private val book = host.field(READER, "book_id")
    private val chapters = host.field(READER, "chapterList")
    private val index = host.field(READER, "curIndex")
    private val current = host.field(READER, "curChapterId")
    private val itemId = host.field(CHAPTER, "chapter_id")
    private val auth = host.field(CHAPTER, "auth_access")
    private val cachedUser = host.field(CiweiMaoClasses.LOGINED_USER, "loginedUser")
    private val info = host.field(CiweiMaoClasses.LOGINED_USER, "readerInfo")
    private val account = host.field("$COMMON.ReaderInfo", "reader_id")

    // 只读进程内已有账号。宿主 getLoginedUser() 在缓存未命中时会读文件。
    class Session(
        reader: Activity, val bookId: String, user: Any, val accountId: String?, list: List<*>,
    ) {
        val reader = WeakReference(reader)
        val user = WeakReference(user)
        val list = WeakReference(list)
    }

    data class Chapter(val index: Int, val id: String, val auth: Int)

    fun session(reader: Activity): Session? {
        val user = cachedUser.get(null) ?: return null
        val bookId = book.get(reader) as? String ?: return null
        val list = chapters.get(reader) as? List<*> ?: return null
        if (bookId.isBlank() || list.isEmpty()) return null
        return Session(reader, bookId, user, accountId(user), list)
    }

    fun matches(reader: Activity, session: Session): Boolean {
        val user = session.user.get() ?: return false
        return !reader.isDestroyed && !reader.isFinishing && session.reader.get() === reader &&
            book.get(reader) == session.bookId && session.list.get() === chapters.get(reader) &&
            cachedUser.get(null) === user && accountId(user) == session.accountId
    }

    private fun accountId(user: Any): String? = info.get(user)?.let { account.get(it) as? String }

    fun chapter(session: Session, at: Int): Chapter? {
        val item = session.list.get()?.getOrNull(at) ?: return null
        val id = itemId.get(item) as? String ?: return null
        if (id.isBlank()) return null
        return Chapter(at, id, auth.getInt(item))
    }

    fun index(reader: Activity) = index.getInt(reader)
    fun id(reader: Activity) = current.get(reader) as? String

    data class Position(val chapter: Chapter, val page: Int, val previous: Boolean)

    inner class Recovery {
        private val retry = HostCallbacks.role(host.type(READER), "findView", "reader.retry", "onClick", View::class.java)
        val retryClick = retry.method
        private val retryButton = host.field(READER, "retryBtn")
        val next = host.method(READER, "nextPage")
        val previous = host.method(READER, "prePage")
        private val error = host.field(READER, "nonetLay")
        private val purchaseLayer = host.field(READER, "buyLay")
        private val loading = host.field(READER, "isLoading")
        private val page = host.field(READER, "pageIndex")
        private val backwards = host.field(READER, "ispre")
        private val pages = host.field(READER, "pageList")
        private val pageView = host.field(READER, "pageView")
        private val visiblePage = host.method(pageView.type.name, "getPage")
        private val pageChapter = host.field(PAGE, "chapterInfo")
        private val pageChapterIndex = host.field(PAGE, "chapterIndex")
        private val pageNumber = host.field(PAGE, "pageindex")
        private val scrollMode = host.field(READER, "scrollMode")
        private val scroll = host.field(READER, "pageScrollView")
        private val scrollPages = host.field(SCROLL, "list")
        private val scrollIndex = host.field(SCROLL, "chapterIndex")
        private val scrollPage = host.field(SCROLL, "pageIndex")
        private val scrollLoading = host.field(SCROLL, "isLoading")
        private val select = host.method(READER, "setCurChapter", Integer.TYPE, Integer.TYPE)
        private val getChapter = host.method(READER, "getChapter", String::class.java)

        fun retryReader(listener: Any?, button: Any?) =
            (retry.receiver(listener) as? Activity)?.takeIf { button != null && retryButton.get(it) === button }
        fun offline(reader: Activity) = (error.get(reader) as? View)?.visibility == View.VISIBLE
        fun purchasing(reader: Activity) = (purchaseLayer.get(reader) as? View)?.visibility == View.VISIBLE
        fun loading(reader: Activity) = loading.getBoolean(reader)

        fun position(reader: Activity, session: Session): Position? {
            val target = chapter(session, index(reader)) ?: return null
            if (target.id != id(reader)) return null
            return Position(target, page.getInt(reader), backwards.getBoolean(reader))
        }

        // 翻章时 curIndex 已推进，PageView 仍持有最后实际显示的页。只回退到仍属于当前目录和页面列表的内容。
        fun readable(reader: Activity, session: Session): Position? {
            if (scrollMode.get(reader) == "6") {
                val view = scroll.get(reader) ?: return null
                if ((scrollPages.get(view) as? List<*>).isNullOrEmpty()) return null
                val old = chapter(session, scrollIndex.getInt(view)) ?: return null
                return Position(old, scrollPage.getInt(view), false)
            }
            val view = pageView.get(reader) ?: return null
            val shown = visiblePage.invoke(view) ?: return null
            val list = pages.get(reader) as? List<*> ?: return null
            val number = pageNumber.getInt(shown)
            if (list.getOrNull(number) !== shown) return null
            val old = chapter(session, pageChapterIndex.getInt(shown)) ?: return null
            val item = pageChapter.get(shown) ?: return null
            if (itemId.get(item) != old.id) return null
            return Position(old, number, false)
        }

        fun offerRetry(reader: Activity, restore: Position?) {
            val layer = error.get(reader) as View
            if (restore != null) move(reader, restore)
            loading.setBoolean(reader, false)
            if (scrollMode.get(reader) == "6") {
                scroll.get(reader)?.let { scrollLoading.setBoolean(it, false) }
            }
            layer.visibility = View.VISIBLE
        }

        fun showRetry(reader: Activity) {
            (error.get(reader) as? View)?.visibility = View.VISIBLE
        }

        fun hideRetry(reader: Activity) {
            (error.get(reader) as? View)?.visibility = View.GONE
        }

        private fun move(reader: Activity, position: Position) {
            select.invoke(reader, position.chapter.index, position.page)
            backwards.setBoolean(reader, position.previous)
        }

        fun retry(reader: Activity, target: Position, refresh: Boolean) {
            move(reader, target)
            hideRetry(reader)
            loading.setBoolean(reader, true)
            if (refresh) checkAuth.invoke(reader, target.chapter.id, true)
            else getChapter.invoke(reader, target.chapter.id)
        }
    }

    class Layout(host: PerformanceHost) {
        val cacheChapter = host.method(READER, "cacheChapter", Integer.TYPE)
        private val parse = host.callback(READER, "parserSpecificChapter", "run")
        private val complete = host.callback(parse.type.name, "run", "onPostExecute", List::class.java)
        val start = parse.method
        val finish = complete.method
        private val job = complete.owner
        private val jobReader = parse.owner
        private val jobChapter = host.field(parse.type.name, "val\$chapterId")
        fun reader(job: Any) = jobReader.get(job) as? Activity
        fun chapter(job: Any) = jobChapter.get(job) as? String
        fun owner(task: Any?) = job.get(task)
    }

    class Network(host: PerformanceHost) {
        private val result = host.type("$NOVEL.task.newtask.Result")
        private val success = host.method(result.name, "isSuccess")
        private val context = host.field(TASK, "context")
        private val empty = host.empty(TASK, "<init>")
        private val nullOwner = empty.owner
        private val call = host.type("okhttp3.Call")
        private val cdn = host.callback(TASK, "getGzip", "onFailure", call, IOException::class.java)
        private val cdnOwner = cdn.owner
        val offline = empty.method
        val cancel = host.method(TASK, "cancelTag")
        val cdnFailure = cdn.method
        val cdnResponse = host.method(cdn.type.name, "onResponse", call, host.type("okhttp3.Response"))

        // 两条读取链 downChapter 和 ab 共用这三种任务。只关联本次阅读调用栈实际提交的实例。
        class Stage(val id: String, val send: Method, val deliver: Method)
        private fun stage(host: PerformanceHost, id: String, type: String) = Stage(
            id, host.method(type, "doHttpRequest", Array<Any>::class.java), host.method(type, "getData", result),
        )
        val stages = listOf(
            stage(host, "command", "$NOVEL.task.task.reader.GetBookCMDTask"),
            stage(host, "content", "$NOVEL.task.task.reader.GetBookContentDetailTask"),
            stage(host, "cdn", "$NOVEL.task.task.bookshelf.GzipTask"),
        )

        fun owner(task: Any) = context.get(task) as? Activity
        fun offlineTask(callback: Any?) = nullOwner.get(callback)
        fun cdnTask(callback: Any?) = cdnOwner.get(callback)
        fun failed(value: Any?) = value != null && success.invoke(value) == false
    }
}
