package com.xiyunmn.cwmhook.core.compose

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.FloatingToolbar
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme

/** ColorOS 17 选词菜单采用大圆角矩形和上图下文的操作项，标准字号下高度为 54dp。 */
@Composable
internal fun ModuleSelectionToolbar(content: @Composable () -> Unit) {
    FloatingToolbar(
        cornerRadius = 16.dp,
        outSidePadding = PaddingValues(0.dp),
        color = COUITheme.colorScheme.surface,
    ) {
        Row(Modifier.padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            content()
        }
    }
}

@Composable
internal fun SelectionToolbarAction(label: String, icon: Int, onClick: () -> Unit) {
    val ink = COUITheme.colorScheme.labelPrimary
    Column(
        modifier = Modifier.cancelMovedTaps()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 9.dp)
            .widthIn(min = 46.dp, max = 76.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ModuleIcon(icon, Modifier.size(20.dp), tint = ink)
        Text(
            label, color = ink, fontSize = 10.sp, fontWeight = FontWeight.Medium,
            style = COUITheme.textStyles.buttonM.copy(lineHeight = 14.sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
