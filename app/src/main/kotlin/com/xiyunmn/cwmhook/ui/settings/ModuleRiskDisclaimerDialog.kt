package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.app.Dialog
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.core.compose.setModuleOverlayContent
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import kotlinx.coroutines.delay

internal class ModuleRiskDisclaimerDialog(
    private val activity: Activity,
) {
    fun show(onAccepted: () -> Unit) {
        if (activity.isDestroyed || activity.isFinishing) return
        val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar).apply {
            setCancelable(false)
        }
        dialog.setModuleOverlayContent(activity, onBack = {}) {
            Disclaimer(
                onReject = {
                    if (!dialog.isShowing) return@Disclaimer
                    dialog.dismiss()
                    Toast.makeText(activity, "已取消", Toast.LENGTH_SHORT).show()
                },
                onAccept = {
                    if (!dialog.isShowing) return@Disclaimer
                    dialog.dismiss()
                    ModuleViewTaskRegistry.post(activity.window.decorView) {
                        if (!activity.isFinishing && !activity.isDestroyed) onAccepted()
                    }
                },
            )
        }
        dialog.show()
    }

    @Composable
    private fun Disclaimer(onReject: () -> Unit, onAccept: () -> Unit) {
        var accepted by remember { mutableStateOf<Boolean?>(null) }
        var remaining by remember { mutableIntStateOf(DISCLAIMER_COUNTDOWN_SECONDS) }
        LaunchedEffect(Unit) {
            while (remaining > 0) {
                delay(1000L)
                remaining--
            }
        }
        ModuleOverlayDialog(
            show = accepted == null,
            title = DISCLAIMER_TITLE,
            handleInsets = true,
            summary = DISCLAIMER_MESSAGE,
            onDismissRequest = {},
            onDismissFinished = { if (accepted == true) onAccept() else onReject() },
        ) {
            DialogButtonBar(
                modifier = Modifier.cancelMovedTaps(),
                negative = DialogButtonBarAction("拒绝", enabled = accepted == null) { accepted = false },
                positive = DialogButtonBarAction(
                    text = if (remaining > 0) "同意 ($remaining)" else "同意",
                    enabled = remaining == 0 && accepted == null,
                    recommended = true,
                    onClick = { if (remaining == 0 && accepted == null) accepted = true },
                ),
            )
        }
    }

    private companion object {
        const val DISCLAIMER_COUNTDOWN_SECONDS = 5
        const val DISCLAIMER_TITLE = "免责声明"
        const val DISCLAIMER_MESSAGE = """本模块仅供学习与技术研究使用。

使用本模块可能导致应用异常、功能不可用、账号风险或其它不可预期后果。

作者不对使用本模块造成的任何后果承担责任。

点击“同意”即表示您已阅读并接受以上声明。"""
    }
}
