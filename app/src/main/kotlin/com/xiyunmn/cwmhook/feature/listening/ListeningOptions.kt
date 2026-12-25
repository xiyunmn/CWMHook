package com.xiyunmn.cwmhook.feature.listening

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceSheet
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.theme.COUITheme

/** 在听书页内完成调速、定时和选章，目录独立滚动并复用行。 */
internal class ListeningOptions(
    private val activity: Activity,
    private val session: ListeningSession,
    private val currentChapterId: () -> String,
) {
    private var active: VoiceSheet? = null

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
        for (items in rows) {
            sheet.rowContent {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                    for (value in items) {
                        TextButton(
                            text = value,
                            onClick = { dismiss(); choose(value) },
                            modifier = Modifier.weight(1f),
                            pressScaleEnabled = false,
                            minWidth = 0.dp,
                            colors = if (value == selected) ButtonDefaults.textButtonColorsPrimary()
                            else ButtonDefaults.textButtonColorsBorderless(),
                            textStyle = COUITheme.textStyles.buttonM,
                            insideMargin = PaddingValues(horizontal = 4.dp),
                        )
                    }
                }
            }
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
        val index = session.chapterIndex
        sheet.content {
            // 自动续章时更新选中项，保留用户已浏览的目录位置。
            val current = currentChapterId()
            val data = session.chapters
            val height = activity.resources.displayMetrics.run { (heightPixels / density).dp }
            Column(Modifier.fillMaxWidth().background(COUITheme.colorScheme.backgroundWithCard)) {
                Text(
                    stringResource(R.string.listening_voice_catalog),
                    Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    style = COUITheme.textStyles.headlineXS,
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = height * .57f),
                    state = rememberLazyListState(initialFirstVisibleItemIndex = (index - 1).coerceAtLeast(0)),
                ) {
                    if (data.isEmpty()) item {
                        Text("暂无可用章节", Modifier.padding(20.dp), color = COUITheme.colorScheme.labelSecondary)
                    }
                    itemsIndexed(data) { _, chapter ->
                        BasicComponent(
                            title = chapter.title,
                            selected = chapter.id == current,
                            onClick = { dismiss(); session.openChapter(chapter) },
                        )
                    }
                }
            }
        }
        open(sheet)
    }
}
