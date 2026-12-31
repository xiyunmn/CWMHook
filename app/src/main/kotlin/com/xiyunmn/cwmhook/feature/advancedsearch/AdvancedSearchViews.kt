package com.xiyunmn.cwmhook.feature.advancedsearch

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleInput
import com.xiyunmn.cwmhook.core.compose.moduleInput
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.sp

@Composable
internal fun searchTextStyle(): TextStyle = COUITheme.textStyles.bodyM.copy(
    fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal,
)

@Composable
internal fun searchHintStyle(): TextStyle = COUITheme.textStyles.bodyS.copy(
    fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal,
)

// 每次编辑都替换表单引用，让普通 Kotlin 草稿的可变字段参与重组。
internal class SearchForm(
    val draft: AdvancedSearchDraft,
    val edit: (AdvancedSearchDraft.() -> Unit) -> Unit,
)

@Composable
internal fun searchInk(accent: Color = COUITheme.colorScheme.primary): Color {
    val surface = COUITheme.colorScheme.cardBackground
    return remember(accent, surface) { Color(HostActionUi.accentInk(accent.toArgb(), surface.toArgb())) }
}

private fun AdvancedSearchDraft.hasSelection(group: SearchGroup): Boolean = when (group) {
    SearchGroup.SCOPE -> query.fields.size != 2 || SearchField.DESCRIPTION in query.fields || query.exact ||
        omitted.isNotBlank() || query.chapterTitle.isNotBlank() || query.bookId.isNotBlank()
    SearchGroup.CATEGORY -> query.category != null || query.comic != null || query.inShelf != null ||
        query.originalAuthor != null || query.bookSource.isNotBlank()
    SearchGroup.TAGS -> query.selectedTags.isNotEmpty()
    SearchGroup.FILTER -> query.finished != null || query.paid != null || minimum.isNotBlank() ||
        maximum.isNotBlank() || query.updatePreset != UpdatePreset.ANY || days.isNotBlank() ||
        query.updatedFrom != null || query.updatedTo != null || ranges.values.any { !it.empty }
    SearchGroup.ORDER -> query.order != SearchOrder.DEFAULT || query.localOrder != LocalOrder.RELEVANCE
}

@Composable
internal fun SearchGroups(form: SearchForm, current: SearchGroup?, choose: (SearchGroup) -> Unit) {
    val scheme = COUITheme.colorScheme
    val accent = searchInk()
    Row(Modifier.fillMaxWidth().background(scheme.cardBackground).padding(horizontal = 6.dp)) {
        for (group in SearchGroup.entries) {
            val open = current == group
            val color = if (open || form.draft.hasSelection(group)) accent else scheme.labelSecondary
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Button(
                    onClick = { choose(group) },
                    modifier = Modifier.fillMaxWidth().semantics { selected = open },
                    pressScaleEnabled = false,
                    minWidth = 0.dp, minHeight = 42.dp,
                    insideMargin = PaddingValues(horizontal = 1.dp),
                    colors = ButtonDefaults.buttonColorsTransparent(color = Color.Transparent),
                ) {
                    Text(group.title, style = searchTextStyle(), fontSize = 14.sp, color = color, maxLines = 1)
                    ModuleIcon(
                        if (open) Lucide.drawable.lucide_ic_chevron_up else Lucide.drawable.lucide_ic_chevron_down,
                        Modifier.padding(start = 2.dp).size(14.dp), tint = color,
                    )
                }
                if (open) Spacer(Modifier.align(Alignment.BottomCenter).size(22.dp, 2.dp).background(accent, CircleShape))
            }
        }
    }
}

@Composable
internal fun SearchAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = searchInk(),
) {
    TextButton(
        text, onClick, modifier, enabled = enabled,
        pressScaleEnabled = false,
        minWidth = 0.dp, minHeight = 44.dp,
        insideMargin = PaddingValues(horizontal = 8.dp),
        textStyle = searchTextStyle().copy(fontSize = 15.sp),
        colors = ButtonDefaults.textButtonColorsBorderless(textColor = color),
    )
}

@Composable
internal fun SearchInput(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    next: FocusRequester? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    onSearch: (() -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    TextField(
        value, onChange, modifier.fillMaxWidth().moduleInput()
            .background(COUITheme.colorScheme.container8, RoundedCornerShape(11.dp)),
        backgroundMode = TextFieldMode.None,
        label = label, singleLine = true, showClearButton = trailingIcon == null, trailingIcon = trailingIcon,
        minHeight = ModuleInput.minHeight,
        insideMargin = ModuleInput.boxPadding,
        useLabelAsPlaceholder = true,
        textStyle = ModuleInput.textStyle,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            imeAction = when {
                onSearch != null -> ImeAction.Search
                next != null -> ImeAction.Next
                else -> ImeAction.Done
            },
        ),
        keyboardActions = KeyboardActions(
            onNext = { next?.requestFocus() },
            onDone = { focus.clearFocus() },
            onSearch = {
                focus.clearFocus()
                onSearch?.invoke()
            },
        ),
    )
}

@Composable
internal fun SearchHint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = searchHintStyle(), color = COUITheme.colorScheme.labelSecondary)
}

@Composable
internal fun SearchOptions(
    labels: List<String>,
    isSelected: (Int) -> Boolean,
    columns: Int = 3,
    onChoose: (Int) -> Unit,
) {
    val focus = LocalFocusManager.current
    val scheme = COUITheme.colorScheme
    val ink = searchInk()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minWidth = if (columns == 4) 60.dp else 88.dp
        val available = ((maxWidth + 8.dp) / (minWidth * LocalDensity.current.fontScale + 8.dp)).toInt()
        val perRow = available.coerceIn(1, columns)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (start in labels.indices step perRow) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (index in start until start + perRow) {
                        if (index >= labels.size) {
                            Spacer(Modifier.weight(1f))
                            continue
                        }
                        val active = isSelected(index)
                        TextButton(
                            text = (if (active) "✓ " else "") + labels[index],
                            onClick = {
                                focus.clearFocus()
                                onChoose(index)
                            },
                            modifier = Modifier.weight(1f).semantics { selected = active },
                            pressScaleEnabled = false,
                            minWidth = 0.dp, minHeight = 36.dp, cornerRadius = 11.dp,
                            insideMargin = PaddingValues(horizontal = 3.dp, vertical = 4.dp),
                            textStyle = searchHintStyle(),
                            colors = ButtonDefaults.textButtonColors(
                                color = if (active) scheme.secondary else scheme.container8,
                                textColor = if (active) ink else scheme.labelPrimary,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SearchSegments(labels: List<String>, selected: Int, onChoose: (Int) -> Unit) {
    SearchOptions(labels, { it == selected }, columns = labels.size, onChoose = onChoose)
}

@Composable
internal fun FilterCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Text(title, style = searchHintStyle(), fontWeight = FontWeight.Medium, color = COUITheme.colorScheme.labelPrimary)
        content()
    }
}

@Composable
internal fun TagChoice(
    label: String,
    mode: TagMode?,
    onClick: () -> Unit,
    remove: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val scheme = COUITheme.colorScheme
    val ink = when (mode) {
        TagMode.EXCLUDE -> searchInk(scheme.error)
        TagMode.PREFER -> searchInk(scheme.orange)
        else -> searchInk()
    }
    val description = if (remove) "移除$label" else label
    TextButton(
        text = if (remove) "$label  ×" else label,
        onClick = onClick,
        modifier = modifier.widthIn(max = 224.dp).semantics {
            contentDescription = description
            selected = mode != null
        },
        pressScaleEnabled = false,
        minWidth = 52.dp,
        minHeight = if (remove) 30.dp else 34.dp,
        cornerRadius = 17.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 3.dp),
        textStyle = searchHintStyle(),
        colors = ButtonDefaults.textButtonColors(
            color = when (mode) {
                null -> scheme.container8
                TagMode.INCLUDE -> scheme.secondary
                else -> ink.copy(alpha = 0.12f)
            },
            textColor = if (mode == null) scheme.labelPrimary else ink,
        ),
    )
}

@Composable
internal fun Conditions(
    conditions: List<SearchCondition>,
    onRemove: (SearchCondition) -> Unit,
    onClear: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().background(COUITheme.colorScheme.cardBackground).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (condition in conditions) {
                TagChoice(condition.label, condition.mode, { onRemove(condition) }, remove = true)
            }
        }
        SearchAction(stringResource(R.string.advanced_search_clear), onClear)
    }
}
