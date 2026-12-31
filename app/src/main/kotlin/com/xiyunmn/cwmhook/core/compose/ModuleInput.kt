package com.xiyunmn.cwmhook.core.compose

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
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

/** 每个 Compose 窗口独立记录编辑焦点。浮层与页面共用同一套触点分发。 */
internal class ModuleInputFocus {
    var active: Any? = null
    var insideField = false
    var imeShown = false

    fun forget(field: Any) {
        if (active === field) active = null
    }
}

internal val LocalModuleInputFocus = staticCompositionLocalOf<ModuleInputFocus> { error("Missing input owner") }

@Composable
internal fun Modifier.moduleInput(): Modifier {
    val owner = LocalModuleInputFocus.current
    val field = remember { Any() }
    DisposableEffect(owner, field) {
        onDispose { owner.forget(field) }
    }
    return onFocusChanged {
        if (it.hasFocus) owner.active = field else owner.forget(field)
    }.pointerInput(owner) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            owner.insideField = true
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.manageInputFocus(): Modifier {
    val owner = LocalModuleInputFocus.current
    val focus = LocalFocusManager.current
    val visible = WindowInsets.isImeVisible
    LaunchedEffect(owner, visible) {
        // 首次请求焦点到键盘弹出之间也会收到隐藏状态，只处理已显示到收起的变化。
        if (owner.imeShown && !visible && owner.active != null) focus.clearFocus()
        owner.imeShown = visible
    }
    return pointerInput(owner, focus) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val active = owner.active ?: return@awaitEachGesture
            owner.insideField = false
            // 输入框、清空按钮和选区先处理自己的按下事件。只旁听手势，不消费点击。
            awaitPointerEvent(PointerEventPass.Final)
            if (owner.insideField) return@awaitEachGesture
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull() ?: break
                if (change.id != down.id || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                if (!change.pressed) {
                    if (owner.active === active) focus.clearFocus()
                    break
                }
            }
        }
    }
}
