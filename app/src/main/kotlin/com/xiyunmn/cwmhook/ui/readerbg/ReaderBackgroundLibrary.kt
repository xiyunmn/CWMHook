package com.xiyunmn.cwmhook.ui.readerbg

import android.app.Activity
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgNightPolicy
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgStyle
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundImporter
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundRenderer
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.common.blendColor
import com.xiyunmn.cwmhook.ui.common.dp
import com.xiyunmn.cwmhook.ui.common.roundRect
import com.xiyunmn.cwmhook.ui.icons.IconType
import com.xiyunmn.cwmhook.ui.icons.InlineIconView
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsConfirmDialog
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsRows
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsSession
import com.xiyunmn.cwmhook.ui.settings.SettingsMenu
import java.util.UUID

internal class BackgroundEditorState(
    item: ReaderBgPreset,
    val night: Boolean,
    val otherForNew: ReaderBgStyle? = null,
) {
    val edit = BackgroundEdit(item)
}

internal class ReaderBackgroundLibrary(
    private val activity: Activity,
    private val theme: PanelTheme,
    private val menu: SettingsMenu,
    private val session: ModuleSettingsSession,
    private val edit: (BackgroundEditorState) -> Unit,
    private val refresh: () -> Unit,
) {
    private val config get() = session.draft.readerBackground
    private val night get() = session.backgroundNightSlot
    private val dayColors = ReaderBackgroundConfig.BUILT_IN_DAY_PRESETS
    private val nightColors = ReaderBackgroundConfig.BUILT_IN_NIGHT_PRESETS

    fun populate(content: LinearLayout, rows: ModuleSettingsRows) {
        rows.addCardContent(buttons(listOf("日间", "夜间"), if (night) 1 else 0) {
            if (night != (it == 1)) {
                session.backgroundNightSlot = it == 1
                refresh()
            }
        })
        if (night) {
            rows.addCardContent(nightChoice())
            if (config.nightPolicy == ReaderBgNightPolicy.AUTO_PAUSE) return
        }
        rows.addCardContent(buttons(listOf("＋ 导入图片", "＋ 新建配色"), null) {
            if (it == 0) importImage() else createCopy(
                if (night) nightColors.first() else dayColors.first(),
                "我的配色",
                if (night) dayColors.first() else nightColors.first(),
            )
        })
        if (config.customItems.isNotEmpty()) {
            rows.addSectionTitle("我的背景")
            grid(content, config.customItems)
        }
        rows.addSectionTitle("内置配色")
        grid(content, ReaderBackgroundConfig.orderedColors(night))
    }

    private fun nightChoice() = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(15), 0, px(12), 0)
        minimumHeight = px(50)
        addView(TextView(activity).apply {
            text = "夜间背景"
            textSize = 14f
            setTextColor(theme.text)
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        addView(TextView(activity).apply {
            text = config.nightPolicy.label
            textSize = 13f
            setTextColor(theme.subText)
        })
        addView(InlineIconView(activity, IconType.CHEVRON_RIGHT, theme.chevron), px(18), px(18))
        setOnClickListener { anchor ->
            menu.show(anchor, ReaderBgNightPolicy.entries.map { policy ->
                val title = if (policy == config.nightPolicy) "✓  " + policy.label else policy.label
                title to { update(config.copy(nightPolicy = policy)) }
            })
        }
    }

    private fun update(next: ReaderBackgroundConfig) {
        session.draft.readerBackground = next
        refresh()
    }

    private fun importImage() {
        val owner = session
        val targetNight = night
        ReaderBackgroundImporter.launch(activity, targetNight, draftOnly = true) { activity, preset ->
            val page = owner.page
            if (page != null && !owner.saving && owner.backgroundEdit == null) {
                page.showBackgroundEditor(BackgroundEditorState(preset, targetNight, ReaderBackgroundImporter.otherImportStyle(preset)))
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

    private fun buttons(labels: List<String>, selected: Int?, click: (Int) -> Unit): LinearLayout {
        return LinearLayout(activity).apply {
            isBaselineAligned = false
            setPadding(px(10), px(5), px(10), px(5))
            labels.forEachIndexed { index, label ->
                val active = selected == index
                val tint = if (active) blendColor(theme.accent, theme.rowBackground, 0.14f) else theme.rowBackground
                val button = TextView(activity).apply {
                    text = label
                    textSize = 14f
                    typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    gravity = Gravity.CENTER
                    minimumHeight = px(40)
                    setPadding(px(3), px(7), px(3), px(7))
                    setTextColor(if (active || selected == null) theme.text else theme.subText)
                    background = roundRect(tint, px(10).toFloat(), if (active) theme.accent else null)
                    isSelected = active
                    setOnClickListener { click(index) }
                }
                addView(button, LayoutParams(0, WRAP_CONTENT, 1f).apply { if (index > 0) marginStart = px(6) })
            }
        }
    }

    private fun grid(parent: LinearLayout, items: List<ReaderBgPreset>) {
        val selected = if (night) config.nightPreset().id else config.dayPreset().id
        val columns = if (activity.resources.configuration.screenWidthDp > 680) 4 else 2
        items.chunked(columns).forEach { group ->
            val row = LinearLayout(activity).apply {
                weightSum = columns.toFloat()
                isBaselineAligned = false
                setPadding(px(6), 0, px(6), px(8))
            }
            group.forEach { item ->
                row.addView(card(item, item.id == selected), LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginStart = px(4)
                    marginEnd = px(4)
                })
            }
            parent.addView(row, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    private fun card(item: ReaderBgPreset, selected: Boolean): LinearLayout {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isSelected = selected
            setPadding(px(6), px(6), px(6), 0)
            background = roundRect(theme.rowBackground, px(15).toFloat()).apply {
                setStroke(if (selected) px(2) else 1, if (selected) theme.accent else theme.separator)
            }
            setOnClickListener { update(config.select(item, night)) }
            setOnLongClickListener {
                showActions(it, item)
                true
            }
        }
        val preview = config.presetFor(item, night)
        val sample = FrameLayout(activity).apply {
            background = roundRect(preview.backgroundColor, px(10).toFloat())
            clipToOutline = true
            if (item.type == ReaderBgType.IMAGE) {
                val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.FIT_XY }
                addView(image, MATCH_PARENT, MATCH_PARENT)
                ReaderBackgroundRenderer.bindPreview(image, preview)
            }
            if (item.type == ReaderBgType.COLOR) {
                addView(TextView(activity).apply {
                    text = "阅"
                    textSize = 23f
                    gravity = Gravity.CENTER
                    typeface = Typeface.SERIF
                    setTextColor(preview.textColor)
                }, MATCH_PARENT, MATCH_PARENT)
            }
            if (selected) {
                addView(InlineIconView(activity, IconType.CHECK, theme.buttonText).apply {
                    background = roundRect(theme.accent, px(12).toFloat())
                }, FrameLayout.LayoutParams(px(23), px(23), Gravity.END or Gravity.TOP).apply {
                    topMargin = px(5)
                    marginEnd = px(5)
                })
            }
        }
        card.addView(sample, MATCH_PARENT, px(if (item.type == ReaderBgType.IMAGE) 90 else 68))
        val caption = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(activity).apply {
                text = item.name
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                textSize = 13f
                setTextColor(theme.text)
                setPadding(px(5), 0, 0, 0)
            }, LayoutParams(0, WRAP_CONTENT, 1f))
            val actions = FrameLayout(activity).apply {
                contentDescription = "管理" + item.name
                addView(InlineIconView(activity, IconType.OVERFLOW_MORE, theme.text),
                    FrameLayout.LayoutParams(px(23), px(23), Gravity.CENTER))
                setOnClickListener { showActions(it, item) }
            }
            addView(actions, px(42), px(40))
        }
        card.addView(caption, MATCH_PARENT, WRAP_CONTENT)
        return card
    }

    private fun showActions(anchor: View, item: ReaderBgPreset) {
        val position = config.customItems.indexOfFirst { it.id == item.id }
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (!item.builtIn) actions += "编辑与重命名" to {
            edit(BackgroundEditorState(config.presetFor(item, night), night))
        }
        actions += "复制并编辑" to { createCopy(item, item.name.take(20) + " 副本") }
        actions += "日间和夜间都使用" to {
            update(config.copy(enabled = true, dayActiveId = item.id, nightActiveId = item.id,
                nightPolicy = ReaderBgNightPolicy.SEPARATE_NIGHT))
        }
        if (position > 0) actions += "前移" to { move(position, -1) }
        if (position >= 0 && position < config.customItems.lastIndex) actions += "后移" to { move(position, 1) }
        if (!item.builtIn) actions += "删除背景" to { confirmDelete(item) }
        menu.show(anchor, actions)
    }

    private fun move(position: Int, delta: Int) {
        val items = config.customItems.toMutableList()
        items.add(position + delta, items.removeAt(position))
        update(config.copy(customItems = items))
    }

    private fun confirmDelete(item: ReaderBgPreset) {
        ModuleSettingsConfirmDialog(activity, theme).show(
            title = "删除背景",
            message = "保存后将移除「" + item.name + "」。使用它的日间或夜间背景将恢复为内置配色。",
            confirmText = "删除",
        ) {
            val remaining = config.customItems.filterNot { it.id == item.id }
            if (remaining.none { it.imagePath == item.imagePath }) {
                ReaderBackgroundImporter.discardDraftImage(activity, item.imagePath)
            }
            update(config.copy(
                customItems = remaining,
                nightStyles = config.nightStyles - item.id,
                dayActiveId = if (config.dayActiveId == item.id) dayColors.first().id else config.dayActiveId,
                nightActiveId = if (config.nightActiveId == item.id) nightColors.first().id else config.nightActiveId,
            ))
        }
    }

    private fun px(value: Int) = dp(activity, value)
}
