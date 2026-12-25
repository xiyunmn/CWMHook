package com.xiyunmn.cwmhook.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.basic.More
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.ModuleMenu

internal class SettingsMenu {
    private var expanded by mutableStateOf(false)
    private var confirmation by mutableStateOf<SettingsConfirmation?>(null)
    private var confirming by mutableStateOf(false)

    val showing get() = expanded || confirmation != null

    fun dismiss(): Boolean {
        if (!expanded && confirmation == null) return false
        expanded = false
        confirming = false
        return true
    }

    fun confirm(title: String, message: String, confirmText: String, onConfirm: () -> Unit) {
        expanded = false
        confirmation = SettingsConfirmation(title, message, confirmText, onConfirm)
        confirming = true
    }

    @Composable
    fun MoreAction(onReset: () -> Unit) {
        Box {
            IconButton(
                onClick = { expanded = true },
                modifier = Modifier.cancelMovedTaps(),
            ) {
                Icon(COUIIcons.Basic.More, contentDescription = "更多设置")
            }
            ModuleMenu(
                show = expanded,
                items = listOf(
                    DropdownItem(text = "恢复默认设置", alert = true, onClick = onReset),
                ),
                onDismissRequest = { expanded = false },
            )
        }
    }

    @Composable
    fun Overlays() {
        val prompt = confirmation ?: return
        SettingsConfirmDialog(
            prompt = prompt,
            show = confirming,
            onDismiss = { confirming = false },
            onDismissFinished = { if (confirmation === prompt) confirmation = null },
        )
    }
}
