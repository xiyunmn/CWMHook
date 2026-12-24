package com.xiyunmn.cwmhook.feature.shelfsearch

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.host.bookshelf.ShelfCoverLoader
import java.util.Locale
import kotlin.math.roundToInt

internal class ShelfSearchResults(
    private val activity: Activity,
    private val colors: HostSkinPalette,
    private val detail: (String) -> Unit,
    private val more: (ShelfMatch) -> Unit,
) : BaseAdapter() {
    private val covers = ShelfCoverLoader(activity.javaClass.classLoader ?: activity.classLoader)
    private var matches: List<ShelfMatch> = emptyList()
    private var keyword = ""

    fun submit(items: List<ShelfMatch>, query: String): Boolean {
        if (keyword == query && matches == items) return false
        matches = items
        keyword = query
        notifyDataSetChanged()
        return true
    }

    override fun getCount() = matches.size
    override fun getItem(position: Int) = matches[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = convertView as? BookRow ?: BookRow()
        row.bind(matches[position])
        return row
    }

    fun recycle(view: View) {
        (view as? BookRow)?.let { covers.clear(it.cover) }
    }

    private inner class BookRow : LinearLayout(activity) {
        val cover = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = HostActionUi.pillDrawable(colors.mainBackground, radiusPx = px(3).toFloat())
            clipToOutline = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val title = line(15f, colors.primaryText).apply { typeface = Typeface.DEFAULT_BOLD }
        private val author = line(12f, colors.secondaryText).apply {
            val badge = object : HostActionUi.TintableGlyphDrawable(colors.accent, px(13)) {
                private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

                override fun draw(canvas: Canvas) {
                    val size = bounds.width().toFloat()
                    val center = bounds.exactCenterX()
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(center, bounds.exactCenterY(), size / 2, paint)
                    canvas.drawCircle(center, bounds.top + size * 0.37f, size * 0.19f, ink)
                    canvas.drawOval(center - size * 0.30f, bounds.top + size * 0.56f,
                        center + size * 0.30f, bounds.top + size * 0.86f, ink)
                }
            }
            setCompoundDrawablesRelativeWithIntrinsicBounds(badge, null, null, null)
            compoundDrawablePadding = px(5)
        }
        private val latest = line(12f, colors.primaryText)
        private val progress = line(12f, colors.primaryText)
        private val menu = line(16f, colors.secondaryText).apply {
            text = "•••"
            letterSpacing = 0.08f
            gravity = Gravity.CENTER
            setOnClickListener { match?.let(more) }
        }
        private var match: ShelfMatch? = null

        init {
            orientation = VERTICAL
            background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT,
                HostActionUi.withAlpha(colors.primaryText, 0x14), 0f)
            val body = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(14), px(10), px(6), px(10))
                addView(cover, LayoutParams(px(60), px(80)).apply { marginEnd = px(10) })
                val column = LinearLayout(activity).apply {
                    orientation = VERTICAL
                    addView(title, MATCH_PARENT, WRAP_CONTENT)
                    for (info in listOf(author, latest, progress)) {
                        addView(info, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(4) })
                    }
                }
                addView(column, LayoutParams(0, WRAP_CONTENT, 1f))
                addView(menu, px(38), px(48))
            }
            addView(body, MATCH_PARENT, WRAP_CONTENT)
            addView(View(activity).apply { setBackgroundColor(colors.divider) }, LayoutParams(MATCH_PARENT, 1).apply {
                marginStart = px(84)
                marginEnd = px(14)
            })
            setOnClickListener { match?.book?.bookId?.let(detail) }
        }

        fun bind(value: ShelfMatch) {
            match = value
            val book = value.book
            covers.bind(cover, book.coverUrl)
            title.text = highlight(book.title)
            val meta = SpannableStringBuilder(highlight(book.author?.takeIf { it.isNotBlank() } ?: "未知作者"))
            if (book.totalWordCount > 0) {
                meta.append(" · ")
                if (book.totalWordCount < 10_000) meta.append(book.totalWordCount.toString()).append("字")
                else meta.append(String.format(Locale.ROOT, "%.1f万字", book.totalWordCount / 10_000.0))
            }
            author.text = meta
            val update = listOfNotNull(book.updateLabel, book.latestChapter).joinToString(" / ")
            latest.visibility = if (update.isEmpty()) GONE else VISIBLE
            latest.text = "更新：" + update
            progress.text = book.lastReadChapter?.let { "上次读到：" + it } ?: "暂无阅读记录"
            menu.contentDescription = book.title + "的更多操作"
        }
    }

    private fun line(size: Float, color: Int) = TextView(activity).apply {
        textSize = size
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private fun highlight(text: String): CharSequence {
        if (keyword.isEmpty()) return text
        var start = text.indexOf(keyword, ignoreCase = true)
        if (start < 0) return text
        val highlighted = SpannableStringBuilder(text)
        while (start >= 0) {
            val end = start + keyword.length
            highlighted.setSpan(ForegroundColorSpan(colors.accentText), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            highlighted.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            start = text.indexOf(keyword, end, ignoreCase = true)
        }
        return highlighted
    }

    private fun px(dp: Int) = (dp * activity.resources.displayMetrics.density).roundToInt()
}
