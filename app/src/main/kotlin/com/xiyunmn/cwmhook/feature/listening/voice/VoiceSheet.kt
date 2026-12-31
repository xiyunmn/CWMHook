package com.xiyunmn.cwmhook.feature.listening.voice

import android.app.Activity
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleInput
import com.xiyunmn.cwmhook.core.compose.moduleInput
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.compose.ModuleComposeEnvironment
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleHeader
import com.xiyunmn.cwmhook.feature.listening.PlayerIcon
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.BasicComponentDefaults
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.CheckboxPreference
import com.xiyunmn.cwmhook.core.compose.ModuleToggleRow
import io.github.suqi8.coui.kmp.theme.COUITheme

internal fun Activity.voiceReady() = !isDestroyed && !isFinishing && !XposedCompat.isRetiring()

internal fun Activity.notice(message: String) {
    if (voiceReady()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

internal fun Throwable.displayProblem() = (this as? VoiceProblem)?.message ?: "语音操作失败，请检查配置"

private val concealedText = VisualTransformation { input ->
    val mask = buildString(input.length) {
        for (char in input.text) append(if (char == '\n') char else '•')
    }
    TransformedText(AnnotatedString(mask), OffsetMapping.Identity)
}

/** 字段属于当前窗口，选择区和输入法组合文本在切换遮罩时一起保留。 */
internal class VoiceField(initial: String, private val limit: Int, private val multi: Boolean) {
    private var value by mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
    val text get() = value.text
    var enabled by mutableStateOf(true)
    var concealed by mutableStateOf(false)

    fun replace(text: String) {
        val next = text.take(limit)
        value = TextFieldValue(next, TextRange(next.length))
    }

    @Composable
    fun Input(title: String?, hint: String = "", description: String? = null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            if (title != null) {
                Text(title, style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelPrimary)
                if (description != null) {
                    Text(description, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                }
            }
            val focus = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            TextField(
                value = value,
                onValueChange = { if (it.text.length <= limit || it.text.length < value.text.length) value = it },
                modifier = Modifier.fillMaxWidth().padding(top = if (title == null) 0.dp else 6.dp)
                    .moduleInput().semantics { if (concealed) password() },
                backgroundMode = TextFieldMode.Rectangle,
                minHeight = ModuleInput.minHeight,
                insideMargin = ModuleInput.boxPadding,
                useLabelAsPlaceholder = true,
                textStyle = ModuleInput.textStyle,
                label = hint,
                enabled = enabled,
                singleLine = !multi,
                minLines = if (multi) 2 else 1,
                maxLines = if (multi) 7 else 1,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    autoCorrectEnabled = false,
                    imeAction = if (multi) ImeAction.Default else ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = {
                    focus.clearFocus(force = true)
                    keyboard?.hide()
                }),
                visualTransformation = if (concealed) concealedText else VisualTransformation.None,
            )
        }
    }
}

internal data class SheetTile(
    val title: String,
    val icon: PlayerIcon,
    val detail: String = "",
    val selected: Boolean = false,
    val click: () -> Unit,
)

internal class SheetAction(title: String, val click: () -> Unit, val destructive: Boolean = false) {
    var label by mutableStateOf(title)
    var enabled by mutableStateOf(true)
}

@Composable
internal fun VoiceHeaderButton(label: Int, icon: Int, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = COUITheme.colorScheme
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.cancelMovedTaps().padding(vertical = 5.dp),
        minWidth = 0.dp,
        minHeight = 36.dp,
        cornerRadius = 18.dp,
        pressScaleEnabled = false,
        insideMargin = PaddingValues(horizontal = 13.dp, vertical = 4.dp),
        colors = ButtonDefaults.buttonColors(color = colors.container8, contentColor = colors.labelPrimary),
    ) {
        ModuleIcon(icon, Modifier.size(17.dp))
        Text(
            stringResource(label), Modifier.padding(start = 6.dp),
            style = COUITheme.textStyles.buttonM, fontSize = 14.sp, color = colors.labelPrimary,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun SheetLink(
    label: String,
    click: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val colors = COUITheme.colorScheme
    TextButton(
        text = label,
        onClick = click,
        modifier = modifier.cancelMovedTaps(),
        enabled = enabled,
        colors = ButtonDefaults.textButtonColorsBorderless(textColor = if (destructive) colors.error else colors.primaryText),
        pressScaleEnabled = false,
        minWidth = 0.dp,
        minHeight = 44.dp,
        insideMargin = PaddingValues(horizontal = 8.dp),
        textStyle = COUITheme.textStyles.buttonM,
    )
}

/** 页面只持有草稿、回调和父子关系。窗口与实际退场由 VoiceHost 统一管理。 */
internal class VoiceSheet(
    val activity: Activity,
    val title: String,
    private val parent: VoiceSheet? = null,
    val fullScreen: Boolean = false,
    val modal: Boolean = false,
) {
    private var host: VoiceHost? = null
    var sensitive = false
        private set
    private val children = mutableSetOf<VoiceSheet>()
    private val scroll = ScrollState(0)
    private val header = mutableStateListOf<@Composable () -> Unit>()
    private val rows = mutableStateListOf<SheetRow>()
    private val footer = mutableStateListOf<SheetAction>()
    private var customContent: (@Composable () -> Unit)? = null
    var modalActions: (@Composable () -> Unit)? = null
    private var renderList: (VoiceSheet.() -> Unit)? = null
    private var observesDevices = false
    private var closed = false
    private var status by mutableStateOf("")
    var onClose: () -> Unit = {}
    var onBack: (() -> Boolean)? = null
    var canPreviewBack: () -> Boolean = { onBack == null }
    val alive get() = !closed && activity.voiceReady()
    val hasChildren get() = children.isNotEmpty()

    private class SheetRow(val section: String?, val content: @Composable () -> Unit)
    private var nextSection: String? = null

    internal fun back() {
        if (alive && onBack?.invoke() != true) close()
    }

    fun refreshTheme() {
        if (alive) ModuleComposeEnvironment.refreshSkins()
    }

    fun content(block: @Composable () -> Unit) {
        customContent = block
    }

    @Composable
    internal fun Content() {
        val content = customContent
        when {
            content == null -> Page()
            modal -> Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(scroll)) { content() }
            else -> content()
        }
    }

    @Composable
    fun ModalFooter() {
        Footer()
        modalActions?.invoke()
    }

    fun open(settingsHost: VoiceHost? = null): Boolean {
        if (!alive || parent?.alive == false) {
            close()
            return false
        }
        if (host != null) return true
        parent?.children?.add(this)
        val surface = parent?.host ?: settingsHost ?: VoiceHost.forActivity(activity)
        host = surface
        if (surface.push(this)) return true
        close()
        return false
    }

    fun close() {
        if (closed) return
        closed = true
        children.toList().forEach { it.close() }
        parent?.children?.remove(this)
        host?.remove(this)
        host = null
        onClose()
    }

    fun child(title: String) = VoiceSheet(activity, title, this)
    fun dialog(title: String) = VoiceSheet(activity, title, parent = this, modal = true)
    fun page(title: String) = VoiceSheet(activity, title, this, true)

    fun bindList(devices: Boolean = false, render: VoiceSheet.() -> Unit) {
        observesDevices = devices
        renderList = render
        render()
    }

    fun refreshLists(deviceOnly: Boolean = false) {
        if (!alive) return
        if (!deviceOnly || observesDevices) {
            renderList?.let { render ->
                clearRows()
                render()
            }
        }
        children.toList().forEach { it.refreshLists(deviceOnly) }
    }

    fun clearRows() {
        rows.clear()
        nextSection = null
    }

    val rowCount get() = rows.size

    fun clearAfter(index: Int) {
        if (index < rows.size) rows.subList(index, rows.size).clear()
        nextSection = null
    }

    fun headerAction(text: String, destructive: Boolean = false, click: () -> Unit) {
        header.add { SheetLink(text, click, destructive = destructive) }
    }

    fun headerButton(label: Int, icon: Int, click: () -> Unit) {
        header.add { VoiceHeaderButton(label, icon, onClick = click) }
    }

    fun report(text: String) {
        status = text
    }

    @Composable
    private fun Page() {
        val bounds = if (fullScreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth()
        BoxWithConstraints(bounds.background(COUITheme.colorScheme.backgroundWithCard)) {
            val compact = maxHeight < 210.dp
            val page = if (fullScreen) Modifier.fillMaxSize() else Modifier.heightIn(max = maxHeight)
            Column(page) {
                if (fullScreen) {
                    ModuleHeader(title, ::back) { HeaderActions() }
                } else {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(title, Modifier.weight(1f), style = COUITheme.textStyles.headlineS, maxLines = 2)
                        HeaderActions()
                    }
                }
                // In a short landscape window the form and actions scroll together above the keyboard.
                Column(Modifier.weight(1f, fill = fullScreen).verticalScroll(scroll)) {
                    val groups = mutableListOf<MutableList<SheetRow>>()
                    for (row in rows) {
                        if (groups.isEmpty() || row.section != null) groups.add(mutableListOf())
                        groups.last().add(row)
                    }
                    for (group in groups) {
                        ModuleGroup(title = group.first().section) {
                            CardListGroup {
                                for (row in group) item(content = row.content)
                            }
                        }
                    }
                    if (compact) Footer()
                }
                if (!compact) Footer()
            }
        }
    }

    @Composable
    private fun HeaderActions() {
        for (action in header) action()
    }

    @Composable
    private fun Footer() {
        AnimatedContent(
            targetState = status,
            transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(100)) },
            label = "来源操作状态",
        ) { text ->
            if (text.isNotEmpty()) {
                Text(
                    text,
                    Modifier.fillMaxWidth().heightIn(max = 68.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    color = COUITheme.colorScheme.primaryText,
                    style = COUITheme.textStyles.bodyS,
                )
            }
        }
        if (footer.isNotEmpty()) ActionBar(footer, true)
    }

    fun section(value: String) {
        nextSection = value
    }

    fun rowContent(content: @Composable () -> Unit) {
        rows.add(SheetRow(nextSection, content))
        nextSection = null
    }

    fun note(value: String) = rowContent {
        Text(
            value,
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            color = COUITheme.colorScheme.labelSecondary,
            style = COUITheme.textStyles.bodyM,
        )
    }

    fun primary(title: String, footer: Boolean = false, click: () -> Unit): SheetAction {
        val action = SheetAction(title, click)
        if (footer) this.footer.add(action) else rowContent { ActionBar(listOf(action), true) }
        return action
    }

    fun outline(title: String, click: () -> Unit) = rowContent {
        SheetLink(title, click, Modifier.fillMaxWidth())
    }

    fun actions(vararg options: Pair<String, () -> Unit>, footer: Boolean = false, destructiveLast: Boolean = false) {
        val actions = options.mapIndexed { index, (label, action) ->
            SheetAction(label, action, destructiveLast && index == options.lastIndex)
        }
        if (footer) this.footer.addAll(actions) else rowContent { ActionBar(actions, false) }
    }

    @Composable
    private fun ActionBar(actions: List<SheetAction>, primary: Boolean) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for ((index, action) in actions.withIndex()) {
                if (primary && index == actions.lastIndex) {
                    TextButton(
                        text = action.label,
                        onClick = action.click,
                        modifier = Modifier.weight(1f).cancelMovedTaps(),
                        enabled = action.enabled,
                        pressScaleEnabled = false,
                        minWidth = 0.dp,
                        insideMargin = PaddingValues(horizontal = 8.dp),
                        colors = if (action.destructive) ButtonDefaults.textButtonColors(
                            color = COUITheme.colorScheme.errorTextBg, textColor = COUITheme.colorScheme.error,
                        ) else ButtonDefaults.textButtonColorsPrimary(),
                        textStyle = COUITheme.textStyles.buttonM,
                    )
                } else SheetLink(action.label, action.click, Modifier.weight(1f), action.enabled, action.destructive)
            }
        }
    }

    fun tabs(first: String, second: String, firstSelected: Boolean, switch: (Boolean) -> Unit) {
        rowContent {
            SegmentButton(
                listOf(first, second),
                if (firstSelected) 0 else 1,
                { if ((it == 0) != firstSelected) switch(it == 0) },
                dragAnimationEnabled = false,
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            )
        }
    }

    fun choices(options: List<String>, selected: Int, change: (Int) -> Unit) {
        var index by mutableIntStateOf(selected.coerceAtLeast(0))
        rowContent {
            SegmentButton(
                options, index,
                { index = it; change(it) },
                dragAnimationEnabled = false,
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            )
        }
    }

    fun tiles(items: List<SheetTile>) {
        for (item in items) {
            rowContent {
                BasicComponent(
                    modifier = Modifier.cancelMovedTaps(),
                    title = item.title,
                    summary = item.detail.ifBlank { null },
                    selected = item.selected,
                    titleColor = choiceColor(item.selected),
                    startAction = { ToneIcon(item.icon) },
                    endActions = { if (item.selected) SelectionMark() },
                    onClick = item.click,
                )
            }
        }
    }

    fun item(icon: PlayerIcon, title: String, value: String = "", selected: Boolean = false, click: () -> Unit) {
        item(title, value, selected, leading = { ToneIcon(icon) }, click = click)
    }

    fun item(
        title: String,
        value: String = "",
        selected: Boolean = false,
        leading: @Composable () -> Unit,
        click: () -> Unit,
    ) {
        rowContent {
            if (fullScreen) {
                ArrowPreference(
                    title, modifier = Modifier.cancelMovedTaps(), summary = value.ifBlank { null },
                    startAction = leading, selected = selected, onClick = click,
                )
            } else {
                BasicComponent(
                    modifier = Modifier.cancelMovedTaps(),
                    title = title,
                    titleColor = choiceColor(selected),
                    summary = value.ifBlank { null },
                    selected = selected,
                    startAction = leading,
                    endActions = { if (selected) SelectionMark() },
                    onClick = click,
                )
            }
        }
    }

    fun sectionAction(title: String, action: String, click: () -> Unit): SheetAction {
        val control = SheetAction(action, click)
        rowContent {
            BasicComponent(title = title, endActions = { SheetLink(control.label, control.click) })
        }
        return control
    }

    fun row(
        value: String,
        vararg actions: Pair<String, () -> Unit>,
        selected: Boolean = false,
        destructiveLast: Boolean = false,
        leading: (@Composable () -> Unit)? = null,
        select: (() -> Unit)? = null,
    ) {
        rowContent {
            BasicComponent(
                modifier = Modifier.cancelMovedTaps(),
                title = value.substringBefore('\n'),
                summary = value.substringAfter('\n', "").ifBlank { null },
                selected = selected,
                titleColor = choiceColor(selected),
                onClick = select,
                startAction = leading,
                endActions = {
                    for ((index, action) in actions.withIndex()) {
                        SheetLink(action.first, action.second, destructive = destructiveLast && index == actions.lastIndex)
                    }
                    if (selected) SelectionMark()
                },
            )
        }
    }

    fun check(title: String, checked: Boolean, change: (Boolean) -> Unit) {
        var value by mutableStateOf(checked)
        rowContent {
            ModuleToggleRow(checked = value, onCheckedChange = { value = it; change(it) }, title = title)
        }
    }

    fun checkbox(title: String, checked: () -> Boolean, change: (Boolean) -> Unit) {
        rowContent { CheckboxPreference(title, checked(), change) }
    }

    fun field(
        value: String,
        hint: String,
        multi: Boolean = false,
        limit: Int = if (multi) 65536 else 64,
        visible: (VoiceField) -> Boolean = { true },
        title: String? = null,
        sensitive: Boolean = false,
    ): VoiceField {
        if (sensitive) this.sensitive = true
        val field = VoiceField(value, maxOf(limit, value.length), multi)
        rowContent {
            if (visible(field)) {
                field.Input(title ?: hint, hint = if (title != null) hint else "")
            }
        }
        return field
    }

    fun confirm(title: String, message: String, positive: String, destructive: Boolean = false, accept: () -> Unit) {
        val prompt = child(title)
        prompt.note(message)
        prompt.actions("取消" to { prompt.close() }, positive to {
            prompt.close()
            accept()
        }, footer = true, destructiveLast = destructive)
        prompt.open()
    }

    companion object {
        fun releaseAll() = VoiceHost.releaseAll()
    }
}

@Composable
private fun choiceColor(selected: Boolean) = BasicComponentDefaults.titleColor(
    color = if (selected) COUITheme.colorScheme.primaryText else COUITheme.colorScheme.labelPrimary,
)

@Composable
private fun SelectionMark() {
    ModuleIcon(Lucide.drawable.lucide_ic_check, Modifier.size(22.dp), tint = COUITheme.colorScheme.primaryText)
}

@Composable
private fun ToneIcon(icon: PlayerIcon) {
    val drawable = when (icon) {
        PlayerIcon.BOOK -> Lucide.drawable.lucide_ic_book_open
        PlayerIcon.HISTORY -> Lucide.drawable.lucide_ic_history
        PlayerIcon.PLAY -> Lucide.drawable.lucide_ic_circle_play
        PlayerIcon.HEADPHONES -> Lucide.drawable.lucide_ic_headphones
        PlayerIcon.FILE -> Lucide.drawable.lucide_ic_file_text
        PlayerIcon.ADD -> Lucide.drawable.lucide_ic_plus
        PlayerIcon.MANAGE -> Lucide.drawable.lucide_ic_settings_2
        PlayerIcon.RETRY -> Lucide.drawable.lucide_ic_refresh_cw
        PlayerIcon.CHECK -> Lucide.drawable.lucide_ic_check
        PlayerIcon.VOICE -> Lucide.drawable.lucide_ic_smartphone
        else -> Lucide.drawable.lucide_ic_audio_lines
    }
    ModuleIcon(drawable, Modifier.size(22.dp), tint = COUITheme.colorScheme.labelSecondary)
}
