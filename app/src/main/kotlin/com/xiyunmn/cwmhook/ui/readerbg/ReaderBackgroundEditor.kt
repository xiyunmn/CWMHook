package com.xiyunmn.cwmhook.ui.readerbg

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.Point
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.core.compose.ModuleHeader
import com.xiyunmn.cwmhook.core.compose.ModuleInput
import com.xiyunmn.cwmhook.core.compose.moduleInput
import com.xiyunmn.cwmhook.feature.readerbg.ReaderBackgroundRenderer
import com.xiyunmn.cwmhook.feature.readerbg.readerWindowSize
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Slider
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class BackgroundEdit(val original: ReaderBgPreset) {
    var value by mutableStateOf(original)
    var tab by mutableIntStateOf(0)
    var secondary by mutableStateOf(false)
    var scrollY = 0
    var cropDraft by mutableStateOf<ReaderBgPreset?>(null)
    var hex by mutableStateOf<String?>(null)
}

internal class ReaderBackgroundEditor(
    private val activity: Activity,
    private val hideKeyboard: () -> Unit,
    private val edit: BackgroundEdit,
    private val night: Boolean,
    private val finish: (ReaderBgPreset?) -> Unit,
) {
    private val preset get() = edit.value
    private val imageMode = preset.type == ReaderBgType.IMAGE
    private val defaults = if (night) ReaderBackgroundConfig.BUILT_IN_NIGHT_PRESETS.first()
        else ReaderBackgroundConfig.BUILT_IN_DAY_PRESETS.first()
    private val nameFocus = FocusRequester()
    private val hexFocus = FocusRequester()
    private var focusName by mutableStateOf(false)
    private var enlarged by mutableStateOf(false)
    private var scroll by mutableStateOf(ScrollState(edit.scrollY))
    private var viewportHeight by mutableIntStateOf(0)

    fun rememberScroll() {
        edit.scrollY = scroll.value
    }

    fun handleBack() {
        hideKeyboard()
        when {
            edit.cropDraft != null -> edit.cropDraft = null
            enlarged -> enlarged = false
            else -> finish(null)
        }
    }

    private fun complete() {
        if (edit.hex?.let { parseHex(it) == null } == true) {
            hexFocus.requestFocus()
            toast("请填写六位色值，例如 #F4ECD8")
            return
        }
        val title = preset.name.trim()
        if (title.isEmpty()) {
            selectTab(0)
            focusName = true
            toast("请填写背景名称")
            return
        }
        hideKeyboard()
        finish(preset.copy(name = title))
    }

    private fun selectTab(index: Int) {
        hideKeyboard()
        edit.tab = index
        edit.hex = null
        scroll = ScrollState(0)
    }

    private fun expandPreview() {
        hideKeyboard()
        enlarged = true
    }

    @Composable
    fun Content(modifier: Modifier = Modifier) {
        BoxWithConstraints(modifier.fillMaxSize().background(COUITheme.colorScheme.backgroundWithCard)) {
            // 输入法会缩短外层安全区，保持输入框所在的布局分支和焦点稳定。
            val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            val compact = maxHeight < 440.dp
            val crop = edit.cropDraft
            when {
                crop != null -> CropPanel(crop, landscape)
                enlarged -> ReadingSample(Modifier.fillMaxSize().clickable(onClick = ::handleBack))
                else -> Column(Modifier.fillMaxSize()) {
                    ModuleHeader(
                        title = if (night) "编辑夜间背景" else "编辑日间背景",
                        onBack = ::handleBack,
                    ) {
                        TextButton(
                            pressScaleEnabled = false,
                            textStyle = controlStyle(),
                            text = "还原",
                            onClick = {
                                edit.value = edit.original
                                selectTab(edit.tab)
                            },
                            minWidth = 0.dp,
                            colors = ButtonDefaults.textButtonColorsBorderless(),
                        )
                    }
                    if (landscape) {
                        Row(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                            Preview(Modifier.weight(0.42f))
                            Controls(Modifier.weight(0.58f).padding(start = 16.dp))
                        }
                    } else {
                        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                            if (!compact) Preview(Modifier.weight(0.30f))
                            Controls(Modifier.weight(0.70f))
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TextButton(
                            pressScaleEnabled = false,
                            textStyle = controlStyle(),
                            text = "预览",
                            onClick = ::expandPreview,
                            modifier = Modifier.weight(1f),
                            minWidth = 0.dp,
                            colors = ButtonDefaults.textButtonColorsBorderless(),
                        )
                        TextButton(
                            pressScaleEnabled = false,
                            textStyle = controlStyle(),
                            text = "完成编辑",
                            onClick = ::complete,
                            modifier = Modifier.weight(1.5f),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun Preview(modifier: Modifier) {
        Column(modifier) {
            ReadingSample(
                Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = ::expandPreview),
            )
            val bg = AndroidColor.luminance(ReaderBackgroundRenderer.representativeColor(preset))
            val auxiliary = edit.secondary && edit.tab == 1
            val fg = AndroidColor.luminance(if (auxiliary) preset.secondaryTextColor else preset.textColor)
            val ratio = (max(bg, fg) + 0.05f) / (min(bg, fg) + 0.05f)
            val field = if (auxiliary) "辅助文字" else "正文"
            val prefix = field + if (imageMode) "对比度约 " else "对比度 "
            val hint = if (ratio < 4.5f) "  ·  建议提高对比度" else ""
            Text(
                prefix + String.format(Locale.ROOT, "%.1f ∶ 1", ratio) + hint,
                modifier = Modifier.padding(vertical = 8.dp),
                style = COUITheme.textStyles.bodyS,
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                color = if (ratio < 4.5f) COUITheme.colorScheme.error else COUITheme.colorScheme.labelSecondary,
            )
        }
    }

    @Composable
    private fun ReadingSample(modifier: Modifier) {
        Box(
            modifier.background(Color(preset.backgroundColor))
                .semantics { contentDescription = if (enlarged) "收起阅读预览" else "放大阅读预览" },
            contentAlignment = Alignment.Center,
        ) {
            if (imageMode) {
                val size = remember { Point().also { readerWindowSize(activity, it) } }
                BackgroundImage(preset, size)
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(
                    "第一章　风起",
                    color = Color(preset.secondaryTextColor),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                )
                Text(
                    "　　风穿过竹林，几片叶子落在窗前。远处的山还笼着一层薄雾。",
                    modifier = Modifier.padding(top = 8.dp),
                    color = Color(preset.textColor),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    lineHeight = 23.sp,
                )
            }
        }
    }

    @Composable
    private fun Controls(modifier: Modifier) {
        Column(
            modifier.onSizeChanged { viewportHeight = it.height }.verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SegmentButton(
                dragAnimationEnabled = false,
                textStyle = controlStyle(),
                items = listOf(if (imageMode) "图片" else "底色", "文字"),
                selectedIndex = edit.tab,
                onSelectedIndexChange = { if (it != edit.tab) selectTab(it) },
                modifier = Modifier.fillMaxWidth(),
            )
            if (edit.tab == 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Input(
                        value = preset.name,
                        label = "背景名称",
                        limit = 32,
                        modifier = Modifier.weight(1f).focusRequester(nameFocus),
                    ) { edit.value = preset.copy(name = it) }
                    LaunchedEffect(focusName) {
                        if (focusName) {
                            nameFocus.requestFocus()
                            focusName = false
                        }
                    }
                    if (imageMode) {
                        TextButton(
                            pressScaleEnabled = false,
                            textStyle = controlStyle(),
                            text = "调整图片",
                            onClick = {
                                hideKeyboard()
                                edit.cropDraft = preset
                            },
                            minWidth = 0.dp,
                            colors = ButtonDefaults.textButtonColorsBorderless(),
                        )
                    }
                }
            }
            when {
                edit.tab == 1 -> TextControls()
                imageMode -> {
                    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(12.dp)) {
                        Level("不透明度", (preset.overlayAlpha * 100f / 255).roundToInt(), 88, "%") {
                            edit.value = preset.copy(overlayAlpha = (it * 2.55f).roundToInt())
                        }
                        Level("模糊", preset.blurRadius, 18) { edit.value = preset.copy(blurRadius = it) }
                    }
                    ColorControls(preset.overlayColor, 0xFF0E151C.toInt(), "遮罩颜色") {
                        edit.value = preset.copy(overlayColor = it)
                    }
                }
                else -> ColorControls(preset.backgroundColor, defaults.backgroundColor, "背景颜色") {
                    edit.value = preset.copy(backgroundColor = it)
                }
            }
        }
    }

    @Composable
    private fun TextControls() {
        SegmentButton(
            dragAnimationEnabled = false,
            textStyle = controlStyle(),
            items = listOf("正文", "章节与页码"),
            selectedIndex = if (edit.secondary) 1 else 0,
            onSelectedIndexChange = {
                edit.secondary = it == 1
                selectTab(1)
            },
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(
            pressScaleEnabled = false,
            textStyle = controlStyle(),
            text = "自动匹配文字颜色",
            onClick = {
                val (body, secondary) = ReaderBackgroundConfigStore.recommendedTextColors(
                    ReaderBackgroundRenderer.representativeColor(preset),
                )
                edit.value = preset.copy(textColor = body, secondaryTextColor = secondary)
                selectTab(1)
            },
            minWidth = 0.dp,
            colors = ButtonDefaults.textButtonColorsBorderless(),
            modifier = Modifier.fillMaxWidth(),
        )
        val defaultColor = when {
            imageMode && edit.secondary -> 0xFFB8C2CE.toInt()
            imageMode -> 0xFFF2F5F8.toInt()
            edit.secondary -> defaults.secondaryTextColor
            else -> defaults.textColor
        }
        val field = if (edit.secondary) "辅助文字" else "正文颜色"
        val current = if (edit.secondary) preset.secondaryTextColor else preset.textColor
        ColorControls(current, defaultColor, field) { color ->
            edit.value = if (edit.secondary) preset.copy(secondaryTextColor = color) else preset.copy(textColor = color)
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun Input(
        value: String,
        label: String,
        limit: Int,
        modifier: Modifier,
        error: Boolean = false,
        change: (String) -> Unit,
    ) {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val bringIntoView = remember { BringIntoViewRequester() }
        var focused by remember { mutableStateOf(false) }
        LaunchedEffect(focused, viewportHeight) {
            if (focused && viewportHeight > 0) bringIntoView.bringIntoView()
        }
        TextField(
            value = value,
            onValueChange = { if (it.length <= limit || it.length < value.length) change(it) },
            label = label,
            modifier = modifier.bringIntoViewRequester(bringIntoView).moduleInput().onFocusChanged { focused = it.hasFocus },
            singleLine = true,
            minHeight = ModuleInput.minHeight,
            insideMargin = ModuleInput.boxPadding,
            useLabelAsPlaceholder = true,
            textStyle = ModuleInput.textStyle,
            backgroundMode = TextFieldMode.Rectangle,
            isError = error,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onDone = {
                focus.clearFocus()
                keyboard?.hide()
            }),
        )
    }

    @Composable
    private fun ColorControls(color: Int, default: Int, field: String, applyColor: (Int) -> Unit) {
        var hsv by remember(field, scroll) { mutableStateOf(hsvFor(color)) }
        val hex = edit.hex ?: toHex(color)
        val invalid = parseHex(hex) == null
        fun setColor(value: Int) {
            edit.hex = null
            applyColor(value)
        }
        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(12.dp)) {
            val colors = listOf(
                default, AndroidColor.WHITE, 0xFFF8E9D1.toInt(), 0xFFDFEEE2.toInt(), 0xFFE1ECF8.toInt(), 0xFFEEE5F6.toInt(),
                AndroidColor.BLACK, 0xFF42454A.toInt(), 0xFF594231.toInt(), 0xFF254738.toInt(), 0xFF223B55.toInt(), 0xFF483458.toInt(),
            )
            colors.chunked(6).forEachIndexed { row, group ->
                Row(Modifier.fillMaxWidth()) {
                    group.forEachIndexed { index, candidate ->
                        val initial = row == 0 && index == 0
                        val label = if (initial) "默认颜色 " else "颜色 "
                        Box(
                            Modifier.weight(1f).heightIn(min = 44.dp).clip(CircleShape)
                                .semantics { contentDescription = label + toHex(candidate) }
                                .clickable {
                                    hideKeyboard()
                                    hsv = hsvFor(candidate)
                                    setColor(candidate)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Swatch(candidate, colors.indexOf(color) == row * 6 + index, initial)
                        }
                    }
                }
            }
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(field, fontSize = 15.sp, fontWeight = FontWeight.Normal, modifier = Modifier.padding(end = 8.dp))
                Swatch(color, color !in colors, false)
                Input(
                    value = hex,
                    label = field + "色值",
                    limit = 7,
                    modifier = Modifier.weight(1f).padding(start = 8.dp).focusRequester(hexFocus),
                    error = invalid,
                ) { value ->
                    edit.hex = value
                    parseHex(value)?.let {
                        hsv = hsvFor(it)
                        applyColor(it)
                    }
                }
            }
            if (invalid) {
                Text(
                    "请输入六位色值，例如 #F4ECD8",
                    color = COUITheme.colorScheme.error,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                )
            }
            listOf("色相", "饱和度", "明度").forEachIndexed { index, title ->
                val scale = if (index == 0) 1f else 100f
                Level(title, (hsv[index] * scale).roundToInt(), if (index == 0) 360 else 100, if (index == 0) "°" else "%") {
                    hsv = hsv.copyOf().also { channels -> channels[index] = it / scale }
                    setColor(AndroidColor.HSVToColor(hsv))
                }
            }
        }
    }

    @Composable
    private fun Swatch(color: Int, active: Boolean, initial: Boolean) {
        val shape = CircleShape
        val scheme = COUITheme.colorScheme
        Box(
            Modifier.size(36.dp)
                .then(if (active) Modifier.border(2.dp, scheme.primary, shape) else Modifier)
                .padding(4.dp).background(Color(color), shape).border(1.dp, scheme.divider, shape),
            contentAlignment = Alignment.Center,
        ) {
            if (initial) {
                Text("默认", fontSize = 10.sp, color = if (AndroidColor.luminance(color) > 0.18f) Color.Black else Color.White)
            }
        }
    }

    @Composable
    private fun Level(title: String, value: Int, limit: Int, suffix: String = "", onChange: (Int) -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Normal, modifier = Modifier.widthIn(min = 64.dp))
            Slider(
                value = value.toFloat(),
                onValueChange = { onChange(it.roundToInt()) },
                modifier = Modifier.weight(1f).semantics { contentDescription = title },
                valueRange = 0f..limit.toFloat(),
                showKeyPoints = false,
                material = false,
            )
            Text(
                "$value$suffix",
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.widthIn(min = 44.dp),
                textAlign = TextAlign.End,
            )
        }
    }

    @Composable
    private fun CropPanel(value: ReaderBgPreset, landscape: Boolean) {
        val pad = if (landscape) 8.dp else 16.dp
        Box(Modifier.fillMaxSize().background(COUITheme.colorScheme.mask)) {
            Box(Modifier.matchParentSize().clickable(onClick = ::handleBack))
            Card(Modifier.fillMaxSize().padding(pad), insideMargin = PaddingValues(pad)) {
                Text("调整图片", fontSize = 16.sp, fontWeight = FontWeight.Normal, modifier = Modifier.padding(bottom = 8.dp))
                AndroidView(
                    factory = { ReaderCropView(activity, value) { edit.cropDraft = it } },
                    update = { it.show(value) },
                    modifier = Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(12.dp)),
                )
                Text(
                    "拖动图片，双指缩放  ·  ${value.zoom}%",
                    modifier = Modifier.padding(vertical = 8.dp),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                    color = COUITheme.colorScheme.labelSecondary,
                )
                Row(Modifier.fillMaxWidth()) {
                    TextButton(
                        pressScaleEnabled = false,
                        textStyle = controlStyle(),
                        text = "重置",
                        onClick = {
                            edit.cropDraft = preset.copy(zoom = 100, offsetX = 50, offsetY = 50, rotationDegrees = 0, mirrored = false)
                        },
                        modifier = Modifier.weight(1f),
                        minWidth = 0.dp,
                        colors = ButtonDefaults.textButtonColorsBorderless(),
                    )
                    TextButton(
                        pressScaleEnabled = false,
                        textStyle = controlStyle(),
                        text = "旋转 90°",
                        onClick = {
                            val angle = if (value.mirrored) 270 else 90
                            edit.cropDraft = value.copy(
                                rotationDegrees = (value.rotationDegrees + angle) % 360,
                                offsetX = 100 - value.offsetY,
                                offsetY = value.offsetX,
                            )
                        },
                        modifier = Modifier.weight(1.25f),
                        minWidth = 0.dp,
                        colors = ButtonDefaults.textButtonColorsBorderless(),
                    )
                    TextButton(
                        pressScaleEnabled = false,
                        textStyle = controlStyle(),
                        text = "镜像",
                        onClick = { edit.cropDraft = value.copy(mirrored = !value.mirrored, offsetX = 100 - value.offsetX) },
                        modifier = Modifier.weight(1f),
                        minWidth = 0.dp,
                        colors = if (value.mirrored) ButtonDefaults.textButtonColorsPrimary()
                            else ButtonDefaults.textButtonColorsBorderless(),
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        pressScaleEnabled = false,
                        textStyle = controlStyle(),
                        text = "取消",
                        onClick = ::handleBack,
                        modifier = Modifier.weight(1f),
                        minWidth = 0.dp,
                        colors = ButtonDefaults.textButtonColorsBorderless(),
                    )
                    TextButton(
                        pressScaleEnabled = false,
                        textStyle = controlStyle(),
                        text = "确定",
                        onClick = {
                            edit.value = edit.cropDraft ?: value
                            edit.cropDraft = null
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        }
    }

    @Composable
    private fun controlStyle() = COUITheme.textStyles.bodyL.copy(fontSize = 15.sp, fontWeight = FontWeight.Normal)

    private fun hsvFor(color: Int) = FloatArray(3).also { AndroidColor.colorToHSV(color, it) }

    private fun parseHex(value: String): Int? {
        val digits = value.trim().removePrefix("#")
        if (digits.length != 6 || digits.any { !it.isDigit() && it.lowercaseChar() !in 'a'..'f' }) return null
        return digits.toIntOrNull(16)?.or(AndroidColor.BLACK)
    }

    private fun toHex(color: Int) = String.format(Locale.ROOT, "#%06X", color and 0xFFFFFF)
    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
}

@Composable
internal fun BoxScope.BackgroundImage(preset: ReaderBgPreset, size: Point? = null) {
    // 预览复用阅读器的异步缩略图、裁剪矩阵和柔焦缓存，图层上方的文字与交互由 Compose 绘制。
    AndroidView(
        factory = { context ->
            ImageView(context).apply {
                scaleType = if (size == null) ImageView.ScaleType.FIT_XY else ImageView.ScaleType.CENTER_CROP
            }
        },
        modifier = Modifier.matchParentSize(),
        update = { ReaderBackgroundRenderer.bindPreview(it, preset, size) },
        onReset = null,
        onRelease = { it.setImageDrawable(null) },
    )
}
