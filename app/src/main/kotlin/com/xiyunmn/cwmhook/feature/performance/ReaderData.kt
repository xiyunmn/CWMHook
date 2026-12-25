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
import io.github.libxposed.api.XposedInterface
import java.util.IdentityHashMap

internal object ReaderData {
    private class Subscriber(val task: Any, val view: View)

    private class Read(val task: Any, val book: String, val sameSession: () -> Boolean) {
        var subscriber: Subscriber? = null
    }

    private val pending = IdentityHashMap<Activity, Read>()

    fun install(hooks: PerformanceHooks) {
        hooks.target("多卷目录读取") {
            val catalog = Catalog(hooks.host)
            hooks.intercept(catalog.getList, "readerData.catalog") { chain ->
                val reader = chain.thisObject
                if (reader == null || !hooks.enabled(PerformanceRule.CATALOG)) return@intercept chain.proceed()
                runCatching { catalog.read(reader) }.getOrNull() ?: chain.proceed()
            }
        }
        hooks.target("阅读页书签首页合并") {
            hooks.installBookmarks(Bookmarks(hooks.host))
        }
    }

    private class Volume {
        val chapters = ArrayList<Any>()
        var lastIndex = Long.MIN_VALUE
    }

    // 顺序以本次 getDivisionInfo 返回值为准。按卷号归组，不把章节上的 division_index 当作卷序。
    private fun Catalog.read(reader: Any): List<*>? {
        val bookId = book(reader) ?: return null
        val volumes = divisions(bookId) ?: return null
        if (volumes.isEmpty()) return ArrayList<Any>()
        if (volumes.size == 1) {
            val volumeId = id(volumes.first()) ?: return null
            return ArrayList(singleVolume(bookId, volumeId) ?: return null)
        }
        val ordered = linkedMapOf<String, Volume>()
        for (division in volumes) {
            val volumeId = id(division) ?: return null
            if (volumeId.isBlank() || ordered.put(volumeId, Volume()) != null) return null
        }
        val chapters = readChapters(bookId) { cursor, divisionColumn, indexColumn ->
            val size = cursor.count
            do {
                val volume = ordered[cursor.getString(divisionColumn)] ?: return@readChapters null
                if (cursor.isNull(indexColumn)) return@readChapters null
                val index = cursor.getLong(indexColumn)
                // 同卷同序号的行无法保证与逐卷查询的先后关系，交回宿主处理。
                if (index <= volume.lastIndex) return@readChapters null
                volume.lastIndex = index
                volume.chapters.add(chapter(cursor))
            } while (cursor.moveToNext())
            val result = ArrayList<Any>(size)
            for (volume in ordered.values) result.addAll(volume.chapters)
            result.takeIf { it.size == size }
        }
        return chapters?.takeIf { book(reader) == bookId }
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
