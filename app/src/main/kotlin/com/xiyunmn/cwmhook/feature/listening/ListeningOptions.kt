package com.xiyunmn.cwmhook.feature.listening

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ListView
import android.widget.TextView
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceSheet

/** 在听书页内完成调速、定时和选章，目录独立滚动并复用行。 */
internal class ListeningOptions(private val activity: Activity, private val session: ListeningSession) {
    private var active: VoiceSheet? = null
    private fun dp(value: Int) = activity.listenDp(value)

    private fun open(sheet: VoiceSheet) {
        dismiss()
        active = sheet
        sheet.onClose = { if (active === sheet) active = null }
        sheet.open()
    }

    fun dismiss() {
        active?.close()
        active = null
    }

    private fun choices(title: String, rows: List<List<String>>, selected: String, choose: (String) -> Unit) {
        val sheet = VoiceSheet(activity, title)
        val colors = sheet.colors
        for (items in rows) {
            val row = LinearLayout(activity)
            for (value in items) {
                val current = selected == value
                val chip = sheet.label(value).apply {
                    gravity = Gravity.CENTER
                    minHeight = dp(46)
                    isSelected = current
                    background = HostActionUi.ripplePillDrawable(
                        if (current) colors.soft else colors.quiet, colors.ripple, dp(12).toFloat(),
                        if (current) colors.accent else Color.TRANSPARENT, dp(1),
                    )
                    if (current) setTextColor(colors.link)
                    setOnClickListener { dismiss(); choose(value) }
                }
                row.addView(chip, LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            sheet.body.addView(row, MATCH_PARENT, WRAP_CONTENT)
        }
        open(sheet)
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
        val sheet = VoiceSheet(activity, "章节目录")
        val data = session.chapters
        val index = session.chapterIndex
        val list = ListView(activity).apply {
            divider = null
            adapter = object : BaseAdapter() {
                override fun getCount() = data.size
                override fun getItem(position: Int) = data[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = convertView as? TextView ?: sheet.label("", 15).apply {
                        setSingleLine()
                        ellipsize = TextUtils.TruncateAt.END
                        minHeight = dp(48)
                        setPadding(dp(10), 0, dp(10), 0)
                    }
                    view.text = data[position].title
                    view.isSelected = index == position
                    view.setTypeface(null, if (view.isSelected) Typeface.BOLD else Typeface.NORMAL)
                    view.setTextColor(if (view.isSelected) sheet.colors.link else sheet.colors.text)
                    return view
                }
            }
            setOnItemClickListener { _, _, at, _ -> dismiss(); session.openChapter(data[at]) }
            setSelectionFromTop(index.coerceAtLeast(0), dp(60))
        }
        val height = minOf(dp(50) * data.size, (activity.resources.displayMetrics.heightPixels * .57f).toInt())
        sheet.useList(list, height)
        open(sheet)
    }
}
