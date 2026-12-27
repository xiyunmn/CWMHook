package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.bookshield.BookShieldConfig
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.feature.advancedsearch.*
import com.xiyunmn.cwmhook.feature.bookshield.BookShieldFeature
import com.xiyunmn.cwmhook.feature.bookshield.shieldKind
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ShieldTagsRow(config: BookShieldConfig, edit: () -> Unit) {
    val count = TagType.entries.sumOf { config[it.shieldKind].size }
    BasicComponent(
        title = stringResource(R.string.shield_tags), insideMargin = settingsRowInsets, onClick = edit,
        endActions = {
            Text(
                if (count == 0) stringResource(R.string.shield_tags_select) else stringResource(R.string.shield_tags_count, count),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.primaryText,
            )
        },
    )
}

// 键沿用屏蔽规则的类型和规范化名称，显示时保留宿主提供的大小写。
private data class Options(val names: Map<SearchTag, String>, val hot: Set<SearchTag>) {
    val types = names.keys.map { it.type }.toSet()
    val duplicates = names.keys.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
}

private fun options(state: AdvancedSearchState, saved: Set<SearchTag>, impressions: List<String>): Options {
    val names = linkedMapOf<SearchTag, String>()
    fun add(tag: SearchTag): SearchTag? {
        val value = BookShieldConfig.parse(tag.type.shieldKind, tag.name) ?: return null
        val key = tag.copy(name = value)
        names.putIfAbsent(key, tag.name)
        return key
    }
    val hot = state.hotTags.mapNotNullTo(linkedSetOf(), ::add)
    state.tags.forEach(::add)
    impressions.forEach { add(SearchTag(it, TagType.IMPRESSION)) }
    // 已下架的标签和旧版手填规则也能取消勾选。目录失败时不丢已有规则。
    saved.forEach(::add)
    return Options(names, hot)
}

@Composable
internal fun ShieldTagPicker(
    activity: Activity,
    config: BookShieldConfig,
    dismiss: () -> Unit,
    apply: (BookShieldConfig) -> Unit,
) {
    var open by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    val saved = remember {
        buildSet { for (type in TagType.entries) for (name in config[type.shieldKind]) add(SearchTag(name, type)) }
    }
    var selected by remember { mutableStateOf(saved) }
    var state by remember { mutableStateOf(AdvancedSearchState(metadataLoading = true)) }
    val session = remember(activity) { AdvancedSearchSession(activity) { state = it } }
    DisposableEffect(session, open) {
        if (open) session.loadMetadata() else session.close()
        onDispose { session.close() }
    }
    val catalog by produceState(Options(emptyMap(), emptySet()), state.tags, state.hotTags) {
        val snapshot = state
        val impressions = BookShieldFeature.impressions()
        value = withContext(Dispatchers.Default) { options(snapshot, saved, impressions) }
    }
    ModuleOverlayDialog(
        show = open, title = null, onDismissRequest = { open = false }, onDismissFinished = dismiss,
        customContent = {
            val windowHeight = LocalWindowInfo.current.containerSize.height
            val insets = WindowInsets.systemBars.union(WindowInsets.ime)
            val available = with(LocalDensity.current) {
                (windowHeight - insets.getTop(this) - insets.getBottom(this)).toDp()
            }
            // 给确认栏和窗口边距留出空间。键盘出现时优先收缩标签网格。
            Column(Modifier.fillMaxWidth().heightIn(max = (available - 120.dp).coerceAtLeast(192.dp))) {
                ShieldEditorHeader(stringResource(R.string.shield_tags), selected.isNotEmpty()) {
                    selected = emptySet()
                }
                ShieldSearchField(query, stringResource(R.string.advanced_search_find_tag)) { query = it }
                TagGrid(catalog, state, selected, query, session::loadMetadata) { tag ->
                    selected = if (tag in selected) selected - tag else selected + tag
                }
            }
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(android.R.string.cancel)) { open = false },
            positive = DialogButtonBarAction(stringResource(android.R.string.ok), recommended = true) {
                if (saved != selected) {
                    var next = config
                    for (type in TagType.entries) {
                        val values = selected.filter { it.type == type }.mapTo(linkedSetOf()) { it.name }
                        next = next.replacing(type.shieldKind, values)
                    }
                    apply(next)
                }
                open = false
            },
        )
    }
}

@Composable
private fun TagGrid(
    catalog: Options,
    state: AdvancedSearchState,
    selected: Set<SearchTag>,
    query: String,
    retry: () -> Unit,
    toggle: (SearchTag) -> Unit,
) {
    val groups = TagType.entries.filter { it in catalog.types }
    val tabs = listOf(
        stringResource(R.string.shield_tags_all), stringResource(R.string.shield_tags_selected, selected.size),
        stringResource(R.string.shield_tags_hot),
    ) + groups.map { if (it == TagType.UNKNOWN) stringResource(R.string.shield_tags_plain) else it.label }
    var group by remember { mutableIntStateOf(0) }
    val index = group.coerceIn(tabs.indices)
    val filter = groups.getOrNull(index - 3)
    val source = when (index) {
        0 -> catalog.names.keys
        1 -> selected
        2 -> catalog.hot
        else -> catalog.names.keys
    }
    val choices = remember(source, filter, query) {
        val term = BookShieldConfig.normalized(query)
        source.filter { (filter == null || it.type == filter) && term in it.name }
    }
    val scroll = rememberLazyGridState()
    LaunchedEffect(index, query) { scroll.scrollToItem(0) }
    TabRow(
        tabs = tabs, selectedTabIndex = index, onTabSelected = { group = it },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        colors = TabRowDefaults.underlineColors(selectedContentColor = searchInk(), indicatorColor = searchInk()),
        minWidth = 48.dp, height = 42.dp, horizontalMargin = 0.dp,
    )
    LazyVerticalGrid(
        columns = GridCells.Adaptive(78.dp * LocalDensity.current.fontScale), state = scroll,
        modifier = Modifier.fillMaxWidth().height(390.dp),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (index != 1 && state.metadataLoading) item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.Center) {
                InfiniteProgressIndicator(size = 20.dp)
            }
        } else if (index != 1 && state.metadataError != null) item(span = { GridItemSpan(maxLineSpan) }) {
            SearchAction(stringResource(R.string.shield_tags_retry), retry, Modifier.fillMaxWidth())
        } else if (choices.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
                SearchHint(stringResource(if (index == 1 && selected.isEmpty()) R.string.shield_tags_none else R.string.shield_tags_no_match))
            }
        }
        items(choices, key = { "${it.type}:${it.name}" }, span = { tag ->
            val wide = tag.name in catalog.duplicates || tag.name.length > 4
            GridItemSpan(if (wide) minOf(2, maxLineSpan) else 1)
        }) { tag ->
            val name = catalog.names[tag] ?: tag.name
            val title = if (tag.name in catalog.duplicates) "$name · ${tag.type.shieldKind.title}" else name
            TagChoice(title, TagMode.INCLUDE.takeIf { tag in selected }, { toggle(tag) })
        }
    }
}
