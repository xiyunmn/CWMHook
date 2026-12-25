package com.xiyunmn.cwmhook.core.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.theme.COUITheme

/** 与音色库搜索栏对齐。只约束最小高度，放大字体和多行内容可以自然撑开。 */
internal object ModuleInput {
    val minHeight = 40.dp
    val boxPadding = DpSize(12.dp, 6.dp)
    val linePadding = DpSize(0.dp, 6.dp)

    val textStyle: TextStyle
        @Composable get() = COUITheme.textStyles.bodyM.copy(
            fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal,
        )
}
