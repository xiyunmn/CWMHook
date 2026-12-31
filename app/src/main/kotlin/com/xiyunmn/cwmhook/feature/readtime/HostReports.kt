package com.xiyunmn.cwmhook.feature.readtime

import android.app.Activity
import android.os.Looper
import com.xiyunmn.cwmhook.core.FeatureHooks
import com.xiyunmn.cwmhook.host.reader.ReaderAccount
import com.xiyunmn.cwmhook.host.readtime.ReportHost
import com.xiyunmn.cwmhook.host.readtime.ReportReceipt
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedModule
import java.util.WeakHashMap

internal class HostSubmission(
    val book: ReadingBook,
    val kind: ReadKind,
    val end: Long,
    val seconds: Int,
    val retry: Boolean,
) {
    internal var rowId: Long? = null
}

/** 371 的三个页面、同步断网回调和异步 getData 均在主线程。仅在原调用期间持有页面。 */
internal object HostReports {
    private class Save(val page: ReportHost.Page, val activity: Activity, val kind: ReadKind?) {
        var skipped = false
    }

    private class Attempt(val event: HostSubmission, val time: String) {
        var cacheSeen = false
        var queued = false

        fun finish(receipt: ReportReceipt?) {
            val code = receipt?.code
            val state = when {
                code == 100000 -> ReportState.SUCCESS
                queued -> ReportState.QUEUED
                code == null -> ReportState.UNKNOWN
                else -> ReportState.FAILED
            }
            ReadTimeFeature.hostFinished(event, state, code, receipt?.tip.orEmpty())
        }
    }

    @Volatile private var installed = false
    private var retryInstalled = false
    val available: Boolean get() = installed && retryInstalled && skip != null
    private var skip: ReportHost.ReaderSkip? = null
    private var saving: Save? = null
    private var dispatching: Attempt? = null
    private val pending = WeakHashMap<Any, Attempt>()

    fun install(module: XposedModule, loader: ClassLoader) {
        val hooks = FeatureHooks(module, "CWMHook.ReadTime")
        hooks.target("阅读时长 · 宿主上报与回执") {
            val host = ReportHost(loader)
            check(hooks.after(host.enqueue, "queue", ::queued))
            check(hooks.intercept(host.deliver, "result", ::delivered))
            check(hooks.intercept(host.submit, "submit", ::submitted))
            watch(hooks, host.reader, ReadKind.NOVEL)
            hooks.target("阅读时长 · 小说跳过提交") { skip = host.ReaderSkip() }
            hooks.target("阅读时长 · 宿主补传") {
                watch(hooks, host.retry(), null)
                retryInstalled = true
            }
            hooks.target("阅读时长 · 漫画上报") { watch(hooks, host.comic(), ReadKind.COMIC) }
            installed = true
        }
    }

    private fun watch(hooks: FeatureHooks, page: ReportHost.Page, kind: ReadKind?) {
        check(hooks.intercept(page.save, "save") { chain ->
            val activity = chain.thisObject as? Activity
            if (activity == null || !onMain() || !installed) {
                return@intercept chain.proceed()
            }
            val previous = saving
            val scope = if (ReadTimeFeature.enabled) Save(page, activity, kind) else null
            saving = scope
            if (scope != null && kind == ReadKind.NOVEL) {
                scope.skipped = runCatching { skip?.skipped(activity) == true }.getOrDefault(false)
            }
            var returned = false
            try {
                val result = chain.proceed()
                returned = true
                result
            } finally {
                if (installed && saving === scope) {
                    saving = previous
                    if (kind == ReadKind.NOVEL) {
                        runCatching { ReadTimeFeature.readerSaved(activity, returned && scope?.skipped == true) }
                    }
                }
            }
        })
    }

    private fun onMain() = Looper.myLooper() === Looper.getMainLooper()

    private fun Save.identify(task: Any, arguments: Any?): Attempt? {
        // 保存期间一旦进入时长提交路径，即使无法关联到具体任务也不能再认定为跳过。
        skipped = false
        if (!page.owns(activity, task)) return null
        if (task in pending || arguments !is Array<*>) return null
        val account = ReadTimeFeature.account() ?: return null
        if (account == "0" || !ReaderAccount.signedIn(account)) return null
        val data = page.submission(activity, arguments, account) ?: return null
        val book = ReadingBook(account, data.id, data.name)
        // 主界面没有书籍类型。retry 只能匹配原 QUEUED 行，类型、书名均沿用该行。
        val event = HostSubmission(book, kind ?: ReadKind.NOVEL, data.end, data.seconds, retry = kind == null)
        return Attempt(event, data.time)
    }

    private fun submitted(chain: Chain): Any? {
        if (!onMain()) return chain.proceed()
        val scope = saving ?: return chain.proceed()
        val task = chain.thisObject ?: return chain.proceed()
        val attempt = runCatching { scope.identify(task, chain.getArg(0)) }.getOrNull() ?: return chain.proceed()

        pending[task] = attempt
        runCatching { ReadTimeFeature.hostStarted(attempt.event) }
        // 无网时 doHttpRequest 内直接执行空结果回调，可能在本方法返回前就已转交离线缓存。
        return observe(chain, attempt) { returned ->
            if ((!returned || attempt.cacheSeen) && pending.remove(task) === attempt) attempt.finish(null)
        }
    }

    private fun delivered(chain: Chain): Any? {
        if (!onMain()) return chain.proceed()
        val task = chain.thisObject ?: return chain.proceed()
        val attempt = pending.remove(task) ?: return chain.proceed()
        val receipt = ReportReceipt.parse(chain.getArg(0))
        // 先取走任务，再让宿主分派。失败分支可能入队，主界面还会嵌套启动下一条补传。
        return observe(chain, attempt) { attempt.finish(receipt) }
    }

    private inline fun observe(chain: Chain, attempt: Attempt, after: (Boolean) -> Unit): Any? {
        val previous = dispatching
        dispatching = attempt
        var returned = false
        try {
            val result = chain.proceed()
            returned = true
            return result
        } finally {
            if (dispatching === attempt) {
                dispatching = previous
                runCatching { after(returned) }
            }
        }
    }

    private fun queued(chain: Chain) {
        if (!onMain()) return
        saving?.skipped = false
        val attempt = dispatching ?: return
        val event = attempt.event
        // 宿主从 Activity 重读书号和结束时间，快速切后台后可能已经变成另一段。
        // QUEUED 表示同一任务已交给宿主 DAO。其底层 bpUpdate 会捕获数据库异常。
        attempt.cacheSeen = true
        if (!event.retry && chain.getArg(0) == event.book.id && chain.getArg(1) == attempt.time &&
            chain.getArg(2) == event.seconds.toLong()
        ) attempt.queued = true
    }

    fun close() {
        installed = false
        retryInstalled = false
        skip = null
        saving = null
        dispatching = null
        pending.clear()
    }
}
