package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.os.Handler
import android.os.Message
import android.widget.RadioButton
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.MAIN_FRAME_ACTIVITY
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import org.json.JSONObject
import java.lang.reflect.Modifier

internal object StartupHost {
    // 371 的消息 11 在检查登录、协议、青少年模式和展示频次之后才会初始化第三方开屏。
    class Welcome(host: PerformanceHost) {
        val dispatch = host.method(CiweiMaoClasses.WELCOME_ACTIVITY_HANDLER, "handleMessage", Message::class.java)
        val initAd = host.method(CiweiMaoClasses.PUSH_HELPER, "initTob")
        private val page = host.field(dispatch.declaringClass.name, "this\$0")

        init {
            check(Handler::class.java.isAssignableFrom(dispatch.declaringClass))
            check(page.type.name == CiweiMaoClasses.WELCOME_ACTIVITY)
            check(Modifier.isStatic(initAd.modifiers) && initAd.returnType == Void.TYPE)
        }

        fun activity(handler: Handler): Activity? = page.get(handler) as? Activity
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
            return (buttons.getOrNull(4) as? RadioButton)?.isChecked == false
        }
    }

    fun auxiliary(host: PerformanceHost, source: Auxiliary) =
        host.method(MAIN_FRAME_ACTIVITY, source.method).apply { check(returnType == Void.TYPE) }

    fun responseLogger(host: PerformanceHost) = host.method("c7.a", "a", Any::class.java).apply {
        check(Modifier.isStatic(modifiers) && returnType == Void.TYPE)
    }

    // getC、getCS、uploadC、getAuthor、uploadAuthorC 分别只记录一次 接口号====>响应。
    val workers = listOf(8, 9, 11, 12, 14)

    class Worker(host: PerformanceHost, number: Int) {
        private val owner = CiweiMaoClasses.BASE_TASK_NEW + "$" + number
        val run = host.method(owner, "run")
        private val endpoint = host.field(owner, "val\$subUrl")

        init {
            check(Runnable::class.java.isAssignableFrom(run.declaringClass))
            check(host.field(owner, "this\$0").type.name == CiweiMaoClasses.BASE_TASK_NEW)
            check(endpoint.type == if (number == 9) String::class.java else Integer.TYPE)
        }

        fun prefix(worker: Any): String? = endpoint.get(worker)?.let { "$it====>" }
    }

    class Dispatch(host: PerformanceHost) {
        private val worker = host.type("${CiweiMaoClasses.BASE_TASK_NEW}\$8")
        private val reply = host.type("${worker.name}\$3")
        val createWorker = worker.getDeclaredConstructor(
            host.type(CiweiMaoClasses.BASE_TASK_NEW), Integer.TYPE, JSONObject::class.java,
            host.type("$NOVEL.task.newtask.Result"), Map::class.java,
        )
        val createReply = reply.getDeclaredConstructor(worker)
        val deliver = host.method(reply.name, "run")
    }
}
