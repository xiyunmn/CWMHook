package com.xiyunmn.cwmhook.core.compose

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.BasicComponentColors
import io.github.suqi8.coui.kmp.basic.BasicComponentDefaults
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.SwitchDefaults
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic

/**
 * COUI Switch 的内部拖动会在纵滑和取消时也结算开关。由外层接收点击，
 * 保留 COUI 的轨道、拇指动画、触感与按压反馈，移动不提交设置。
 */
@Composable
internal fun ModuleToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = rememberCouiHaptic()
    val interactions = remember { MutableInteractionSource() }
    Switch(
        checked = checked,
        onCheckedChange = null,
        modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 44.dp).cancelMovedTaps()
            .toggleable(
                value = checked,
                role = Role.Switch,
                interactionSource = interactions,
                indication = null,
                onValueChange = {
                    onCheckedChange(it)
                    haptic(CouiHapticEffect.Switch)
                },
            )
            // 保留完整触摸区，按压层只画在开关轨道内。
            .wrapContentSize().size(SwitchDefaults.TrackWidth, SwitchDefaults.TrackHeight)
            .clip(CircleShape).indication(interactions, LocalIndication.current),
    )
}

@Composable
internal fun ModuleToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    titleColor: BasicComponentColors = BasicComponentDefaults.titleColor(),
) {
    val haptic = rememberCouiHaptic()
    BasicComponent(
        modifier = modifier.cancelMovedTaps().semantics { toggleableState = ToggleableState(checked) },
        title = title,
        titleColor = titleColor,
        role = Role.Switch,
        onClick = {
            haptic(CouiHapticEffect.Switch)
            onCheckedChange(!checked)
        },
        endActions = { Switch(checked = checked, onCheckedChange = null) },
    )
}
