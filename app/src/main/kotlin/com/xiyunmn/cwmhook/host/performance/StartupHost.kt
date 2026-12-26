package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.os.Handler
import android.os.Message
import android.widget.RadioButton
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.MainFrameHost
import com.xiyunmn.cwmhook.host.HostCallbacks
import com.xiyunmn.cwmhook.host.HostDexIndex
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.MAIN_FRAME_ACTIVITY
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import org.json.JSONObject
import java.lang.reflect.Modifier

internal object StartupHost {
    // 371 的消息 11 在检查登录、协议、青少年模式和展示频次之后才会初始化第三方开屏。
    class Welcome(host: PerformanceHost) {
        private val welcome = host.type(CiweiMaoClasses.WELCOME_ACTIVITY)
        val create = welcome.getDeclaredConstructor()
        private val handler = host.field(welcome.name, "handler")
        val initAd = host.method(CiweiMaoClasses.PUSH_HELPER, "initTob")

        init {
            check(Handler::class.java.isAssignableFrom(handler.type))
            check(Modifier.isStatic(initAd.modifiers) && initAd.returnType == Void.TYPE)
        }

        fun dispatch(page: Any): HostCallbacks.Binding {
            val instance = checkNotNull(handler.get(page) as? Handler)
            val method = instance.javaClass.getDeclaredMethod("handleMessage", Message::class.java)
            val owner = HostCallbacks.outer(instance.javaClass, welcome)
            check(owner.get(instance) === page && method.returnType == Void.TYPE)
            return HostCallbacks.Binding(method, owner)
        }

        fun matches(page: Activity, value: Handler) = handler.get(page) === value
    }

    enum class Auxiliary(val method: String) {
        CHECK("getCheck"), SPLASH("getStartImg"), PROFILE("loadProp"),
    }

    class Main(host: PerformanceHost) {
        private val user = host.field(CiweiMaoClasses.LOGINED_USER, "loginedUser")
        private val reader = host.field(CiweiMaoClasses.LOGINED_USER, "readerInfo")
        private val readerId = host.field(reader.type.name, "reader_id")
        private val tabs = host.field(CiweiMaoClasses.DG_FRAME_ACTIVITY, "tabBtns")
        val destroy = host.method(MAIN_FRAME_ACTIVITY, "onDestroy")

        fun account(): String? {
            val current = user.get(null) ?: return null
            val info = reader.get(current) ?: return null
            return (readerId.get(info) as? String)?.takeIf { it.isNotBlank() && it != "0" }
        }

        fun profileInBackground(activity: Activity): Boolean {
            val buttons = tabs.get(activity) as? Array<*> ?: return false
            val slot = MainFrameHost.tabs(activity)?.slot(4) ?: return false
            return (buttons.getOrNull(slot) as? RadioButton)?.isChecked == false
        }
    }

    fun auxiliary(host: PerformanceHost, source: Auxiliary) =
        host.method(MAIN_FRAME_ACTIVITY, source.method).apply { check(returnType == Void.TYPE) }

    fun responseLogger(host: PerformanceHost): java.lang.reflect.Method {
        val descriptor = HostCallbacks.unique(HostDexIndex.special("responseLog"), "响应日志")
        return host.method(descriptor.substringBefore('|'), descriptor.substringAfter('|'), Any::class.java).apply {
            check(Modifier.isStatic(modifiers) && Modifier.isPublic(modifiers) && returnType == Void.TYPE)
        }
    }

    val workers = listOf("getC", "getCS", "uploadC", "getAuthor", "uploadAuthorC")

    class Worker(host: PerformanceHost, factory: String) {
        private val target = HostCallbacks.role(host.type(CiweiMaoClasses.BASE_TASK_NEW), factory, "worker.$factory", "run")
        val run = target.method
        private val endpoint = host.field(target.type.name, "val\$subUrl")

        init {
            check(Runnable::class.java.isAssignableFrom(target.type))
            check(endpoint.type == if (factory == "getCS") String::class.java else Integer.TYPE)
        }

        fun prefix(worker: Any): String? = endpoint.get(worker)?.let { "$it====>" }
    }

    class Dispatch(host: PerformanceHost) {
        private val worker = Worker(host, "getC").run.declaringClass
        private val reply = HostCallbacks.role(worker, "run", "dispatch", "run").type
        val createWorker = worker.getDeclaredConstructor(
            host.type(CiweiMaoClasses.BASE_TASK_NEW), Integer.TYPE, JSONObject::class.java,
            host.type("$NOVEL.task.newtask.Result"), Map::class.java,
        )
        val createReply = reply.getDeclaredConstructor(worker)
        val deliver = host.method(reply.name, "run")
    }
}
