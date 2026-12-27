package com.xiyunmn.cwmhook.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.ModuleToggle
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.moduleRowInsets
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.TagView
import io.github.suqi8.coui.kmp.basic.TagViewDefaults
import io.github.suqi8.coui.kmp.basic.Text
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
    titleTag: (@Composable () -> Unit)? = null,
) {
    val haptic = rememberCouiHaptic()
    val open = onOpen?.takeIf { enabled }
    val row = modifier.cancelMovedTaps()
    val rowModifier = if (open != null) row else row.semantics { toggleableState = ToggleableState(checked) }
    val click = open ?: {
        onCheckedChange(!checked)
        haptic(CouiHapticEffect.Switch)
    }
    val actions: @Composable RowScope.() -> Unit = {
        if (open == null) {
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(COUIIcons.Basic.ArrowRight, contentDescription = null, tint = COUITheme.colorScheme.labelTertiary)
                VerticalDivider(Modifier.height(22.dp))
                ModuleToggle(checked, onCheckedChange, Modifier.semantics { contentDescription = title })
            }
        }
    }
    val role = if (open == null) Role.Switch else Role.Button
    if (titleTag == null) {
        BasicComponent(
            modifier = rowModifier,
            title = title,
            summary = summary,
            enabled = enabled,
            insideMargin = settingsRowInsets,
            startAction = startAction,
            role = role,
            onClick = click,
            endActions = actions,
        )
        return
    }
    BasicComponent(
        modifier = rowModifier,
        enabled = enabled,
        insideMargin = settingsRowInsets,
        startAction = startAction,
        role = role,
        onClick = click,
        endActions = actions,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, modifier = Modifier.weight(1f, fill = false), style = COUITheme.textStyles.headlineXS,
                color = COUITheme.colorScheme.labelPrimary)
            titleTag()
        }
        if (summary != null) {
            Text(summary, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        }
    }
}


internal val settingsRowInsets = moduleRowInsets

internal fun settingsIcon(drawable: Int): @Composable () -> Unit = {
    ModuleIcon(drawable, modifier = Modifier.size(20.dp), tint = COUITheme.colorScheme.labelSecondary)
}

@Composable
internal fun ModuleFeatureTag(modifier: Modifier = Modifier) {
    val colors = COUITheme.colorScheme
    val origin = stringResource(R.string.settings_module_feature_description)
    TagView(
        text = stringResource(R.string.settings_module_feature),
        modifier = modifier.clearAndSetSemantics { contentDescription = origin },
        shape = RoundedCornerShape(6.dp),
        colors = TagViewDefaults.tagViewColors(containerColor = colors.secondary, contentColor = colors.primaryText),
        strokeWidth = 0.dp,
        textSize = 11.dp,
        insideMargin = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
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
