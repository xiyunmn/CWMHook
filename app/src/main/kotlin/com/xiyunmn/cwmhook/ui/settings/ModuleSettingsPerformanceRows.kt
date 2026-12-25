package com.xiyunmn.cwmhook.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.config.startupopt.StartupOptimizeConfig
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardListGroupScope
import io.github.suqi8.coui.kmp.basic.SegmentButton

internal enum class PerformanceTab(val label: Int) {
    START(R.string.performance_tab_start),
    NETWORK(R.string.performance_tab_network),
    SHELF(R.string.performance_tab_shelf),
    READER(R.string.performance_tab_reader),
}

internal class PerformancePageState {
    var tab by mutableStateOf(PerformanceTab.START)
    val scroll = PerformanceTab.entries.associateWith { ScrollState(0) }
}

@Composable
internal fun performanceSummary(settings: ModuleSettingsDraft): String {
    val startup = settings.startupOptimize
    val startupCount = if (startup.enabled) startup.enabledCount else 0
    val count = startupCount + settings.performance.enabled.size
    return if (count == 0) stringResource(R.string.performance_disabled)
    else stringResource(R.string.performance_summary, count, StartupOptimizeConfig.OPTION_COUNT + PerformanceRule.entries.size)
}

@Composable
internal fun PerformanceControls(
    page: PerformancePageState,
    settings: ModuleSettingsDraft,
    edit: (ModuleSettingsDraft.() -> Unit) -> Unit,
) {
    val startup = settings.startupOptimize
    fun CardListGroupScope.startupOption(
        title: Int,
        checked: Boolean,
        summary: Int? = null,
        enabled: Boolean = startup.enabled,
        update: StartupOptimizeConfig.(Boolean) -> StartupOptimizeConfig,
    ) {
        item {
            SettingsSwitchRow(
                title = stringResource(title),
                checked = checked,
                summary = summary?.let { stringResource(it) },
                enabled = enabled,
                onCheckedChange = { value -> edit { startupOptimize = startupOptimize.update(value) } },
            )
        }
    }

    fun CardListGroupScope.option(rule: PerformanceRule, title: Int, summary: Int? = null) {
        item {
            SettingsSwitchRow(
                title = stringResource(title),
                summary = summary?.let { stringResource(it) },
                checked = rule in settings.performance.enabled,
                onCheckedChange = { value -> edit { performance = performance.withRule(rule, value) } },
            )
        }
    }

    SegmentButton(
        items = PerformanceTab.entries.map { stringResource(it.label) },
        selectedIndex = page.tab.ordinal,
        onSelectedIndexChange = { page.tab = PerformanceTab.entries[it] },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
    key(page.tab) {
        Column(Modifier.fillMaxWidth().verticalScroll(page.scroll.getValue(page.tab))) {
            when (page.tab) {
                PerformanceTab.START -> ModuleGroup(stringResource(R.string.settings_startup_optimize)) {
                    CardListGroup {
                        startupOption(R.string.performance_master, startup.enabled, R.string.performance_master_summary, enabled = true) {
                            copy(enabled = it)
                        }
                        startupOption(R.string.performance_self, startup.skipSelfSplash) {
                            copy(skipSelfSplash = it)
                        }
                        startupOption(R.string.performance_third, startup.skipThirdPartySplash) {
                            copy(skipThirdPartySplash = it)
                        }
                        startupOption(R.string.performance_prefetch_ad, startup.disableStartPagePrefetch, R.string.performance_prefetch_ad_summary) {
                            copy(disableStartPagePrefetch = it)
                        }
                        startupOption(R.string.performance_fallback, startup.skipAdvertisementActivity) {
                            copy(skipAdvertisementActivity = it)
                        }
                        startupOption(R.string.performance_log, startup.disableNativeNetworkLog, R.string.performance_log_summary) {
                            copy(disableNativeNetworkLog = it)
                        }
                        startupOption(R.string.performance_delay, startup.delayAuxiliaryStartupTasks, R.string.performance_delay_summary) {
                            copy(delayAuxiliaryStartupTasks = it)
                        }
                    }
                }
                PerformanceTab.NETWORK -> ModuleGroup(stringResource(R.string.performance_group_network)) {
                    CardListGroup {
                        option(PerformanceRule.REFRESH, R.string.performance_refresh, R.string.performance_refresh_summary)
                        option(PerformanceRule.STALE_ERRORS, R.string.performance_stale_errors, R.string.performance_stale_errors_summary)
                        option(PerformanceRule.READER_RECOVERY, R.string.performance_reader_recovery, R.string.performance_reader_recovery_summary)
                    }
                }
                PerformanceTab.SHELF -> ModuleGroup(stringResource(R.string.performance_group_shelf)) {
                    CardListGroup {
                        option(PerformanceRule.SHELF_EMPTY, R.string.performance_shelf_empty, R.string.performance_shelf_empty_summary)
                        option(PerformanceRule.SHELF_PRIORITY, R.string.performance_shelf_priority, R.string.performance_shelf_priority_summary)
                        option(PerformanceRule.DETAIL, R.string.performance_detail, R.string.performance_detail_summary)
                    }
                }
                PerformanceTab.READER -> ModuleGroup(stringResource(R.string.performance_group_reader)) {
                    CardListGroup {
                        option(PerformanceRule.CATALOG, R.string.performance_catalog, R.string.performance_catalog_summary)
                        option(PerformanceRule.BOOKMARKS, R.string.performance_bookmarks)
                        option(PerformanceRule.PREFETCH, R.string.performance_prefetch)
                        option(PerformanceRule.SEARCH, R.string.performance_search, R.string.performance_search_summary)
                        option(
                            PerformanceRule.SEARCH_PAGING,
                            R.string.performance_search_paging,
                            R.string.performance_search_paging_summary,
                        )
                    }
                }
            }
        }
    }
}
