package com.xiyunmn.cwmhook.config.performance

import android.content.Context

internal enum class PerformanceRule {
    REFRESH, STALE_ERRORS,
    SHELF_EMPTY, SHELF_PRIORITY, DETAIL,
    READER_RECOVERY, CATALOG, PREFETCH, BOOKMARKS, SEARCH, SEARCH_PAGING,
}

internal data class PerformanceConfig(
    val enabled: Set<PerformanceRule> = emptySet(),
    val version: Int = 0,
) {
    fun withRule(rule: PerformanceRule, checked: Boolean): PerformanceConfig =
        copy(enabled = if (checked) enabled + rule else enabled - rule)
}

// 旧六项仍由 StartupOptimizeConfigStore 读写，运行期规则拥有独立的版本与保存结果。
internal object PerformanceConfigStore {
    private const val PREF = "cwmhook_performance"
    private const val ENABLED = "enabled_rules"
    private const val VERSION = "version"

    fun readLocal(context: Context): PerformanceConfig {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val names = prefs.getStringSet(ENABLED, null).orEmpty()
        return PerformanceConfig(
            enabled = PerformanceRule.entries.filterTo(mutableSetOf()) { it.name in names },
            version = prefs.getInt(VERSION, 0).coerceAtLeast(0),
        )
    }

    fun writeLocal(context: Context, config: PerformanceConfig): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putStringSet(ENABLED, config.enabled.mapTo(mutableSetOf()) { it.name })
            .putInt(VERSION, config.version)
            .commit()
}
