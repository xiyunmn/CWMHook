package com.xiyunmn.cwmhook.host.advancedsearch

import android.content.Context
import com.xiyunmn.cwmhook.feature.advancedsearch.AdvancedSearchQuery
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchOrder
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchPath
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Proxy

internal enum class SearchTaskKind(val className: String) {
    BOOKS(LibraryActionsHost.CATEGORY_BOOK_LIST_TASK),
    LEGACY("$NOVEL.task.task.bookcity.GetSimilarBookListTask"),
    OFFICIAL("$NOVEL.activity.booktag.task.GetAllTagTask"),
    ALL("$NOVEL.task.task.bookcity.GetTotalTagTask"),
}

internal class SearchTasks(private val loader: ClassLoader) {
    private val base = loader.loadClass(CiweiMaoClasses.BASE_TASK_NEW)
    private val result = loader.loadClass("$NOVEL.task.newtask.Result")
    private val message = result.getMethod("getMessage")
    private val value = result.getMethod("getValue")
    private val showProgress = base.getMethod("setShowProgressDialog", Boolean::class.javaPrimitiveType)
    private val execute = base.getMethod("execute", Array<Any>::class.java)
    private val cancel = base.getMethod("cancelTag")

    private inner class Callback(name: String, val method: String, vararg params: Class<*>) {
        val type = loader.loadClass("${base.name}\$AsyncTask${name}Callback")
        val setter = base.getMethod("setAsyncTask${name}Callback", type)

        init {
            check(type.isInterface && type.getMethod(method, *params).returnType == Void.TYPE)
        }

        fun bind(task: Any, listener: (Any?) -> Unit) {
            val proxy = Proxy.newProxyInstance(loader, arrayOf(type)) { instance, called, args ->
                when (called.name) {
                    method -> {
                        listener(args?.firstOrNull())
                        null
                    }
                    "equals" -> instance === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(instance)
                    "toString" -> type.simpleName
                    else -> null
                }
            }
            setter.invoke(task, proxy)
        }
    }

    private val success = Callback("Success", "successCallback", result)
    private val failure = Callback("Fail", "failCallback", result)
    private val offline = Callback("ResultNull", "resultNullCallback")

    // 371 的 getC 为每次调用创建独立 Result，交给宿主线程池。cancelTag 仅置本实例的
    // isCancel，不能中断在途网络。每页单独持有任务和回调，无网时 execute 内同步回调。
    inner class Request(
        context: Context,
        kind: SearchTaskKind,
        private var deliver: ((String?) -> Unit)?,
    ) {
        private val task = loader.loadClass(kind.className).asSubclass(base)
            .getConstructor(Context::class.java).newInstance(context)

        init {
            showProgress.invoke(task, false)
            success.bind(task) { response ->
                // getValue 已经由宿主解析。同期原始 message 保留字段缺失、显式零值和空数组的区别。
                val raw = runCatching {
                    if (value.invoke(response) == null) null else message.invoke(response) as? String
                }.getOrNull()
                finish(raw)
            }
            failure.bind(task) { finish(null) }
            offline.bind(task) { finish(null) }
        }

        private fun finish(raw: String?) {
            val listener = deliver ?: return
            deliver = null
            listener(raw)
        }

        fun start(args: Array<Any>) {
            execute.invoke(task, args)
        }

        fun stop() {
            deliver = null
            runCatching { cancel.invoke(task) }
        }
    }

    fun arguments(query: AdvancedSearchQuery, path: SearchPath, page: Int): Array<Any> {
        if (path.legacy) {
            val type = when {
                query.order == SearchOrder.UPDATED -> 2
                query.finished == true -> 3
                query.paid == false -> 4
                else -> 1
            }
            return arrayOf(path.tags.single(), type, PAGE_SIZE, page)
        }
        val tags = JSONArray()
        for (name in path.tags) {
            tags.put(JSONObject().put("tag", name).put("filter", "1"))
        }
        // 41 的空标签与原生作品页相同。有标签时显式传 11 项，不触发旧补丁对 10 项的改写。
        val params = arrayOf<Any>(
            page, PAGE_SIZE, path.keyword, query.category?.id ?: "0", tags.toString(),
            path.wordBand?.key.orEmpty(), query.updatePreset.key, query.paid.flag(), query.order.key, query.finished.flag(),
        )
        return if (path.tags.isEmpty()) params else params + 1
    }

    private fun Boolean?.flag(): String = when (this) {
        true -> "1"
        false -> "0"
        null -> ""
    }

    private companion object {
        // 41、42 都按调用方传入的 count 分页。整条路径固定步长，短页仍按原页号递增。
        const val PAGE_SIZE = 30
    }
}
