package com.xiyunmn.cwmhook.host.readtime

import android.content.Context
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.host.HostBookTasks
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 手动确认和自动补足共用宿主任务，每次调用只接收本次任务的回执。 */
internal class ReadingDelivery(loader: ClassLoader) {
    private val tasks = HostBookTasks(loader)
    private val type = loader.loadClass("${CiweiMaoPackages.NOVEL}.task.task.bookcity.SaveTimeTask")
    private val date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

    init {
        type.getConstructor(Context::class.java)
        check(type.getDeclaredMethod("doHttpRequest", Array<Any>::class.java).returnType == Void.TYPE)
    }

    fun send(context: Context, book: String, start: Long, end: Long, deliver: (ReportReceipt) -> Unit) {
        val seconds = (end - start) / 1000
        require(seconds in 1..Int.MAX_VALUE.toLong() && book.isNotBlank())
        val finished = date.format(Instant.ofEpochMilli(end).atZone(ZoneId.systemDefault()))
        val request = tasks.Request(context, type, includeFailure = true) { deliver(ReportReceipt.parse(it)) }
        request.start(arrayOf(book, finished, seconds.toInt()))
    }
}
