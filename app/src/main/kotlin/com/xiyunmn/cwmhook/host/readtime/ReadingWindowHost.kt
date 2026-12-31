package com.xiyunmn.cwmhook.host.readtime

import android.app.Activity
import android.app.Dialog
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import com.xiyunmn.cwmhook.host.CiweiMaoViewClasses
import com.xiyunmn.cwmhook.host.listening.readerField
import java.lang.reflect.Method

/** 371 两种阅读器共用的窗口信号。只读取当前窗口的控件和已绑定的数据。 */
internal abstract class ReadingWindowHost(loader: ClassLoader, name: String, vararg panels: String) {
    val type = loader.loadClass(name).asSubclass(Activity::class.java)
    val resume = type.getDeclaredMethod("onResume")
    val pause = type.getDeclaredMethod("onPause")
    val destroy = type.getDeclaredMethod("onDestroy")
    abstract val changes: List<Method>

    private val info = type.readerField("bookInfo")
    private val bookId = type.readerField("book_id")
    private val infoId = info.type.getMethod("getBook_id")
    private val bookName = info.type.getMethod("getBook_name")
    private val loading = type.readerField("isLoading")
    private val progress = type.readerField("progressDialog")
    private val covers = (listOf("buyLay", "nonetLay") + panels).map { type.readerField(it) }
    private val childPosition = loader.loadClass(CiweiMaoViewClasses.RECYCLER_VIEW)
        .getMethod("getChildAdapterPosition", View::class.java)

    abstract fun bind(activity: Activity): Body

    abstract inner class Body(val owner: Activity) {
        private val blockers = covers.map { it.get(owner) as View }
        private val clip = Rect()
        private var viewport: ViewGroup? = null
        private var first: View? = null
        private var last: View? = null

        open fun observe(changed: () -> Unit): AutoCloseable? = null
        open fun popup(): View? = null
        protected abstract fun readable(id: String): Boolean

        fun visibleId(): String? {
            if (loading.getBoolean(owner) || blockers.any { it.isShown } ||
                (progress.get(owner) as? Dialog)?.isShowing == true
            ) return null
            val id = bookId.get(owner) as? String ?: return null
            val book = info.get(owner) ?: return null
            if (id.isBlank() || infoId.invoke(book) != id) return null
            return id.takeIf(::readable)
        }

        fun title() = (bookName.invoke(info.get(owner)) as? String).orEmpty()

        protected fun View.visibleOnScreen() = isShown && getGlobalVisibleRect(clip)

        // 滚动时只比较可见区两端的 View，进入或移出一行才重新核对数据。
        fun scrolled(): Boolean {
            val list = viewport ?: return false
            if (!list.isShown) return false
            val oldFirst = first
            val oldLast = last
            track(list)
            return first !== oldFirst || last !== oldLast
        }

        private fun edge(list: ViewGroup, start: Boolean): View? {
            var index = if (start) 0 else list.childCount - 1
            while (index in 0 until list.childCount) {
                val child = list.getChildAt(index)
                if (child.visibility == View.VISIBLE && child.bottom > list.paddingTop &&
                    child.top < list.height - list.paddingBottom && child.right > list.scrollX &&
                    child.left < list.scrollX + list.width
                ) return child
                index += if (start) 1 else -1
            }
            return null
        }

        protected fun track(list: ViewGroup) {
            viewport = list
            first = edge(list, true)
            last = edge(list, false)
        }

        protected fun positions(list: ViewGroup): IntRange {
            track(list)
            val start = positionOf(list, first ?: return IntRange.EMPTY)
            val end = positionOf(list, last ?: return IntRange.EMPTY)
            if (start < 0 || end - start !in 0 until list.childCount) return IntRange.EMPTY
            return start..end
        }

        protected fun positionOf(list: ViewGroup, child: View) = childPosition.invoke(list, child) as Int
    }
}
