package com.xiyunmn.cwmhook.feature.listening.voice

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.ModuleHeader
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.TabRow
import io.github.suqi8.coui.kmp.basic.TabRowDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.TopAppBarSearchBar
import io.github.suqi8.coui.kmp.basic.cardListPositionOf
import io.github.suqi8.coui.kmp.basic.rememberTopAppBarSearchState
import io.github.suqi8.coui.kmp.basic.topAppBarSearchContent
import io.github.suqi8.coui.kmp.basic.topAppBarSearchResults
import io.github.suqi8.coui.kmp.squircle.squircleClip
import io.github.suqi8.coui.kmp.theme.COUITheme

internal enum class VoiceGroup(val label: Int) {
    ALL(R.string.listening_voice_all), FAVORITES(R.string.listening_voice_favorite), RECENT(R.string.listening_voice_recent),
}

/** 跨 Activity 只保留导航和列表锚点，编辑表单和朗读源内容由原窗口持有。 */
internal data class VoiceLibraryState(
    val group: VoiceGroup,
    val filter: String,
    val query: String,
    val searching: Boolean,
    val managingSources: Boolean,
    val anchor: String?,
    val offset: Int,
)

/** 快选直接应用，全屏库把当前音色、待选音色和试听状态独立呈现。 */
internal class VoicePicker(private val manager: VoiceManager, restore: VoiceLibraryState?) {
    private val window = manager.window
    private val full = manager.full
    private data class Page(
        val group: VoiceGroup,
        val voices: List<ListeningVoice> = emptyList(),
        val message: String = "",
        val problem: String? = null,
        val canLoadMore: Boolean = false,
    )

    private var loading by mutableStateOf(manager.management)
    private var library by mutableStateOf(Page(manager.group))
    private var results by mutableStateOf(Page(manager.group))
    // 快选面板在全屏库打开时会卸载，滚动位置随本次选择会话保留。
    private var groupStates by mutableStateOf(newGroupStates())
    private var filterKey = manager.filter
    private var resultsReset by mutableIntStateOf(0)
    private var searching by mutableStateOf(restore?.searching == true)
    private var visibleList: LazyListState? = null
    private var positionToRestore = restore?.takeIf { it.anchor != null }
    private var focusRequest by mutableIntStateOf(0)

    init {
        window.content { if (full) Library() else QuickPick() }
        window.canPreviewBack = { !searching && !manager.saving }
        window.onBack = {
            if (searching) {
                closeSearch()
                true
            } else false
        }
    }

    fun capture(managingSources: Boolean): VoiceLibraryState {
        val list = visibleList
        val first = list?.layoutInfo?.visibleItemsInfo?.firstOrNull { it.index == list.firstVisibleItemIndex }
        return VoiceLibraryState(
            manager.group, manager.filter, manager.query, searching, managingSources,
            first?.key as? String, list?.firstVisibleItemScrollOffset ?: 0,
        )
    }

    fun previousRows(reset: Boolean): List<ListeningVoice> {
        val previous = if (searching) results else library
        return if (!reset && previous.group == VoiceGroup.ALL) previous.voices else emptyList()
    }

    fun render(rows: List<ListeningVoice>, reset: Boolean) {
        loading = false
        if (reset || filterKey != manager.filter) positionToRestore = null
        val page = Page(manager.group, rows, manager.footer(rows.isEmpty()), manager.problem, manager.canLoadMore)
        if (searching) {
            results = page
            if (reset) resultsReset++
        } else {
            if (filterKey != manager.filter || reset && library.group == page.group) {
                filterKey = manager.filter
                groupStates = newGroupStates()
            }
            library = page
        }
    }

    fun leaveSearch() {
        searching = false
        focusRequest++
    }

    private fun openSearch() {
        if (searching) return
        results = library
        resultsReset++
        searching = true
    }

    private fun closeSearch() {
        if (!searching) return
        leaveSearch()
        manager.search("", immediate = true, reset = false)
    }

    @Composable
    private fun QuickPick() {
        val available = window.activity.resources.displayMetrics.run { (heightPixels / density).dp }
        val height = if (available < 440.dp) available * .88f else minOf(available * .68f, 580.dp)
        Column(Modifier.fillMaxWidth().heightIn(max = height)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.listening_voice_quick),
                    Modifier.weight(1f),
                    style = COUITheme.textStyles.headlineS,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                VoiceHeaderButton(
                    R.string.listening_voice_library, Lucide.drawable.lucide_ic_library,
                    enabled = !manager.saving, onClick = manager::expand,
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Groups(Modifier.weight(1f))
                ScopeMenu()
            }
            GroupList(Modifier.weight(1f, fill = false), showCurrent = true)
        }
    }

    @Composable
    private fun ScopeMenu() {
        val ink = COUITheme.colorScheme.labelPrimary
        val book = stringResource(R.string.listening_voice_scope_book)
        val default = stringResource(R.string.listening_voice_scope_default)
        VoiceMenu(manager, window, items = {
            buildList {
                add(DropdownItem(book, selected = manager.local, onClick = { manager.selectScope(true) }))
                add(DropdownItem(
                    default, summary = stringResource(R.string.listening_voice_default_summary),
                    selected = !manager.local, onClick = { manager.selectScope(false) },
                ))
                if (manager.local && !manager.follows) {
                    add(DropdownItem(stringResource(R.string.listening_voice_restore), onClick = manager::inheritance))
                }
            }
        }) { open ->
            Button(
                onClick = open,
                enabled = !manager.saving,
                minWidth = 0.dp,
                minHeight = 44.dp,
                insideMargin = PaddingValues(horizontal = 6.dp),
                pressScaleEnabled = false,
                colors = ButtonDefaults.buttonColorsTransparent(color = Color.Transparent),
            ) {
                Text(if (manager.local) book else default, color = ink, style = COUITheme.textStyles.bodyM, maxLines = 1)
                ModuleIcon(Lucide.drawable.lucide_ic_chevron_down, Modifier.padding(start = 4.dp).size(16.dp), tint = ink)
            }
        }
    }

    @Composable
    private fun VoiceItem(
        voice: ListeningVoice,
        modifier: Modifier,
        onClick: () -> Unit,
        trailing: @Composable RowScope.() -> Unit,
        picked: Boolean = false,
        index: Int = 0,
        count: Int = 1,
        clickLabel: String? = null,
        content: @Composable () -> Unit,
    ) {
        Row(
            modifier.fillMaxWidth().background(COUITheme.colorScheme.cardBackground)
                .cancelMovedTaps().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PreviewIcon(voice)
            BasicComponent(
                modifier = Modifier.weight(1f),
                cardListPosition = cardListPositionOf(index, count),
                selected = picked,
                enabled = !manager.saving,
                insideMargin = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                onClickLabel = clickLabel,
                onClick = onClick,
            ) { content() }
            trailing()
        }
    }

    @Composable
    private fun Library() {
        if (loading) {
            ModuleHeader(stringResource(R.string.listening_voice_library), onBack = window::close)
            return
        }
        val search = rememberTopAppBarSearchState(searching)
        val resultList = rememberLazyListState()
        val focus = LocalFocusManager.current
        LaunchedEffect(resultsReset) { if (resultsReset != 0) resultList.scrollToItem(0) }
        LaunchedEffect(focusRequest) { if (focusRequest > 0) focus.clearFocus(force = true) }
        Column(Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = !searching,
                enter = expandVertically(tween(180)) + fadeIn(tween(150)),
                exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
            ) {
                ModuleHeader(
                    title = stringResource(R.string.listening_voice_library),
                    onBack = window::close,
                    modifier = Modifier.topAppBarSearchContent(search),
                ) {
                    VoiceHeaderButton(
                        R.string.listening_voice_manage_sources,
                        Lucide.drawable.lucide_ic_sliders_horizontal,
                        enabled = !manager.saving, onClick = manager::manage,
                    )
                }
            }
            TopAppBarSearchBar(
                query = manager.query,
                onQueryChange = { manager.search(it) },
                expanded = searching,
                onExpandedChange = { if (it) openSearch() else closeSearch() },
                cancelText = stringResource(R.string.listening_voice_cancel),
                onSearch = { manager.search(it, immediate = true); focus.clearFocus() },
                label = stringResource(
                    if (manager.filter.isEmpty()) R.string.listening_voice_search_all
                    else R.string.listening_voice_search_source,
                ),
            )
            Box(Modifier.weight(1f)) {
                if (search.isContentVisible) {
                    Column(Modifier.fillMaxSize().topAppBarSearchContent(search)) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Groups(Modifier.weight(1f))
                            SourceFilter()
                        }
                        GroupList(Modifier.weight(1f), showCurrent = false)
                    }
                }
                if (search.isResultsVisible) {
                    VoiceList(results, resultList, Modifier.fillMaxSize().topAppBarSearchResults(search))
                }
            }
            AnimatedVisibility(
                visible = manager.pending || manager.saving,
                enter = expandVertically(tween(180)) + fadeIn(tween(150)),
                exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
            ) { Selection() }
        }
    }

    @Composable
    private fun Groups(modifier: Modifier) {
        val groups = VoiceGroup.entries.filter { full || it != VoiceGroup.ALL }
        TabRow(
            tabs = groups.map {
                if (it == VoiceGroup.RECENT && manager.showQuickDefaults) stringResource(R.string.listening_voice_available)
                else stringResource(it.label)
            },
            selectedTabIndex = groups.indexOf(manager.group).coerceAtLeast(0),
            colors = TabRowDefaults.underlineColors(
                selectedContentColor = COUITheme.colorScheme.primaryText,
                indicatorColor = COUITheme.colorScheme.primaryText,
            ),
            onTabSelected = { manager.group(groups[it]) },
            modifier = modifier.fillMaxWidth(),
            enabled = !manager.saving,
            height = 44.dp,
            horizontalMargin = 0.dp,
            itemSpacing = 4.dp,
            minWidth = 0.dp,
        )
    }

    @Composable
    private fun SourceFilter() {
        val label = manager.sourceLabel
        val colors = COUITheme.colorScheme
        val tint = if (manager.filter.isEmpty() && !colors.isDark) colors.labelSecondary else colors.primaryText
        VoiceMenu(manager, window, items = { manager.sourceMenuItems() }) { open ->
            Button(
                onClick = open,
                enabled = !manager.saving,
                modifier = Modifier.widthIn(max = 108.dp),
                minWidth = 0.dp,
                minHeight = 44.dp,
                insideMargin = PaddingValues(horizontal = 4.dp),
                pressScaleEnabled = false,
                colors = ButtonDefaults.buttonColorsTransparent(color = Color.Transparent),
            ) {
                Text(
                    text = label,
                    modifier = Modifier.weight(1f, fill = false),
                    color = tint,
                    style = COUITheme.textStyles.bodyM,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                ModuleIcon(
                    Lucide.drawable.lucide_ic_chevrons_up_down,
                    modifier = Modifier.size(16.dp),
                    description = stringResource(R.string.listening_voice_filter, label),
                    tint = tint,
                )
            }
        }
    }

    private fun newGroupStates() = VoiceGroup.entries.associateWith { LazyListState() }

    @Composable
    private fun GroupList(modifier: Modifier, showCurrent: Boolean) {
        val page = library
        VoiceList(page, groupStates.getValue(page.group), modifier.fillMaxWidth(), showCurrent)
    }

    @Composable
    private fun VoiceList(page: Page, state: LazyListState, modifier: Modifier, showCurrent: Boolean = false) {
        val (_, voices, message, problem, canLoadMore) = page
        val focus = LocalFocusManager.current
        SideEffect { visibleList = state }
        val previous = positionToRestore
        if (previous != null) LaunchedEffect(state, voices) {
            val index = voices.indexOfFirst { it.id == previous.anchor }
            if (index >= 0) {
                positionToRestore = null
                state.scrollToItem(index + if (problem == null) 0 else 1, previous.offset)
            }
        }
        LaunchedEffect(state) {
            snapshotFlow { state.isScrollInProgress }.collect {
                if (it) {
                    positionToRestore = null
                    focus.clearFocus()
                }
            }
        }
        LaunchedEffect(state, canLoadMore) {
            if (canLoadMore) snapshotFlow {
                val layout = state.layoutInfo
                state.isScrollInProgress && (state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 0) &&
                    (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 4
            }.collect { if (it) manager.more() }
        }
        LazyColumn(
            state = state,
            modifier = modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            val firstVoice = if (showCurrent) 1 else 0
            if (showCurrent) item(key = "current") {
                VoiceRow(manager.current, 0, voices.size + 1)
            }
            problem?.let { issue ->
                item(key = "problem") {
                    BasicComponent(title = issue, modifier = Modifier.squircleClip(CardDefaults.CornerRadius), onClick = manager::statusAction)
                }
            }
            itemsIndexed(voices, key = { _, voice -> voice.id }) { index, voice ->
                VoiceRow(voice, index + firstVoice, voices.size + firstVoice)
            }
            if (message.isNotEmpty() && (problem == null || voices.isNotEmpty() || canLoadMore)) item(key = "footer") {
                if (canLoadMore) SheetLink(message, manager::more, Modifier.fillMaxWidth())
                else if (voices.isEmpty() && manager.activeProfile != null && manager.query.isEmpty() &&
                    page.group == VoiceGroup.ALL
                ) {
                    BasicComponent(title = message, modifier = Modifier.squircleClip(CardDefaults.CornerRadius), onClick = manager::addTone)
                }
                else Text(
                    message,
                    Modifier.padding(16.dp),
                    color = COUITheme.colorScheme.labelSecondary,
                    style = COUITheme.textStyles.bodyM,
                )
            }
        }
    }

    @Composable
    private fun VoiceRow(voice: ListeningVoice, index: Int, count: Int) {
        val starred = voice.id in manager.starIds
        val current = voice.id == manager.current.id && voice.revision == manager.current.revision
        val picked = full && manager.pending && voice.id == manager.selected.id &&
            voice.revision == manager.selected.revision
        val status = when {
            manager.audition == voice.id -> stringResource(R.string.listening_voice_auditioning)
            picked -> stringResource(R.string.listening_voice_selected)
            current && manager.usingTemporaryVoice -> stringResource(R.string.listening_voice_temporary)
            current && !full && manager.follows -> stringResource(R.string.listening_voice_scope_follows)
            current && !full && manager.local -> stringResource(R.string.listening_voice_scope_custom)
            current -> stringResource(R.string.listening_voice_in_use)
            else -> null
        }
        val top = if (index == 0) CardDefaults.CornerRadius else 0.dp
        val bottom = if (index == count - 1) CardDefaults.CornerRadius else 0.dp
        val mask = if (top == 0.dp && bottom == 0.dp) Modifier else Modifier.squircleClip(top, top, bottom, bottom)
        val colors = COUITheme.colorScheme
        VoiceItem(
            voice = voice,
            modifier = mask,
            index = index,
            count = count,
            picked = picked,
            clickLabel = when {
                full -> stringResource(R.string.listening_voice_select_tone)
                manager.local -> stringResource(R.string.listening_voice_apply_book)
                else -> stringResource(R.string.listening_voice_apply_default)
            },
            onClick = {
                if (searching) focusRequest++
                manager.pick(voice)
            },
            trailing = {
                val label = if (starred) stringResource(R.string.listening_voice_unfavorite)
                else stringResource(R.string.listening_voice_favorite)
                IconButton(
                    onClick = { manager.favorite(voice) },
                    modifier = Modifier.size(48.dp),
                    enabled = !manager.saving,
                    material = false,
                ) {
                    ModuleIcon(
                        if (starred) R.drawable.ic_star_filled else Lucide.drawable.lucide_ic_star,
                        modifier = Modifier.size(20.dp),
                        description = label + voice.label,
                        tint = if (starred) colors.primaryText else colors.labelSecondary,
                    )
                }
                if (full) {
                    VoiceMenu(manager, window, items = { manager.toneMenuItems(voice) }) { open ->
                        IconButton(
                            onClick = open,
                            modifier = Modifier.size(48.dp),
                            enabled = !manager.saving,
                            material = false,
                        ) {
                            ModuleIcon(
                                Lucide.drawable.lucide_ic_ellipsis,
                                modifier = Modifier.size(21.dp),
                                description = stringResource(R.string.listening_voice_manage_tone, voice.label),
                                tint = colors.labelSecondary,
                            )
                        }
                    }
                }
            },
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    voice.label,
                    modifier = Modifier.weight(1f, fill = false),
                    style = COUITheme.textStyles.bodyL,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    color = if (picked || current) colors.primaryText else colors.labelPrimary,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                )
                GenderMark(voice.displayGender)
                if (picked || current && !manager.pending) {
                    ModuleIcon(
                        Lucide.drawable.lucide_ic_check,
                        modifier = Modifier.size(17.dp),
                        tint = colors.primaryText,
                    )
                }
            }
            val detail = listOfNotNull(status, manager.origin(voice), voice.language.ifBlank { null })
            Text(
                detail.joinToString(" · "),
                style = COUITheme.textStyles.bodyS,
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                color = colors.labelSecondary,
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
            )
        }
    }

    @Composable
    private fun PreviewIcon(voice: ListeningVoice) {
        val playing = manager.audition == voice.id
        val label = when {
            playing -> stringResource(R.string.listening_voice_stop_preview)
            voice.sampleUrl != null -> stringResource(R.string.listening_voice_sample)
            else -> stringResource(R.string.listening_voice_preview)
        }
        IconButton(
            onClick = { manager.preview(voice) },
            modifier = Modifier.size(48.dp).semantics { contentDescription = label + voice.label },
            material = false,
        ) {
            val colors = COUITheme.colorScheme
            if (playing) {
                ModuleIcon(Lucide.drawable.lucide_ic_square, Modifier.size(21.dp), tint = colors.primaryText)
            } else {
                Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                    manager.SourceIcon(voice.sourceId)
                    ModuleIcon(
                        Lucide.drawable.lucide_ic_play,
                        Modifier.align(Alignment.BottomEnd).size(15.dp)
                            .background(colors.cardBackground, CircleShape).padding(2.dp),
                        tint = colors.labelSecondary,
                    )
                }
            }
        }
    }

    @Composable
    private fun Selection() {
        val picked = manager.selected
        val action = when {
            manager.saving -> stringResource(R.string.listening_voice_saving)
            manager.needsConfirmation && picked.id == manager.current.id && !manager.follows ->
                stringResource(R.string.listening_voice_confirm)
            manager.local -> stringResource(R.string.listening_voice_apply_book)
            else -> stringResource(R.string.listening_voice_apply_default)
        }
        Row(
            Modifier.fillMaxWidth().background(COUITheme.colorScheme.cardBackground)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                picked.label,
                modifier = Modifier.weight(1f),
                style = COUITheme.textStyles.bodyM,
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal,
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
            )
            GenderMark(picked.displayGender)
            SheetLink(
                stringResource(R.string.listening_voice_cancel),
                manager::clearChoice,
                enabled = !manager.saving,
            )
            TextButton(
                text = action,
                onClick = manager::applyChoice,
                enabled = !manager.saving,
                pressScaleEnabled = false,
                colors = ButtonDefaults.textButtonColorsPrimary(),
                minWidth = 0.dp,
                insideMargin = PaddingValues(horizontal = 12.dp),
                textStyle = COUITheme.textStyles.buttonM,
            )
        }
    }
}
