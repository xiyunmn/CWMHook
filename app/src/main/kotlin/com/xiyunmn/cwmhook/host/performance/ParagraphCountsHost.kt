package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.content.Context
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.BASE_TASK_NEW
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.READER_ACTIVITY
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import java.lang.ref.WeakReference

/** 只识别小说阅读器提交的段落计数任务。正文间帖、弹幕列表和漫画走各自的任务。 */
internal class ParagraphCountsHost(host: PerformanceHost) {
    private companion object {
        const val TASK = "$NOVEL.task.task.reader.GetTsukkomiTask"
        const val READER = READER_ACTIVITY
    }

    private val success = host.success(READER, "updateParagraphJianTie")
    private val failure = host.failure(READER, "updateParagraphJianTie")
    private val callback = host.field(BASE_TASK_NEW, "asyncTaskSuccessCallback")
    private val failCallback = host.field(BASE_TASK_NEW, "asyncTaskFailCallback")
    private val context = host.field(BASE_TASK_NEW, "context")
    private val cancelled = host.field(BASE_TASK_NEW, "isCancel")
    private val connected = host.method(BASE_TASK_NEW, "hasNetwork", Context::class.java)
    private val chapter = host.field(TASK, "chapter_id")
    private val target = host.field(success.type.name, "val\$chapter_id")
    private val direction = host.field(success.type.name, "val\$type")
    private val book = host.field(READER, "book_id")
    private val currentId = host.field(READER, "curChapterId")
    private val scroll = host.field(READER, "scrollMode")
    private val index = host.field(READER, "curIndex")
    private val chapters = host.field(READER, "chapterList")
    private val chapterId = host.field("$NOVEL.task.data.common.ChapterInfo", "chapter_id")
    private val pageMap = host.field(READER, "pageMap")
    private val user = ShelfRefreshHost.Account(host)
    private val result = host.resultClass
    private val isSuccess = host.method(result.name, "isSuccess")
    private val value = host.method(result.name, "getValue")
    private val counts = host.method("$NOVEL.task.data.reader.GetTsukkomiData", "getTsukkomi_num_info")

    val request = host.method(TASK, "doHttpRequest", Array<Any>::class.java)
    val deliver = host.method(TASK, "getData", result)
    val reload = host.method(READER, "reloadJiantie", result, String::class.java, String::class.java)
    private val worker = host.callback(READER, "reloadJiantie", "onPostExecute", List::class.java)
    val create = worker.type.getDeclaredConstructor(host.type(READER), result, String::class.java, String::class.java)
    val compute = host.method(worker.type.name, "doInBackground", Array<Void>::class.java)
    val render = worker.method
    val destroy = host.method(READER, "onDestroy")
    val cancel = host.method(BASE_TASK_NEW, "cancelTag")
    val checkAuth = host.method(READER, "checkAuth", String::class.java, java.lang.Boolean.TYPE)
    val posted = host.callback(READER, "onCreate", "onAddTsukkomi", host.type("$NOVEL.task.data.common.TsukkomiInfo"))
    val refresh = host.method("$NOVEL.activity.bookshelf.reader.tsukkomi.TsukkomiLayout", "doPullDownRefresh")
    private val refreshedId = host.field(refresh.declaringClass.name, "chapter_id")
    val changes = listOf("GetSendTsukkomiTask", "AddTsuReplyTask", "DelTsukkomiTask").map {
        host.method("$NOVEL.task.task.Found.$it", "getData", result)
    }
    val accounts = listOf(ShelfRefreshHost.login(host), ShelfRefreshHost.logout(host), ShelfRefreshHost.reader(host))
    val offline = host.empty(BASE_TASK_NEW, "<init>")

    init {
        check(request.returnType == Void.TYPE && deliver.returnType == Void.TYPE && reload.returnType == Void.TYPE)
        check(compute.returnType == List::class.java && counts.returnType.isArray)
        check(chapter.type == String::class.java && target.type == chapter.type && direction.type == chapter.type)
    }

    class Page(
        reader: Activity, val account: ShelfRefreshHost.Session, val bookId: String,
        val id: String, val type: String, layout: List<*>,
    ) {
        val reader = WeakReference(reader)
        val pages = WeakReference(layout)
    }

    private fun pages(reader: Activity, id: String) = (pageMap.get(reader) as? Map<*, *>)?.get(id) as? List<*>

    fun page(task: Any): Page? {
        val handler = callback.get(task)
        val reader = success.receiver(handler) as? Activity ?: return null
        if (context.get(task) !== reader || failure.receiver(failCallback.get(task)) !== reader || cancelled(task)) return null
        val id = chapter.get(task) as? String ?: return null
        val type = direction.get(handler) as? String ?: return null
        if (id.isBlank() || target.get(handler) != id || (type != "cur" && type != "pre" && type != "next")) return null
        val bookId = book.get(reader) as? String ?: return null
        val layout = pages(reader, id) ?: return null
        if (bookId.isBlank() || layout.isEmpty()) return null
        return Page(reader, user.session() ?: return null, bookId, id, type, layout).takeIf(::current)
    }

    fun sameSession(page: Page): Boolean {
        val reader = page.reader.get() ?: return false
        return !reader.isFinishing && !reader.isDestroyed && page.account.matches(user.session()) &&
            book.get(reader) == page.bookId
    }

    fun current(page: Page): Boolean {
        val reader = page.reader.get() ?: return false
        val expected = page.pages.get() ?: return false
        if (!sameSession(page) || expected.isEmpty() || pages(reader, page.id) !== expected) return false
        // 目录同步会替换 chapterList，当前书、章和排版仍可能有效。
        if (currentId.get(reader) == page.id) return true
        // 滚动阅读的排版回调也用 cur 加载前后两章，翻页模式只能更新当前章。
        if (page.type != "cur" || scroll.get(reader) != "6") return false
        val list = chapters.get(reader) as? List<*> ?: return false
        val at = index.getInt(reader)
        return list.getOrNull(at - 1)?.let { chapterId.get(it) } == page.id ||
            list.getOrNull(at + 1)?.let { chapterId.get(it) } == page.id
    }

    fun cancelled(task: Any) = cancelled.getBoolean(task)
    fun refreshChapter(layout: Any?) = refreshedId.get(layout) as? String
    fun online(task: Any, reader: Activity) = connected.invoke(task, reader) == true
    fun succeeded(response: Any?) = response != null && isSuccess.invoke(response) == true
    fun countSize(response: Any): Int? {
        val data = value.invoke(response) ?: return null
        val rows = counts.invoke(data) as? Array<*> ?: return null
        return rows.size.takeIf { rows.none { it == null } }
    }
}
