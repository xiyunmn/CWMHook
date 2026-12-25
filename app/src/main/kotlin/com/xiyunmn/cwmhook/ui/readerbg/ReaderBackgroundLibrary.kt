package com.xiyunmn.cwmhook.ui.readerbg

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgNightPolicy
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgStyle
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.core.compose.ModuleChoice
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.ModuleMenu
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundImporter
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundRenderer
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsSession
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.util.UUID
import kotlin.math.roundToInt

internal class BackgroundEditorState(
    item: ReaderBgPreset,
    val night: Boolean,
    val otherForNew: ReaderBgStyle? = null,
) {
    val edit = BackgroundEdit(item)
}

internal class ReaderBackgroundLibrary(
    private val activity: Activity,
    private val session: ModuleSettingsSession,
    private val edit: (BackgroundEditorState) -> Unit,
    private val update: (ReaderBackgroundConfig) -> Unit,
    private val refresh: () -> Unit,
) {
    companion object {
        private const val IMAGE_ASPECT = 1.35f
        private val wideWidth = 680.dp

        fun prepare(config: ReaderBackgroundConfig, night: Boolean, width: Int, density: Density) = with(density) {
            if (width <= 0 || night && config.nightPolicy == ReaderBgNightPolicy.AUTO_PAUSE) return@with
            val columns = if (width >= wideWidth.roundToPx()) 4 else 2
            val grid = width - 2 * 16.dp.roundToPx() - (columns - 1) * 12.dp.roundToPx()
            val card = (grid.toFloat() / columns).roundToInt() - 2 * 6.dp.roundToPx()
            val height = (card / IMAGE_ASPECT).roundToInt()
            for (preset in config.customItems.take(columns * 2)) {
                if (preset.type == ReaderBgType.IMAGE) {
                    ReaderBackgroundRenderer.prepareThumbnail(config.presetFor(preset, night), card, height)
                }
            }
        }
    }

    private val config get() = session.saved.readerBackground
    private var night by mutableStateOf(session.backgroundNightSlot)
    private val dayColors = ReaderBackgroundConfig.BUILT_IN_DAY_PRESETS
    private val nightColors = ReaderBackgroundConfig.BUILT_IN_NIGHT_PRESETS
    private var menuId by mutableStateOf<String?>(null)
    private var deleting by mutableStateOf<ReaderBgPreset?>(null)
    private var confirmVisible by mutableStateOf(false)
    private var deleteConfirmed = false
    private var policyExpanded by mutableStateOf(false)
    private var policyKey by mutableIntStateOf(0)

    private val scroll = LazyListState(session.backgroundListIndex, session.backgroundScrollY)

    fun rememberScroll() {
        session.backgroundListIndex = scroll.firstVisibleItemIndex
        session.backgroundScrollY = scroll.firstVisibleItemScrollOffset
    }

    val handlingBack get() = deleting != null || menuId != null || policyExpanded

    fun handleBack(): Boolean {
        when {
            deleting != null -> confirmVisible = false
            menuId != null -> menuId = null
            policyExpanded -> {
                policyExpanded = false
                policyKey++
            }
            else -> return false
        }
        return true
    }

    @Composable
    fun Content(config: ReaderBackgroundConfig, modifier: Modifier = Modifier) {
        val paused = night && config.nightPolicy == ReaderBgNightPolicy.AUTO_PAUSE
        val selected = if (night) config.nightPreset().id else config.dayPreset().id
        BoxWithConstraints(modifier.fillMaxWidth()) {
            val columns = if (maxWidth >= wideWidth) 4 else 2
            LazyColumn(Modifier.fillMaxWidth(), state = scroll) {
                item(key = "controls") { Controls(config, paused) }
                if (!paused) {
                    if (config.customItems.isNotEmpty()) {
                        grid(R.string.reader_bg_custom, config.customItems, config, selected, columns)
                    }
                    grid(R.string.reader_bg_builtin, ReaderBackgroundConfig.orderedColors(night), config, selected, columns)
                }
            }
        }
        DeleteConfirmation()
    }

    @Composable
    private fun Controls(config: ReaderBackgroundConfig, paused: Boolean) {
        Column(Modifier.fillMaxWidth()) {
            SegmentButton(
                items = listOf(stringResource(R.string.reader_bg_day), stringResource(R.string.reader_bg_night)),
                dragAnimationEnabled = false,
                textStyle = COUITheme.textStyles.bodyL.copy(fontSize = 15.sp, fontWeight = FontWeight.Normal),
                selectedIndex = if (night) 1 else 0,
                onSelectedIndexChange = {
                    if (night != (it == 1)) {
                        night = it == 1
                        session.backgroundNightSlot = night
                        refresh()
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
            AnimatedVisibility(
                visible = night,
                enter = fadeIn(tween(160)) + expandVertically(tween(200)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(180)),
            ) {
                ModuleGroup {
                    CardListGroup {
                        item(key = policyKey) {
                            ModuleChoice(
                                title = stringResource(R.string.reader_bg_night_policy),
                                items = ReaderBgNightPolicy.entries.map { it.label },
                                selectedIndex = config.nightPolicy.ordinal,
                                onExpandedChange = { policyExpanded = it },
                                onSelectedIndexChange = {
                                    update(this@ReaderBackgroundLibrary.config.copy(nightPolicy = ReaderBgNightPolicy.entries[it]))
                                },
                            )
                        }
                    }
                }
            }
            if (paused) return@Column

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LibraryAction(
                    icon = Lucide.drawable.lucide_ic_image_down,
                    label = stringResource(R.string.reader_bg_import),
                    modifier = Modifier.weight(1f),
                    onClick = ::importImage,
                )
                val paletteName = stringResource(R.string.reader_bg_new_palette_name)
                LibraryAction(
                    icon = Lucide.drawable.lucide_ic_palette,
                    label = stringResource(R.string.reader_bg_new_palette),
                    modifier = Modifier.weight(1f),
                ) {
                    createCopy(
                        if (night) nightColors.first() else dayColors.first(),
                        paletteName,
                        if (night) dayColors.first() else nightColors.first(),
                    )
                }
            }
        }
    }

    @Composable
    private fun DeleteConfirmation() {
        deleting?.let { item ->
            ModuleOverlayDialog(
                show = confirmVisible,
                title = "删除背景",
                summary = buildString {
                    append("确认后立即移除「${item.name}」。")
                    if (item.id == config.dayActiveId || item.id == config.nightActiveId) {
                        append("使用它的时段将恢复内置配色。")
                    }
                    if (item.imagePath != null) append("相册原图会保留。")
                },
                onDismissRequest = { confirmVisible = false },
                onDismissFinished = {
                    if (deleting === item) {
                        deleting = null
                        if (deleteConfirmed) delete(item)
                        deleteConfirmed = false
                    }
                },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", enabled = confirmVisible) { confirmVisible = false },
                    positive = null,
                    neutral = DialogButtonBarAction("删除", enabled = confirmVisible) {
                        deleteConfirmed = true
                        confirmVisible = false
                    },
                    material = false,
                )
            }
        }
    }

    @Composable
    private fun LibraryAction(icon: Int, label: String, modifier: Modifier, onClick: () -> Unit) {
        val colors = COUITheme.colorScheme
        Button(
            onClick = onClick,
            modifier = modifier,
            minWidth = 0.dp,
            minHeight = 48.dp,
            cornerRadius = 16.dp,
            pressScaleEnabled = false,
            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            colors = ButtonDefaults.buttonColors(color = colors.cardBackground, contentColor = colors.primaryText),
        ) {
            ModuleIcon(icon, modifier = Modifier.size(20.dp), tint = colors.primaryText)
            Text(
                label,
                modifier = Modifier.padding(start = 8.dp),
                color = colors.primaryText,
                style = COUITheme.textStyles.bodyL,
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    private fun LazyListScope.grid(
        title: Int,
        presets: List<ReaderBgPreset>,
        config: ReaderBackgroundConfig,
        selected: String,
        columns: Int,
    ) {
        item(key = title, contentType = "header") {
            PreferenceCategory(title = stringResource(title))
        }
        val rows = (presets.size + columns - 1) / columns
        items(rows, key = { "$title:$it" }, contentType = { "presets" }) { index ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                    .padding(bottom = if (index == rows - 1) 16.dp else 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                repeat(columns) { column ->
                    val item = presets.getOrNull(index * columns + column)
                    if (item == null) {
                        Box(Modifier.weight(1f))
                    } else key(item.id) {
                        PresetCard(item, config.presetFor(item, night), selected == item.id, Modifier.weight(1f))
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun PresetCard(item: ReaderBgPreset, preview: ReaderBgPreset, active: Boolean, modifier: Modifier) {
        val colors = COUITheme.colorScheme
        val shape = RoundedCornerShape(18.dp)
        val outline by animateColorAsState(
            if (active) colors.primary else colors.divider,
            animationSpec = tween(180),
            label = "背景选中描边",
        )
        val choose = { update(config.select(item, night)) }
        val manage = {
            if (menuId == null) {
                menuId = item.id
            }
        }
        val selectArea = Modifier.combinedClickable(role = Role.Button, onClick = choose, onLongClick = manage)
        Column(
            modifier.clip(shape)
                .background(colors.cardBackground)
                .border(if (active) 2.dp else 1.dp, outline, shape)
                .semantics { selected = active }
                .padding(start = 6.dp, top = 6.dp, end = 6.dp),
        ) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(if (item.type == ReaderBgType.IMAGE) IMAGE_ASPECT else 1.95f)
                    .clip(RoundedCornerShape(13.dp)).background(Color(preview.backgroundColor)).then(selectArea),
                contentAlignment = Alignment.Center,
            ) {
                if (item.type == ReaderBgType.IMAGE) {
                    BackgroundImage(preview)
                } else {
                    Text("阅", color = Color(preview.textColor), fontFamily = FontFamily.Serif, fontSize = 24.sp)
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = active,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                    enter = fadeIn(tween(160)),
                    exit = fadeOut(tween(120)),
                ) {
                    Box(Modifier.size(23.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                        ModuleIcon(Lucide.drawable.lucide_ic_check, modifier = Modifier.size(16.dp), tint = colors.labelOnColor)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 50.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.name,
                    modifier = Modifier.weight(1f).then(selectArea).padding(start = 6.dp, top = 10.dp, bottom = 10.dp),
                    style = COUITheme.textStyles.bodyM,
                    fontSize = 15.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Normal,
                    color = colors.labelPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Box {
                    IconButton(onClick = manage, modifier = Modifier.size(48.dp), material = false) {
                        ModuleIcon(
                            Lucide.drawable.lucide_ic_ellipsis_vertical,
                            modifier = Modifier.size(20.dp),
                            description = stringResource(R.string.reader_bg_manage, item.name),
                            tint = colors.labelSecondary,
                        )
                    }
                    if (menuId == item.id) {
                        ModuleMenu(
                            show = true,
                            items = actions(item),
                            onDismissRequest = { menuId = null },
                        )
                    }
                }
            }
        }
    }

    private fun actions(item: ReaderBgPreset): List<DropdownItem> = buildList {
        val position = config.customItems.indexOfFirst { it.id == item.id }
        if (!item.builtIn) {
            add(DropdownItem("编辑与重命名", onClick = {
                edit(BackgroundEditorState(config.presetFor(item, night), night))
            }))
        }
        add(DropdownItem("复制并编辑", onClick = { createCopy(item, item.name.take(20) + " 副本") }))
        add(DropdownItem("日间和夜间都使用", onClick = {
            update(config.copy(
                enabled = true, dayActiveId = item.id, nightActiveId = item.id,
                nightPolicy = ReaderBgNightPolicy.SEPARATE_NIGHT,
            ))
        }))
        if (position > 0) add(DropdownItem("前移", onClick = { move(position, -1) }))
        if (position in 0 until config.customItems.lastIndex) {
            add(DropdownItem("后移", onClick = { move(position, 1) }))
        }
        if (!item.builtIn) add(DropdownItem("删除背景", alert = true, onClick = {
            deleting = item
            confirmVisible = true
        }))
    }

    private fun importImage() {
        val owner = session
        val targetNight = night
        ReaderBackgroundImporter.launch(activity, targetNight, draftOnly = true) { activity, preset ->
            val page = owner.page
            if (page != null && !owner.saving && owner.backgroundEdit == null) {
                page.showBackgroundEditor(
                    BackgroundEditorState(preset, targetNight, ReaderBackgroundImporter.otherImportStyle(preset)),
                )
            } else {
                ReaderBackgroundImporter.discardDraftImage(activity, preset.imagePath)
            }
        }
    }

    private fun createCopy(item: ReaderBgPreset, name: String, other: ReaderBgPreset = config.presetFor(item, !night)) {
        val copy = config.presetFor(item, night).copy(
            id = "custom_" + UUID.randomUUID(), name = name, builtIn = false, nightPreset = night,
        )
        edit(BackgroundEditorState(copy, night, other.style()))
    }

    private fun move(position: Int, delta: Int) {
        val items = config.customItems.toMutableList()
        items.add(position + delta, items.removeAt(position))
        update(config.copy(customItems = items))
    }

    private fun delete(item: ReaderBgPreset) {
        val remaining = config.customItems.filterNot { it.id == item.id }
        update(config.copy(
            customItems = remaining,
            nightStyles = config.nightStyles - item.id,
            dayActiveId = if (config.dayActiveId == item.id) dayColors.first().id else config.dayActiveId,
            nightActiveId = if (config.nightActiveId == item.id) nightColors.first().id else config.nightActiveId,
        ))
    }
}
