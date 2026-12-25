package com.xiyunmn.cwmhook.core.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.DropdownDefaults
import io.github.suqi8.coui.kmp.basic.DropdownImpl
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.ListPopupColumn
import io.github.suqi8.coui.kmp.basic.PopupPositionProvider
import io.github.suqi8.coui.kmp.layout.NavigationPopupMenuDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayListPopup
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.basic.ArrowUpDown
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun ModuleIcon(
    id: Int,
    modifier: Modifier = Modifier,
    description: String? = null,
    tint: Color = COUITheme.colorScheme.labelPrimary,
) {
    Icon(painterResource(id), description, modifier, tint)
}

@Composable
private fun menuColors() = DropdownDefaults.dropdownColors(
    selectedContentColor = COUITheme.colorScheme.primaryText,
    selectedIndicatorColor = COUITheme.colorScheme.primaryText,
    alertContentColor = COUITheme.colorScheme.error,
)

/** COUI's navigation menu forces bold labels and ignores alert. Use the same rows as single choice popups. */
@Composable
internal fun ModuleMenu(
    show: Boolean,
    items: List<DropdownItem>,
    onDismissRequest: () -> Unit,
) {
    // 菜单随本次点击直接卸载。下一次独立的按下无需等待上一轮退出动画。
    if (!show || items.isEmpty()) return
    var handled by remember { mutableStateOf(false) }
    OverlayListPopup(
        show = true,
        popupPositionProvider = NavigationPopupMenuDefaults.PositionProvider,
        alignment = PopupPositionProvider.Align.End,
        onDismissRequest = {
            if (!handled) {
                handled = true
                onDismissRequest()
            }
        },
        maxHeight = NavigationPopupMenuDefaults.MaxHeight,
        minWidth = 168.dp,
        materialBlur = false,
    ) {
        val colors = menuColors()
        val reserveIcon = items.any { it.icon != null }
        ListPopupColumn {
            items.forEachIndexed { index, item ->
                key(index) {
                    DropdownImpl(
                        item = item,
                        optionSize = items.size,
                        index = index,
                        isSelected = item.selected,
                        enabled = item.enabled,
                        dropdownColors = colors,
                        reserveIconSlot = reserveIcon,
                    ) {
                        if (!handled && item.enabled) {
                            handled = true
                            onDismissRequest()
                            item.onClick?.invoke()
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ModuleChoice(
    title: String,
    items: List<String>,
    selectedIndex: Int,
    onSelectedIndexChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
    showValue: Boolean = true,
    onExpandedChange: ((Boolean) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var expanded by remember { mutableStateOf(false) }
    fun dismiss() {
        expanded = false
        onExpandedChange?.invoke(false)
    }
    Box(modifier.fillMaxWidth()) {
        BasicComponent(
            modifier = Modifier.cancelMovedTaps(),
            title = title,
            summary = summary,
            enabled = enabled && items.isNotEmpty(),
            onClick = {
                if (!expanded) {
                    if (ime.getBottom(density) > 0) {
                        focus.clearFocus()
                        keyboard?.hide()
                    }
                    expanded = true
                    onExpandedChange?.invoke(true)
                }
            },
            endActions = {
                val colors = COUITheme.colorScheme
                if (showValue) {
                    Text(
                        items.getOrNull(selectedIndex).orEmpty(),
                        modifier = Modifier.widthIn(max = 152.dp),
                        color = if (enabled) colors.labelSecondary else colors.disabledNeutral,
                        style = COUITheme.textStyles.bodyM,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(COUIIcons.Basic.ArrowUpDown, contentDescription = null, tint = colors.labelTertiary)
            },
        )
        if (expanded && (!enabled || items.isEmpty())) {
            LaunchedEffect(Unit) { dismiss() }
        } else if (expanded) {
            ModuleMenu(
                show = true,
                items = items.mapIndexed { index, label ->
                    DropdownItem(label, selected = index == selectedIndex, onClick = { onSelectedIndexChange(index) })
                },
                onDismissRequest = ::dismiss,
            )
        }
    }
}
