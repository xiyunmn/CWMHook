package com.xiyunmn.cwmhook.feature.textinteraction

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.os.Build
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.compose.GuardOverlayExit
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.setModuleOverlayContent
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.theme.COUITheme

internal fun Activity.allowsSelection() = !isFinishing && !isDestroyed && !XposedCompat.isRetiring() &&
    window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0

internal fun copyText(owner: Activity, text: String): Boolean {
    if (!owner.allowsSelection() || text.isBlank()) return false
    return runCatching {
        val clipboard = checkNotNull(owner.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(ClipData.newPlainText("文字", text))
    }.onSuccess {
        HookDiagnostics.recordResult("textinteraction", "已复制文字")
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(owner, "已复制", Toast.LENGTH_SHORT).show()
    }.onFailure {
        HookDiagnostics.recordResult("textinteraction", "剪贴板写入失败")
        Toast.makeText(owner, "复制失败", Toast.LENGTH_SHORT).show()
    }.isSuccess
}

/** 只复制显示样式，宿主的链接、图片和点击回调不进入模块窗口。 */
private fun displayText(value: CharSequence) = buildAnnotatedString {
    append(value.toString().replace('\uFFFC', ' '))
    if (value !is Spanned) return@buildAnnotatedString
    for (span in value.getSpans(0, value.length, Any::class.java)) {
        val style = when (span) {
            is StyleSpan -> SpanStyle(
                fontWeight = if (span.style and Typeface.BOLD != 0) FontWeight.Bold else null,
                fontStyle = if (span.style and Typeface.ITALIC != 0) androidx.compose.ui.text.font.FontStyle.Italic else null,
            )
            is RelativeSizeSpan -> SpanStyle(fontSize = span.sizeChange.coerceIn(0.8f, 1.5f).em)
            is UnderlineSpan -> SpanStyle(textDecoration = TextDecoration.Underline)
            else -> continue
        }
        val start = value.getSpanStart(span)
        val end = value.getSpanEnd(span)
        if (start >= 0 && end in (start + 1)..value.length) addStyle(style, start, end)
    }
}

internal fun copyDialog(owner: Activity, title: String, source: CharSequence): Dialog {
    val body = displayText(source)
    val dialog = Dialog(owner, android.R.style.Theme_Material_NoActionBar)
    var open by mutableStateOf(true)
    dialog.setModuleOverlayContent(owner, onBack = { open = false }) {
        OverlayDialog(
            show = open,
            largeScreen = true,
            materialBlur = false,
            onDismissRequest = { open = false },
            onDismissFinished = dialog::dismiss,
            customContent = {
                val colors = COUITheme.colorScheme
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            title, Modifier.weight(1f), style = COUITheme.textStyles.headlineS,
                            fontWeight = FontWeight.SemiBold, color = colors.labelPrimary,
                        )
                        TextButton(
                            text = "关闭", onClick = { open = false }, minWidth = 0.dp, minHeight = 44.dp,
                            insideMargin = PaddingValues(horizontal = 6.dp),
                            colors = ButtonDefaults.textButtonColorsBorderless(textColor = colors.labelSecondary),
                        )
                    }
                    SelectionContainer(Modifier.weight(1f, fill = false)) {
                        androidx.compose.foundation.text.BasicText(
                            text = body,
                            style = COUITheme.textStyles.bodyM.copy(
                                color = colors.labelPrimary, fontSize = 16.sp, lineHeight = 25.sp,
                            ),
                            modifier = Modifier.fillMaxWidth()
                                .heightIn(max = (LocalConfiguration.current.screenHeightDp * .6f).dp)
                                .verticalScroll(rememberScrollState()),
                        )
                    }
                    Button(
                        onClick = { if (open && copyText(owner, body.text)) open = false },
                        modifier = Modifier.align(Alignment.End).cancelMovedTaps(),
                        minWidth = 0.dp, minHeight = 40.dp, cornerRadius = 20.dp,
                        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
                        colors = ButtonDefaults.buttonColors(color = colors.secondary, contentColor = colors.primaryText),
                    ) {
                        ModuleIcon(Lucide.drawable.lucide_ic_copy, Modifier.size(16.dp), tint = colors.primaryText)
                        Text("复制全部", Modifier.padding(start = 5.dp), color = colors.primaryText,
                            style = COUITheme.textStyles.buttonM, fontSize = 14.sp)
                    }
                }
            },
        ) {
            GuardOverlayExit(open)
        }
    }
    return dialog
}
