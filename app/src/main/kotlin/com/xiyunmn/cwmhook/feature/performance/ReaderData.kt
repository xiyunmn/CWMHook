package com.xiyunmn.cwmhook.feature.performance

import android.app.Activity
import android.os.Looper
import android.util.Log
import android.view.View
import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.host.performance.ReaderDataHost.Bookmarks
import com.xiyunmn.cwmhook.host.performance.ReaderDataHost.Catalog
import com.xiyunmn.cwmhook.host.performance.ReaderDataHost.CatalogPage
import com.xiyunmn.cwmhook.host.performance.ReaderDataHost.ChapterExists
import com.xiyunmn.cwmhook.host.performance.ReaderDataHost.ReaderCatalog
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.util.IdentityHashMap

internal object ReaderData {
    private class Subscriber(val task: Any, val view: View)

    private class Read(val task: Any, val book: String, val sameSession: () -> Boolean) {
        var subscriber: Subscriber? = null
    }

    private val pending = IdentityHashMap<Activity, Read>()

    fun installCatalog(hooks: PerformanceHooks) {
        hooks.target("多卷目录读取") {
            val catalog = Catalog(hooks.host)
            hooks.target("阅读器目录") {
                val source = ReaderCatalog(hooks.host)
                check(hooks.intercept(source.getList, "readerData.catalog") { chain ->
                    val reader = chain.thisObject
                    if (reader == null || !hooks.enabled(PerformanceRule.CATALOG)) return@intercept chain.proceed()
                    runCatching { catalog.read(source, reader) }.getOrNull() ?: chain.proceed()
                })
            }
            hooks.target("独立目录正序与倒序") {
                hooks.installCatalogPage(catalog, CatalogPage(hooks.host, catalog))
            }
        }
        hooks.target("目录同步章节检查") {
            val checkChapter = ChapterExists(hooks.host)
            check(hooks.intercept(checkChapter.exists, "readerData.exists") { chain ->
                val dao = chain.thisObject
                val id = chain.getArg(0) as? String
                if (dao == null || id.isNullOrBlank() || !hooks.enabled(PerformanceRule.CATALOG)) {
                    return@intercept chain.proceed()
                }
                runCatching { checkChapter.read(dao, id) }.getOrNull() ?: chain.proceed()
            })
        }
    }

    fun installBookmarks(hooks: PerformanceHooks) = hooks.installBookmarks(Bookmarks(hooks.host))

    private class Volume {
        val chapters = ArrayList<Any>()
        var lastIndex = 0L
    }

    private fun Catalog.read(source: ReaderCatalog, reader: Any): List<*>? {
        val bookId = source.book(reader) ?: return null
        val volumes = divisions(bookId) ?: return null
        if (volumes.isEmpty()) return ArrayList<Any>()
        if (volumes.size == 1) {
            val volumeId = id(volumes.first()) ?: return null
            return ArrayList(singleVolume(bookId, volumeId) ?: return null)
        }
        val ordered = group(bookId, volumes, descending = false) ?: return null
        if (source.book(reader) != bookId) return null
        val result = ArrayList<Any>(ordered.values.sumOf { it.chapters.size })
        for (volume in ordered.values) result.addAll(volume.chapters)
        return result
    }

    // 顺序以本次宿主返回的卷列表为准。完整遍历并校验后才允许使用任何一卷。
    private fun Catalog.group(bookId: String, volumes: List<*>, descending: Boolean): LinkedHashMap<String, Volume>? {
        val ordered = linkedMapOf<String, Volume>()
        for (division in volumes) {
            val volumeId = id(division) ?: return null
            if (volumeId.isBlank() || ordered.put(volumeId, Volume()) != null) return null
        }
        val expectedOrder = if (descending) -1 else 1
        val complete = readChapters(bookId, descending) { cursor, divisionColumn, indexColumn ->
            val size = cursor.count
            var mapped = 0
            do {
                val volume = ordered[cursor.getString(divisionColumn)] ?: return@readChapters false
                if (cursor.isNull(indexColumn)) return@readChapters false
                val index = cursor.getLong(indexColumn)
                // 相同序号无法保证与逐卷查询的先后关系，交回宿主处理。
                if (volume.chapters.isNotEmpty() && index.compareTo(volume.lastIndex) != expectedOrder) return@readChapters false
                volume.lastIndex = index
                volume.chapters.add(chapter(cursor))
                mapped++
            } while (cursor.moveToNext())
            mapped == size
        }
        return ordered.takeIf { complete }
    }

    private class PageRead {
        var book: String? = null
        var descending = false
        var volumes: LinkedHashMap<String, Volume>? = null
    }

    private val pageRead = ThreadLocal<PageRead>()

    // getList 的参数控制定位，排序方向由实际调用的 DAO 方法决定。宿主继续构建列表、选中与展开。
    private fun PerformanceHooks.installCatalogPage(catalog: Catalog, page: CatalogPage) {
        fun direction(volumes: Method, chapters: Method, descending: Boolean) {
            check(intercept(volumes, "readerData.divisions") { chain ->
                val read = pageRead.get() ?: return@intercept chain.proceed()
                val result = chain.proceed()
                val book = chain.getArg(0) as? String
                read.book = book
                read.descending = descending
                read.volumes = if (book.isNullOrBlank() || result !is List<*> || result.size < 2) {
                    null
                } else {
                    runCatching { catalog.group(book, result, descending) }.getOrNull()
                }
                result
            })
            check(intercept(chapters, "readerData.volume") { chain ->
                val read = pageRead.get()
                if (read == null || read.descending != descending || read.book != chain.getArg(0)) {
                    return@intercept chain.proceed()
                }
                // 每卷仅交付一次。宿主会就地修改 ChapterInfo.selected。
                read.volumes?.remove(chain.getArg(1) as? String)?.chapters ?: chain.proceed()
            })
        }
        direction(catalog.volumes, catalog.byVolume, false)
        direction(page.volumesDesc, page.byVolumeDesc, true)
        check(intercept(page.load, "readerData.catalogPage") { chain ->
            if (!enabled(PerformanceRule.CATALOG)) return@intercept chain.proceed()
            val previous = pageRead.get()
            pageRead.set(PageRead())
            try {
                chain.proceed()
            } finally {
                if (previous == null) pageRead.remove() else pageRead.set(previous)
            }
        })
    }

    private fun PerformanceHooks.installBookmarks(marks: Bookmarks) {
        // 先装交付及失效点。任一缺失时保留两次原请求，补装仍使用同一张在途表。
        check(intercept(marks.deliver, "readerData.markResult") { chain -> marks.deliverResult(chain) })
        check(after(marks.cancel, "readerData.markCancel") { chain ->
            val task = chain.thisObject ?: return@after
            if (marks.request.declaringClass.isInstance(task)) marks.cancelled(task)
        })
        check(intercept(marks.change, "readerData.markChange") { chain ->
            (chain.thisObject as? Activity)?.let { marks.invalidate(it) }
            chain.proceed()
        })
        check(intercept(marks.destroy, "readerData.markDestroy") { chain ->
            (chain.thisObject as? Activity)?.let { marks.invalidate(it) }
            chain.proceed()
        })
        check(intercept(marks.list, "readerData.markRefresh") { chain ->
            val fragment = chain.thisObject
            if (fragment != null) runCatching {
                if (marks.refresh(fragment)) marks.ownerOfList(fragment)?.let { marks.invalidate(it) }
            }
            chain.proceed()
        })
        intercept(marks.request, "readerData.markRequest") { chain ->
            if (!enabled(PerformanceRule.BOOKMARKS) || Looper.myLooper() != Looper.getMainLooper()) {
                return@intercept chain.proceed()
            }
            marks.requestPage(chain)
        }
    }

    private fun Bookmarks.requestPage(chain: XposedInterface.Chain): Any? {
        val task = chain.thisObject ?: return chain.proceed()
        val args = chain.getArg(0) as? Array<*> ?: return chain.proceed()
        if (args.size != 3 || args[1] != 0 || args[2] != 50) return chain.proceed()
        val book = (args[0] as? String)?.takeIf { it.isNotBlank() } ?: return chain.proceed()
        val reader = runCatching { owner(task)?.takeIf { ownsBook(it, book) && canRequest(task) } }.getOrNull()
            ?: return chain.proceed()

        // initData 先提交阅读器任务，随后才创建书签 Fragment。仅后者的首次加载能加入。
        val active = synchronized(pending) { pending[reader] }
        if (active != null) {
            val joined = runCatching { join(active, task, reader, book) }.getOrDefault(false)
            return if (joined) null else chain.proceed()
        }
        val sameSession = runCatching { if (readerRequest(task, reader)) sessionCheck() else null }.getOrNull()
            ?: return chain.proceed()
        var offline = false
        val restore = runCatching { observeOffline(task) { offline = true } }.getOrNull() ?: return chain.proceed()
        try {
            val result = chain.proceed()
            if (!offline) synchronized(pending) {
                if (pending[reader] == null && runCatching { canRequest(task) }.getOrDefault(false)) {
                    pending[reader] = Read(task, book, sameSession)
                }
            }
            return result
        } finally {
            runCatching { restore() }
        }
    }

    private fun Bookmarks.join(active: Read, task: Any, reader: Activity, book: String): Boolean {
        if (book != active.book || !active.sameSession()) return false
        val view = firstPage(task, reader, book) ?: return false
        if (!online(task, reader)) return false
        synchronized(pending) {
            if (pending[reader] !== active || active.subscriber != null || !canRequest(active.task) || !canRequest(task)) {
                return false
            }
            val subscriber = Subscriber(task, view)
            if (!ModuleLifetime.beginTask()) return false
            active.subscriber = subscriber
        }
        return true
    }

    // 关闭开关只停止接收新的合并。已接管的列表请求仍要收到原任务解析后的成功或失败结果。
    private fun Bookmarks.deliverResult(chain: XposedInterface.Chain): Any? {
        val task = chain.thisObject ?: return chain.proceed()
        val reader = runCatching { owner(task) }.getOrNull() ?: return chain.proceed()
        val read = synchronized(pending) {
            if (pending[reader]?.task === task) pending.remove(reader) else null
        } ?: return chain.proceed()
        val subscriber = read.subscriber ?: return chain.proceed()
        try {
            val current = runCatching {
                canRequest(task) && read.sameSession() && ownsBook(reader, read.book) && readerRequest(task, reader)
            }.getOrDefault(false)
            if (!current) return null
            val result = chain.proceed()
            val response = chain.getArg(0) ?: return result
            runCatching {
                if (canRequest(subscriber.task) && owner(subscriber.task) === reader && read.sameSession() &&
                    ownsBook(reader, read.book) &&
                    firstPage(subscriber.task, reader, read.book) === subscriber.view && attached(reader, subscriber.view)
                ) {
                    notifyList(subscriber.task, response)
                }
            }.onFailure { failure ->
                ModuleFileLogger.throttled(
                    "readerData.markResult", 60_000L, Log.WARN, "CWMHook.Performance",
                    "书签列表回调失败 ${failure.javaClass.simpleName}",
                )
            }
            return result
        } finally {
            ModuleLifetime.finishTask()
        }
    }

    private fun Bookmarks.cancelled(task: Any) {
        val reader = runCatching { owner(task) }.getOrNull() ?: return
        synchronized(pending) {
            val read = pending[reader] ?: return
            if (read.task === task) {
                pending.remove(reader)
            } else if (read.subscriber?.task !== task) {
                return
            }
            if (read.subscriber == null) return
            read.subscriber = null
            ModuleLifetime.finishTask()
        }
    }

    private fun Bookmarks.invalidate(reader: Activity) {
        val read = synchronized(pending) { pending.remove(reader) } ?: return
        // 仅取消旧的首页读取，宿主 $8$3 在交付前检查 isCancel。手动刷新和增删照常执行。
        try {
            runCatching { cancel.invoke(read.task) }
        } finally {
            if (read.subscriber != null) ModuleLifetime.finishTask()
        }
    }

    fun clear() {
        // 关闭开关时仅移除候选。热重载会先等 ModuleLifetime 空闲，届时已无待交付的合并请求。
        synchronized(pending) { pending.values.removeAll { it.subscriber == null } }
    }
}
