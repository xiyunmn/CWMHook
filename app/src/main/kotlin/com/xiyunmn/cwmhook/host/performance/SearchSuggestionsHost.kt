package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.text.Editable
import android.view.KeyEvent
import android.view.View
import android.widget.AdapterView
import android.widget.EditText
import android.widget.TextView
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.advancedsearch.AdvancedSearchHost

/** 2.9.371 原生搜索页的联想链。两个成功监听器原样保存同一个 CharSequence。 */
internal class SearchSuggestionsHost(host: PerformanceHost) {
    private companion object {
        const val PAGE = AdvancedSearchHost.SEARCH_HOME
        const val WATCHER = "$PAGE\$11"
        const val BOOK_LISTS = "$PAGE\$12"
        const val KEYWORDS = "$PAGE\$14"
        const val SELECTION = "$KEYWORDS\$1"
        const val EDITOR = "$PAGE\$3"
    }

    val request = host.method(PAGE, "getSearchBlist", CharSequence::class.java)
    val change = host.method(WATCHER, "afterTextChanged", Editable::class.java)
    val pause = host.method(PAGE, "onPause")
    val resume = host.method(PAGE, "onResume")
    val editor = host.method(
        EDITOR, "onEditorAction", TextView::class.java, Int::class.javaPrimitiveType!!, KeyEvent::class.java,
    )
    val selection = host.method(
        SELECTION, "onItemClick", AdapterView::class.java, View::class.java,
        Int::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!,
    )
    val bookLists = Reply(host, BOOK_LISTS)
    val keywords = Reply(host, KEYWORDS)

    private val input = host.field(PAGE, "searchEt")
    private val watcherPage = host.field(WATCHER, "this\$0")
    private val editorPage = host.field(EDITOR, "this\$0")
    private val selectionReply = host.field(SELECTION, "this\$1")

    init {
        check(request.returnType == Void.TYPE && change.returnType == Void.TYPE)
        check(editor.returnType == Boolean::class.javaPrimitiveType)
        check(input.type == EditText::class.java && selectionReply.type.name == KEYWORDS)
        check(watcherPage.type.name == PAGE && editorPage.type.name == PAGE)
    }

    fun text(page: Activity): Editable? = (input.get(page) as? EditText)?.text

    fun changedPage(watcher: Any?): Activity? = watcherPage.get(watcher) as? Activity

    fun submittedPage(listener: Any?): Activity? = editorPage.get(listener) as? Activity

    fun selectedPage(listener: Any?): Activity? = selectionReply.get(listener)?.let(keywords::page)

    class Reply(host: PerformanceHost, owner: String) {
        val success = host.method(owner, "successCallback", host.type("$NOVEL.task.newtask.Result"))
        private val activity = host.field(owner, "this\$0")
        private val query = host.field(owner, "val\$temp")

        init {
            check(success.returnType == Void.TYPE && activity.type.name == PAGE)
            check(query.type == CharSequence::class.java)
        }

        fun page(listener: Any?): Activity? = activity.get(listener) as? Activity

        fun snapshot(listener: Any?): CharSequence? = query.get(listener) as? CharSequence
    }
}
