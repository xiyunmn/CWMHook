package com.xiyunmn.cwmhook.core.compose

import android.app.Activity
import android.app.Dialog
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.xiyunmn.cwmhook.BuildConfig
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.overlay.OverlayBottomSheet
import io.github.suqi8.coui.kmp.theme.COUITheme

/** 宿主的窗口需要指定模块资源包，系统才能解析全屏页的进出动画。 */
internal fun Window.useModulePageAnimation() {
    attributes = attributes.apply {
        packageName = BuildConfig.APPLICATION_ID
        windowAnimations = R.style.CwmPageWindowAnimation
    }
}

/** COUI owns the mask, insets and animation here. Dismiss the window from onDismissFinished. */
internal fun Dialog.setModuleOverlayContent(
    activity: Activity,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    requestWindowFeature(Window.FEATURE_NO_TITLE)
    setCanceledOnTouchOutside(false)
    window?.setWindowAnimations(0)
    val frame = ModuleSystemBarFrame(activity, applyInsetsPadding = false)
    val view = moduleComposeView(activity, scaffold = false) {
        Scaffold(
            modifier = Modifier.guardOverlayInput().manageInputFocus(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { content() }
    }
    view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    view.isSaveEnabled = false
    frame.addView(view, MATCH_PARENT, MATCH_PARENT)
    setContentView(frame)
    bindModuleWindow(activity, transparent = true, onBack = onBack)
}

/** COUI handles the top inset and IME. Pad the controls, leaving the panel and scrim edge-to-edge. */
@Composable
internal fun ModuleBottomSheet(
    show: Boolean,
    onDismissRequest: () -> Unit,
    onDismissFinished: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    endAction: (@Composable () -> Unit)? = null,
    draggable: Boolean = true,
    enableWindowDim: Boolean = true,
    content: @Composable () -> Unit,
) {
    OverlayBottomSheet(
        show = show,
        title = title,
        endAction = endAction,
        backgroundColor = COUITheme.colorScheme.backgroundWithCard,
        draggable = draggable && show,
        showDragHandle = draggable,
        enablePullUp = false,
        enableWindowDim = enableWindowDim,
        materialBlur = false,
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
        modifier = modifier,
    ) {
        GuardOverlayExit(show)
        Column(
            Modifier.fillMaxWidth().windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
            ),
        ) { content() }
    }
}
