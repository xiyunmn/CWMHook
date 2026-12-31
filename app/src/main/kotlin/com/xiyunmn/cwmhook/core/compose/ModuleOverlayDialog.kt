package com.xiyunmn.cwmhook.core.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.suqi8.coui.kmp.overlay.OverlayDialog

/**
 * 保留调用位置，关闭时把 show 切为 false。需要离开页面或关闭窗口的动作放在
 * onDismissFinished 中执行，避免 COUI 仍在绘制退出帧时拆掉下面的页面。
 */
@Composable
internal fun ModuleOverlayDialog(
    show: Boolean,
    title: String?,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    handleInsets: Boolean = true,
    centered: Boolean = false,
    onDismissFinished: (() -> Unit)? = null,
    customContent: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    OverlayDialog(
        show = show,
        title = title,
        summary = summary,
        modifier = modifier,
        defaultWindowInsetsPadding = handleInsets,
        largeScreen = true.takeIf { centered },
        materialBlur = false,
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
        customContent = customContent,
    ) {
        GuardOverlayExit(show)
        content()
    }
}

/** COUI stops hit testing popup rows at the start of the exit animation. Hold input until disposal. */
@Composable
internal fun GuardOverlayExit(show: Boolean) {
    if (show) return
    val owner = LocalView.current.findViewTreeLifecycleOwner() as? ModuleCompositionOwner ?: return
    DisposableEffect(owner) {
        owner.exitingOverlays++
        onDispose { owner.exitingOverlays-- }
    }
    NavigationBackHandler(
        state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
        onBackCompleted = {},
    )
}

@Composable
internal fun Modifier.guardOverlayInput(): Modifier {
    val owner = LocalView.current.findViewTreeLifecycleOwner() as? ModuleCompositionOwner ?: return this
    return pointerInput(owner) {
        awaitPointerEventScope {
            var dropping = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (owner.exitingOverlays > 0) dropping = true
                if (dropping) event.changes.forEach { it.consume() }
                if (event.changes.none { it.pressed }) dropping = false
            }
        }
    }
}
