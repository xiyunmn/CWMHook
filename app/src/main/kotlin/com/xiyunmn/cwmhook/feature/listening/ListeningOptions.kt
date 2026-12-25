package com.xiyunmn.cwmhook.feature.listening

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import com.xiyunmn.cwmhook.core.hostui.HostActionUi

/** 在听书页内完成调速、定时和选章，目录独立滚动并复用行。 */
internal class ListeningOptions(private val activity: Activity, private val session: ListeningSession) {
    private var active: Dialog? = null
    private fun dp(value: Int) = activity.listenDp(value)
    private fun label(value: String, size: Float = 15f) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(PLAYER_TEXT)
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun show(title: String, content: View) {
        dismiss()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(8), dp(15), dp(17))
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(label(title, 17f).apply {
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(5), 0, 0, 0)
                }, LayoutParams(0, WRAP_CONTENT, 1f))
                addView(ListeningIcon(activity, PlayerIcon.EXIT, Color.WHITE, 20).apply {
                    contentDescription = "关闭"
                    setOnClickListener { dismiss() }
                }, dp(42), dp(42))
            }, MATCH_PARENT, dp(46))
            addView(content, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        }
        val popup = Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar)
        active = popup
        popup.requestWindowFeature(Window.FEATURE_NO_TITLE)
        popup.window?.apply {
            val r = dp(23).toFloat()
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(PLAYER_PANEL)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            })
            setGravity(Gravity.BOTTOM)
            setDimAmount(.38f)
        }
        popup.setContentView(container)
        popup.setOnDismissListener { if (active === popup) active = null }
        popup.show()
        popup.window?.setLayout(MATCH_PARENT, WRAP_CONTENT)
    }

    fun dismiss() {
        active?.let { runCatching { it.dismiss() } }
        active = null
    }

    private fun choices(title: String, rows: List<List<String>>, selected: String, choose: (String) -> Unit) {
        val grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        for (items in rows) {
            val row = LinearLayout(activity)
            for (value in items) {
                val current = selected == value
                val chip = label(value, 14f).apply {
                    gravity = Gravity.CENTER
                    isSelected = current
                    background = HostActionUi.ripplePillDrawable(
                        if (current) 0x30ffca75 else 0x10ffffff, 0x26ffffff, dp(12).toFloat(),
                        if (current) PLAYER_GOLD else Color.TRANSPARENT, dp(1),
                    )
                    if (current) setTextColor(PLAYER_GOLD)
                    setOnClickListener { dismiss(); choose(value) }
                }
                row.addView(chip, LayoutParams(0, dp(45), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            grid.addView(row, MATCH_PARENT, WRAP_CONTENT)
        }
        show(title, ScrollView(activity).apply { addView(grid) })
    }

    fun speed() {
        val rates = listOf(.5f, .75f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)
        val options = rates.associateBy(::formatRate)
        choices("朗读语速", options.keys.chunked(4), formatRate(session.speed)) { session.changeSpeed(options.getValue(it)) }
    }

    fun timer() {
        val times = listOf(10, 15, 30, 45, 60, 90).associateBy { "$it 分钟" }
        val chapters = mapOf("本章结束" to 1, "再听 2 章" to 2, "再听 3 章" to 3)
        val active = session.timerSelection
        val title = if (active == "关闭定时") "定时停止" else "定时停止 · " + session.timerLabel
        choices(title, times.keys.chunked(3) + listOf(chapters.keys.toList(), listOf("关闭定时")), active) {
            session.stopAfter(minutes = times[it] ?: 0, chapters = chapters[it] ?: 0)
        }
    }

    fun catalog() {
        val data = session.chapters
        val index = session.chapterIndex
        val list = ListView(activity).apply {
            divider = null
            adapter = object : BaseAdapter() {
                override fun getCount() = data.size
                override fun getItem(position: Int) = data[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = convertView as? TextView ?: label("").apply {
                        setSingleLine()
                        ellipsize = TextUtils.TruncateAt.END
                        minHeight = dp(48)
                        setPadding(dp(10), 0, dp(10), 0)
                    }
                    view.text = data[position].title
                    view.setTextColor(if (index == position) PLAYER_GOLD else Color.WHITE)
                    return view
                }
            }
            setOnItemClickListener { _, _, at, _ -> dismiss(); session.openChapter(data[at]) }
            setSelectionFromTop(index.coerceAtLeast(0), dp(60))
        }
        val height = minOf(dp(50) * data.size, (activity.resources.displayMetrics.heightPixels * .57f).toInt())
        show("可连续朗读的章节", LinearLayout(activity).apply { addView(list, MATCH_PARENT, height) })
    }
}
