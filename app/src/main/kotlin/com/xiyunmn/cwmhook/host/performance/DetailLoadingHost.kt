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
        const val PROGRESS = "$NOVEL.widgets.dialog.DGProgressDialog"
    }

    private val observer = host.type("io.reactivex.Observer")
    private val zip = host.callback(PAGE, "getData", "onComplete")
    private val main = host.callback(PAGE, "getBookData", "subscribeActual", observer)
    private val success = host.success(main.type.name, "subscribeActual")
    private val failure = host.failure(main.type.name, "subscribeActual")
    private val empty = host.empty(main.type.name, "subscribeActual")
    val getData = host.method(PAGE, "getData")
    val onSubscribe = host.method(zip.type.name, "onSubscribe", host.type("io.reactivex.disposables.Disposable"))
    val onComplete = zip.method
    val subscribeBook = main.method
    val bookSuccess = success.method
    val bookFailure = failure.method
    val bookEmpty = empty.method
    val getCacheBook = host.method(PAGE, "getCacheBook")
    val onDestroy = host.method(PAGE, "onDestroy")

    private val zipOwner = zip.owner
    private val bookOwner = main.owner
    private val successSource = success.owner
    private val failureSource = failure.owner
    private val emptySource = empty.owner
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
        private val review = host.callback(PAGE, "getLongCommentList", "subscribeActual", host.type("io.reactivex.Observer"))
        private val failed = host.failure(review.type.name, "subscribeActual")
        val subscribe = review.method
        val failure = failed.method
        private val owner = review.owner
        private val source = failed.owner

        fun page(request: Any): Activity = owner.get(request) as Activity
        fun request(callback: Any?): Any = checkNotNull(source.get(callback))
    }

    class Recommendation(host: PerformanceHost) {
        private val target = host.success(PAGE, "getRecommentList")
        val success = target.method
        private val owner = target.owner

        fun page(callback: Any?): Activity = owner.get(callback) as Activity
    }
}
