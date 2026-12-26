package com.xiyunmn.cwmhook.core.compose

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.theme.COUITheme

internal enum class RowAction(val icon: Int, val size: Dp = 21.dp) {
    IMPORT(R.drawable.ic_action_import, 24.dp),
    EXPORT(R.drawable.ic_action_export, 24.dp),
    UPLOAD(Lucide.drawable.lucide_ic_upload),
    COPY(Lucide.drawable.lucide_ic_copy),
    DELETE(Lucide.drawable.lucide_ic_trash_2),
    RESET(Lucide.drawable.lucide_ic_rotate_ccw),
}

internal val moduleRowInsets = PaddingValues(horizontal = 16.dp, vertical = 6.dp)

@Composable
internal fun ModuleActionButton(
    label: String,
    action: RowAction,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = COUITheme.colorScheme
    IconButton(
        modifier = Modifier.size(48.dp).cancelMovedTaps(),
        enabled = enabled,
        material = false,
        onClick = onClick,
    ) {
        ModuleIcon(
            action.icon,
            modifier = Modifier.size(action.size),
            description = label,
            tint = when {
                !enabled -> colors.labelTertiary
                action == RowAction.DELETE -> colors.error
                action == RowAction.IMPORT || action == RowAction.EXPORT -> colors.primary
                else -> colors.primaryText
            },
        )
    }
}

/** 左侧标识内容，右侧按钮单独接收操作，滑动和点按说明文字都不会触发文件选择器。 */
@Composable
internal fun ModuleActionRow(
    title: String,
    icon: Int,
    action: RowAction,
    summary: String? = null,
    enabled: Boolean = true,
    onAction: () -> Unit,
) {
    BasicComponent(
        title = title,
        summary = summary,
        enabled = enabled,
        insideMargin = moduleRowInsets,
        startAction = { ModuleIcon(icon, Modifier.size(20.dp), tint = COUITheme.colorScheme.labelSecondary) },
        endActions = { ModuleActionButton(title, action, enabled, onAction) },
    )
}
