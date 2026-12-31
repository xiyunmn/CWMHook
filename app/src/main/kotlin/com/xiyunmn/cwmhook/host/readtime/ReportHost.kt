package com.xiyunmn.cwmhook.host.readtime

import android.app.Activity
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.BASE_TASK_NEW
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.MAIN_FRAME_ACTIVITY
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.READER_ACTIVITY
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.HostSymbols
import java.lang.reflect.Modifier
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

internal class ReportHost(loader: ClassLoader) : HostSymbols(loader) {
    private companion object {
        const val TASK = "$NOVEL.task.task.bookcity.SaveTimeTask"
        const val COMIC = "$NOVEL.activity.bookshelf.reader.comic.ComicReadActivity"
        const val BOOK = "$NOVEL.task.data.common.BookInfo"
        const val CHAPTER = "$NOVEL.task.data.common.ChapterInfo"
        val timestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT)
    }

    private fun target(owner: String, name: String, vararg args: Class<*>) =
        method(owner, name, *args).apply { check(returnType == Void.TYPE && !Modifier.isStatic(modifiers)) }

    val submit = target(TASK, "doHttpRequest", Array<Any>::class.java)
    val deliver = target(TASK, "getData", resultClass)
    val enqueue = target("$NOVEL.dao.ReadTimeDao", "saveTime", String::class.java, String::class.java, Long::class.java)
    private val context = field(BASE_TASK_NEW, "context")
    private val success = field(BASE_TASK_NEW, "asyncTaskSuccessCallback")
    private val bookId = method(BOOK, "getBook_id")
    private val title = method(BOOK, "getBook_name")

    val reader = Page(READER_ACTIVITY)
    fun comic() = Page(COMIC)
    fun retry() = Page(MAIN_FRAME_ACTIVITY)

    init {
        val task = submit.declaringClass
        check(task.superclass == type(BASE_TASK_NEW))
        // 弱键按对象身份匹配，不能让不同任务通过值相等共享回执。
        check(task.getMethod("equals", Any::class.java).declaringClass == Any::class.java)
        check(task.getMethod("hashCode").declaringClass == Any::class.java)
        check(resultClass.getMethod("getMessage").returnType == String::class.java)
    }

    // 371 DateUtils.getCurTime 使用设备本地时间。时区回拨造成的同名时刻无法唯一归属。
    private fun millis(text: String): Long? {
        val local = LocalDateTime.parse(text, timestamp)
        val offset = ZoneId.systemDefault().rules.getValidOffsets(local).singleOrNull() ?: return null
        return local.toInstant(offset).toEpochMilli()
    }

    class Submission(val id: String, val name: String, val time: String, val end: Long, val seconds: Int)

    inner class Page(owner: String) {
        val save = target(owner, "saveTime")
        private val info = if (owner == MAIN_FRAME_ACTIVITY) null else field(owner, "bookInfo")
        private var callbackClass: Class<*>? = null

        // 三个页面均在各自的 saveTime 内创建成功回调。模块的独立任务即便借用同一 Activity 也不匹配。
        fun owns(activity: Activity, task: Any): Boolean {
            if (task.javaClass != submit.declaringClass || context.get(task) !== activity) return false
            val callback = success.get(task)?.javaClass ?: return false
            if (callback != callbackClass) {
                if (callback.enclosingMethod != save) return false
                callbackClass = callback
            }
            return true
        }

        fun submission(activity: Activity, args: Array<*>, account: String): Submission? {
            val id = (args.getOrNull(0) as? String)?.takeIf { it.isNotBlank() && it != "0" } ?: return null
            val time = args.getOrNull(1) as? String ?: return null
            val end = millis(time) ?: return null
            val seconds = if (info == null) {
                if (args.size != 3) return null
                (args[2] as? String)?.toIntOrNull() ?: return null
            } else {
                if (args.size != 4 || args[3] != account) return null
                args[2] as? Int ?: return null
            }
            if (seconds <= 0 || end <= seconds * 1000L) return null
            val book = info?.get(activity)?.takeIf { bookId.invoke(it) == id }
            val name = book?.let { title.invoke(it) as? String }.orEmpty()
            return Submission(id, name, time, end, seconds)
        }
    }

    inner class ReaderSkip {
        private val send = field(READER_ACTIVITY, "isSendAll")
        private val chapters = field(READER_ACTIVITY, "chapterList")
        private val cached = field(READER_ACTIVITY, "cacheCurIndex")
        private val current = field(READER_ACTIVITY, "curIndex")
        private val chapterId = field(READER_ACTIVITY, "curChapterId")
        private val id = field(READER_ACTIVITY, "book_id")
        private val info = field(READER_ACTIVITY, "bookInfo")
        private val start = field(READER_ACTIVITY, "startTimeString")
        private val loading = field(READER_ACTIVITY, "isLoading")
        private val chapterBook = method(CHAPTER, "getBook_id")
        private val chapter = method(CHAPTER, "getChapter_id")
        private val valid = method(CHAPTER, "getIs_valid")
        private val access = method(CHAPTER, "getAuth_access")

        // D4 #48814 先检查目录范围，随后才因 isSendAll=false 返回。缺少任务本身不能证明跳过。
        fun skipped(activity: Activity): Boolean {
            if (send.getBoolean(activity) || loading.getBoolean(activity)) return false
            val list = chapters.get(activity) as? List<*> ?: return false
            if (list.getOrNull(cached.getInt(activity)) == null) return false
            val item = list.getOrNull(current.getInt(activity)) ?: return false
            val book = id.get(activity) as? String ?: return false
            if (book.isBlank() || book == "0" || bookId.invoke(info.get(activity) ?: return false) != book) return false
            val currentId = chapterId.get(activity) as? String ?: return false
            if (currentId.isBlank() || currentId == "0" || chapterBook.invoke(item) != book ||
                chapter.invoke(item) != currentId || valid.invoke(item) != 1 || access.invoke(item) != 1
            ) return false
            val from = millis(start.get(activity) as? String ?: return false) ?: return false
            return from > 0 && System.currentTimeMillis() - from >= 1000L
        }
    }
}
