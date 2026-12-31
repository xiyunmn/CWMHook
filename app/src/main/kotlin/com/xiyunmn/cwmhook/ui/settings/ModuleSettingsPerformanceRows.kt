package com.xiyunmn.cwmhook.ui.settings

import android.content.res.Resources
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
import com.xiyunmn.cwmhook.config.performance.PerformanceConfig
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

internal val PerformanceRule.titleRes: Int
    get() = when (this) {
        PerformanceRule.REFRESH -> R.string.performance_refresh
        PerformanceRule.STALE_ERRORS -> R.string.performance_stale_errors
        PerformanceRule.READER_RECOVERY -> R.string.performance_reader_recovery
        PerformanceRule.SHELF_EMPTY -> R.string.performance_shelf_empty
        PerformanceRule.SHELF_PRIORITY -> R.string.performance_shelf_priority
        PerformanceRule.DETAIL -> R.string.performance_detail
        PerformanceRule.CATALOG -> R.string.performance_catalog
        PerformanceRule.PARAGRAPH_COUNTS -> R.string.performance_paragraph
        PerformanceRule.BOOKMARKS -> R.string.performance_bookmarks
        PerformanceRule.PREFETCH -> R.string.performance_prefetch
        PerformanceRule.SEARCH -> R.string.performance_search
        PerformanceRule.SEARCH_PAGING -> R.string.performance_search_paging
    }

internal fun performanceSummary(strings: Resources, config: PerformanceConfig): String {
    val count = config.startup.enabledCount + config.rules.size
    return if (!config.enabled || count == 0) strings.getString(R.string.performance_description)
    else strings.getString(R.string.performance_summary, count, StartupOptimizeConfig.OPTION_COUNT + PerformanceRule.entries.size)
}

@Composable
internal fun PerformanceControls(
    page: PerformancePageState,
    settings: ModuleSettingsDraft,
    edit: (ModuleSettingsDraft.() -> Unit) -> Unit,
) {
    val startup = settings.performance.startup
    fun CardListGroupScope.startupOption(
        title: Int,
        checked: Boolean,
        summary: Int? = null,
        update: StartupOptimizeConfig.(Boolean) -> StartupOptimizeConfig,
    ) {
        item {
            SettingsSwitchRow(
                title = stringResource(title),
                checked = checked,
                summary = summary?.let { stringResource(it) },
                onCheckedChange = { value -> edit { performance = performance.copy(startup = performance.startup.update(value)) } },
            )
        }
    }

    fun CardListGroupScope.option(rule: PerformanceRule, summary: Int? = null) {
        item {
            SettingsSwitchRow(
                title = stringResource(rule.titleRes),
                summary = summary?.let { stringResource(it) },
                checked = rule in settings.performance.rules,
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
                        option(PerformanceRule.REFRESH, R.string.performance_refresh_summary)
                        option(PerformanceRule.STALE_ERRORS, R.string.performance_stale_errors_summary)
                        option(PerformanceRule.READER_RECOVERY, R.string.performance_reader_recovery_summary)
                    }
                }
                PerformanceTab.SHELF -> ModuleGroup(stringResource(R.string.performance_group_shelf)) {
                    CardListGroup {
                        option(PerformanceRule.SHELF_EMPTY, R.string.performance_shelf_empty_summary)
                        option(PerformanceRule.SHELF_PRIORITY, R.string.performance_shelf_priority_summary)
                        option(PerformanceRule.DETAIL, R.string.performance_detail_summary)
                    }
                }
                PerformanceTab.READER -> ModuleGroup(stringResource(R.string.performance_group_reader)) {
                    CardListGroup {
                        option(PerformanceRule.CATALOG, R.string.performance_catalog_summary)
                        option(PerformanceRule.PARAGRAPH_COUNTS, R.string.performance_paragraph_summary)
                        option(PerformanceRule.BOOKMARKS)
                        option(PerformanceRule.PREFETCH)
                        option(PerformanceRule.SEARCH, R.string.performance_search_summary)
                        option(PerformanceRule.SEARCH_PAGING, R.string.performance_search_paging_summary)
                    }
                }
            }
        }
    }
}
