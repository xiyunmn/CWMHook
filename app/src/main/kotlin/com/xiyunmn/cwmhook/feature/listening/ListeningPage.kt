package com.xiyunmn.cwmhook.feature.listening

import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.InfiniteProgressIndicator
import io.github.suqi8.coui.kmp.basic.Slider
import io.github.suqi8.coui.kmp.basic.SliderDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.squircle.squircleClip
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.roundToInt

@Composable
internal fun ListeningPage(player: ListeningPlayer, modifier: Modifier = Modifier) {
    val theme = player.theme
    val background = remember(theme) {
        Brush.verticalGradient(0f to Color(theme.top), .62f to Color(theme.page), 1f to Color(theme.page))
    }
    BoxWithConstraints(modifier.fillMaxSize().background(background), contentAlignment = Alignment.Center) {
        val wide = maxWidth >= 480.dp && maxWidth > maxHeight
        val compact = maxHeight < 610.dp
        val shortPortrait = !wide && maxHeight < 490.dp
        val tight = maxHeight < 340.dp || (shortPortrait && maxHeight < 440.dp)
        val inset = if (maxWidth < 360.dp) 12.dp else 16.dp
        Column(
            Modifier.widthIn(max = if (wide) 920.dp else 560.dp).fillMaxSize()
                .padding(horizontal = inset).padding(top = if (tight) 0.dp else 6.dp, bottom = if (compact) 4.dp else 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PlayerHeader(player, tight)
            if (wide) {
                Row(
                    Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Column(Modifier.weight(.85f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                        BookInfo(player, compact = true)
                    }
                    Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                        PlaybackControls(player, compact = true, tight = tight, wide = true)
                    }
                }
                PlayerTools(player, tight)
            } else {
                if (shortPortrait) ShortBookInfo(player, tight) else BookInfo(player, compact)
                PlaybackControls(player, compact, tight)
            }
        }
    }
}

@Composable
private fun PlayerHeader(player: ListeningPlayer, tight: Boolean) {
    val phase = player.state.phase
    val theme = player.theme
    val status = when (phase) {
        PlayerPhase.LOADING -> R.string.listening_player_loading
        PlayerPhase.GENERATING -> R.string.listening_player_generating
        PlayerPhase.READING -> R.string.listening_player_reading
        PlayerPhase.PAUSED -> R.string.listening_player_paused
        PlayerPhase.FAILED -> R.string.listening_player_failed
    }
    val tint by animateColorAsState(
        when (phase) {
            PlayerPhase.FAILED -> COUITheme.colorScheme.error
            PlayerPhase.PAUSED -> Color(theme.sub)
            else -> Color(theme.link)
        },
        label = "playerStatus",
    )
    Row(Modifier.fillMaxWidth().height(if (tight) 44.dp else 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            val collapseLabel = stringResource(R.string.listening_player_collapse)
            IconButton(
                onClick = { player.collapse() }, modifier = Modifier.size(44.dp).semantics {
                    contentDescription = collapseLabel
                },
                material = false, backgroundColor = Color(theme.surface), cornerRadius = 22.dp,
            ) {
                PlayerGlyph(PlayerIcon.DOWN, theme.text, 21.dp)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (phase == PlayerPhase.READING) PlayerGlyph(PlayerIcon.AUDIO, tint.toArgb(), 17.dp)
            Text(stringResource(status), style = COUITheme.textStyles.buttonM, color = tint, maxLines = 1)
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            Button(
                onClick = player.onStop, minWidth = 0.dp, minHeight = 44.dp, cornerRadius = 22.dp,
                insideMargin = PaddingValues(horizontal = 14.dp),
                colors = ButtonDefaults.buttonColors(color = Color(theme.surface), contentColor = Color(theme.text)),
            ) {
                Box(Modifier.size(11.dp).clip(RoundedCornerShape(3.dp)).background(Color(theme.text)))
                Text(
                    stringResource(R.string.listening_player_stop), Modifier.padding(start = 6.dp),
                    color = Color(theme.text), style = COUITheme.textStyles.buttonM, maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.BookInfo(player: ListeningPlayer, compact: Boolean) {
    PlayerCover(player, compact, Modifier.fillMaxWidth().weight(if (compact) 1.55f else 2f))
    BookTitle(player, compact, TextAlign.Center)
}

@Composable
private fun ShortBookInfo(player: ListeningPlayer, tight: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PlayerCover(player, compact = true, modifier = Modifier.size(72.dp, if (tight) 80.dp else 96.dp))
        Column(Modifier.weight(1f)) {
            BookTitle(player, compact = true, alignment = TextAlign.Start)
        }
    }
}

@Composable
private fun PlayerCover(player: ListeningPlayer, compact: Boolean, modifier: Modifier) {
    val book = player.session.book
    BoxWithConstraints(
        modifier
            .pointerInput(player) {
                var distance = 0f
                detectVerticalDragGestures(
                    onDragStart = { distance = 0f },
                    onVerticalDrag = { _, delta ->
                        distance += delta
                        if (distance > minOf(130.dp.toPx(), size.height * .42f)) player.collapse()
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val gap = if (compact) 10.dp else 28.dp
        val width = minOf(208.dp, maxWidth * .78f, (maxHeight - gap) * .75f)
        val radius = if (width < 100.dp) 10 else 18
        if (width > 0.dp) {
            AndroidView(
                factory = {
                    ListeningCover(player.activity, book.bookTitle, radius).apply {
                        var loaded = false
                        addOnLayoutChangeListener { view, left, top, right, bottom, _, _, _, _ ->
                            val w = right - left
                            val h = bottom - top
                            if (w > 0 && h > 0 && !loaded) {
                                // 宿主图片加载器从布局参数读取目标尺寸。
                                loaded = true
                                if (view.layoutParams?.width != w || view.layoutParams?.height != h) {
                                    view.layoutParams = ViewGroup.LayoutParams(w, h)
                                }
                                load(book.coverUrl)
                            }
                        }
                    }
                },
                modifier = Modifier.size(width, width * (4f / 3f))
                    .shadow(6.dp, RoundedCornerShape(radius.dp), clip = false)
                    .squircleClip(radius.dp),
                onRelease = { it.release() },
            )
        }
    }
}

@Composable
private fun BookTitle(player: ListeningPlayer, compact: Boolean, alignment: TextAlign) {
    val book = player.session.book
    val state = player.state
    val theme = player.theme
    Text(
        text = book.bookTitle,
        style = if (compact) COUITheme.textStyles.headlineS else COUITheme.textStyles.headlineM,
        fontWeight = FontWeight.Medium,
        color = Color(theme.text),
        textAlign = alignment,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Text(
        text = state.chapter,
        modifier = Modifier.padding(top = 4.dp),
        style = COUITheme.textStyles.bodyM,
        color = Color(theme.sub),
        textAlign = alignment,
        maxLines = if (compact) 1 else 2,
        overflow = TextOverflow.Ellipsis,
    )
    if (state.fromHere) {
        TextButton(
            text = stringResource(R.string.listening_player_from_here),
            onClick = player::readFromHere,
            modifier = Modifier.padding(top = if (compact) 4.dp else 8.dp),
            minHeight = 42.dp,
            pressScaleEnabled = false,
            minWidth = 0.dp,
            insideMargin = PaddingValues(horizontal = 20.dp),
            colors = ButtonDefaults.textButtonColorsPrimary(
                color = Color(theme.accent),
                textColor = Color(theme.onAccent),
            ),
            textStyle = COUITheme.textStyles.buttonM,
        )
    }
}

@Composable
private fun ColumnScope.PlaybackControls(player: ListeningPlayer, compact: Boolean, tight: Boolean, wide: Boolean = false) {
    val state = player.state
    val timeline = player.timeline
    val enabled = timeline.duration > 0L
    var detail by remember(player) { mutableStateOf<String?>(null) }
    var gestureId by remember { mutableIntStateOf(0) }
    val scrub = remember(state.chapterId, enabled, gestureId) {
        ChapterScrub(player, state.chapterId) { gestureId++ }
    }
    val preview = scrub.position
    val caption = if (preview == null) state.caption else {
        val text = player.session.previewTime(preview)
        if (text.isBlank()) state.caption else PlayerCaption(text)
    }
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        val error = if (preview == null) state.error else null
        val showCaption = error == null || (maxHeight >= 104.dp && caption.text.isNotBlank())
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (error != null) PlayerError(error) { detail = error }
            if (showCaption) {
                FollowText(
                    caption, player.theme,
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 5.dp),
                    previewing = preview != null,
                )
            }
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = Color(player.theme.surface)),
        insideMargin = PaddingValues(horizontal = if (wide) 4.dp else 10.dp, vertical = if (compact) 2.dp else 8.dp),
    ) {
        key(scrub) { Timeline(timeline, scrub, player.theme, tight) }
        Transport(player, compact, tight)
        if (!wide) PlayerTools(player, tight)
    }
    // 详情独立于摘要和拖动预览，退场结束前始终保留弹窗及返回处理器。
    detail?.let { message -> ErrorDetails(player, message) { detail = null } }
}

@Composable
private fun PlayerError(error: String, onDetails: () -> Unit) {
    val colors = COUITheme.colorScheme
    val details = stringResource(R.string.listening_player_details)
    BasicComponent(
        modifier = Modifier.squircleClip(14.dp).background(colors.errorTextBg),
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        onClick = onDetails,
        onClickLabel = details,
        role = Role.Button,
        endActions = {
            Text(details, style = COUITheme.textStyles.buttonS, color = colors.error, maxLines = 1)
        },
    ) {
        Text(
            text = error,
            style = COUITheme.textStyles.bodyM,
            color = colors.error,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ErrorDetails(player: ListeningPlayer, error: String, onFinished: () -> Unit) {
    var expanded by remember { mutableStateOf(true) }
    var action by remember { mutableStateOf<(() -> Unit)?>(null) }
    val visible = expanded && player.state.error == error
    ModuleOverlayDialog(
        show = visible,
        title = stringResource(R.string.listening_player_failed),
        summary = error,
        onDismissRequest = { expanded = false },
        onDismissFinished = {
            val next = action
            action = null
            onFinished()
            if (next != null) player.openErrorAction(error, next)
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.listening_voice_quick), enabled = visible) {
                action = player.onVoice
                expanded = false
            },
            positive = DialogButtonBarAction(stringResource(R.string.listening_player_repair), enabled = visible) {
                action = player.onRepair
                expanded = false
            },
        )
    }
}

@Composable
private fun FollowText(
    caption: PlayerCaption,
    theme: ListeningTheme,
    modifier: Modifier,
    previewing: Boolean,
) {
    val scroll = rememberScrollState()
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val opacity = remember { Animatable(1f) }
    var last by remember { mutableStateOf(caption.text) }
    LaunchedEffect(caption.text, previewing) {
        if (last != caption.text) {
            last = caption.text
            scroll.scrollTo(0)
            if (!previewing) opacity.snapTo(.74f)
        }
        if (previewing) opacity.snapTo(1f) else opacity.animateTo(1f, tween(160))
    }
    val range = caption.highlight
    LaunchedEffect(range, layout, scroll.viewportSize) {
        val result = layout ?: return@LaunchedEffect
        if (range == null || result.layoutInput.text.text != caption.text || scroll.viewportSize <= 0) {
            return@LaunchedEffect
        }
        val row = result.getLineForOffset(range.first)
        val top = result.getLineTop(row)
        if (top < scroll.value || result.getLineBottom(row) > scroll.value + scroll.viewportSize) {
            scroll.scrollTo((top - scroll.viewportSize / 3f).roundToInt().coerceAtLeast(0))
        }
    }
    val message = remember(caption, theme) {
        buildAnnotatedString {
            append(caption.text)
            if (range != null) {
                addStyle(SpanStyle(color = Color(theme.link)), range.first, range.last + 1)
            }
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Text(
            text = message,
            modifier = Modifier.fillMaxWidth().verticalScroll(scroll)
                .graphicsLayer { alpha = opacity.value },
            color = Color(if (range == null) theme.link else theme.sub),
            style = COUITheme.textStyles.bodyXL,
            lineHeight = 25.sp,
            textAlign = TextAlign.Center,
            onTextLayout = { layout = it },
        )
    }
}

/** COUI 的拖动结束回调也会在手势取消时触发，惯性滚动则可能延迟到松手之后。 */
private class ChapterScrub(
    private val player: ListeningPlayer,
    private val chapterId: String,
    private val reset: () -> Unit,
) {
    var position by mutableStateOf<Long?>(null)
        private set
    private var touching = false
    private var cancelled = false

    fun begin() {
        touching = true
        position = null
    }

    fun release() {
        touching = false
    }

    fun cancel() {
        cancelled = true
        touching = false
        position = null
        // 旧滑条可能仍在派发惯性回调。新实例独立接收下一次手势或无障碍定位。
        reset()
    }

    fun change(value: Float) {
        if (cancelled) return
        val target = value.roundToInt().toLong()
        if (touching || position != null) {
            position = target
        } else {
            // 键盘与无障碍 setProgress 不会收到拖动结束回调。
            player.seek(chapterId, target)
        }
    }

    fun finish() {
        val target = position ?: return
        position = null
        player.seek(chapterId, target)
    }
}

private fun Modifier.observeScrub(scrub: ChapterScrub) = pointerInput(scrub) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        scrub.begin()
        var released = false
        try {
            while (true) {
                val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                val finger = changes.firstOrNull { it.id == down.id }
                if (finger == null || finger.isConsumed || changes.any { it.id != down.id && it.pressed }) break
                if (finger.changedToUpIgnoreConsumed()) {
                    // 先让滑条处理点击和最后一次拖动，再进入惯性阶段。
                    awaitPointerEvent(PointerEventPass.Final)
                    scrub.release()
                    released = true
                    break
                }
            }
        } finally {
            if (!released) scrub.cancel()
        }
    }
}

@Composable
private fun Timeline(timeline: PlayerTimeline, scrub: ChapterScrub, theme: ListeningTheme, tight: Boolean) {
    val position = scrub.position ?: timeline.position
    val elapsed = remember(position / 1000L) { formatListeningTime(position) }
    val total = remember(timeline.duration) {
        if (timeline.duration > 0) formatListeningTime(timeline.duration) else "--:--"
    }
    val style = COUITheme.textStyles.bodyS.copy(fontFeatureSettings = "tnum")
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        val touchHeight = if (tight) 40.dp else 48.dp
        val progressLabel = stringResource(R.string.listening_player_timeline, elapsed, total)
        Row(
            Modifier.fillMaxWidth().height(touchHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(elapsed, style = style, color = Color(if (scrub.position == null) theme.sub else theme.link))
            Slider(
                value = position.toFloat(),
                onValueChange = scrub::change,
                onValueChangeFinished = scrub::finish,
                enabled = timeline.duration > 0,
                valueRange = 0f..timeline.duration.coerceAtLeast(1L).toFloat(),
                height = 8.dp,
                colors = SliderDefaults.sliderColors(
                    foregroundColor = Color(theme.accent),
                    backgroundColor = Color(theme.quiet),
                    disabledBackgroundColor = Color(theme.quiet),
                    thumbColor = Color(theme.surface),
                ),
                material = false,
                modifier = Modifier.weight(1f).height(touchHeight)
                    .then(if (timeline.duration > 0) Modifier.observeScrub(scrub) else Modifier)
                    .semantics { contentDescription = progressLabel },
            )
            Text(total, style = style, color = Color(theme.sub))
        }
    }
}

@Composable
private fun Transport(player: ListeningPlayer, compact: Boolean, tight: Boolean) {
    val theme = player.theme
    val state = player.state
    val size = if (tight) 48.dp else if (compact) 56.dp else 66.dp
    val description = when (state.phase.icon) {
        PlayerIcon.RETRY -> R.string.listening_player_retry
        PlayerIcon.PAUSE -> R.string.listening_player_pause
        else -> R.string.listening_player_play
    }
    val descriptionText = stringResource(description)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerButton(PlayerIcon.PREVIOUS, stringResource(R.string.listening_player_prev_chapter), theme, state.previous) {
            player.session.stepChapter(-1)
        }
        PlayerButton(PlayerIcon.BACK, stringResource(R.string.listening_player_prev_part), theme, state.previousPart) {
            player.session.stepParagraph(-1)
        }
        PlayButton(state.phase, theme, size, descriptionText, player.onToggle)
        PlayerButton(PlayerIcon.FORWARD, stringResource(R.string.listening_player_next_part), theme, state.nextPart) {
            player.session.stepParagraph(1)
        }
        PlayerButton(PlayerIcon.NEXT, stringResource(R.string.listening_player_next_chapter), theme, state.next) {
            player.session.stepChapter(1)
        }
    }
}

@Composable
private fun PlayButton(
    phase: PlayerPhase,
    theme: ListeningTheme,
    size: Dp,
    description: String,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(size).semantics { contentDescription = description },
        material = false,
        backgroundColor = Color.Transparent,
        cornerRadius = size / 2,
    ) {
        Box(contentAlignment = Alignment.Center) {
            AnimatedVisibility(
                visible = phase == PlayerPhase.GENERATING || phase == PlayerPhase.LOADING,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                InfiniteProgressIndicator(size = size - 8.dp, color = Color(theme.accent), strokeWidth = 2.dp)
            }
            PlayerGlyph(phase.icon, theme.text, if (size == 48.dp) 30.dp else 38.dp)
        }
    }
}

@Composable
private fun PlayerButton(
    icon: PlayerIcon,
    description: String,
    theme: ListeningTheme,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).semantics { contentDescription = description },
        material = false,
        cornerRadius = 24.dp,
    ) {
        val color = if (enabled) theme.text else Color(theme.text).copy(alpha = .35f).toArgb()
        PlayerGlyph(icon, color, 24.dp)
    }
}

@Composable
private fun PlayerTools(player: ListeningPlayer, tight: Boolean) {
    val state = player.state
    val theme = player.theme
    Row(
        Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(top = if (tight) 0.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Shortcut(PlayerIcon.LIST, R.string.listening_player_catalog, theme, tight, onClick = player.options::catalog)
        Shortcut(PlayerIcon.SPEED, R.string.listening_player_speed, theme, tight, state.rate, player.options::speed)
        Shortcut(PlayerIcon.VOICE, R.string.listening_player_voice, theme, tight, state.voice, player.onVoice)
        Shortcut(
            PlayerIcon.CLOCK, R.string.listening_player_timer, theme, tight,
            state.timer.takeUnless { it == "定时" }, player.options::timer,
        )
        Shortcut(PlayerIcon.BOOK, R.string.listening_player_original, theme, tight, onClick = player.onOriginal)
    }
}

@Composable
private fun RowScope.Shortcut(
    icon: PlayerIcon,
    label: Int,
    theme: ListeningTheme,
    tight: Boolean,
    detail: String? = null,
    onClick: () -> Unit,
) {
    val title = stringResource(label)
    val showVoice = icon == PlayerIcon.VOICE && !tight
    val value = when {
        detail.isNullOrBlank() -> title
        icon == PlayerIcon.SPEED && detail.length == 2 -> stringResource(R.string.listening_player_rate, detail)
        else -> detail
    }
    IconButton(
        onClick = onClick,
        modifier = Modifier.weight(if (showVoice) 1.6f else 1f).heightIn(min = if (tight) 48.dp else 62.dp)
            .semantics { contentDescription = listOfNotNull(title, detail).joinToString("，") },
        material = false,
        cornerRadius = 16.dp,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PlayerGlyph(icon, theme.text, if (tight) 19.dp else 22.dp)
            Text(
                text = if (tight) title else value,
                modifier = if (showVoice) Modifier.basicMarquee() else Modifier,
                color = Color(if (showVoice || icon == PlayerIcon.CLOCK && detail != null) theme.link else theme.text),
                style = COUITheme.textStyles.bodyXS,
                maxLines = 1,
                overflow = if (showVoice) TextOverflow.Clip else TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PlayerGlyph(icon: PlayerIcon, tint: Int, size: Dp) {
    AndroidView(
        factory = { ListeningIcon(it, icon, tint, size.value.roundToInt()) },
        modifier = Modifier.size(size),
        update = {
            it.icon = icon
            it.color = tint
        },
    )
}
