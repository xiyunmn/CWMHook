package com.xiyunmn.cwmhook.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction

internal data class SettingsConfirmation(
    val title: String,
    val message: String,
    val confirmText: String,
    val recommended: Boolean,
    val onConfirm: () -> Unit,
)

@Composable
internal fun SettingsConfirmDialog(
    prompt: SettingsConfirmation,
    show: Boolean,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    centered: Boolean = false,
) {
    var accepted by remember(prompt) { mutableStateOf(false) }
    ModuleOverlayDialog(
        show = show,
        title = prompt.title,
        summary = prompt.message,
        centered = centered,
        onDismissRequest = onDismiss,
        onDismissFinished = {
            onDismissFinished()
            if (accepted) prompt.onConfirm()
        },
    ) {
        val confirm = DialogButtonBarAction(prompt.confirmText, enabled = show, recommended = prompt.recommended) {
            if (!accepted) {
                accepted = true
                onDismiss()
            }
        }
        DialogButtonBar(
            modifier = Modifier.cancelMovedTaps(),
            negative = DialogButtonBarAction("取消", enabled = show, onClick = onDismiss),
            positive = confirm.takeIf { prompt.recommended },
            neutral = confirm.takeUnless { prompt.recommended },
        )
    }
}
