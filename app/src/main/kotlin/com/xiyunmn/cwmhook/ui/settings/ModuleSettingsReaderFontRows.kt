package com.xiyunmn.cwmhook.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import com.xiyunmn.cwmhook.feature.readerfont.FontSample
import com.xiyunmn.cwmhook.feature.readerfont.rememberFontSample
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.ui.res.stringResource
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleActionRow
import com.xiyunmn.cwmhook.core.compose.RowAction
import io.github.suqi8.coui.kmp.basic.CardListGroup
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.ui.bottomtab.SortableSettingsGroup
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.BasicComponentDefaults
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.io.File

@Composable
internal fun ReaderFontSettings(
    paths: List<String>,
    currentPath: String,
    scroll: ScrollState,
    onImport: () -> Unit,
    onSelect: (String) -> Unit,
    onOrderChanged: (List<String>) -> Unit,
    onDelete: (String) -> Unit,
) {
    SortableSettingsGroup(
        title = "本地字体（${paths.size}） · 长按左侧拖动排序",
        keys = paths,
        scroll = scroll,
        beforeRows = { FontImport(paths.isEmpty(), onImport) },
        onMove = { from, to ->
            val ordered = paths.toMutableList()
            ordered.add(to, ordered.removeAt(from))
            onOrderChanged(ordered)
        },
    ) { path, handle ->
        val file = remember(path) { File(path) }
        val selected = file.absolutePath == File(currentPath).absolutePath
        val sample = rememberFontSample(path)
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            handle()
            BasicComponent(
                modifier = Modifier.weight(1f).cancelMovedTaps(),
                title = file.nameWithoutExtension,
                titleColor = BasicComponentDefaults.titleColor(
                    color = if (selected) COUITheme.colorScheme.primaryText else COUITheme.colorScheme.labelPrimary,
                ),
                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                summary = remember(path, sample) { friendlyFontMeta(file, sample) },
                onClick = { onSelect(path) },
                endActions = {
                    Text(
                        "永",
                        style = COUITheme.textStyles.bodyXL,
                        fontFamily = sample?.family ?: COUITheme.fontFamily,
                        color = if (selected) COUITheme.colorScheme.primaryText else COUITheme.colorScheme.labelSecondary,
                    )
                    if (selected) SettingsCheck()
                },
            )
            IconButton(onClick = { onDelete(path) }, modifier = Modifier.size(48.dp).cancelMovedTaps(), material = false) {
                ModuleIcon(
                    Lucide.drawable.lucide_ic_trash_2,
                    modifier = Modifier.size(20.dp),
                    description = stringResource(R.string.settings_delete_font) + file.nameWithoutExtension,
                    tint = COUITheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun FontImport(empty: Boolean, onImport: () -> Unit) {
    ModuleGroup {
        CardListGroup {
            item {
                ModuleActionRow(
                    title = "导入字体文件", summary = "支持 TTF、OTF、TTC，可多选",
                    icon = Lucide.drawable.lucide_ic_type,
                    action = RowAction.IMPORT,
                    onAction = onImport,
                )
            }
            if (empty) {
                item { BasicComponent(title = "暂无本地字体", summary = "导入后可在这里选择、排序和删除字体") }
            }
        }
    }
}

private fun friendlyFontMeta(file: File, sample: FontSample?): String {
    if (sample?.exists == false) return "文件不存在"
    val ext = file.extension.uppercase(java.util.Locale.US).ifBlank { "FONT" }
    val bytes = sample?.bytes ?: return ext
    val sizeText = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> "${(bytes / 1024L).coerceAtLeast(1)} KB"
        else -> "$bytes B"
    }
    return "$ext · $sizeText"
}
