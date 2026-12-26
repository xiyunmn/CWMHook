package com.xiyunmn.cwmhook.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleActionRow
import com.xiyunmn.cwmhook.core.compose.RowAction
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import com.composables.icons.lucide.R as Lucide
import android.app.Activity
import android.os.Build
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.viewinterop.AndroidView
import com.xiyunmn.cwmhook.config.glassbar.GlassBarDimensions
import com.xiyunmn.cwmhook.config.glassbar.GlassBarsConfig
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsGlassBarRows.Scene
import kotlin.math.roundToInt

internal object ModuleSettingsGlassBarRows {
    enum class Scene(val label: String, val description: String) {
        MAIN("主界面", "拖动选中胶囊切换页面"),
        DETAIL("书籍详情", "订阅、阅读和加入书架"),
        CATALOG("目录", "独立目录和阅读侧栏"),
    }
}

@Composable
internal fun ColumnScope.GlassBarControls(
    activity: Activity,
    theme: PanelTheme,
    session: ModuleSettingsSession,
    scroll: ScrollState,
    menu: SettingsMenu,
) {
    var scene by remember(session) { mutableStateOf(session.glassScene) }
    var config by remember(session) { mutableStateOf(session.draft.glassBars) }
    val panel = remember(activity, theme, session) {
        movableContentOf<Modifier, Scene, GlassBarsConfig> { modifier, current, values ->
            Column(modifier) {
                val size = values.dimensions(current)
                // 正常档位保持紧凑；大底距和大高度同时使用时为回弹留出 8dp。
                val gap = if (size.bottomGapDp < 0) 28 else size.bottomGapDp
                val previewHeight = maxOf(96, size.heightDp + gap + 8).dp
                SegmentButton(
                    items = Scene.entries.map { it.label },
                    selectedIndex = current.ordinal,
                    onSelectedIndexChange = {
                        scene = Scene.entries[it]
                        session.glassScene = scene
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
                AndroidView(
                    factory = { GlassBarPreviewHost(activity, theme, session.draft) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(previewHeight),
                    onRelease = { it.release() },
                    update = { it.show(current, values) },
                )
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
        val compact = maxHeight < 300.dp && maxWidth > 360.dp
        val settings: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier.verticalScroll(scroll).padding(top = 8.dp)) {
                GlassSettings(scene, config, menu) {
                    session.draft.glassBars = it
                    config = it
                }
            }
        }
        if (compact) {
            Row(Modifier.fillMaxSize()) {
                panel(Modifier.weight(1f), scene, config)
                settings(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                panel(Modifier.fillMaxWidth(), scene, config)
                settings(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

private fun GlassBarsConfig.dimensions(scene: Scene) = when (scene) {
    Scene.MAIN -> main
    Scene.DETAIL -> detail
    Scene.CATALOG -> catalog
}

@Composable
private fun GlassSettings(scene: Scene, config: GlassBarsConfig, menu: SettingsMenu, change: (GlassBarsConfig) -> Unit) {
    val size = config.dimensions(scene)
    val enabled = when (scene) {
        Scene.MAIN -> config.mainEnabled
        Scene.DETAIL -> config.detailEnabled
        Scene.CATALOG -> config.catalogEnabled
    }
    fun resize(next: GlassBarDimensions) {
        change(when (scene) {
            Scene.MAIN -> config.copy(main = next)
            Scene.DETAIL -> config.copy(detail = next)
            Scene.CATALOG -> config.copy(catalog = next)
        })
    }
    ModuleGroup {
        CardListGroup {
            item {
                SettingsSwitchRow(
                    title = "启用${scene.label}底栏",
                    summary = if (!config.enabled && config.enabledCount > 0) "开启后同时恢复已选底栏" else scene.description,
                    checked = config.enabled && enabled,
                    onCheckedChange = { checked ->
                        val next = when (scene) {
                            Scene.MAIN -> config.copy(mainEnabled = checked)
                            Scene.DETAIL -> config.copy(detailEnabled = checked)
                            Scene.CATALOG -> config.copy(catalogEnabled = checked)
                        }
                        change(next.copy(enabled = true))
                    },
                )
            }
            item {
                ModuleActionRow("恢复默认设置", Lucide.drawable.lucide_ic_ruler, RowAction.RESET) {
                    val scope = if (scene == Scene.MAIN) "尺寸、位置和主界面交互" else "尺寸和位置"
                    menu.confirm("恢复默认设置", "将${scene.label}底栏的${scope}恢复为默认值。", "恢复") {
                        val defaults = GlassBarsConfig()
                        if (scene == Scene.MAIN) {
                            change(config.copy(
                                main = defaults.main,
                                speedPercent = defaults.speedPercent,
                                capsulePercent = defaults.capsulePercent,
                                dragPercent = defaults.dragPercent,
                                haptics = defaults.haptics,
                            ))
                        } else resize(defaults.dimensions(scene))
                    }
                }
            }
        }
    }
    ModuleGroup("尺寸与位置") {
        CardListGroup {
            slider("高度", size.heightDp, GlassBarDimensions.MIN_HEIGHT..GlassBarDimensions.MAX_HEIGHT, " dp") {
                resize(size.copy(heightDp = it))
            }
            val auto = GlassBarDimensions.AUTO_WIDTH_TICK
            val width = if (size.widthPercent == 0) auto else size.widthPercent
            slider("宽度", width, auto..GlassBarDimensions.MAX_WIDTH, auto = auto) {
                resize(size.copy(widthPercent = if (it == auto) 0 else it))
            }
            slider("底部间距", size.bottomGapDp, -1..GlassBarDimensions.MAX_GAP, " dp", auto = -1) {
                resize(size.copy(bottomGapDp = it))
            }
        }
    }
    if (scene == Scene.MAIN) {
        ModuleGroup("主界面交互") {
            CardListGroup {
                slider("点击切换速度", config.speedPercent, 25..175) { change(config.copy(speedPercent = it)) }
                slider("选中胶囊大小", config.capsulePercent, 75..125) { change(config.copy(capsulePercent = it)) }
                slider("拖动强度", config.dragPercent, 0..200) { change(config.copy(dragPercent = it)) }
                item {
                    SettingsSwitchRow(
                        title = "拖动触感", summary = "跨过标签和松手时振动",
                        checked = config.haptics, onCheckedChange = { change(config.copy(haptics = it)) },
                    )
                }
            }
        }
    }
    ModuleGroup("共用玻璃效果") {
        CardListGroup {
            if (Build.VERSION.SDK_INT >= 33) {
                slider("背景模糊", config.blurRadiusDp, 0..14, " dp") { change(config.copy(blurRadiusDp = it)) }
                slider("玻璃折射", config.refractionPercent, 0..200) { change(config.copy(refractionPercent = it)) }
                slider("玻璃染色", config.surfacePercent, 0..100) { change(config.copy(surfacePercent = it)) }
                slider("边缘高光", config.highlightPercent, 0..200) { change(config.copy(highlightPercent = it)) }
                slider("悬浮阴影", config.shadowPercent, 0..200) { change(config.copy(shadowPercent = it)) }
                item {
                    SettingsSwitchRow(
                        title = "重力感应光照", summary = "高光随设备倾斜移动",
                        checked = config.tilt, onCheckedChange = { change(config.copy(tilt = it)) },
                    )
                }
            } else {
                item { BasicComponent(title = "半透明样式", summary = "Android 13 及以上支持完整玻璃效果") }
                slider("玻璃染色", config.surfacePercent, 0..100) { change(config.copy(surfacePercent = it)) }
            }
            item {
                SettingsSwitchRow(
                    title = "按压反馈", summary = "关闭后仍可拖动切换",
                    checked = config.press, onCheckedChange = { change(config.copy(press = it)) },
                )
            }
        }
    }
}

private fun CardListGroupScope.slider(
    title: String,
    value: Int,
    range: IntRange,
    unit: String = "%",
    auto: Int? = null,
    change: (Int) -> Unit,
) {
    item(key = title) {
        SliderPreference(
            title = title,
            insideMargin = settingsRowInsets,
            value = value.toFloat(),
            valueText = if (value == auto) "自动" else "$value$unit",
            valueRange = range.first.toFloat()..range.last.toFloat(),
            showKeyPoints = false,
            material = false,
            onValueChange = {
                val next = it.roundToInt().coerceIn(range)
                if (next != value) change(next)
            },
        )
    }
}
