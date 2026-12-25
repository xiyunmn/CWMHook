package com.xiyunmn.cwmhook.host.popup

import android.app.Activity
import android.content.Context
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import java.lang.reflect.Method

internal object BroadcastPopupHost {
    private const val WINDOW = "${CiweiMaoPackages.NOVEL}.activity.my.box.BoxWindow"
    private const val COMIC = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.comic.ComicReadActivity"
    private const val SETTINGS = CiweiMaoClasses.SETTINGS_MY
    private const val NOTICE_KEY = "boxnotice"

    fun listEntry(host: PopupHost): Method =
        host.method(WINDOW, "showBox", List::class.java).apply { check(returnType == Void.TYPE) }

    fun pageEntry(host: PopupHost): Method =
        host.method(WINDOW, "showBox", Context::class.java, List::class.java)
            .apply { check(returnType == Void.TYPE) }

    fun broadcastGuide(host: PopupHost) = guide(host, "isShowFly")
    fun addBookGuide(host: PopupHost) = guide(host, "isShowBox1")
    fun openChestGuide(host: PopupHost) = guide(host, "isShowBox2")

    private fun guide(host: PopupHost, name: String): Method =
        host.method(SETTINGS, name, Context::class.java).apply { check(returnType == java.lang.Boolean.TYPE) }

    class Queue(host: PopupHost) {
        private val getContext = host.method(CiweiMaoClasses.APP, "getContext")
        private val topAct = host.method(CiweiMaoClasses.APP, "topAct")
        private val settings = NoticeSettings(host)

        // App 在 super.onCreate() 返回后才设置单例。只缓存 Application，栈顶和开关每次重读。
        private val application by lazy { getContext.invoke(null) as Context }

        fun enabled(page: Context?): Boolean? =
            runCatching { settings.read(page ?: application) }.getOrNull()

        fun reading(page: Context?): Boolean {
            if (isReader(page)) return true
            val top = runCatching { topAct.invoke(application) as? Activity }.getOrNull()
            return isReader(top)
        }

        // 小说横屏是独立子类，漫画切换方向后仍启动 ComicReadActivity。
        private fun isReader(context: Context?): Boolean = when (context?.javaClass?.name) {
            CiweiMaoClasses.READER_ACTIVITY, CiweiMaoClasses.READER_LANDSCAPE, COMIC -> true
            else -> false
        }
    }

    private class NoticeSettings(private val host: PopupHost) {
        private val getInstance = host.method(SETTINGS, "getInstance")
        private val getter = host.method(SETTINGS, "getboxNotice", Context::class.java).apply {
            check(returnType == java.lang.Boolean.TYPE)
        }
        private val instance by lazy { getInstance.invoke(null) }

        fun read(context: Context): Boolean = getter.invoke(instance, context) as Boolean

        // 与 SettingUIModel 的青少年模式限制一致。
        fun canChange(context: Context): Boolean {
            val isYoung = host.method(SETTINGS, "isYoung", Context::class.java)
            return isYoung.invoke(instance, context) == false
        }

        fun write(context: Context, enabled: Boolean): Boolean {
            if (!canChange(context)) return false
            // 371 的 setboxNotice 丢弃 commit 结果。写同一份偏好，用 getboxNotice 核对宿主读值。
            val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val previous = if (prefs.contains(NOTICE_KEY)) read(context) else null
            val saved = runCatching {
                prefs.edit().putBoolean(NOTICE_KEY, enabled).commit() && read(context) == enabled
            }.getOrDefault(false)
            // commit 失败也可能已改内存。只撤回本次写入的值，保留宿主随后做出的不同选择。
            if (!saved && prefs.contains(NOTICE_KEY) && prefs.getBoolean(NOTICE_KEY, true) == enabled) {
                val restore = prefs.edit()
                if (previous == null) restore.remove(NOTICE_KEY) else restore.putBoolean(NOTICE_KEY, previous)
                if (!restore.commit()) {
                    ModuleFileLogger.w("CWMHook.Popups", "宝箱广播设置回滚写入失败")
                }
            }
            return saved
        }
    }

    // 设置页可在整组 Hook 尚未启用时单独读写宿主的 settings/boxnotice。
    private fun settings(context: Context): NoticeSettings {
        val app = context.applicationContext
        val loader = app?.takeIf { it.javaClass.name == CiweiMaoClasses.APP }?.javaClass?.classLoader
        return NoticeSettings(PopupHost(loader ?: context.classLoader))
    }

    fun readEnabled(context: Context): Boolean? =
        runCatching { settings(context).read(context) }.getOrNull()

    fun canChange(context: Context): Boolean =
        runCatching { settings(context).canChange(context) }.getOrDefault(false)

    @Synchronized
    fun writeEnabled(context: Context, enabled: Boolean): Boolean =
        runCatching { settings(context).write(context, enabled) }.getOrDefault(false)
}
