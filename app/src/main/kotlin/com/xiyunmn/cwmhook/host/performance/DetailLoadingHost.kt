package com.xiyunmn.cwmhook.host.performance

import android.app.Activity
import android.app.Dialog
import android.view.View
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.BOOK_DETAIL_ACTIVITY
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL

/** 2.9.371 普通详情四路请求。青少年模式的 getBook1 使用另一组回调。 */
internal class DetailLoadingHost(host: PerformanceHost) {
    private companion object {
        const val PAGE = BOOK_DETAIL_ACTIVITY
        const val ZIP = "$PAGE\$1"
        const val MAIN = "$PAGE\$10"
        const val REVIEW = "$PAGE\$27"
        const val RECOMMEND = "$PAGE\$3"
        const val PROGRESS = "$NOVEL.widgets.dialog.DGProgressDialog"
    }

    private val observer = host.type("io.reactivex.Observer")
    private val result = host.type("$NOVEL.task.newtask.Result")
    val getData = host.method(PAGE, "getData")
    val onSubscribe = host.method(ZIP, "onSubscribe", host.type("io.reactivex.disposables.Disposable"))
    val onComplete = host.method(ZIP, "onComplete")
    val subscribeBook = host.method(MAIN, "subscribeActual", observer)
    val bookSuccess = host.method("$MAIN\$1", "successCallback", result)
    val bookFailure = host.method("$MAIN\$2", "failCallback", result)
    val bookEmpty = host.method("$MAIN\$3", "resultNullCallback")
    val getCacheBook = host.method(PAGE, "getCacheBook")
    val onDestroy = host.method(PAGE, "onDestroy")

    private val zipOwner = host.field(ZIP, "this\$0")
    private val bookOwner = host.field(MAIN, "this\$0")
    private val successSource = host.field("$MAIN\$1", "this\$1")
    private val failureSource = host.field("$MAIN\$2", "this\$1")
    private val emptySource = host.field("$MAIN\$3", "this\$1")
    private val bookId = host.field(PAGE, "bookID")
    private val youngView = host.field(PAGE, "youngView")
    private val progress = host.field(PAGE, "progressDialog").apply { check(type == host.type(PROGRESS)) }
    private val progressOwner = host.field(PROGRESS, "con")
    private val scrollView = host.field(PAGE, "scrollView")

    fun zipPage(callback: Any): Activity = zipOwner.get(callback) as Activity
    fun bookPage(source: Any): Activity = bookOwner.get(source) as Activity
    fun success(callback: Any?): Any = checkNotNull(successSource.get(callback))
    fun failure(callback: Any?): Any = checkNotNull(failureSource.get(callback))
    fun empty(callback: Any?): Any = checkNotNull(emptySource.get(callback))
    fun scroll(page: Activity): View? = scrollView.get(page) as? View

    fun ordinaryBook(page: Activity): String? {
        if (page.isFinishing || page.isDestroyed || (youngView.get(page) as? View)?.visibility != View.GONE) {
            return null
        }
        return (bookId.get(page) as? String)?.takeIf { it.isNotBlank() }
    }

    fun loadingDialog(page: Activity): Dialog? {
        val dialog = progress.get(page) as? Dialog ?: return null
        return dialog.takeIf { progressOwner.get(it) === page }
    }

    class Binding(host: PerformanceHost) {
        private val resultValue = host.field("$NOVEL.task.newtask.Result", "value")
        private val detail = host.field(PAGE, "getBookDetailData")
        private val detailBook = host.field("$NOVEL.task.data.bookcity.GetBookDetailData", "book_info")
        private val book = host.field(PAGE, "bookInfo")
        private val id = host.field("$NOVEL.task.data.common.BookInfo", "book_id")
        private val error = host.field(PAGE, "nonetLay")
        private val read = host.field(PAGE, "bottom_lay2")
        private val catalog = host.field(PAGE, "rl_catalog")

        // 两种头图分支均在 successCallback 返回前完成 initBookUI，目录和阅读监听由 init 绑定。
        fun ready(page: Activity, result: Any?, bookId: String): Boolean {
            val data = resultValue.get(result) ?: return false
            if (data !== detail.get(page)) return false
            val info = detailBook.get(data) ?: return false
            return info === book.get(page) && id.get(info) == bookId &&
                (error.get(page) as? View)?.visibility == View.GONE &&
                actionable(read.get(page)) && actionable(catalog.get(page))
        }

        private fun actionable(view: Any?): Boolean = view is View && view.visibility == View.VISIBLE &&
            view.isEnabled && view.isClickable && view.hasOnClickListeners()
    }

    class Review(host: PerformanceHost) {
        val subscribe = host.method(REVIEW, "subscribeActual", host.type("io.reactivex.Observer"))
        val failure = host.method("$REVIEW\$2", "failCallback", host.type("$NOVEL.task.newtask.Result"))
        private val owner = host.field(REVIEW, "this\$0")
        private val source = host.field("$REVIEW\$2", "this\$1")

        fun page(request: Any): Activity = owner.get(request) as Activity
        fun request(callback: Any?): Any = checkNotNull(source.get(callback))
    }

    class Recommendation(host: PerformanceHost) {
        val success = host.method(RECOMMEND, "successCallback", host.type("$NOVEL.task.newtask.Result"))
        private val owner = host.field(RECOMMEND, "this\$0")

        fun page(callback: Any?): Activity = owner.get(callback) as Activity
    }
}
