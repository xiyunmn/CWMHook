package com.xiyunmn.cwmhook.feature.performance

import com.xiyunmn.cwmhook.config.performance.PerformanceConfig
import com.xiyunmn.cwmhook.config.performance.PerformanceConfigStore
import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.config.performance.PerformanceRule.*
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import io.github.libxposed.api.XposedModule

internal object PerformanceFeature {
    const val ID = "performance"
    const val LABEL = "性能优化"

    @Volatile
    var config = PerformanceConfig()
        private set
    private lateinit var hooks: PerformanceHooks

    fun install(module: XposedModule, classLoader: ClassLoader) {
        hooks = PerformanceHooks(module, classLoader)
        config = PerformanceConfigStore.readLocal(checkNotNull(HostProcessInspector.currentApplication()))
        installGroups(config.activeRules)
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        install(module, classLoader)
    }

    // 与首次安装共用一组 Hook。关闭后先更新快照，使已派发的任务也能看到新的选择。
    fun applyRuntimeConfig(next: PerformanceConfig) {
        val previous = config.activeRules
        config = next
        val active = next.activeRules
        val disabled = previous - active
        if (REFRESH in disabled || (STALE_ERRORS in disabled && REFRESH !in active)) ShelfRefresh.clear()
        if (SHELF_PRIORITY in disabled) ShelfQueries.clear()
        if (DETAIL in disabled) DetailLoading.clear()
        if (BOOKMARKS in disabled) ReaderData.clear()
        if (PARAGRAPH_COUNTS in disabled) ParagraphCounts.clear()
        if (READER_RECOVERY in disabled || PREFETCH in disabled) ReaderRecovery.clearDisabled()
        if (SEARCH in disabled) SearchSuggestions.clear()
        if (SEARCH_PAGING in disabled) SearchPaging.clear()

        HookDiagnostics.begin(ID, LABEL)
        try {
            installGroups(active, previous)
        } finally {
            HookDiagnostics.end()
        }
    }

    private fun installGroups(enabled: Set<PerformanceRule>, previous: Set<PerformanceRule> = emptySet()) {
        fun group(label: String, vararg rules: PerformanceRule, install: (PerformanceHooks) -> Unit) {
            if (rules.any(enabled::contains) && rules.none(previous::contains)) {
                hooks.target(label) { install(hooks) }
            }
        }
        group("书架网络恢复", REFRESH, STALE_ERRORS, install = ShelfRefresh::install)
        group("书架加载", SHELF_EMPTY, SHELF_PRIORITY, install = ShelfQueries::install)
        group("书籍详情", DETAIL, install = DetailLoading::install)
        group("阅读加载", READER_RECOVERY, PREFETCH, install = ReaderRecovery::install)
        group("目录加载与同步", CATALOG, install = ReaderData::installCatalog)
        group("阅读页书签首页合并", BOOKMARKS, install = ReaderData::installBookmarks)
        group("间帖计数", PARAGRAPH_COUNTS, install = ParagraphCounts::install)
        group("搜索联想", SEARCH, install = SearchSuggestions::install)
        group("作品列表翻页", SEARCH_PAGING, install = SearchPaging::install)
    }

    fun prepareForHotReload() {
        config = PerformanceConfig()
        ShelfRefresh.clear()
        ShelfQueries.clear()
        DetailLoading.clear()
        ReaderRecovery.clear()
        ReaderData.clear()
        ParagraphCounts.clear()
        SearchSuggestions.clear()
        SearchPaging.clear()
    }
}
