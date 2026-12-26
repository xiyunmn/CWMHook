package com.xiyunmn.cwmhook.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfig
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfigStore
import com.xiyunmn.cwmhook.config.startuptab.StartupTabConfig
import com.xiyunmn.cwmhook.config.startuptab.StartupTabConfigStore
import com.xiyunmn.cwmhook.core.compose.ModuleChoice
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleActionRow
import com.xiyunmn.cwmhook.core.compose.RowAction
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.ModuleToggle
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.ui.bottomtab.BottomTabPanelState
import com.xiyunmn.cwmhook.ui.bottomtab.SortableSettingsGroup
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun BottomTabSettings(
    state: BottomTabPanelState,
    config: BottomTabConfig,
    startup: StartupTabConfig,
    scroll: ScrollState,
    toast: (String) -> Unit,
    menu: SettingsMenu,
    onStartupChanged: (StartupTabConfig) -> Unit,
    onChanged: () -> Unit,
) {
    val minimum = stringResource(R.string.settings_tab_minimum)
    SortableSettingsGroup(
        title = stringResource(R.string.settings_tab_sort_title),
        keys = config.order,
        scroll = scroll,
        onMove = { from, to -> if (state.move(from, to)) onChanged() },
        preview = { order, active ->
            TabPreview(config.copy(order = order), active, startup, onStartupChanged)
        },
        afterRows = {
            val title = stringResource(R.string.settings_tab_reset)
            val summary = stringResource(R.string.settings_tab_reset_summary)
            val confirm = stringResource(R.string.settings_tab_confirm_reset)
            ModuleGroup {
                CardListGroup {
                    item {
                        ModuleActionRow(title, Lucide.drawable.lucide_ic_layout_grid, RowAction.RESET, summary) {
                            menu.confirm(title, summary, confirm) {
                                state.reset()
                                onChanged()
                            }
                        }
                    }
                }
            }
        },
    ) { key, handle ->
        val spec = checkNotNull(BottomTabConfigStore.tabByKey(key))
        val visible = key !in config.hidden
        BasicComponent(
            title = spec.label,
            insideMargin = settingsRowInsets,
            startAction = handle,
            endActions = {
                ModuleToggle(checked = visible, onCheckedChange = {
                    if (visible && state.visibleKeys.size <= 1) {
                        toast(minimum)
                    } else {
                        state.toggleVisible(key)
                        onChanged()
                    }
                })
            },
        )
    }
}

@Composable
private fun TabPreview(
    config: BottomTabConfig,
    active: String?,
    startup: StartupTabConfig,
    onStartupChanged: (StartupTabConfig) -> Unit,
) {
    val visible = config.order.filterNot(config.hidden::contains).mapNotNull(BottomTabConfigStore::tabByKey)
    val target = StartupTabConfigStore.effectiveTabKey(startup, config)
    val follow = stringResource(R.string.settings_tab_follow)
    val colors = COUITheme.colorScheme
    ModuleGroup(stringResource(R.string.settings_tab_preview)) {
        Row(Modifier.fillMaxWidth()) {
            visible.forEach { tab ->
                key(tab.key) {
                    val chosen = tab.key == target
                    val tint = when {
                        chosen -> colors.primaryText
                        colors.isDark -> lerp(colors.labelSecondary, colors.labelPrimary, .42f)
                        else -> colors.labelSecondary
                    }
                    Button(
                        onClick = { onStartupChanged(startup.copy(enabled = true, tabKey = tab.key)) },
                        modifier = Modifier.weight(1f).cancelMovedTaps().semantics { selected = chosen },
                        minWidth = 0.dp,
                        minHeight = 64.dp,
                        insideMargin = PaddingValues(vertical = 8.dp),
                        colors = ButtonDefaults.buttonColorsTransparent(color = Color.Transparent),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            ModuleIcon(tabIcon(tab.key), Modifier.size(22.dp), tint = tint)
                            Text(
                                tab.label, color = tint, style = COUITheme.textStyles.bodyS,
                                fontWeight = if (tab.key == active || chosen) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        ModuleChoice(
            title = stringResource(R.string.settings_tab_startup),
            summary = if (startup.enabled && startup.tabKey in config.hidden) {
                stringResource(R.string.settings_tab_hidden, BottomTabConfigStore.tabByKey(startup.tabKey)?.label.orEmpty())
            } else null,
            items = listOf(follow) + visible.map { it.label },
            selectedIndex = visible.indexOfFirst { it.key == target } + 1,
            onSelectedIndexChange = { index ->
                val tab = visible.getOrNull(index - 1)
                onStartupChanged(startup.copy(enabled = tab != null, tabKey = tab?.key ?: startup.tabKey))
            },
        )
    }
}

private fun tabIcon(key: String): Int = when (key) {
    "store" -> Lucide.drawable.lucide_ic_house
    "rank" -> Lucide.drawable.lucide_ic_trophy
    "shelf" -> Lucide.drawable.lucide_ic_book_open
    "find" -> Lucide.drawable.lucide_ic_compass
    "mine" -> Lucide.drawable.lucide_ic_user_round
    else -> Lucide.drawable.lucide_ic_layout_grid
}
