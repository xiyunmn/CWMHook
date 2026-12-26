package com.xiyunmn.cwmhook.host

import android.content.Context
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import java.lang.reflect.Proxy

internal class HostBookTasks(private val loader: ClassLoader) {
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
        taskType: Class<*>,
        private var deliver: ((Any?) -> Unit)?,
    ) {
        private val task = taskType.asSubclass(base)
            .getConstructor(Context::class.java).newInstance(context)

        init {
            showProgress.invoke(task, false)
            success.bind(task) { response -> finish(response) }
            failure.bind(task) { finish(null) }
            offline.bind(task) { finish(null) }
        }

        private fun finish(raw: Any?) {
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

    fun value(response: Any?): Any? = response?.let { value.invoke(it) }

    // 高级搜索仍读取原始消息，区分未返回字段与显式零值。
    fun raw(response: Any?): String? = runCatching {
        if (value(response) == null) null else message.invoke(response) as? String
    }.getOrNull()
}
