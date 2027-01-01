package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.widget.ImageView
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.rememberRowDrag
import com.xiyunmn.cwmhook.core.compose.sortableRow
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchAction
import com.xiyunmn.cwmhook.feature.advancedsearch.SearchInput
import com.xiyunmn.cwmhook.feature.readtime.ManualBookCatalog
import com.xiyunmn.cwmhook.feature.readtime.ManualNovel
import com.xiyunmn.cwmhook.feature.readtime.ReadTimeSnapshot
import com.xiyunmn.cwmhook.feature.readtime.ReportLibrary
import com.xiyunmn.cwmhook.host.bookshelf.ShelfCoverLoader
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.squircle.squircleClip
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException

@Composable
internal fun ManualNovel.name() = title.ifBlank { stringResource(R.string.read_time_book_id, id) }

@Composable
internal fun BookInfo(
    activity: Activity,
    covers: ShelfCoverLoader,
    book: ManualNovel,
    modifier: Modifier = Modifier,
    detailed: Boolean = false,
) {
    val colors = COUITheme.colorScheme
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val size = if (detailed) Modifier.size(42.dp, 58.dp) else Modifier.size(35.dp, 49.dp)
        Box(size.clip(RoundedCornerShape(5.dp)).background(colors.container8), contentAlignment = Alignment.Center) {
            if (book.cover.isEmpty()) {
                ModuleIcon(Lucide.drawable.lucide_ic_book_open, Modifier.size(19.dp), tint = colors.labelTertiary)
            } else key(book.cover) {
                AndroidView(
                    factory = {
                        ImageView(activity).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            covers.bind(this, book.cover)
                        }
                    },
                    modifier = Modifier.fillMaxSize(), onReset = null, onRelease = covers::clear, update = {},
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(book.name(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = COUITheme.textStyles.headlineXS, color = colors.labelPrimary)
            val style = if (detailed) COUITheme.textStyles.bodyS else COUITheme.textStyles.bodyXS
            if (detailed) {
                if (book.author.isNotBlank()) Text(book.author, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = style, color = colors.labelSecondary)
                Text(stringResource(R.string.read_time_book_id, book.id), style = style, color = colors.labelSecondary)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (book.author.isNotBlank()) {
                        Text(book.author, modifier = Modifier.weight(1f, fill = false), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = style, color = colors.labelSecondary)
                        Text(" · ", style = style, color = colors.labelSecondary)
                    }
                    Text(book.id, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style, color = colors.labelSecondary)
                }
            }
        }
    }
}

@Composable
internal fun ManualBookPicker(activity: Activity, covers: ShelfCoverLoader, editor: ReadTimeEditor) {
    val library = editor.library
    var show by remember { mutableStateOf(true) }
    var manage by remember { mutableStateOf(false) }
    ModuleOverlayDialog(
        show, stringResource(R.string.read_time_choose_book), onDismissRequest = { show = false }, centered = true,
        onDismissFinished = {
            editor.picking = false
            if (manage) editor.openLibrary(returnToPicker = true)
        },
        customContent = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                itemsIndexed(library.books, key = { _, book -> book.id }) { _, book ->
                    val current = book.id == library.lastId
                    BasicComponent(
                        modifier = Modifier.cancelMovedTaps().semantics { selected = current },
                        insideMargin = PaddingValues(horizontal = 24.dp, vertical = 9.dp),
                        role = Role.RadioButton,
                        onClick = {
                            if (show) {
                                editor.update(editor.library.copy(lastId = book.id))
                                show = false
                            }
                        },
                        endActions = { RadioButton(selected = current, onClick = null) },
                    ) { BookInfo(activity, covers, book) }
                }
            }
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.read_time_cancel)) { show = false },
            positive = DialogButtonBarAction(stringResource(R.string.read_time_manage), recommended = true) {
                manage = true
                show = false
            },
        )
    }
}

@Composable
internal fun ReportLibraryPage(
    activity: Activity,
    covers: ShelfCoverLoader,
    editor: ReadTimeEditor,
    data: ReadTimeSnapshot,
    modifier: Modifier,
) {
    val search = remember(activity, editor) { LibrarySearch(activity, editor) }
    val books = editor.library.books
    val focus = LocalFocusManager.current
    val ink = COUITheme.colorScheme.primaryText
    var find by remember { mutableStateOf(books.isEmpty()) }
    var loadLocal by remember { mutableStateOf(find || books.any { it.cover.isBlank() }) }
    val scroll = remember { ScrollState(0) }
    Column(modifier.fillMaxWidth()) {
        TabRow(
            tabs = listOf(
                stringResource(R.string.read_time_chosen, books.size, ReportLibrary.LIMIT),
                stringResource(R.string.read_time_find),
            ),
            selectedTabIndex = if (find) 1 else 0,
            onTabSelected = {
                focus.clearFocus()
                find = it == 1
                if (find) loadLocal = true
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            colors = TabRowDefaults.underlineColors(selectedContentColor = ink, indicatorColor = ink),
            minWidth = 90.dp, height = 44.dp, horizontalMargin = 0.dp,
        )
        if (data.status.isNotBlank()) ReadTimeCaption(data.status)
        if (loadLocal) search.Load()
        if (find) search.Results(activity, covers, data)
        else if (books.isEmpty()) {
            SearchAction(stringResource(R.string.read_time_add_book), {
                loadLocal = true
                find = true
            }, Modifier.fillMaxWidth())
        } else OrderedBooks(activity, covers, editor, scroll)
    }
}

@Composable
private fun OrderedBooks(activity: Activity, covers: ShelfCoverLoader, editor: ReadTimeEditor, scroll: ScrollState) {
    val library = editor.library
    val books = library.books
    val drag = rememberRowDrag(books, scroll)
    var removing by remember { mutableStateOf<ManualNovel?>(null) }
    var position by remember { mutableStateOf<ManualNovel?>(null) }
    ReadTimeCaption(stringResource(R.string.read_time_library_hint))
    Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
        ModuleGroup {
            books.forEachIndexed { index, book ->
                key(book.id) {
                    BasicComponent(
                        modifier = Modifier.sortableRow(drag, index) { from, to ->
                            editor.update(library.move(from, to))
                        }.cancelMovedTaps(),
                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        cardListPosition = cardListPositionOf(index, books.size),
                        startAction = {
                            IconButton(
                                onClick = { position = book }, material = false,
                                modifier = Modifier.size(40.dp, 48.dp), enabled = books.size > 1,
                            ) {
                                ModuleIcon(Lucide.drawable.lucide_ic_menu, Modifier.size(20.dp),
                                    description = stringResource(R.string.read_time_position),
                                    tint = COUITheme.colorScheme.labelTertiary)
                            }
                        },
                        endActions = {
                            SearchAction(stringResource(R.string.read_time_remove), { removing = book },
                                color = COUITheme.colorScheme.error)
                        },
                    ) { BookInfo(activity, covers, book, detailed = true) }
                }
            }
        }
        ReadTimeCaption(stringResource(R.string.read_time_sort))
    }
    removing?.let { book ->
        var show by remember { mutableStateOf(true) }
        val title = stringResource(R.string.read_time_remove_book, book.name())
        val message = stringResource(R.string.read_time_remove_hint)
        val confirm = stringResource(R.string.read_time_remove)
        val prompt = remember(title, message, confirm, book) {
            SettingsConfirmation(title, message, confirm, recommended = false) {
                editor.update(editor.library.remove(book.id))
            }
        }
        SettingsConfirmDialog(prompt, show, { show = false }, { removing = null }, centered = true)
    }
    position?.let { book ->
        val index = books.indexOfFirst { it.id == book.id }
        var show by remember { mutableStateOf(true) }
        var step by remember { mutableIntStateOf(0) }
        ModuleOverlayDialog(
            show && index >= 0, book.name(), onDismissRequest = { show = false }, centered = true,
            onDismissFinished = {
                position = null
                val current = editor.library
                val from = current.books.indexOfFirst { it.id == book.id }
                editor.update(current.move(from, from + step))
            },
        ) {
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(R.string.read_time_up), enabled = index > 0) {
                    step = -1
                    show = false
                },
                positive = DialogButtonBarAction(stringResource(R.string.read_time_down), enabled = index in 0 until books.lastIndex) {
                    step = 1
                    show = false
                },
            )
        }
    }
}

private class LibrarySearch(activity: Activity, private val editor: ReadTimeEditor) {
    private class Search(val text: String, val page: Int, val byId: Boolean)
    private val catalog = ManualBookCatalog(activity.applicationContext, editor.account)
    private var query by mutableStateOf(editor.library.query)
    private var local by mutableStateOf<List<ManualNovel>?>(null)
    private var request by mutableStateOf<Search?>(null)
    private var loading by mutableStateOf(false)
    private var error by mutableStateOf(false)
    private var more by mutableStateOf(false)
    private var results by mutableStateOf<List<ManualNovel>>(emptyList())
    private var findScroll by mutableStateOf(LazyListState())

    private fun search(text: String, page: Int = 0, byId: Boolean = false) {
        if (loading || text.isBlank()) return
        editor.update(editor.library.copy(query = query.trim()))
        if (page == 0) {
            results = emptyList()
            findScroll = LazyListState()
        }
        loading = true
        error = false
        request = Search(text, page, byId)
    }

    @Composable
    fun Load() {
        LaunchedEffect(this) {
            val candidates = catalog.local()
            local = candidates
            // 旧版自动清单只存书号，优先用同一账号本地书架与历史补齐封面和作者。
            val library = editor.library
            if (library.books.any { it.cover.isBlank() }) {
                val byId = candidates.associateBy { it.id }
                val enriched = library.books.map { book ->
                    val info = byId[book.id] ?: return@map book
                    book.copy(
                        title = book.title.ifBlank { info.title },
                        author = book.author.ifBlank { info.author },
                        cover = book.cover.ifBlank { info.cover },
                    )
                }
                editor.update(library.copy(books = enriched))
            }
        }
        val search = request
        LaunchedEffect(search) {
            if (search == null) return@LaunchedEffect
            val page = try {
                catalog.search(search.text, search.page, search.byId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (request !== search) return@LaunchedEffect
            loading = false
            error = page == null
            if (page != null) {
                val merged = (results + page.books).distinctBy { it.id }
                more = page.more && (page.books.isEmpty() || merged.size > results.size)
                results = merged
            }
        }
    }

    @Composable
    fun Results(activity: Activity, covers: ShelfCoverLoader, data: ReadTimeSnapshot) {
        val focus = LocalFocusManager.current
        val term = query.trim()
        val id = term.toLongOrNull()?.takeIf { it > 0 && term.all(Char::isDigit) }?.toString()
        val library = editor.library
        val full = library.books.size >= ReportLibrary.LIMIT
        fun submit() {
            focus.clearFocus()
            search(term)
        }
        val remote = request
        val books = remember(data.books, local, term, remote, results) {
            if (remote != null) results else {
                val history = data.books.map { ManualNovel(it.id, it.title) }
                (local.orEmpty() + history).distinctBy { it.id }.filter { it.matches(term) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            SearchInput(query, stringResource(R.string.read_time_filter_book), Modifier.weight(1f),
                onSearch = ::submit) {
                query = it
                loading = false
                more = false
                error = false
                request = null
                results = emptyList()
                findScroll = LazyListState()
            }
            SearchAction(stringResource(R.string.read_time_search_site), ::submit, enabled = !loading && term.isNotEmpty())
        }
        LaunchedEffect(findScroll.isScrollInProgress) {
            if (findScroll.isScrollInProgress) focus.clearFocus()
        }
        LazyColumn(Modifier.fillMaxWidth(), state = findScroll) {
            item {
                if (id != null) SearchAction(stringResource(R.string.read_time_find_id, id), {
                    focus.clearFocus()
                    search(id, byId = true)
                }, Modifier.fillMaxWidth(), enabled = !loading)
                ReadTimeCaption(stringResource(when {
                    full -> R.string.read_time_full
                    remote == null -> R.string.read_time_local_books
                    remote.byId -> R.string.read_time_id_result
                    else -> R.string.read_time_site_result
                }))
            }
            itemsIndexed(books, key = { _, item -> item.id }) { index, item ->
                val added = library.books.any { it.id == item.id }
                val colors = COUITheme.colorScheme
                val top = if (index == 0) CardDefaults.CornerRadius else 0.dp
                val bottom = if (index == books.lastIndex) CardDefaults.CornerRadius else 0.dp
                BasicComponent(
                    modifier = Modifier.padding(horizontal = 16.dp).squircleClip(top, top, bottom, bottom)
                        .background(colors.cardBackground),
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    cardListPosition = cardListPositionOf(index, books.size),
                    endActions = {
                        TextButton(
                            stringResource(if (added) R.string.read_time_remove else R.string.read_time_add),
                            onClick = {
                                val current = editor.library
                                val selected = current.books.any { it.id == item.id }
                                editor.update(if (selected) current.remove(item.id) else current.add(item, term))
                            },
                            modifier = Modifier.cancelMovedTaps(),
                            enabled = added || !full,
                            minWidth = 60.dp, minHeight = 40.dp, pressScaleEnabled = false,
                            insideMargin = PaddingValues(horizontal = 10.dp),
                            colors = ButtonDefaults.textButtonColors(
                                color = if (added) colors.container8 else colors.secondary,
                                textColor = if (added) colors.error else colors.primaryText,
                            ),
                        )
                    },
                ) { BookInfo(activity, covers, item) }
            }
            item {
                when {
                    remote != null && loading -> ReadTimeCaption(stringResource(R.string.read_time_search_loading))
                    remote == null && local == null && books.isEmpty() ->
                        ReadTimeCaption(stringResource(R.string.read_time_loading))
                    remote != null && error -> SearchAction(stringResource(R.string.read_time_search_retry), {
                        search(remote.text, remote.page, remote.byId)
                    }, Modifier.fillMaxWidth())
                    remote != null && more -> SearchAction(stringResource(R.string.read_time_search_more), {
                        search(remote.text, remote.page + 1)
                    }, Modifier.fillMaxWidth())
                    books.isEmpty() -> ReadTimeCaption(stringResource(
                        if (remote?.byId == true) R.string.read_time_id_missing else R.string.read_time_no_match,
                    ))
                }
            }
        }
    }
}
