package com.xiyunmn.cwmhook.feature.advancedsearch

import android.app.Activity
import android.app.Dialog
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleInput
import com.xiyunmn.cwmhook.core.compose.moduleInput
import com.xiyunmn.cwmhook.core.XposedCompat
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.core.compose.ModuleBackButton
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.bindModuleWindow
import com.xiyunmn.cwmhook.core.compose.moduleComposeView
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.theme.COUITheme

internal class AdvancedSearchWindow(
    private val activity: Activity,
    initial: AdvancedSearchQuery,
    private val onClose: (AdvancedSearchWindow) -> Unit,
) {
    private var closed = false
    private var started = false
    private var pausedRound: Boolean? = null
    private var applied by mutableStateOf(initial.copy(
        includeTags = initial.includeTags.distinctTags(),
        preferredTags = initial.preferredTags.distinctTags(),
        excludeTags = initial.excludeTags.distinctTags(),
    ))
    private var appliedDays = ""
    private var draft = AdvancedSearchDraft(applied)
    private var form by mutableStateOf(SearchForm(draft, ::edit))
    private var keyword by mutableStateOf(keywordValue())
    private var focused by mutableStateOf(false)
    private var panel by mutableStateOf<SearchGroup?>(null)
    private var message by mutableStateOf<String?>(null)
    private var picker by mutableStateOf<DateEndpoint?>(null)
    private var pickerVisible by mutableStateOf(false)
    private var state by mutableStateOf(AdvancedSearchState(query = applied))
    private val session = AdvancedSearchSession(activity, ::update)
    private val main = Handler(Looper.getMainLooper())
    private val root = ModuleSystemBarFrame(activity).apply {
        isFocusableInTouchMode = true
        isClickable = true
    }
    private val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
    private val results = AdvancedSearchResults(activity, session) {
        active() && panel == null && dialog.window?.decorView?.hasWindowFocus() == true &&
            draft.query.keyword.trim() == applied.keyword
    }
    private var skin = HostSkinPalette.from(activity)

    private fun active() = !closed && !activity.isDestroyed && !activity.isFinishing && !XposedCompat.isRetiring()

    fun show() {
        ModuleSystemBarWindows.mark(dialog.window)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener { close() }
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.setContentView(root)
        dialog.bindModuleWindow(activity, previewBack = {
            !focused && picker == null && panel == null && !results.showingPending
        }) { back() }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        bind()
        dialog.show()
        root.requestFocus()
        if (applied == AdvancedSearchQuery()) {
            session.loadMetadata()
            showGroup(SearchGroup.TAGS)
        } else {
            started = true
            session.search(applied)
            session.loadMetadata()
        }
    }

    private fun bind() {
        val content = moduleComposeView(activity) { Page() }
        content.isSaveEnabled = false
        root.addView(content, MATCH_PARENT, MATCH_PARENT)
        dialog.window?.let { root.configure(it, skin.rowBackground, skin.rowBackground) }
    }

    fun refreshTheme() {
        if (!active() || !dialog.isShowing) return
        session.refreshAccount()
        val next = HostSkinPalette.from(activity)
        if (skin == next) return
        skin = next
        cancelPendingSearch()
        pickerVisible = false
        dialog.window?.let { root.configure(it, skin.rowBackground, skin.rowBackground) }
    }

    private fun update(snapshot: AdvancedSearchState) {
        if (!active()) return
        state = snapshot
        results.update(snapshot)
    }

    fun pauseSearch() {
        if (closed) return
        cancelPendingSearch()
        if (state.loading) {
            pausedRound = state.continuous
            session.cancel()
        }
    }

    fun resumeSearch() {
        val continuous = pausedRound ?: return
        pausedRound = null
        if (active() && state.error == null && state.hasMore && state.query == applied) {
            session.loadMore(continuous, resume = true)
        }
    }

    private fun keywordValue() = TextFieldValue(draft.query.keyword, TextRange(draft.query.keyword.length))

    private fun edit(change: AdvancedSearchDraft.() -> Unit) {
        draft.change()
        form = SearchForm(draft, ::edit)
        message = null
    }

    private val searchAfterTyping = Runnable {
        // 只在编辑时排入查询。收起键盘会清焦，已完成的输入仍应执行最后一次防抖查询。
        if (!active() || panel != null || !root.hasWindowFocus() || keyword.composition != null) {
            return@Runnable
        }
        val term = keyword.text.trim()
        if (term == applied.keyword) return@Runnable
        applied = applied.copy(keyword = term)
        started = applied != AdvancedSearchQuery()
        if (started) session.search(applied) else session.clearResults()
    }

    private fun changeKeyword(value: TextFieldValue) {
        val previous = keyword
        keyword = value
        if (previous.text == value.text && previous.composition == value.composition) return
        edit { query = query.copy(keyword = value.text) }
        cancelPendingSearch()
        if (panel == null && focused && value.text.trim() != applied.keyword) {
            if (state.loading) session.cancel()
            if (value.composition == null) main.postDelayed(searchAfterTyping, 480L)
        }
    }

    private fun cancelPendingSearch() {
        main.removeCallbacks(searchAfterTyping)
        results.stopPreload()
    }

    private fun submit() {
        if (!active()) return
        val query = draft.validated { group, error ->
            if (panel != group) showGroup(group)
            form = SearchForm(draft, ::edit)
            message = error
        } ?: return
        search(query)
    }

    private fun restoreDraft() {
        draft = if (appliedDays.isEmpty()) AdvancedSearchDraft(applied)
        else AdvancedSearchDraft(applied.copy(updatedFrom = null, updatedTo = null)).apply {
            days = appliedDays
            earlier = applied.updatedTo != null
        }
        form = SearchForm(draft, ::edit)
        keyword = keywordValue()
    }

    private fun search(query: AdvancedSearchQuery) {
        if (!active()) return
        val reuse = started && query == applied && (panel != null || state.loading) && state.error == null
        cancelPendingSearch()
        hidePanel()
        appliedDays = if (query.updatedFrom != null || query.updatedTo != null) draft.days else ""
        applied = query
        started = true
        restoreDraft()
        session.search(query, reuse = reuse)
    }

    private fun showGroup(group: SearchGroup) {
        if (!active()) return
        cancelPendingSearch()
        if (state.continuous) session.cancel()
        root.requestFocus()
        pickerVisible = false
        message = null
        panel = group
    }

    private fun hidePanel() {
        root.requestFocus()
        pickerVisible = false
        message = null
        panel = null
    }

    private fun cancelPanel() {
        restoreDraft()
        hidePanel()
    }

    private fun back() {
        if (closed) return
        when {
            picker != null -> pickerVisible = false
            panel != null -> cancelPanel()
            results.back() -> Unit
            else -> close()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        dialog.setOnDismissListener(null)
        cancelPendingSearch()
        results.close()
        if (dialog.isShowing) dialog.dismiss()
        root.removeAllViews()
        session.close()
        onClose(this)
    }

    @Composable
    private fun Page() {
        val focus = LocalFocusManager.current
        val group = panel
        val submitQuery = {
            focus.clearFocus()
            submit()
        }
        val scheme = COUITheme.colorScheme
        val title = stringResource(R.string.advanced_search_title)
        BoxWithConstraints(
            Modifier.fillMaxSize().background(scheme.backgroundWithCard).semantics { paneTitle = title },
        ) {
            val compact = maxHeight < 260.dp
            val groups: @Composable () -> Unit = {
                SearchGroups(form, group) { item ->
                    focus.clearFocus()
                    if (item == group) cancelPanel() else showGroup(item)
                }
            }
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().background(scheme.cardBackground)
                        .padding(start = 2.dp, end = 6.dp, top = 4.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ModuleBackButton(::back)
                    TextField(
                        value = keyword,
                        onValueChange = ::changeKeyword,
                        modifier = Modifier.weight(1f).moduleInput().background(scheme.container8, CircleShape).onFocusChanged {
                            focused = it.isFocused
                            if (focused && !started && panel == SearchGroup.TAGS &&
                                draft.tagText.isBlank() && draft.query == applied
                            ) {
                                message = null
                                panel = null
                            }
                        },
                        leadingIcon = {
                            ModuleIcon(
                                Lucide.drawable.lucide_ic_search,
                                Modifier.padding(start = 12.dp, end = 8.dp).size(17.dp),
                                tint = scheme.labelSecondary,
                            )
                        },
                        backgroundMode = TextFieldMode.None,
                        minHeight = ModuleInput.minHeight,
                        insideMargin = ModuleInput.boxPadding,
                        useLabelAsPlaceholder = true,
                        textStyle = ModuleInput.textStyle,
                        label = stringResource(R.string.advanced_search_keyword),
                        singleLine = true,
                        showClearButton = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submitQuery() }),
                    )
                    SearchAction(
                        stringResource(R.string.advanced_search_submit), submitQuery,
                        Modifier.widthIn(min = 50.dp),
                    )
                }
                if (!compact) groups()
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val conditions = remember(applied, appliedDays) { applied.conditions(appliedDays) }
                    val conditionBar: @Composable () -> Unit = {
                        Conditions(conditions, onRemove = {
                            focus.clearFocus()
                            search(it.without.copy(keyword = draft.query.keyword.trim()))
                        }, onClear = {
                            focus.clearFocus()
                            search(AdvancedSearchQuery(keyword = draft.query.keyword.trim()))
                        })
                    }
                    // 筛选面板覆盖列表，编辑草稿期间保留原有的结果、封面和滚动锚点。
                    val listLayer = if (group == null) Modifier else Modifier.clearAndSetSemantics { }
                    Column(listLayer.fillMaxSize()) {
                        if (!compact && conditions.isNotEmpty()) conditionBar()
                        results.Content(
                            Modifier.weight(1f),
                            compactHeader = if (compact) {
                                {
                                    groups()
                                    if (conditions.isNotEmpty()) conditionBar()
                                }
                            } else null,
                        )
                    }
                    if (group != null) {
                        Box(
                            Modifier.matchParentSize().background(scheme.mask.copy(alpha = .24f))
                                .clickable(interactionSource = null, indication = null, onClick = ::cancelPanel),
                        )
                        key(group) {
                            AdvancedSearchFilters(
                                form, group, state, message, session::loadMetadata,
                                onDate = {
                                    if (picker == null) {
                                        picker = it
                                        pickerVisible = true
                                    }
                                },
                                onCancel = ::cancelPanel, onApply = submitQuery,
                                compactHeader = if (compact) groups else null,
                            )
                        }
                    }
                }
            }
            picker?.let { endpoint ->
                DateDialog(endpoint, draft.query, show = pickerVisible, onDismiss = { pickerVisible = false }) { date ->
                    picker = null
                    if (date == null || !active() || panel != SearchGroup.FILTER) return@DateDialog
                    edit {
                        days = ""
                        query = if (endpoint == DateEndpoint.START) {
                            query.copy(updatedFrom = date, updatePreset = UpdatePreset.ANY)
                        } else query.copy(updatedTo = date, updatePreset = UpdatePreset.ANY)
                    }
                }
            }
        }
    }
}
