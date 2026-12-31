package com.xiyunmn.cwmhook.feature.readerfont

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.core.compose.ReorderHandle
import com.xiyunmn.cwmhook.core.compose.rememberRowDrag
import com.xiyunmn.cwmhook.core.compose.sortableRow
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.ToolbarTextButton
import io.github.suqi8.coui.kmp.layout.DialogButtonBarDefaults
import com.xiyunmn.cwmhook.core.compose.ModuleBottomSheet
import io.github.suqi8.coui.kmp.theme.COUITheme
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ReaderFontManager(
    show: Boolean,
    paths: List<String>,
    selected: String?,
    typefaceProvider: ReaderFontTypefaceProvider,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onOrderChanged: (List<String>) -> Unit,
    onDone: () -> Unit,
    onDismissFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var deleting by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val drag = rememberRowDrag(paths, scroll)
    val view = LocalView.current
    val save by rememberUpdatedState(onOrderChanged)
    val move: (Int, Int) -> Unit = { from, to ->
        if (show && deleting == null && from != to && from in paths.indices && to in paths.indices) {
            val ordered = paths.toMutableList()
            ordered.add(to, ordered.removeAt(from))
            save(ordered)
        }
    }

    ModuleBottomSheet(
        show = show,
        modifier = modifier,
        title = "管理本地字体",
        draggable = false,
        onDismissRequest = { if (deleting == null) onDone() },
        onDismissFinished = onDismissFinished,
        endAction = {
            ToolbarTextButton("完成", enabled = show && deleting == null, onClick = onDone)
        },
    ) {
        Text(
            "点击切换字体，长按拖动排序",
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary,
        )
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(scroll)) {
                CardListGroup {
                    paths.forEachIndexed { index, path ->
                        item(key = path) {
                            FontRow(
                                path = path,
                                selected = selected == path,
                                typefaceProvider = typefaceProvider,
                                onSelect = {
                                    if (show && deleting == null && !drag.active && selected != path) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                        onSelect(path)
                                    }
                                },
                                onDelete = {
                                    if (show && deleting == null && !drag.active) deleting = path
                                },
                                modifier = Modifier.sortableRow(drag, index, move),
                                raised = drag.source == index,
                            )
                        }
                    }
                }
            }
        }
    }
    deleting?.let { path ->
        ConfirmFontDeletion(
            name = typefaceProvider.displayName(path),
            selected = path == selected,
            exists = File(path).isFile,
            onFinished = { confirmed ->
                deleting = null
                if (confirmed && show && path in paths) onDelete(path)
            },
        )
    }
}

@Composable
private fun ConfirmFontDeletion(
    name: String,
    selected: Boolean,
    exists: Boolean,
    onFinished: (Boolean) -> Unit,
) {
    var visible by remember { mutableStateOf(true) }
    var confirmed by remember { mutableStateOf(false) }
    val summary = buildString {
        append(if (exists) "将移除「$name」及其本地副本。" else "「$name」的文件已不存在，将移除这条记录。")
        if (selected) append("当前阅读字体将恢复为默认字体。")
    }
    ModuleOverlayDialog(
        show = visible,
        title = "删除字体",
        summary = summary,
        onDismissRequest = { visible = false },
        onDismissFinished = { onFinished(confirmed) },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(
                text = "取消",
                onClick = { visible = false },
                enabled = visible,
                modifier = Modifier.weight(1f),
                minWidth = 0.dp,
                pressScaleEnabled = false,
                colors = DialogButtonBarDefaults.buttonColors(),
            )
            TextButton(
                text = "删除",
                onClick = {
                    if (visible) {
                        confirmed = true
                        visible = false
                    }
                },
                enabled = visible,
                modifier = Modifier.weight(1f),
                minWidth = 0.dp,
                pressScaleEnabled = false,
                colors = DialogButtonBarDefaults.neutralButtonColors(),
            )
        }
    }
}

@Composable
private fun FontRow(
    path: String,
    selected: Boolean,
    typefaceProvider: ReaderFontTypefaceProvider,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier,
    raised: Boolean,
) {
    val sample = rememberFontSample(path, typefaceProvider)
    val name = remember(path) { typefaceProvider.displayName(path) }
    val colors = COUITheme.colorScheme
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BasicComponent(
            modifier = Modifier.weight(1f).semantics { this.selected = selected },
            role = Role.RadioButton,
            selected = selected || raised,
            onClick = if (sample?.exists == false) null else onSelect,
            startAction = { ReorderHandle(raised) },
        ) {
            Text(
                text = name,
                style = COUITheme.textStyles.bodyXL,
                fontWeight = FontWeight.Normal,
                fontSize = 16.sp,
                fontFamily = sample?.family ?: COUITheme.fontFamily,
                color = if (selected) colors.primaryText else colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when {
                    sample?.exists == false -> "文件不存在"
                    selected -> "当前使用 · $path"
                    else -> path
                },
                style = COUITheme.textStyles.bodyS,
                color = if (sample?.exists == false) colors.error else colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(48.dp), material = false) {
            ModuleIcon(
                Lucide.drawable.lucide_ic_trash_2,
                modifier = Modifier.size(20.dp),
                description = "删除$name",
                tint = colors.error,
            )
        }
    }
}

internal data class FontSample(val exists: Boolean, val bytes: Long, val family: FontFamily?)

private val fontWorker = Dispatchers.IO.limitedParallelism(2)

@Composable
internal fun rememberFontSample(path: String, provider: ReaderFontTypefaceProvider? = null): FontSample? {
    val sample by produceState<FontSample?>(null, path, provider) {
        if (!ModuleLifetime.beginTask()) return@produceState
        try {
            value = withContext(fontWorker) {
                val file = File(path)
                val typeface = if (provider != null) provider.load(path)
                    else runCatching { android.graphics.Typeface.createFromFile(file) }.getOrNull()
                FontSample(file.isFile, file.length(), typeface?.let { FontFamily(it) })
            }
        } finally {
            ModuleLifetime.finishTask()
        }
    }
    return sample
}
