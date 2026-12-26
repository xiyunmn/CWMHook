package com.xiyunmn.cwmhook.host.popup

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import com.xiyunmn.cwmhook.host.HostCallbacks
import android.os.Message
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import java.lang.reflect.Method

internal class ReadingPopupHost(private val host: PopupHost) {
    fun timedAdd() = host.voidMethod(READER, "showAddbook")

    class ReaderMessages(host: PopupHost) {
        private val binding = host.callback(READER, "<init>", "handleMessage", Message::class.java)
        private val handler = host.field(READER, "handler")
        val dispatch = binding.method
        fun matches(instance: Any?) = binding.receiver(instance)?.let { handler.get(it) === instance } == true
    }

    fun feedbackCheck() = host.method(READER, "isShowNewPop").apply {
        check(returnType == java.lang.Boolean.TYPE)
    }

    fun comicAdd() = host.voidMethod(COMIC, "showAddDia", java.lang.Boolean.TYPE)

    fun comicHistory() = History(host, COMIC)

    fun novelReport() = host.voidMethod(READER, "showJubao", String::class.java)

    fun comicReport() = host.voidMethod(COMIC, "showJubao", String::class.java)

    // 371 中阅读页和目录页分别使用不同的提示方法，后者的成功文案带有末尾的 1。
    fun readerNotice() = host.voidMethod(TOAST, "diaplayKindlyReminder_nocancel", Context::class.java, String::class.java)

    fun catalogNotice() = host.voidMethod(TOAST, "diaplayKindlyReminder", Context::class.java, String::class.java)

    fun novelGuide() = host.voidMethod("${CiweiMaoPackages.NOVEL}.widgets.reader.ReaderGuideLayout", "checkShow")

    fun comicGuide() = host.voidMethod(COMIC, "showGuideLay")

    // 只识别 exit 内记录阅读历史并退出的负按钮，保留主动加入书架的点击路径。
    class NovelExitAdd(host: PopupHost) {
        val create = host.method(BUILDER, "baseCreate").apply { check(returnType == host.type(DIALOG)) }
        val show = host.voidMethod(DIALOG, "show")
        val history = History(host, READER)
        private val negativeListener = host.field(BUILDER, "negativeButtonClickListener")
        private val listenerOwner = HostCallbacks.role(
            host.type(READER), "exit", "reader.exit", "onClick", DialogInterface::class.java, Integer.TYPE,
        ).owner

        fun readerFor(builder: Any?): Activity? {
            val listener = negativeListener.get(builder ?: return null)
            if (!listenerOwner.declaringClass.isInstance(listener)) return null
            return listenerOwner.get(listener) as? Activity
        }
    }

    class History(host: PopupHost, owner: String) {
        private val book = host.field(owner, "bookInfo")
        private val recordMethod = host.voidMethod(owner, "recordHistory", book.type)

        fun record(activity: Activity) {
            recordMethod.invoke(activity, book.get(activity))
        }
    }

    companion object {
        const val READER_SUCCESS = "目录更新成功"
        const val CATALOG_SUCCESS = "目录更新成功1"
        private const val TOAST = "${CiweiMaoPackages.NOVEL}.utils.ToastUtil"
        const val AUTO_RECHARGE_MESSAGE = 103
        private const val READER = CiweiMaoClasses.READER_ACTIVITY
        private const val COMIC = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.comic.ComicReadActivity"
        private const val DIALOG = "${CiweiMaoPackages.NOVEL}.widgets.dialog.MyBaseDialog"
        private const val BUILDER = "$DIALOG\$Builder"
    }
}

private fun PopupHost.voidMethod(owner: String, name: String, vararg parameters: Class<*>): Method =
    method(owner, name, *parameters).apply { check(returnType == Void.TYPE) }
