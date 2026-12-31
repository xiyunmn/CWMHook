package com.xiyunmn.cwmhook.feature.fulltextsearch

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.UUID

/** 每个账号、每本书独立保存最近提交的搜索词。读写按提交顺序执行，关闭窗口后仍完成已提交的写入。 */
internal class BookSearchHistory(
    private val app: Context,
    account: String,
    bookId: String,
) {
    private val key = historyKey(account, bookId)

    fun load(deliver: (List<String>) -> Unit) = update(null, deliver)
    fun record(query: String, deliver: (List<String>) -> Unit) = update(query, deliver)
    fun clear(deliver: (List<String>) -> Unit) = update("", deliver)

    private fun update(query: String?, deliver: (List<String>) -> Unit) {
        if (!ModuleLifetime.beginTask()) return
        CoroutineScope(worker).launch {
            try {
                val items = runCatching {
                    val prefs = app.getSharedPreferences("cwmhook_book_search_history", Context.MODE_PRIVATE)
                    if (query == "") {
                        prefs.edit().remove(key).apply()
                        emptyList()
                    } else {
                        val old = decode(prefs.getString(key, null))
                        if (query == null) old else recent(old, query).also {
                            prefs.edit().putString(key, JSONArray(it).toString()).apply()
                        }
                    }
                }.getOrNull() ?: return@launch
                withContext(main) { deliver(items) }
            } finally {
                ModuleLifetime.finishTask()
            }
        }
    }

    companion object {
        private const val LIMIT = 10
        private val worker = Dispatchers.IO.limitedParallelism(1)
        private val main by lazy { Handler(Looper.getMainLooper()).asCoroutineDispatcher() }

        fun historyKey(account: String, bookId: String) =
            UUID.nameUUIDFromBytes("$account\u0000$bookId".toByteArray()).toString()

        fun recent(items: List<String>, query: String): List<String> =
            (listOf(query.trim()) + items).filter(String::isNotBlank).distinct().take(LIMIT)

        fun decode(raw: String?): List<String> {
            val array = raw?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
            return (0 until minOf(array.length(), LIMIT)).mapNotNull { array.opt(it) as? String }
                .filter(String::isNotBlank).distinct()
        }
    }
}
