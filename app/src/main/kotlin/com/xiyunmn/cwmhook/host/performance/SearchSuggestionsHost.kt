package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.text.Editable
import android.view.KeyEvent
import android.view.View
import android.widget.AdapterView
import android.widget.EditText
import android.widget.TextView
import com.xiyunmn.cwmhook.host.HostCallbacks
import com.xiyunmn.cwmhook.host.advancedsearch.AdvancedSearchHost

/** 2.9.371 原生搜索页的联想链。两个成功监听器原样保存同一个 CharSequence。 */
internal class SearchSuggestionsHost(host: PerformanceHost) {
    private companion object {
        const val PAGE = AdvancedSearchHost.SEARCH_HOME
    }

    val request = host.method(PAGE, "getSearchBlist", CharSequence::class.java)
    private val watcher = host.callback(PAGE, "<init>", "afterTextChanged", Editable::class.java)
    val change = watcher.method
    val pause = host.method(PAGE, "onPause")
    val resume = host.method(PAGE, "onResume")
    private val submit = HostCallbacks.resolve(
        host.type(PAGE), "init", "onEditorAction", TextView::class.java, Integer.TYPE, KeyEvent::class.java,
        returns = java.lang.Boolean.TYPE,
    )
    val editor = submit.method
    val bookLists = Reply(host, "getSearchBlist")
    val keywords = Reply(host, "getSearchBook")
    private val choose = host.callback(
        keywords.success.declaringClass.name, "successCallback", "onItemClick",
        AdapterView::class.java, View::class.java, Integer.TYPE, java.lang.Long.TYPE,
    )
    val selection = choose.method
    private val input = host.field(PAGE, "searchEt")
    private val currentWatcher = host.field(PAGE, "mTextWatcher1")

    init {
        check(request.returnType == Void.TYPE && input.type == EditText::class.java)
        check(currentWatcher.type.isAssignableFrom(watcher.type))
    }

    fun text(page: Activity): Editable? = (input.get(page) as? EditText)?.text

    fun changedPage(listener: Any?): Activity? =
        (watcher.receiver(listener) as? Activity)?.takeIf { currentWatcher.get(it) === listener }

    fun submittedPage(listener: Any?): Activity? = submit.receiver(listener) as? Activity

    fun selectedPage(listener: Any?): Activity? = choose.receiver(listener)?.let(keywords::page)

    class Reply(host: PerformanceHost, factory: String) {
        private val binding = host.success(PAGE, factory)
        val success = binding.method
        private val activity = binding.owner
        private val query = host.field(binding.type.name, "val\$temp")

        init {
            check(success.returnType == Void.TYPE && activity.type.name == PAGE)
            check(query.type == CharSequence::class.java)
        }

        fun page(listener: Any?): Activity? = activity.get(listener) as? Activity

        fun snapshot(listener: Any?): CharSequence? = query.get(listener) as? CharSequence
    }
}
