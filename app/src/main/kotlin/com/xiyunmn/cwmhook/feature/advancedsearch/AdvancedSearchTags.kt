package com.xiyunmn.cwmhook.feature.advancedsearch

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min

private val tagGroups = listOf("全部", "已选", "相关", "热门") + TagType.entries.map { it.label }

@Composable
internal fun AdvancedSearchTags(
    form: SearchForm,
    state: AdvancedSearchState,
    retry: () -> Unit,
    modifier: Modifier = Modifier,
    compactHeader: (@Composable () -> Unit)? = null,
) {
    val draft = form.draft
    val query = draft.query
    val selected = query.selectedTags
    var added by remember { mutableStateOf(emptySet<SearchTag>()) }
    val catalog = remember(state.relatedTags, state.hotTags, state.tags, added) {
        TagCatalog((state.relatedTags + state.hotTags + state.tags + selected + added).distinct())
    }
    val modes = remember(query, catalog) {
        selected.associate { catalog.resolve(it) to query.modeOf(it) }
    }
    val term = draft.tagText.trim()
    val group = draft.tagGroup
    val choices = remember(catalog, term, group, modes) {
        val subset = when (group) {
            "相关" -> state.relatedTags
            "热门" -> state.hotTags
            else -> null
        }?.mapTo(hashSetOf(), catalog::resolve)
        val source = if (group == "已选") selected.distinctTags().map(catalog::resolve).distinct() else catalog.tags
        source.filter { tag ->
            tag.name.contains(term, ignoreCase = true) && when {
                subset != null -> tag in subset
                group == "全部" || group == "已选" -> true
                else -> group == tag.type.label
            }
        }
    }
    val addImpression = term.isNotEmpty() && term != "[]" && !state.metadataLoading &&
        ((group == "全部" && choices.isEmpty()) || group == TagType.IMPRESSION.label) &&
        catalog.tags.none { it.name == term && (group == "全部" || it.type == TagType.IMPRESSION) }
    val list = rememberLazyListState()
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val compact = maxHeight < 295.dp
        LaunchedEffect(term, group) {
            // 保留输入框，查找时先展示候选。向上滚动仍可切换标签组与匹配方式。
            list.scrollToItem(if (compact && term.isNotEmpty()) 1 else 0)
        }
        val lines = rememberTagLines(choices, modes, catalog, maxWidth)
        Column(Modifier.fillMaxSize().padding(top = 10.dp)) {
            SearchInput(draft.tagText, stringResource(R.string.advanced_search_find_tag)) { value ->
                form.edit { tagText = value }
            }
            if (!compact) TagControls(form, catalog)
            LazyColumn(
                state = list,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (compact) item(key = "controls") {
                    compactHeader?.invoke()
                    TagControls(form, catalog)
                }
                if (state.metadataLoading) {
                    item(key = "loading") { SearchHint("正在加载标签…") }
                } else if (state.metadataError != null) {
                    item(key = "retry") {
                        SearchAction("标签加载不完整，点击重试", retry, color = COUITheme.colorScheme.error)
                    }
                }
                if (addImpression) {
                    item(key = "custom") {
                        SearchAction("添加「$term」为作品印象", {
                            val tag = SearchTag(term, TagType.IMPRESSION)
                            if (tag !in catalog.tags) {
                                added = added + tag
                                form.edit { toggleTag(tag, resolve = catalog::resolve) }
                            }
                        })
                    }
                } else if (choices.isEmpty() && !state.metadataLoading) {
                    item(key = "empty") {
                        SearchHint(if (group == "已选" && term.isEmpty()) "尚未选择标签" else "这一组没有匹配的标签")
                    }
                }
                items(lines, key = { "tag:${it.first().tag.type}:${it.first().tag.name}" }) { line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (choice in line) {
                            TagChoice(choice.title, choice.mode, {
                                form.edit { toggleTag(choice.tag, resolve = catalog::resolve) }
                            })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TagControls(form: SearchForm, catalog: TagCatalog) {
    val draft = form.draft
    val query = draft.query
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (mode in TagMode.entries) {
                TagChoice(
                    "${mode.symbol} ${mode.label}", mode.takeIf { it == draft.tagMode },
                    { form.edit { tagMode = mode } }, modifier = Modifier.weight(1f),
                )
            }
        }
        if (draft.tagMode == TagMode.INCLUDE && query.includeTags.size > 1) {
            SearchSegments(listOf("全部符合", "任一符合"), if (query.matchAllTags) 0 else 1) { index ->
                form.edit { this.query = query.copy(matchAllTags = index == 0) }
            }
        } else {
            SearchHint(when (draft.tagMode) {
                TagMode.INCLUDE -> "仅保留包含所选标签的作品"
                TagMode.PREFER -> "按匹配程度排序时，命中的标签越多，排名越靠前"
                TagMode.EXCLUDE -> "排除含有任一所选标签的作品"
            })
        }
        if (query.selectedTags.isNotEmpty() && draft.tagGroup != "已选") {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (tag in query.selectedTags.distinctTags()) {
                    val mode = query.modeOf(tag) ?: continue
                    TagChoice("${mode.symbol} ${catalog.display(tag)}", mode, {
                        form.edit { toggleTag(tag, remove = true, resolve = catalog::resolve) }
                    }, remove = true)
                }
            }
        }
        TabRow(
            tabs = tagGroups.map { if (it == "已选" && query.selectedTags.isNotEmpty()) "已选 ${query.selectedTags.size}" else it },
            colors = TabRowDefaults.underlineColors(selectedContentColor = searchInk(), indicatorColor = searchInk()),
            selectedTabIndex = tagGroups.indexOf(draft.tagGroup).coerceAtLeast(0),
            onTabSelected = { index -> form.edit { tagGroup = tagGroups[index] } },
            modifier = Modifier.fillMaxWidth(),
            minWidth = 48.dp, height = 40.dp, horizontalMargin = 0.dp,
        )
    }
}

private class TagCatalog(known: List<SearchTag>) {
    private val types = known.filter { it.type != TagType.UNKNOWN }.groupBy { it.name }
    val tags = known.filter { it.type != TagType.UNKNOWN || it.name !in types }

    fun display(tag: SearchTag) = if (types[tag.name].orEmpty().size > 1) {
        "${tag.name} · ${tag.type.label}"
    } else tag.name

    fun resolve(tag: SearchTag) = if (tag.type == TagType.UNKNOWN) {
        types[tag.name]?.singleOrNull() ?: tag
    } else tag
}

private data class TagOption(val tag: SearchTag, val title: String, val mode: TagMode?)

// 仅测量文字并按实际宽度分行。目录变大时仍只组合可见行，不把全部候选放入一个流式布局。
@Composable
private fun rememberTagLines(
    choices: List<SearchTag>,
    modes: Map<SearchTag, TagMode?>,
    catalog: TagCatalog,
    width: Dp,
): List<List<TagOption>> {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = searchHintStyle()
    val widths = remember(density, style, catalog) { mutableMapOf<String, Dp>() }
    return remember(choices, modes, catalog, width, widths) {
        val lines = mutableListOf<MutableList<TagOption>>()
        var used = 0.dp
        for (tag in choices) {
            val mode = modes[tag]
            val title = (mode?.let { "${it.symbol} " } ?: "") + catalog.display(tag)
            val size = widths.getOrPut(title) {
                val textWidth = with(density) {
                    measurer.measure(
                        title, style, maxLines = 1, softWrap = false,
                        constraints = Constraints(maxWidth = 200.dp.roundToPx()),
                    ).size.width.toDp()
                }
                max(52.dp, min(224.dp, textWidth + 24.dp))
            }
            if (lines.isEmpty() || used + 8.dp + size > width) {
                lines.add(mutableListOf())
                used = 0.dp
            }
            lines.last().add(TagOption(tag, title, mode))
            used += if (used == 0.dp) size else size + 8.dp
        }
        lines
    }
}
