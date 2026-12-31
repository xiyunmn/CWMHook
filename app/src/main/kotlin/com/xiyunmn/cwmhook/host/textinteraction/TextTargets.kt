package com.xiyunmn.cwmhook.host.textinteraction

import android.app.Activity
import android.graphics.Rect
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.EditText
import android.widget.PopupWindow
import android.widget.TextView
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoIds
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.host.listening.readerField

internal object TextTargets {
    private const val ACTIVITY = "${CiweiMaoPackages.NOVEL}.activity"
    private const val POSTS = "$ACTIVITY.Found.Bbs"
    private const val REVIEWS = "$ACTIVITY.Found.review"
    private const val BOOK_LIST = "$ACTIVITY.booklist"
    private const val LIST_INTRO = "contentTV"
    private const val PARAGRAPH = "$ACTIVITY.bookshelf.reader.tsukkomi"
    private val details = setOf(
        "$REVIEWS.ReviewDetail2Activity", "$REVIEWS.NewAllReviewReply3Activity",
        "$POSTS.BbsDetailActivity", "$POSTS.NewAllReplyActivity", "$POSTS.picture.detail.PicBbsDetailActivity",
        "$BOOK_LIST.review.BListReviewDetailActivity", "$BOOK_LIST.review.BlistReviewReplyActivity",
    )
    private val paragraphs = setOf(
        "$PARAGRAPH.TsukkomiActivity", "$PARAGRAPH.TsukkomiActivity_Read", "$PARAGRAPH.TsukkomiActivity_LANDSCAPE",
    )
    private val bodies = setOf("contentTv2", "twoRecommentContentTv", "contentTv", "hContentTv")
    private val descriptions = setOf("descriptionTv", "allDescriptionTv")
    private val reviews = setOf("contentTv", "desTv")
    private val detailTexts = descriptions + reviews
    private val bookListTexts = setOf(LIST_INTRO, "contentTv")

    enum class Page { READER, BOOK_DETAIL, BOOK_LIST, REVIEW_LIST, COMMENT, PARAGRAPH }

    fun page(activity: Activity): Page? = when (activity.javaClass.name) {
        CiweiMaoClasses.READER_ACTIVITY, CiweiMaoClasses.READER_LANDSCAPE -> Page.READER
        CiweiMaoClasses.BOOK_DETAIL_ACTIVITY -> Page.BOOK_DETAIL
        "$BOOK_LIST.bldetail.BookListDetailNewActivity" -> Page.BOOK_LIST
        "$REVIEWS.ReviewList1Activity" -> Page.REVIEW_LIST
        in details -> Page.COMMENT
        in paragraphs -> Page.PARAGRAPH
        else -> null
    }

    private fun View.hostName(): String? {
        if (id == View.NO_ID || id == 0) return null
        return runCatching { resources.getResourceEntryName(id) }.getOrNull()
    }

    fun paragraphOpen(owner: Activity): Boolean {
        val id = owner.resources.getIdentifier(CiweiMaoIds.READER_COMMENT, "id", CiweiMaoPackages.NOVEL)
        return id != 0 && owner.findViewById<View>(id)?.isShown == true
    }

    fun isIntro(view: TextView) = view.hostName().let { it == LIST_INTRO || it in descriptions }

    private fun reviewRow(view: View): View? {
        var row = view
        while (row.parent is ViewGroup) {
            val parent = row.parent as ViewGroup
            if (parent is AdapterView<*>) return row
            row = parent
        }
        return null
    }

    private fun View.label(id: String): TextView? =
        findViewById<TextView>(resources.getIdentifier(id, "id", CiweiMaoPackages.NOVEL))

    // 折叠简介的两个 TextView 同时绑定同一本书。长评的标题和正文只在当前行内配对。
    fun content(page: Page, view: TextView): CharSequence {
        if (page == Page.BOOK_DETAIL && isIntro(view)) {
            val header = generateSequence(view.parent) { it.parent }
                .firstOrNull { it.javaClass.name == CiweiMaoClasses.BOOK_INFO_TOP_LAYOUT } as? View
            return header?.label("allDescriptionTv")?.text?.takeIf { it.isNotBlank() } ?: view.text
        }
        if (page != Page.REVIEW_LIST && page != Page.BOOK_DETAIL) return view.text
        val row = reviewRow(view) ?: return view.text
        val title = row.label("contentTv")?.takeIf { it.isShown && it.text.isNotBlank() }
        val body = row.label("desTv")?.takeIf { it.isShown && it.text.isNotBlank() }
        if (title == null || body == null) return view.text
        return SpannableStringBuilder().append(title.text.trim()).append("\n\n").append(body.text)
    }

    /** 沿按下位置查找最上层可交互控件。保留链接、头像、输入栏及图片自己的手势。 */
    fun target(owner: Activity, page: Page, x: Int, y: Int): TextView? {
        val bounds = Rect()
        val ids = when (page) {
            Page.BOOK_DETAIL -> detailTexts
            Page.BOOK_LIST -> bookListTexts
            Page.REVIEW_LIST -> reviews
            Page.COMMENT -> bodies
            else -> setOf("contentTv")
        }
        fun hit(view: View): View? {
            if (view.visibility != View.VISIBLE || view.alpha == 0f ||
                !view.getGlobalVisibleRect(bounds) || !bounds.contains(x, y)) return null
            if (view is ViewGroup) {
                for (index in view.childCount - 1 downTo 0) {
                    hit(view.getChildAt(index))?.let { return it }
                }
            }
            if (view is TextView && view.hostName() in ids) return view
            return view.takeIf { it.isClickable || it.isLongClickable }
        }
        val view = hit(owner.window.decorView) as? TextView ?: return null
        if (view is EditText || view.hostName() !in ids || view.isTextSelectable ||
            !view.isEnabled || view.text.isBlank()) return null
        if (view.isLongClickable && view.movementMethod !is LinkMovementMethod) return null
        if (page == Page.BOOK_DETAIL && !isIntro(view)) {
            val list = reviewRow(view)?.parent as? AdapterView<*> ?: return null
            if (list.adapter?.javaClass?.name != "$ACTIVITY.bookshelf.shelfAda.BookReviewAda") return null
        }
        // AddBookHead 的 contentTV 只切换 maxLines。评论页的 contentTv 和书目评语 commentTV 是其他控件。
        if (page == Page.BOOK_LIST && isIntro(view)) {
            if (generateSequence(view.parent) { it.parent }.none { it.javaClass.name == "$BOOK_LIST.bldetail.AddBookHead" }) {
                return null
            }
        } else if ((page == Page.REVIEW_LIST || page == Page.BOOK_LIST) && reviewRow(view) == null) return null
        if (page == Page.PARAGRAPH) {
            // 段落引文和间帖正文的 ID 相同。排除引文、图片占位、分组及加载更多行。
            val parents = generateSequence(view.parent) { it.parent }
            if (parents.none { it is AdapterView<*> } ||
                generateSequence(view.parent) { it.parent }.any { it.javaClass.name == "$PARAGRAPH.TsukkomiTopLay" }) return null
        }
        val layout = view.layout ?: return null
        view.getLocationOnScreen(origin)
        val localX = (x - origin[0] - view.totalPaddingLeft + view.scrollX).toFloat()
        val localY = y - origin[1] - view.totalPaddingTop + view.scrollY
        val line = layout.getLineForVertical(localY)
        if (localY !in 0 until layout.height) return null
        val onText = localX in layout.getLineLeft(line)..layout.getLineRight(line)
        // 简介允许从段间空行和段尾留白发起长按，范围仍限定在命中的简介控件内。
        if (!onText && layout.lineCount != 1 && !isIntro(view)) return null
        val styled = view.text as? Spanned
        val offset = layout.getOffsetForHorizontal(line, localX)
        if (onText && styled != null && styled.getSpans(offset, offset, ClickableSpan::class.java).isNotEmpty()) return null
        return view
    }

    private val origin = IntArray(2)

    class BookListMenu(loader: ClassLoader) {
        private val fragment = loader.loadClass("$BOOK_LIST.bldetail.BLDetailFrag")
        private val callback = loader.loadClass(fragment.name + "\$3")
        val show = callback.getDeclaredMethod(
            "onItemLongClick", AdapterView::class.java, View::class.java, Integer.TYPE, java.lang.Long.TYPE,
        )
        private val source = callback.readerField("this\$0")
        private val window = fragment.readerField("pop")
        private val activity = fragment.readerField("act")
        fun owner(listener: Any) = activity.get(source.get(listener)) as? Activity
        fun popup(listener: Any) = window.get(source.get(listener)) as? PopupWindow
        fun review(row: View) = row.findViewById<TextView>(
            row.resources.getIdentifier("commentTV", "id", CiweiMaoPackages.NOVEL),
        )
        fun template(root: View) = root.findViewById<TextView>(
            root.resources.getIdentifier("tv_detail", "id", CiweiMaoPackages.NOVEL),
        )
    }
}
