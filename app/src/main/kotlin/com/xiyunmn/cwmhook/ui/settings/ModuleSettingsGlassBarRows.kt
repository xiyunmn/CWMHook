package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.content.res.ColorStateList
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.SeekBar
import android.widget.TextView
import com.xiyunmn.cwmhook.config.glassbar.GlassBarDimensions
import com.xiyunmn.cwmhook.config.glassbar.GlassBarsConfig
import com.xiyunmn.cwmhook.core.hostui.ScrollingSeekBar
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.common.blendColor
import com.xiyunmn.cwmhook.ui.common.dp
import com.xiyunmn.cwmhook.ui.common.roundRect
import com.xiyunmn.cwmhook.ui.icons.IconType

internal class ModuleSettingsGlassBarRows(
    private val activity: Activity,
    private val theme: PanelTheme,
    private val rows: ModuleSettingsRows,
    private val session: ModuleSettingsSession,
    private val refresh: () -> Unit,
) {
    enum class Scene(val label: String, val icon: IconType) {
        MAIN("主界面", IconType.BOTTOM_TAB),
        DETAIL("书籍详情", IconType.BOOK),
        CATALOG("目录", IconType.ORDER),
    }

    private val scene = session.glassScene
    private var config: GlassBarsConfig
        get() = session.draft.glassBars
        set(value) { session.draft.glassBars = value }
    private val size get() = when (scene) {
        Scene.MAIN -> config.main
        Scene.DETAIL -> config.detail
        Scene.CATALOG -> config.catalog
    }
    private val preview = GlassBarPreview(activity, theme, scene, session.draft)
    private var restoreRow: View? = null

    fun render(header: ModuleSettingsRows) {
        val selector = row()
        Scene.entries.forEach { location ->
            val selected = location == scene
            val button = label(location.label, if (selected) theme.buttonText else theme.text).apply {
                background = roundRect(if (selected) theme.accent else theme.panelBackground, px(11).toFloat())
                gravity = Gravity.CENTER
                isSelected = selected
                minimumHeight = px(36)
                setOnClickListener {
                    if (!selected) {
                        session.glassScene = location
                        refresh()
                    }
                }
            }
            selector.addView(button, LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (location != Scene.MAIN) marginStart = px(6)
            })
        }
        header.addCardContent(selector)
        header.addCardContent(preview)
        rows.endGroup()
        val enabled = when (scene) {
            Scene.MAIN -> config.mainEnabled
            Scene.DETAIL -> config.detailEnabled
            Scene.CATALOG -> config.catalogEnabled
        }
        val description = when (scene) {
            Scene.MAIN -> "拖动选中胶囊切换页面"
            Scene.DETAIL -> "订阅、阅读和加入书架"
            Scene.CATALOG -> "独立目录和阅读侧栏，兼容章节导出"
        }
        toggle("启用" + scene.label + "悬浮底栏", description, enabled, scene.icon) {
            when (scene) {
                Scene.MAIN -> copy(mainEnabled = !mainEnabled)
                Scene.DETAIL -> copy(detailEnabled = !detailEnabled)
                Scene.CATALOG -> copy(catalogEnabled = !catalogEnabled)
            }.copy(enabled = true)
        }
        if (!config.enabled) {
            restoreRow = rows.addActionRow("恢复已选底栏", "总开关已关闭，点此恢复已选位置", IconType.POWER) {
                config = config.copy(enabled = true)
                updatePreview()
            }
        }
        val height = slider("高度", size.heightDp, GlassBarDimensions.MIN_HEIGHT..GlassBarDimensions.MAX_HEIGHT, " dp") {
            resize(size.copy(heightDp = it))
        }
        val auto = GlassBarDimensions.AUTO_WIDTH_TICK
        val width = slider("宽度", size.widthPercent.takeIf { it > 0 } ?: auto, auto..GlassBarDimensions.MAX_WIDTH, "%", auto) {
            resize(size.copy(widthPercent = if (it == auto) 0 else it))
        }
        val gap = slider("底部间距", size.bottomGapDp, -1..GlassBarDimensions.MAX_GAP, " dp", -1) {
            resize(size.copy(bottomGapDp = it))
        }
        if (scene == Scene.MAIN) {
            rows.addSectionTitle("主界面交互")
            slider("点击切换速度", config.speedPercent, 25..175) { config = config.copy(speedPercent = it) }
            slider("选中胶囊大小", config.capsulePercent, 75..125) {
                config = config.copy(capsulePercent = it)
            }
            slider("拖动强度", config.dragPercent, 0..200) { config = config.copy(dragPercent = it) }
            toggle("拖动触感", "跨过标签和松手选定时振动", config.haptics, IconType.DRAG) { copy(haptics = !haptics) }
        }
        rows.addSectionTitle("共用材质与动效")
        if (Build.VERSION.SDK_INT >= 33) {
            slider("背景模糊", config.blurRadiusDp, 0..14, " dp") { config = config.copy(blurRadiusDp = it) }
            slider("玻璃折射", config.refractionPercent, 0..200) { config = config.copy(refractionPercent = it) }
            slider("边缘高光", config.highlightPercent, 0..200) { config = config.copy(highlightPercent = it) }
            slider("悬浮阴影", config.shadowPercent, 0..200) { config = config.copy(shadowPercent = it) }
            toggle("重力感应光照", "高光随设备倾斜移动", config.tilt, IconType.TILT) { copy(tilt = !tilt) }
        } else {
            rows.addInfoRow("半透明样式", "Android 13 及以上支持完整玻璃效果")
        }
        slider("玻璃染色", config.surfacePercent, 0..100) { config = config.copy(surfacePercent = it) }
        toggle("按压反馈", "底栏按压回弹，关闭后仍可拖动切换", config.press, IconType.SPRING) { copy(press = !press) }
        rows.addActionRow("还原当前尺寸", "仅重置" + scene.label + "底栏的高度、宽度和间距", IconType.RESET) {
            resize(GlassBarDimensions())
            height.progress = size.heightDp - GlassBarDimensions.MIN_HEIGHT
            width.progress = size.widthPercent - auto
            gap.progress = size.bottomGapDp + 1
            updatePreview()
        }
    }

    private fun updatePreview() {
        if (config.enabled) {
            restoreRow?.let(rows::removeRow)
            restoreRow = null
        }
        preview.update(config)
    }

    private fun resize(next: GlassBarDimensions) {
        config = when (scene) {
            Scene.MAIN -> config.copy(main = next)
            Scene.DETAIL -> config.copy(detail = next)
            Scene.CATALOG -> config.copy(catalog = next)
        }
    }

    private fun slider(
        title: String, initial: Int, range: IntRange, unit: String = "%", auto: Int? = null, change: (Int) -> Unit,
    ): SeekBar {
        fun format(value: Int) = if (value == auto) "自动" else value.toString() + unit
        val amount = label(format(initial), theme.text).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        val bar = ScrollingSeekBar(activity).apply {
            contentDescription = title
            max = range.last - range.first
            progress = initial - range.first
            thumbTintList = ColorStateList.valueOf(theme.accent)
            progressTintList = ColorStateList.valueOf(theme.accent)
            progressBackgroundTintList = ColorStateList.valueOf(blendColor(theme.subText, theme.rowBackground, 0.26f))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    val value = progress + range.first
                    amount.text = format(value)
                    if (!fromUser) return
                    change(value)
                    preview.update(config)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
            })
        }
        rows.addCardContent(row().apply {
            addView(label(title, theme.text), px(90), WRAP_CONTENT)
            addView(bar, LayoutParams(0, px(40), 1f))
            addView(amount, px(52), WRAP_CONTENT)
        })
        return bar
    }

    private fun toggle(title: String, subtitle: String, checked: Boolean, icon: IconType, next: GlassBarsConfig.() -> GlassBarsConfig) {
        lateinit var control: ModuleSettingsToggleIconView
        control = checkNotNull(rows.addOverviewRow(title, subtitle, checked, onToggle = {
            config = config.next()
            control.checked = !control.checked
            updatePreview()
        }, onOpen = null, icon = icon))
    }

    private fun row() = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        setPadding(px(12), px(4), px(12), px(4))
    }

    private fun label(title: String, color: Int) = TextView(activity).apply {
        text = title
        textSize = 14f
        setTextColor(color)
    }

    private fun px(value: Int) = dp(activity, value)
}
