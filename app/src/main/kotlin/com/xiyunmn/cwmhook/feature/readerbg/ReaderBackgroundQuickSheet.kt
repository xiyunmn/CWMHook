package com.xiyunmn.cwmhook.feature.readerbg

import android.app.Activity
import android.app.Dialog
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgNightPolicy
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.compose.ModuleBottomSheet
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.ModuleToggle
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.setModuleOverlayContent
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Slider
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal class ReaderBackgroundQuickSheet(
    private val activity: Activity,
    private val onChanged: () -> Unit,
    private val onOpenFullManager: (Boolean) -> Unit,
    private val onClosed: (ReaderBackgroundQuickSheet) -> Unit,
) {
    private var dialog: Dialog? = null
    private var editingNightSlot by mutableStateOf(false)
    private var config by mutableStateOf(ReaderBackgroundConfig())
    private var pendingImage by mutableStateOf<ReaderBgPreset?>(null)
    private var pendingWrites = 0
    private var afterSave: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private val saveSliders = Runnable { flushSliders() }

    private fun ownerAlive() = !XposedCompat.isRetiring() && !activity.isFinishing && !activity.isDestroyed

    fun show() {
        if (!ownerAlive() || dialog != null) return
        val d = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        dialog = d
        // 与上一次关闭时的保存共用串行队列，快速重开也能读到最新值。
        configTask({ ReaderBackgroundConfigStore.readLocal(activity.applicationContext) }) { loaded ->
            if (dialog !== d || !ownerAlive()) return@configTask
            if (loaded == null) {
                release()
                Toast.makeText(activity, "读取阅读背景失败", Toast.LENGTH_SHORT).show()
                return@configTask
            }
            config = loaded
            showContent(d)
        }
    }

    private fun showContent(d: Dialog) {
        editingNightSlot = HostSkinResolver.currentSkinKey(activity) == "night"
        var open by mutableStateOf(true)
        d.setModuleOverlayContent(activity, onBack = { open = false }) {
            ModuleBottomSheet(
                show = open,
                enableWindowDim = false,
                onDismissRequest = { open = false },
                onDismissFinished = { if (dialog === d) dismiss() },
            ) { Sheet() }
        }
        d.setOnDismissListener { if (dialog === d) release() }
        runCatching { d.show() }.onFailure {
            release()
            ModuleFileLogger.w(TAG, "Cannot show reader background sheet", it)
        }
    }

    fun dismiss() {
        val d = dialog ?: return
        d.setOnDismissListener(null)
        release()
        if (d.isShowing) runCatching { d.dismiss() }
    }

    private fun release() {
        dialog = null
        afterSave = null
        flushSliders()
        onClosed(this)
    }

    fun applySavedConfig(saved: ReaderBackgroundConfig) {
        if (dialog?.isShowing == true && pendingWrites == 0 && pendingImage == null) config = saved
    }

    @Composable
    private fun Sheet() {
        val nativeNight = editingNightSlot && config.nightPolicy == ReaderBgNightPolicy.AUTO_PAUSE
        val active = if (editingNightSlot) config.nightPreset() else config.dayPreset()
        val selected = active.takeIf { config.enabled && !nativeNight }
        val colors = COUITheme.colorScheme
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 312.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            Column(
                Modifier.fillMaxWidth().heightIn(max = maxHeight * 0.9f)
                    .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SheetActions(stacked)
                if (nativeNight) {
                    Text(
                        "夜间使用刺猬猫默认背景，选择下方背景可更换",
                        style = COUITheme.textStyles.bodyS,
                        color = colors.labelSecondary,
                    )
                }
                PresetStrip(selected?.id)
                if (selected?.type == ReaderBgType.IMAGE && !selected.builtIn) {
                    key(editingNightSlot, selected.id) {
                        ImageControls(pendingImage ?: selected)
                    }
                }
            }
        }
    }

    @Composable
    private fun SheetActions(stacked: Boolean) {
        val title = stringResource(R.string.reader_bg_title)
        val switchLabel = stringResource(R.string.reader_bg_enabled)
        val manage = stringResource(R.string.reader_bg_open_manager)
        val importLabel = stringResource(R.string.reader_bg_import)
        val spacing = Arrangement.spacedBy(10.dp)
        val actionWidth = Modifier.width(110.dp)
        val openManager = { whenSaved { onOpenFullManager(editingNightSlot) } }
        val addImage = {
            val night = editingNightSlot
            whenSaved { importPhoto(night) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = spacing) {
            Text(title, style = COUITheme.textStyles.headlineXS, modifier = if (stacked) Modifier.weight(1f) else Modifier)
            ModuleToggle(
                checked = config.enabled,
                onCheckedChange = { updateConfig(config.copy(enabled = it)) },
                modifier = Modifier.semantics { contentDescription = switchLabel },
            )
            if (!stacked) {
                Spacer(Modifier.weight(1f))
                SheetAction(manage, Lucide.drawable.lucide_ic_layout_grid, actionWidth, openManager)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = spacing) {
            SegmentButton(
                items = listOf(stringResource(R.string.reader_bg_day), stringResource(R.string.reader_bg_night)),
                selectedIndex = if (editingNightSlot) 1 else 0,
                onSelectedIndexChange = {
                    val night = it == 1
                    if (night != editingNightSlot) updateConfig(config, nextNight = night)
                },
                modifier = Modifier.weight(1f),
            )
            if (!stacked) SheetAction(importLabel, Lucide.drawable.lucide_ic_image_plus, actionWidth, addImage)
        }
        if (stacked) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = spacing) {
                SheetAction(manage, Lucide.drawable.lucide_ic_layout_grid, Modifier.weight(1f), openManager)
                SheetAction(importLabel, Lucide.drawable.lucide_ic_image_plus, Modifier.weight(1f), addImage)
            }
        }
    }

    @Composable
    private fun SheetAction(label: String, icon: Int, modifier: Modifier, onClick: () -> Unit) {
        val colors = COUITheme.colorScheme
        Button(
            onClick = onClick,
            modifier = modifier.cancelMovedTaps(),
            minWidth = 0.dp,
            minHeight = 44.dp,
            cornerRadius = 22.dp,
            insideMargin = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
            pressScaleEnabled = false,
            colors = ButtonDefaults.buttonColors(color = colors.cardBackground, contentColor = colors.primaryText),
        ) {
            ModuleIcon(icon, Modifier.size(18.dp), tint = colors.primaryText)
            Text(
                text = label,
                modifier = Modifier.padding(start = 6.dp),
                color = colors.primaryText,
                style = COUITheme.textStyles.buttonM,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    private fun PresetStrip(selectedId: String?) {
        val presets = remember(config, editingNightSlot) {
            config.customItems.map { config.presetFor(it, editingNightSlot) } +
                ReaderBackgroundConfig.orderedColors(editingNightSlot)
        }
        val selectedIndex = presets.indexOfFirst { it.id == selectedId }
        val gap = 10.dp
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            // 连续导入的两个不同背景都可能位于索引 0，不能沿用上一张的滚动锚点。
            val list = remember(selectedId, selectedIndex, editingNightSlot, maxWidth, density) {
                // 初次测量就定位到选中项，避免入场时先构造列表开头再跳到中间。
                val stride = with(density) { THUMB_WIDTH.roundToPx() + gap.roundToPx() }
                val center = with(density) { ((maxWidth - THUMB_WIDTH) / 2).roundToPx() }
                val start = (selectedIndex * stride - center).coerceAtLeast(0)
                LazyListState(start / stride, start % stride)
            }
            LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(gap)) {
                items(presets, key = { it.id }) { preset ->
                    val active = selectedId == preset.id
                    val preview = pendingImage?.takeIf { active && it.id == preset.id } ?: preset
                    Thumb(preview, active) { updateConfig(config.select(preset, editingNightSlot)) }
                }
            }
        }
    }

    @Composable
    private fun Thumb(preset: ReaderBgPreset, active: Boolean, choose: () -> Unit) {
        val colors = COUITheme.colorScheme
        val shape = RoundedCornerShape(12.dp)
        Column(
            Modifier.width(THUMB_WIDTH).clip(shape).semantics { selected = active }.clickable(role = Role.Button, onClick = choose),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.fillMaxWidth().height(80.dp).clip(shape)
                    .background(Color(preset.backgroundColor)),
                contentAlignment = Alignment.Center,
            ) {
                if (preset.type == ReaderBgType.IMAGE) {
                    AndroidView(
                        factory = { context -> ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY } },
                        modifier = Modifier.matchParentSize(),
                        update = { ReaderBackgroundRenderer.bindPreview(it, preset) },
                        onReset = null,
                        onRelease = { it.setImageDrawable(null) },
                    )
                }
                Box(Modifier.matchParentSize().border(if (active) 2.dp else 1.dp, if (active) colors.primary else colors.divider, shape))
                Text("Aa", color = Color(preset.textColor), fontFamily = FontFamily.Serif, fontSize = 18.sp)
            }
            Text(
                preset.name,
                modifier = Modifier.padding(top = 4.dp),
                style = COUITheme.textStyles.bodyS,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (active) colors.primaryText else colors.labelSecondary,
            )
        }
    }

    @Composable
    private fun ImageControls(image: ReaderBgPreset) {
        Level("遮罩不透明度", image.overlayAlpha, 225, "${(image.overlayAlpha * 100 / 255f).roundToInt()}%") {
            copy(overlayAlpha = it)
        }
        Level("模糊", image.blurRadius, 18, if (image.blurRadius == 0) "原图" else image.blurRadius.toString()) {
            copy(blurRadius = it)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("文字颜色", style = COUITheme.textStyles.bodyM, modifier = Modifier.weight(1f))
            SegmentButton(
                items = listOf(stringResource(R.string.reader_bg_dark_text), stringResource(R.string.reader_bg_light_text)),
                selectedIndex = if (AndroidColor.luminance(image.textColor) > 0.5f) 1 else 0,
                onSelectedIndexChange = { index ->
                    val current = pendingImage ?: image
                    val updated = if (index == 1) {
                        current.copy(
                            textColor = 0xFFF2F5F8.toInt(),
                            secondaryTextColor = 0xFFB8C2CE.toInt(),
                            overlayColor = 0xFF0E151C.toInt(),
                        )
                    } else {
                        current.copy(
                            textColor = 0xFF22252A.toInt(),
                            secondaryTextColor = 0xFF5D6470.toInt(),
                            overlayColor = 0xFFFFFFFF.toInt(),
                        )
                    }
                    updateConfig(config, updated)
                },
                modifier = Modifier.weight(2f),
            )
        }
    }

    @Composable
    private fun Level(
        title: String,
        value: Int,
        limit: Int,
        formatted: String,
        adjust: ReaderBgPreset.(Int) -> ReaderBgPreset,
    ) {
        var tracking by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = COUITheme.textStyles.bodyM, modifier = Modifier.width(96.dp))
            Slider(
                value = value.toFloat(),
                onValueChange = { next ->
                    if (dialog?.isShowing != true || !ownerAlive()) return@Slider
                    val current = pendingImage ?: if (editingNightSlot) config.nightPreset() else config.dayPreset()
                    val updated = current.adjust(next.roundToInt())
                    if (updated == current) return@Slider
                    if (pendingImage == null && !ModuleLifetime.beginTask()) return@Slider
                    pendingImage = updated
                    // 无障碍调整没有拖动结束事件，静止后提交。
                    if (!tracking) scheduleSave()
                },
                onValueChangeFinished = ::flushSliders,
                modifier = Modifier.weight(1f).semantics { contentDescription = title }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            tracking = true
                            main.removeCallbacks(saveSliders)
                            try {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                } while (event.changes.any { it.pressed })
                            } finally {
                                tracking = false
                                if (pendingImage != null) scheduleSave()
                            }
                        }
                    },
                valueRange = 0f..limit.toFloat(),
                showKeyPoints = false,
                material = false,
            )
            Text(
                formatted,
                modifier = Modifier.width(48.dp),
                textAlign = TextAlign.End,
                color = COUITheme.colorScheme.primaryText,
                style = COUITheme.textStyles.bodyS,
            )
        }
    }

    private fun importPhoto(night: Boolean) {
        val ownerDialog = dialog ?: return
        ReaderBackgroundImporter.launch(activity, targetNightSlot = night) { owner, _ ->
            if (!ownerAlive()) return@launch
            if (dialog === ownerDialog && ownerDialog.isShowing) {
                // 导入器已提交新图和选中状态，展示实际写入的日夜槽位。
                editingNightSlot = night
                config = ReaderBackgroundConfigStore.readLocal(owner)
            }
            onChanged()
        }
    }

    private fun whenSaved(action: () -> Unit) {
        if (!ownerAlive() || dialog?.isShowing != true || afterSave != null) return
        afterSave = action
        openIfReady()
    }

    private fun openIfReady() {
        if (afterSave == null || dialog?.isShowing != true) return
        flushSliders()
        if (pendingWrites != 0) return
        val action = afterSave ?: return
        afterSave = null
        action()
    }

    private fun scheduleSave() {
        main.removeCallbacks(saveSliders)
        if (!main.postDelayed(saveSliders, 250L)) flushSliders()
    }

    private fun flushSliders() {
        if (pendingImage != null) updateConfig(config)
    }

    private fun endSliderEdit() {
        if (pendingImage == null) return
        main.removeCallbacks(saveSliders)
        pendingImage = null
        ModuleLifetime.finishTask()
    }

    private fun updateConfig(
        next: ReaderBackgroundConfig,
        image: ReaderBgPreset? = pendingImage,
        nextNight: Boolean = editingNightSlot,
    ) {
        try {
            // 切换时仍按拖动开始的槽位合并，避免把待保存的日间参数带进夜间。
            val merged = if (image == null) next else next.withPreset(image, editingNightSlot)
            editingNightSlot = nextNight
            if (merged != config) save(merged)
        } finally {
            endSliderEdit()
        }
    }

    private fun save(next: ReaderBackgroundConfig) {
        val previous = config
        val target = next.copy(version = if (previous.version == Int.MAX_VALUE) 1 else previous.version + 1)
        // 下次点击以最新提交的内容为基础，较早的成功回调只刷新阅读器。
        config = target
        pendingWrites++
        val context = activity.applicationContext
        configTask({
            synchronized(ReaderBackgroundConfigStore) {
                val current = ReaderBackgroundConfigStore.readLocal(context)
                if (current == previous && ReaderBackgroundConfigStore.writeLocal(context, target)) target else current
            }
        }) { saved ->
            pendingWrites--
            if (!ownerAlive()) return@configTask
            if (saved == target) {
                onChanged()
                openIfReady()
            } else if (pendingWrites == 0) {
                endSliderEdit()
                afterSave = null
                Toast.makeText(activity, "阅读背景保存失败，请重试", Toast.LENGTH_SHORT).show()
                if (dialog?.isShowing != true) return@configTask
                config = saved ?: ReaderBackgroundConfigStore.readLocal(context)
            }
        }
    }

    private fun configTask(work: () -> ReaderBackgroundConfig, deliver: (ReaderBackgroundConfig?) -> Unit) {
        if (!ModuleLifetime.beginTask()) return
        fun complete(result: ReaderBackgroundConfig?) {
            try {
                deliver(result)
            } finally {
                ModuleLifetime.finishTask()
            }
        }
        try {
            worker.execute {
                var posted = false
                try {
                    val result = runCatching(work).onFailure {
                        ModuleFileLogger.w(TAG, "Background settings task failed", it)
                    }.getOrNull()
                    posted = main.post { complete(result) }
                } finally {
                    if (!posted) ModuleLifetime.finishTask()
                }
            }
        } catch (failure: Throwable) {
            ModuleFileLogger.w(TAG, "Cannot schedule background settings task", failure)
            complete(null)
        }
    }

    private companion object {
        const val TAG = "CWMHook.ReaderBg"
        val THUMB_WIDTH = 72.dp
        val worker = ThreadPoolExecutor(
            0, 1, 5L, TimeUnit.SECONDS, LinkedBlockingQueue(),
        ) { task -> Thread(task, "CWMHook-QuickBackground") }
    }
}
