package com.xiyunmn.cwmhook.feature.advancedsearch

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleChoice
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.core.compose.ModulePickerScope
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun AdvancedSearchFilters(
    form: SearchForm,
    group: SearchGroup,
    state: AdvancedSearchState,
    message: String?,
    retry: () -> Unit,
    onDate: (DateEndpoint) -> Unit,
    onCancel: () -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
    compactHeader: (@Composable () -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
    var resetCount by remember { mutableIntStateOf(0) }
    val colors = COUITheme.colorScheme
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp))
            .background(colors.cardBackground)
            // 面板空白处也参与命中测试，避免触发背后遮罩的取消操作。
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
    ) {
        key(resetCount) {
            if (group == SearchGroup.TAGS) {
                AdvancedSearchTags(form, state, retry, Modifier.weight(1f), compactHeader)
            } else {
                val section = form.draft.section.takeIf { group == SearchGroup.FILTER }
                val scroll = rememberScrollState()
                LaunchedEffect(section) { scroll.scrollTo(0) }
                Column(
                    Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll).padding(vertical = 6.dp),
                ) {
                    compactHeader?.invoke()
                    when (group) {
                        SearchGroup.SCOPE -> Scope(form)
                        SearchGroup.CATEGORY -> Categories(form, state, retry)
                        SearchGroup.FILTER -> Filters(form, onDate)
                        SearchGroup.ORDER -> Sort(form)
                        SearchGroup.TAGS -> Unit
                    }
                }
            }
        }
        Spacer(Modifier.fillMaxWidth().height(0.5.dp).background(colors.divider))
        message?.let {
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                color = COUITheme.colorScheme.error, style = searchHintStyle())
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SearchAction(stringResource(R.string.advanced_search_cancel), onCancel,
                color = COUITheme.colorScheme.labelSecondary)
            SearchAction(stringResource(R.string.advanced_search_reset), {
                focus.clearFocus()
                form.edit { reset(group) }
                resetCount++
            })
            Spacer(Modifier.weight(1f))
            TextButton(
                stringResource(R.string.advanced_search_apply), onApply,
                minWidth = 76.dp, minHeight = 36.dp, cornerRadius = 18.dp,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                textStyle = searchTextStyle().copy(fontSize = 14.sp),
                pressScaleEnabled = false,
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

@Composable
private fun Scope(form: SearchForm) {
    val query = form.draft.query
    val chapter = remember { FocusRequester() }
    val bookId = remember { FocusRequester() }
    FilterCard("搜索范围 · 可多选") {
        val fields = SearchField.entries
        val all = fields.toSet()
        SearchOptions(listOf("全部") + fields.map { it.label },
            { if (it == 0) query.fields == all else query.fields != all && fields[it - 1] in query.fields },
            columns = 4,
        ) { index ->
            val field = fields.getOrNull(index - 1)
            form.edit {
                this.query = query.copy(fields = when {
                    field == null -> all
                    query.fields == all -> setOf(field)
                    field in query.fields -> query.fields - field
                    else -> query.fields + field
                })
            }
        }
        SearchHint("匹配方式")
        SearchSegments(listOf("包含", "完全一致"), if (query.exact) 1 else 0) { index ->
            form.edit { this.query = query.copy(exact = index == 1) }
        }
    }
    FilterCard("排除词") {
        SearchInput(form.draft.omitted, "多个词用空格或逗号分隔", next = chapter) { value ->
            form.edit { omitted = value }
        }
    }
    FilterCard("最新章节") {
        SearchInput(query.chapterTitle, "章名包含", Modifier.focusRequester(chapter), next = bookId) { value ->
            form.edit { this.query = query.copy(chapterTitle = value) }
        }
    }
    FilterCard("书籍 ID") {
        SearchInput(query.bookId, "输入完整 ID", Modifier.focusRequester(bookId), KeyboardType.Number) { value ->
            form.edit { this.query = query.copy(bookId = value) }
        }
        SearchHint("仅在已查作品中匹配 ID")
    }
}

@Composable
private fun Categories(form: SearchForm, state: AdvancedSearchState, retry: () -> Unit) {
    val query = form.draft.query
    val focus = LocalFocusManager.current
    FilterCard("作品分类") {
        val categories = remember(state.categories, query.category) {
            (state.categories + listOfNotNull(query.category)).distinctBy { it.id }
        }
        SearchOptions(listOf("不限") + categories.map { it.name }, {
            categories.getOrNull(it - 1)?.id == query.category?.id
        }) { index ->
            form.edit { this.query = query.copy(category = categories.getOrNull(index - 1)) }
        }
        if (state.metadataLoading && state.categories.isEmpty()) {
            SearchHint("正在加载分类…")
        } else if (!state.metadataLoading && (state.categories.isEmpty() || state.metadataError != null)) {
            SearchAction("分类或标签加载不完整，重试", retry, color = COUITheme.colorScheme.error)
        }
    }
    ChoiceOptions("作品类型", "小说", "漫画", query.comic) { value ->
        form.edit { this.query = query.copy(comic = value) }
    }
    CardListGroup {
        item {
            ChoiceRow("我的书架", "已在架", "未在架", query.inShelf, firstValue = true) { value ->
                form.edit { this.query = query.copy(inShelf = value) }
            }
        }
        item {
            ChoiceRow("作者类型", "原创作者", "UP主", query.originalAuthor) { value ->
                form.edit { this.query = query.copy(originalAuthor = value) }
            }
        }
    }
    FilterCard("首发来源") {
        val names = remember(state.bookSources) {
            listOf("") + state.bookSources.map(::normalizeBookSource).filter(String::isNotBlank).distinct()
        }
        val source = normalizeBookSource(query.bookSource)
        var manual by remember { mutableStateOf(source !in names) }
        val labels = names.map { it.ifEmpty { "不限" } } + "手动填写"
        SearchOptions(labels, { if (manual) it == names.size else names.getOrNull(it) == source }, columns = 2) { index ->
            focus.clearFocus()
            if (!manual || index != names.size) {
                manual = index == names.size
                form.edit { this.query = query.copy(bookSource = names.getOrNull(index).orEmpty()) }
            }
        }
        if (manual) SearchInput(query.bookSource, "输入完整来源名称") { value ->
            form.edit { this.query = query.copy(bookSource = value) }
        }
    }
}

@Composable
private fun ChoiceOptions(title: String, first: String, second: String, value: Boolean?, set: (Boolean?) -> Unit) {
    FilterCard(title) {
        val selected = when (value) {
            null -> 0
            false -> 1
            true -> 2
        }
        SearchOptions(listOf("不限", first, second), { it == selected }) { index ->
            set(if (index == 0) null else index == 2)
        }
    }
}

@Composable
private fun ChoiceRow(
    title: String,
    first: String,
    second: String,
    current: Boolean?,
    firstValue: Boolean = false,
    onChange: (Boolean?) -> Unit,
) {
    val focus = LocalFocusManager.current
    ModuleChoice(
        title = title,
        items = listOf("不限", first, second),
        selectedIndex = when (current) {
            null -> 0
            firstValue -> 1
            else -> 2
        },
        onExpandedChange = { if (it) focus.clearFocus() },
        onSelectedIndexChange = { onChange(if (it == 0) null else (it == 1) == firstValue) },
    )
}

@Composable
private fun Sort(form: SearchForm) {
    val query = form.draft.query
    val orders = LocalOrder.entries.filterNot { it.byMetric }
    ModuleChoice(
        title = "站内排序",
        items = SearchOrder.entries.map { it.label },
        selectedIndex = query.order.ordinal,
        onSelectedIndexChange = { index ->
            form.edit { this.query = query.copy(order = SearchOrder.entries[index]) }
        },
    )
    FilterCard("已查作品排序") {
        SearchOptions(orders.map { it.label } + "按数值排序", {
            if (it == orders.size) query.localOrder.byMetric else orders[it] == query.localOrder
        }, columns = 2) { index ->
            val order = orders.getOrNull(index) ?: query.localOrder.takeIf { it.byMetric } ?: LocalOrder.METRIC_DESC
            form.edit {
                this.query = query.copy(
                    localOrder = order,
                    sortMetric = if (order.byMetric) query.sortMetric else SearchMetric.CHAPTERS,
                )
            }
        }
    }
    if (query.localOrder.byMetric) {
        ModuleChoice(
            title = "排序指标",
            items = SearchMetric.entries.map { it.label },
            selectedIndex = query.sortMetric.ordinal,
            onSelectedIndexChange = { index ->
                form.edit { this.query = query.copy(sortMetric = SearchMetric.entries[index]) }
            },
        )
        FilterCard("排序方向") {
            SearchSegments(listOf("从高到低", "从低到高"), if (query.localOrder == LocalOrder.METRIC_ASC) 1 else 0) { index ->
                val order = if (index == 0) LocalOrder.METRIC_DESC else LocalOrder.METRIC_ASC
                form.edit { this.query = query.copy(localOrder = order) }
            }
        }
    }
}

@Composable
private fun Filters(form: SearchForm, onDate: (DateEndpoint) -> Unit) {
    val focus = LocalFocusManager.current
    val draft = form.draft
    TabRow(
        tabs = FilterSection.entries.map { it.title },
        selectedTabIndex = draft.section.ordinal,
        onTabSelected = { index ->
            focus.clearFocus()
            form.edit { section = FilterSection.entries[index] }
        },
        colors = TabRowDefaults.underlineColors(selectedContentColor = searchInk(), indicatorColor = searchInk()),
        modifier = Modifier.fillMaxWidth(), height = 40.dp, minWidth = 0.dp, horizontalMargin = 8.dp,
    )
    when (draft.section) {
        FilterSection.BASIC -> Basic(form)
        FilterSection.DATE -> Dates(form, onDate)
        FilterSection.METRIC -> Metrics(form)
    }
}

@Composable
private fun Basic(form: SearchForm) {
    val draft = form.draft
    val query = draft.query
    ChoiceOptions("连载状态", "连载中", "已完结", query.finished) { value ->
        form.edit { this.query = query.copy(finished = value) }
    }
    ChoiceOptions("付费状态", "免费", "VIP", query.paid) { value ->
        form.edit { this.query = query.copy(paid = value) }
    }
    FilterCard("字数范围（万字，含上下限）") {
        val ranges = remember {
            listOf("" to "") + WordBand.entries.map {
                it.min?.inTenThousands().orEmpty() to it.max?.inTenThousands().orEmpty()
            }
        }
        SearchOptions(listOf("不限") + WordBand.entries.map { it.label.replace(" ", "").replace("～", "–") }, {
            ranges[it] == (draft.minimum to draft.maximum)
        }) { index ->
            form.edit {
                minimum = ranges[index].first
                maximum = ranges[index].second
            }
        }
        RangeInputs(draft.minimum, draft.maximum, KeyboardType.Decimal, "最低万字", "最高万字",
            onLow = { value -> form.edit { minimum = value } },
            onHigh = { value -> form.edit { maximum = value } },
        )
        SearchHint("可只填一端，最多四位小数")
    }
}

@Composable
private fun RangeInputs(
    low: String,
    high: String,
    type: KeyboardType,
    lowLabel: String,
    highLabel: String,
    onLow: (String) -> Unit,
    onHigh: (String) -> Unit,
) {
    val upper = remember { FocusRequester() }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SearchInput(low, lowLabel, Modifier.weight(1f), type, next = upper, onChange = onLow)
        SearchHint("至")
        SearchInput(high, highLabel, Modifier.weight(1f).focusRequester(upper), type, onChange = onHigh)
    }
}

@Composable
private fun Metrics(form: SearchForm) {
    val draft = form.draft
    val metric = draft.metric
    val focus = LocalFocusManager.current
    ModuleGroup("章节与热度") {
        ModuleChoice(
            title = "筛选指标",
            items = SearchMetric.entries.map { it.label },
            selectedIndex = metric.ordinal,
            onExpandedChange = { if (it) focus.clearFocus() },
            onSelectedIndexChange = { index -> form.edit { this.metric = SearchMetric.entries[index] } },
        )
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val current = draft.ranges[metric]
            key(metric) {
                RangeInputs(current?.low.orEmpty(), current?.high.orEmpty(), KeyboardType.Number, "最低", "最高",
                    onLow = { value -> form.edit { ranges.getOrPut(metric) { MetricInput() }.low = value } },
                    onHigh = { value -> form.edit { ranges.getOrPut(metric) { MetricInput() }.high = value } },
                )
            }
            SearchHint("可叠加多个条件")
            ChipGroup(animationsEnabled = false) {
                for ((key, bounds) in draft.ranges) {
                    if (bounds.empty) continue
                    TagChoice(key.rangeLabel(bounds.low, bounds.high), TagMode.INCLUDE, {
                        focus.clearFocus()
                        form.edit { ranges.remove(key) }
                    }, remove = true)
                }
            }
        }
    }
}

internal enum class DateEndpoint(val title: String) {
    START("起始日期"), END("结束日期"),
}

@Composable
private fun Dates(form: SearchForm, onDate: (DateEndpoint) -> Unit) {
    val draft = form.draft
    val query = draft.query
    val focus = LocalFocusManager.current
    FilterCard("最近更新") {
        SearchOptions(UpdatePreset.entries.map { it.label }, {
            draft.days.isEmpty() && query.updatedFrom == null && query.updatedTo == null &&
                query.updatePreset == UpdatePreset.entries[it]
        }) { index ->
            form.edit {
                days = ""
                this.query = query.copy(updatePreset = UpdatePreset.entries[index], updatedFrom = null, updatedTo = null)
            }
        }
        SearchInput(draft.days, "天数", keyboardType = KeyboardType.Number) { value ->
            form.edit {
                days = value
                if (value.isNotEmpty()) {
                    this.query = query.copy(updatePreset = UpdatePreset.ANY, updatedFrom = null, updatedTo = null)
                }
            }
        }
        SearchSegments(listOf("天内", "天前及更早"), if (draft.earlier) 1 else 0) { index ->
            form.edit { earlier = index == 1 }
        }
    }
    ModuleGroup("指定日期") {
        CardListGroup {
            for (endpoint in DateEndpoint.entries) {
                item {
                    val start = endpoint == DateEndpoint.START
                    val date = if (start) query.updatedFrom else query.updatedTo
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(endpoint.title, Modifier.weight(1f), style = searchTextStyle())
                        SearchAction(date?.toString() ?: stringResource(R.string.advanced_search_choose), {
                            focus.clearFocus()
                            onDate(endpoint)
                        })
                        if (date != null) {
                            SearchAction(stringResource(R.string.advanced_search_remove), {
                                form.edit {
                                    this.query = if (start) query.copy(updatedFrom = null) else query.copy(updatedTo = null)
                                }
                            }, color = COUITheme.colorScheme.labelSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DateDialog(
    endpoint: DateEndpoint,
    query: AdvancedSearchQuery,
    show: Boolean,
    onDismiss: () -> Unit,
    onDismissFinished: (LocalDate?) -> Unit,
) {
    val date = (if (endpoint == DateEndpoint.START) query.updatedFrom else query.updatedTo)
        ?: LocalDate.now(ZoneId.of("Asia/Shanghai"))
    var value by remember(endpoint) { mutableStateOf(DateValue(date.year, date.monthValue, date.dayOfMonth)) }
    var confirmed by remember(endpoint) { mutableStateOf<LocalDate?>(null) }
    ModuleOverlayDialog(
        show = show,
        title = endpoint.title,
        onDismissRequest = onDismiss,
        onDismissFinished = { onDismissFinished(confirmed) },
        customContent = {
            ModulePickerScope {
                DatePicker(
                    value = value,
                    onValueChange = { value = it },
                    yearLabel = { "${it}年" }, monthLabel = { "${it}月" }, dayLabel = { "${it}日" },
                    fieldOrder = DateFieldOrder.YearMonthDay,
                )
            }
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(
                stringResource(R.string.advanced_search_cancel), enabled = show, onClick = onDismiss,
            ),
            positive = DialogButtonBarAction(stringResource(R.string.advanced_search_done), enabled = show) {
                confirmed = LocalDate.of(value.year, value.month, value.day)
                onDismiss()
            },
        )
    }
}
