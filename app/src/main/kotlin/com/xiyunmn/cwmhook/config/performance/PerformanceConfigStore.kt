package com.xiyunmn.cwmhook.config.performance

import android.content.Context
import com.xiyunmn.cwmhook.config.startupopt.StartupOptimizeConfig
import com.xiyunmn.cwmhook.config.startupopt.StartupOptimizeConfigStore

internal enum class PerformanceRule {
    REFRESH, STALE_ERRORS,
    SHELF_EMPTY, SHELF_PRIORITY, DETAIL,
    READER_RECOVERY, CATALOG, PREFETCH, BOOKMARKS, PARAGRAPH_COUNTS, SEARCH, SEARCH_PAGING,
}

internal data class PerformanceConfig(
    val startup: StartupOptimizeConfig = StartupOptimizeConfigStore.defaultConfig(),
    val rules: Set<PerformanceRule> = emptySet(),
) {
    // 总开关沿用冷启动阶段读取的 enabled。所有子项和开关一起保存。
    val enabled get() = startup.enabled
    val version get() = startup.version
    val activeRules get() = if (enabled) rules else emptySet()

    fun withEnabled(enabled: Boolean) = copy(startup = startup.copy(enabled = enabled))

    fun withRule(rule: PerformanceRule, checked: Boolean) =
        copy(rules = if (checked) rules + rule else rules - rule)

    companion object {
        fun fromLegacy(startup: StartupOptimizeConfig, rules: Set<PerformanceRule>): PerformanceConfig {
            // 旧版可以只开启运行期规则。此时不能因统一开关而启用此前停用的开屏选项。
            val effective = if (!startup.enabled && rules.isNotEmpty()) {
                StartupOptimizeConfigStore.defaultConfig().copy(enabled = true, version = startup.version)
            } else startup
            return PerformanceConfig(effective, rules)
        }
    }
}

internal object PerformanceConfigStore {
    fun readLocal(context: Context): PerformanceConfig {
        val startup = StartupOptimizeConfigStore.readLocal(context)
        fun rules(names: Set<String>) = PerformanceRule.entries.filterTo(mutableSetOf()) { it.name in names }
        val saved = StartupOptimizeConfigStore.runtimeRules(context)
        if (saved != null) return PerformanceConfig(startup, rules(saved))

        val legacy = context.getSharedPreferences("cwmhook_performance", Context.MODE_PRIVATE)
        val names = legacy.getStringSet("enabled_rules", null).orEmpty()
        val version = maxOf(startup.version, legacy.getInt("version", 0))
        return PerformanceConfig.fromLegacy(startup.copy(version = version), rules(names))
    }

    fun writeLocal(context: Context, config: PerformanceConfig): Boolean =
        StartupOptimizeConfigStore.writeLocal(context, config.startup, config.rules.mapTo(mutableSetOf()) { it.name })
}
