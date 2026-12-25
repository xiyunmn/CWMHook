package com.xiyunmn.cwmhook.core.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import io.github.suqi8.coui.kmp.theme.COUITheme

/** 拖动过程中只移动预览中的副本，取消手势时直接显示原顺序。 */
internal fun List<String>.previewOrder(source: Int, target: Int): List<String> {
    if (source == target || source !in indices || target !in indices) return this
    return toMutableList().apply { add(target, removeAt(source)) }
}

@Composable
internal fun ReorderHandle(raised: Boolean, modifier: Modifier = Modifier) {
    val colors = COUITheme.colorScheme
    Box(
        modifier = modifier.size(48.dp).padding(8.dp)
            .background(colors.backgroundWithCard, RoundedCornerShape(9.dp)),
        contentAlignment = Alignment.Center,
    ) {
        ModuleIcon(
            Lucide.drawable.lucide_ic_grip_vertical,
            modifier = Modifier.size(20.dp),
            description = stringResource(R.string.settings_sort_handle),
            tint = if (raised) colors.primaryText else colors.labelSecondary,
        )
    }
}
