package com.xiyunmn.cwmhook.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.ModuleToggle
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.VerticalDivider
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.basic.ArrowRight
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic

@Composable
internal fun SettingsSwitchRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    onOpen: (() -> Unit)? = null,
    startAction: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    if (onOpen != null && enabled) {
        BasicComponent(
            modifier = modifier.cancelMovedTaps(),
            title = title,
            summary = summary,
            insideMargin = settingsRowInsets,
            startAction = startAction,
            onClick = onOpen,
            endActions = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(COUIIcons.Basic.ArrowRight, contentDescription = null, tint = COUITheme.colorScheme.labelTertiary)
                    VerticalDivider(Modifier.height(22.dp))
                    ModuleToggle(checked, onCheckedChange, Modifier.semantics { contentDescription = title })
                }
            },
        )
        return
    }
    val haptic = rememberCouiHaptic()
    BasicComponent(
        modifier = modifier.cancelMovedTaps().semantics { toggleableState = ToggleableState(checked) },
        title = title,
        summary = summary,
        enabled = enabled,
        insideMargin = settingsRowInsets,
        startAction = startAction,
        role = Role.Switch,
        onClick = {
            onCheckedChange(!checked)
            haptic(CouiHapticEffect.Switch)
        },
        endActions = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
    )
}


internal val settingsRowInsets = PaddingValues(horizontal = 16.dp, vertical = 6.dp)

internal fun settingsIcon(drawable: Int): @Composable () -> Unit = {
    ModuleIcon(drawable, modifier = Modifier.size(20.dp), tint = COUITheme.colorScheme.labelSecondary)
}

@Composable
internal fun SettingsActionRow(
    title: String,
    icon: Int,
    summary: String? = null,
    clear: Boolean = false,
    onAction: () -> Unit,
) {
    BasicComponent(
        title = title,
        summary = summary,
        insideMargin = settingsRowInsets,
        startAction = settingsIcon(icon),
        endActions = {
            IconButton(
                modifier = Modifier.size(44.dp).cancelMovedTaps(),
                material = false,
                onClick = onAction,
            ) {
                ModuleIcon(
                    if (clear) Lucide.drawable.lucide_ic_trash_2 else Lucide.drawable.lucide_ic_rotate_ccw,
                    modifier = Modifier.size(21.dp),
                    description = title,
                    tint = if (clear) COUITheme.colorScheme.error else COUITheme.colorScheme.primaryText,
                )
            }
        },
    )
}

@Composable
internal fun SettingsCheck() {
    ModuleIcon(
        Lucide.drawable.lucide_ic_check,
        modifier = Modifier.size(20.dp),
        tint = COUITheme.colorScheme.primaryText,
    )
}
