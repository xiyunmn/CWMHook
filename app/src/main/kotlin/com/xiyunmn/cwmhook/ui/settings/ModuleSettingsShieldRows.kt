package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.bookshield.BookShieldConfig
import com.xiyunmn.cwmhook.config.bookshield.PrefetchBudget
import com.xiyunmn.cwmhook.config.bookshield.RuleKind
import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.core.compose.ModuleActionButton
import com.xiyunmn.cwmhook.core.compose.ModuleChoice
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.ModuleInput
import com.xiyunmn.cwmhook.core.compose.moduleInput
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.core.compose.RowAction
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchInput
import com.xiyunmn.cwmhook.feature.bookshield.ShieldHistory
import com.xiyunmn.cwmhook.feature.bookshield.ShieldRules
import com.xiyunmn.cwmhook.host.advancedsearch.AdvancedSearchHost
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ShieldControls(activity: Activity, config: BookShieldConfig, change: (BookShieldConfig) -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<RuleKind?>(null) }
    var words by remember { mutableStateOf(false) }
    var tags by remember { mutableStateOf(false) }
    val rulesScroll = rememberScrollState()
    val areasScroll = rememberLazyListState()
    val historyScroll = rememberLazyListState()
    SegmentButton(
        items = listOf("规则", "生效位置", "近期记录"), selectedIndex = tab, onSelectedIndexChange = { tab = it },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
    when (tab) {
        0 -> Column(Modifier.fillMaxWidth().verticalScroll(rulesScroll)) {
            ModuleGroup {
                CardListGroup {
                    item {
                        SettingsSwitchRow(config.quick, { change(config.copy(quick = it)) },
                            stringResource(R.string.shield_quick), summary = stringResource(R.string.shield_quick_hint))
                    }
                    item {
                        ModuleChoice(
                            title = stringResource(R.string.shield_budget),
                            summary = stringResource(R.string.shield_budget_hint),
                            items = listOf(
                                stringResource(R.string.shield_budget_low),
                                stringResource(R.string.shield_budget_balanced),
                                stringResource(R.string.shield_budget_high),
                            ),
                            selectedIndex = config.prefetch.ordinal,
                            onSelectedIndexChange = { change(config.copy(prefetch = PrefetchBudget.entries[it])) },
                        )
                    }
                }
            }
            ModuleGroup(stringResource(R.string.shield_identity)) {
                CardListGroup {
                    for (kind in listOf(RuleKind.ID, RuleKind.AUTHOR, RuleKind.TITLE, RuleKind.KEYWORD)) item {
                        RuleRow(kind, config) { editing = kind }
                    }
                }
            }
            ModuleGroup(stringResource(R.string.shield_attributes)) {
                CardListGroup {
                    item {
                        RuleRow(RuleKind.CATEGORY, config) { editing = RuleKind.CATEGORY }
                    }
                    item {
                        ShieldTagsRow(config) { tags = true }
                    }
                    item {
                        val limits = listOfNotNull(config.low?.let { "≤ $it 字" }, config.high?.let { "≥ $it 字" })
                        BasicComponent(title = "小说字数", insideMargin = settingsRowInsets,
                            summary = limits.joinToString(" 或 ").ifEmpty { "仅匹配有明确字数的小说" },
                            onClick = { words = true })
                    }
                }
            }
        }
        1 -> LazyColumn(Modifier.fillMaxWidth(), state = areasScroll) {
            val groups = listOf("推荐" to ShieldArea.entries.takeWhile { it < ShieldArea.CATEGORY },
                "浏览" to ShieldArea.entries.filter { it >= ShieldArea.CATEGORY && it < ShieldArea.SEARCH },
                "主动搜索" to ShieldArea.entries.filter { it >= ShieldArea.SEARCH })
            for ((label, areas) in groups) item {
                ModuleGroup(label) {
                    CardListGroup {
                        for (area in areas) item {
                            SettingsSwitchRow(area in config.areas, { selected ->
                                change(config.copy(areas = if (selected) config.areas + area else config.areas - area))
                            }, area.title, titleTag = when (area) {
                                ShieldArea.STORE -> { -> StoreLoadingWarning() }
                                ShieldArea.ADVANCED -> { -> ModuleFeatureTag() }
                                else -> null
                            })
                        }
                    }
                }
            }
        }
        2 -> {
            var stats by remember { mutableStateOf(ShieldHistory.snapshot()) }
            var selected by remember { mutableStateOf<ShieldHistory.Entry?>(null) }
            LazyColumn(Modifier.fillMaxWidth(), state = historyScroll) {
                item {
                    ModuleGroup {
                        BasicComponent(
                            title = "本次已隐藏 ${stats.hidden} 次",
                            summary = "整批保护 ${stats.protectedPages} 次 · 信息不足 ${stats.missing} 次",
                            endActions = {
                                IconButton(onClick = { stats = ShieldHistory.snapshot() }, material = false) {
                                    ModuleIcon(Lucide.drawable.lucide_ic_refresh_cw, Modifier.size(20.dp), "刷新记录")
                                }
                            },
                        )
                    }
                }
                if (stats.entries.isEmpty()) item { Caption("本次运行还没有屏蔽记录") }
                items(stats.entries) { entry ->
                    val book = entry.hit.book
                    ModuleGroup {
                        BasicComponent(
                            title = book.title.ifBlank { "书号 ${book.id}" },
                            summary = "${entry.area.title} · ${entry.hit.reason.label}",
                            onClick = { selected = entry },
                        )
                    }
                }
            }
            selected?.let { entry ->
                val book = entry.hit.book
                val reason = entry.hit.reason
                val next = remember(config, entry) { config.remove(reason) }
                val remaining = remember(next, book) { ShieldRules(next).match(book) }
                var open by remember(entry) { mutableStateOf(true) }
                ModuleOverlayDialog(
                    show = open, title = book.title.ifBlank { "书号 ${book.id}" },
                    summary = buildString {
                        append(listOf(book.author, book.id).filter(String::isNotEmpty).joinToString(" · "))
                        append("\n命中规则　").append(reason.label)
                        if (next == config) append("\n这条规则已移除")
                        if (remaining != null) append("\n仍会命中　").append(remaining.label)
                    },
                    onDismissRequest = { open = false }, onDismissFinished = { selected = null },
                ) {
                    DialogButtonBar(
                        positive = null,
                        negative = DialogButtonBarAction("关闭") { open = false },
                        neutral = if (next == config) null else DialogButtonBarAction("移除这条规则") {
                            change(next)
                            open = false
                        },
                    )
                }
            }
        }
    }
    editing?.let { kind ->
        RuleEditor(activity, kind, config, { editing = null }, change)
    }
    if (words) WordLimits(config, { words = false }, change)
    if (tags) ShieldTagPicker(activity, config, { tags = false }, change)
}

@Composable
private fun StoreLoadingWarning() {
    val warning = COUITheme.colorScheme.orange
    TagView(
        text = stringResource(R.string.shield_store_warning),
        shape = RoundedCornerShape(6.dp),
        colors = TagViewDefaults.tagViewColors(containerColor = warning.copy(alpha = 0.12f), contentColor = warning),
        strokeWidth = 0.dp, textSize = 11.dp,
        insideMargin = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun RuleRow(kind: RuleKind, config: BookShieldConfig, edit: () -> Unit) {
    val hint = when (kind) {
        RuleKind.ID -> "仅屏蔽指定书号"
        RuleKind.AUTHOR -> "完整匹配，同名作者一并生效"
        RuleKind.TITLE -> "匹配所有同名作品"
        RuleKind.KEYWORD -> "书名包含任一关键词"
        RuleKind.CATEGORY -> "按分类编号匹配"
        else -> null
    }
    BasicComponent(title = kind.title, summary = hint, onClick = edit, insideMargin = settingsRowInsets,
        endActions = {
            Text(if (config[kind].isEmpty()) "添加" else "${config[kind].size} 条",
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.primaryText)
        })
}

@Composable
private fun Caption(message: String) {
    Text(message, Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
        color = COUITheme.colorScheme.labelSecondary, style = COUITheme.textStyles.bodyS)
}

@Composable
internal fun ShieldEditorHeader(title: String, canClear: Boolean, onClear: () -> Unit) {
    val colors = COUITheme.colorScheme
    val ink = if (canClear) colors.error else colors.labelTertiary
    Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        Text(
            title, Modifier.padding(horizontal = 72.dp),
            style = COUITheme.textStyles.headlineS, fontWeight = FontWeight.SemiBold,
            color = colors.labelPrimary,
        )
        Button(
            onClick = onClear, enabled = canClear,
            modifier = Modifier.align(Alignment.CenterEnd).cancelMovedTaps(),
            minWidth = 0.dp, minHeight = 48.dp,
            insideMargin = PaddingValues(horizontal = 8.dp),
            colors = ButtonDefaults.buttonColors(
                color = Color.Transparent, disabledColor = Color.Transparent,
                contentColor = ink, disabledContentColor = ink,
            ),
        ) {
            ModuleIcon(RowAction.DELETE.icon, Modifier.size(17.dp), tint = ink)
            Text(stringResource(R.string.shield_clear), Modifier.padding(start = 4.dp),
                color = ink, style = COUITheme.textStyles.bodyS)
        }
    }
}

@Composable
internal fun ShieldSearchField(query: String, label: String, change: (String) -> Unit) {
    SearchInput(
        query, label, modifier = Modifier.padding(horizontal = 18.dp),
        trailingIcon = {
            IconButton(
                modifier = Modifier.size(40.dp).cancelMovedTaps(),
                enabled = query.isNotEmpty(), material = false, onClick = { change("") },
            ) {
                ModuleIcon(
                    Lucide.drawable.lucide_ic_x, Modifier.size(18.dp),
                    description = stringResource(R.string.shield_clear_query),
                    tint = if (query.isEmpty()) COUITheme.colorScheme.labelTertiary else COUITheme.colorScheme.labelSecondary,
                )
            }
        },
        onChange = change,
    )
}

@Composable
private fun RuleInput(
    value: String,
    label: String,
    multi: Boolean = false,
    change: (String) -> Unit,
) {
    TextField(
        value = value, onValueChange = change,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp).moduleInput(),
        label = label, singleLine = !multi, maxLines = if (multi) 5 else 1, minLines = if (multi) 2 else 1,
        showClearButton = true, useLabelAsPlaceholder = true, backgroundMode = TextFieldMode.Rectangle,
        minHeight = ModuleInput.minHeight, insideMargin = ModuleInput.boxPadding, textStyle = ModuleInput.textStyle,
    )
}

@Composable
private fun RuleEditor(
    activity: Activity,
    kind: RuleKind,
    original: BookShieldConfig,
    dismiss: () -> Unit,
    apply: (BookShieldConfig) -> Unit,
) {
    var open by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var values by remember { mutableStateOf(original[kind]) }
    val category = kind == RuleKind.CATEGORY
    var catalog by remember { mutableStateOf<Map<String, String>?>(null) }
    if (category) LaunchedEffect(activity) {
        catalog = withContext(Dispatchers.Default) {
            runCatching { AdvancedSearchHost.categories(activity.classLoader).associate { it.id to it.name } }
                .getOrDefault(emptyMap())
        }
    }
    val names = remember(catalog) { original.categoryNames + catalog.orEmpty() }
    // 选择时只更新勾选状态，保留宿主分类顺序和已失效分类的移除入口。
    val categories = remember(catalog) { catalog.orEmpty().keys + original[RuleKind.CATEGORY] }
    val lines = remember(text) { text.lineSequence().filter { it.isNotBlank() }.toList() }
    val additions = remember(lines, values) {
        lines.mapNotNullTo(linkedSetOf()) { BookShieldConfig.parse(kind, it) } - values
    }
    val displayed = if (category) {
        remember(catalog) { if (catalog == null) emptyList() else categories.toList() }
    } else remember(query, values) {
        values.filter { it.contains(query, ignoreCase = true) }
    }
    val deleted = remember(values, additions) { (original[kind] - values - additions).size }
    val inserted = remember(values, additions) { (values + additions - original[kind]).size }
    val showRules = category || original[kind].isNotEmpty()
    ModuleOverlayDialog(
        show = open, title = kind.title.takeUnless { showRules }, onDismissRequest = { open = false }, onDismissFinished = dismiss,
        customContent = {
            Column(Modifier.fillMaxWidth()) {
                if (showRules) {
                    ShieldEditorHeader(kind.title, values.isNotEmpty()) { values = emptySet() }
                }
                if (!category || catalog?.isEmpty() == true) {
                    RuleInput(text, if (category) "输入分类编号，每行一个" else "新增或批量粘贴，每行一条",
                        multi = true) { text = it }
                    if (lines.isNotEmpty() || deleted > 0) {
                        Caption("新增 $inserted · 移除 $deleted · 跳过 ${lines.size - additions.size} 条重复或无效输入")
                    }
                }
                if (!category && showRules) {
                    Spacer(Modifier.height(4.dp))
                    ShieldSearchField(query, "查找${kind.title}") { query = it }
                }
                if (showRules) {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = if (category) 384.dp else 192.dp)) {
                        if (category && catalog == null) {
                            item {
                                Box(Modifier.fillMaxWidth().height(192.dp), contentAlignment = Alignment.Center) {
                                    InfiniteProgressIndicator(size = 20.dp)
                                }
                            }
                        }
                        items(displayed, key = { it }) { value ->
                            BasicComponent(
                                title = if (category) names[value] ?: "分类 $value" else value,
                                insideMargin = settingsRowInsets,
                                onClick = if (category) ({
                                    values = if (value in values) values - value else values + value
                                }) else null,
                                endActions = {
                                    if (category) {
                                        if (value in values) SettingsCheck()
                                    } else {
                                        ModuleActionButton("移除$value", RowAction.DELETE) { values = values - value }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction("取消") { open = false },
            positive = DialogButtonBarAction("确定", recommended = true) {
                val edited = if (category) original.copy(categoryNames = names) else original
                apply(edited.replacing(kind, values + additions))
                open = false
            },
        )
    }
}

@Composable
private fun WordLimits(config: BookShieldConfig, dismiss: () -> Unit, apply: (BookShieldConfig) -> Unit) {
    var open by remember { mutableStateOf(true) }
    var low by remember { mutableStateOf(config.low?.toString().orEmpty()) }
    var high by remember { mutableStateOf(config.high?.toString().orEmpty()) }
    val lower = low.toLongOrNull()
    val upper = high.toLongOrNull()
    val valid = (low.isBlank() || lower != null && lower > 0) &&
        (high.isBlank() || upper != null && upper > 0) && (lower == null || upper == null || lower < upper)
    ModuleOverlayDialog(
        show = open, title = "小说字数", onDismissRequest = { open = false }, onDismissFinished = dismiss,
        customContent = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Caption("按实际字数填写，留空表示不限。")
                RuleInput(low, "屏蔽字数小于或等于") { low = it.trim() }
                RuleInput(high, "屏蔽字数大于或等于") { high = it.trim() }
                if (!valid) Caption("请填写正整数，下限须小于上限。")
            }
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction("取消") { open = false },
            positive = DialogButtonBarAction("确定", enabled = valid, recommended = true) {
                apply(config.copy(low = lower, high = upper))
                open = false
            },
        )
    }
}
