package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics.Feature
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics.Snapshot
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun diagnosticEnvironment(
    activity: Activity,
    generation: Int,
    snapshot: Snapshot,
    saved: ModuleSettingsDraft,
): DiagnosticEnvironment? {
    val strings = LocalResources.current
    val app = activity.applicationContext
    val config = remember(generation) { saved.copy() }
    // 刷新时先清除上次的环境信息，避免新旧数据混在同一份报告中。
    return key(generation) {
        produceState<DiagnosticEnvironment?>(null, snapshot) {
            value = withContext(Dispatchers.IO) {
                snapshot.environment(app, strings, config.diagnosticOptions(strings))
            }
        }.value
    }
}

@Composable
internal fun DiagnosticActions(
    activity: Activity,
    snapshot: Snapshot,
    device: DiagnosticEnvironment?,
    refresh: () -> Unit,
    toast: (String) -> Unit,
) {
    val strings = LocalResources.current
    val scope = key(snapshot) { rememberCoroutineScope() }
    IconButton(
        modifier = Modifier.size(44.dp).cancelMovedTaps(), material = false,
        onClick = {
            refresh()
            toast(strings.getString(R.string.diagnostics_refreshed))
        },
    ) {
        ModuleIcon(Lucide.drawable.lucide_ic_refresh_cw, Modifier.size(21.dp), stringResource(R.string.diagnostics_refresh))
    }
    IconButton(
        modifier = Modifier.size(44.dp).cancelMovedTaps(), material = false,
        enabled = device != null,
        onClick = {
            if (device == null) return@IconButton
            scope.launch {
                runCatching {
                    val text = withContext(Dispatchers.Default) { snapshot.report(strings, device) }
                    val clipboard = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
                    clipboard.setPrimaryClip(ClipData.newPlainText(strings.getString(R.string.settings_diagnostics), text))
                }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    toast(strings.getString(R.string.diagnostics_copy_failed))
                }
                    .onSuccess { if (Build.VERSION.SDK_INT < 33) toast(strings.getString(R.string.diagnostics_copied)) }
            }
        },
    ) {
        ModuleIcon(Lucide.drawable.lucide_ic_copy, Modifier.size(21.dp), stringResource(R.string.diagnostics_copy))
    }
    IconButton(
        modifier = Modifier.size(44.dp).cancelMovedTaps(), material = false,
        enabled = device != null,
        onClick = {
            if (device != null) SettingsFiles.exportDiagnostics(activity, snapshot, device)
        },
    ) {
        ModuleIcon(R.drawable.ic_action_export, Modifier.size(24.dp), stringResource(R.string.diagnostics_export))
    }
}

@Composable
internal fun DiagnosticResults(snapshot: Snapshot, device: DiagnosticEnvironment?, scroll: ScrollState) {
    val groups = remember(snapshot) { snapshot.features.groupBy { it.group } }
    // 刷新时功能可能从待触发移到已收到回调，展开状态跟随功能。
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(top = 8.dp)) {
        Dashboard(snapshot, device, groups)
        for (group in Group.entries) {
            val features = groups[group] ?: continue
            ModuleGroup(stringResource(R.string.diagnostics_group, stringResource(group.title), features.size)) {
                CardListGroup {
                    for (feature in features) item {
                        val open = expanded[feature.label] == true
                        DiagnosticRow(feature, device?.options?.get(feature.id), open) { expanded[feature.label] = !open }
                    }
                }
            }
        }
    }
}

@Composable
private fun Dashboard(snapshot: Snapshot, device: DiagnosticEnvironment?, groups: Map<Group, List<Feature>>) {
    val colors = COUITheme.colorScheme
    val styles = COUITheme.textStyles
    ModuleGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val title = stringResource(R.string.diagnostics_host, snapshot.hostVersion.substringBefore(' '))
                val code = snapshot.hostVersion.substringAfter(' ', "")
                Text(
                    buildAnnotatedString {
                        append(title)
                        if (code.isNotEmpty()) withStyle(
                            SpanStyle(color = colors.labelSecondary, fontSize = styles.bodyXS.fontSize, fontWeight = FontWeight.Normal),
                        ) { append("  $code") }
                    },
                    Modifier.weight(1f), style = styles.headlineXS,
                    fontWeight = FontWeight.Medium, color = colors.labelPrimary,
                )
                Text(
                    stringResource(R.string.diagnostics_total, snapshot.features.size),
                    color = colors.labelSecondary, style = styles.bodyS,
                )
            }
            if (snapshot.features.isEmpty()) {
                Text(stringResource(R.string.diagnostics_empty), color = colors.labelSecondary, style = styles.bodyS)
            } else {
                StatusCounts(groups)
            }
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    EnvironmentLine(R.string.diagnostics_module, MODULE)
                    EnvironmentLine(R.string.diagnostics_framework, device?.framework ?: stringResource(R.string.diagnostics_reading))
                    EnvironmentLine(R.string.diagnostics_system, device?.system ?: "Android ${Build.VERSION.RELEASE}")
                    if (device != null) {
                        EnvironmentLine(R.string.diagnostics_device, device.device)
                        EnvironmentLine(R.string.diagnostics_collected, device.collected)
                    }
                    EnvironmentLine(R.string.diagnostics_process, device?.process ?: snapshot.process)
                    EnvironmentLine(R.string.diagnostics_application, snapshot.application)
                    EnvironmentLine(R.string.diagnostics_resolution, snapshot.dexStatus)
                    if (snapshot.reload.isNotBlank()) {
                        Text(snapshot.reload, color = colors.labelSecondary, style = styles.bodyS)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCounts(groups: Map<Group, List<Feature>>) {
    val colors = COUITheme.colorScheme
    val order = listOf(Group.RECEIVED, Group.PENDING, Group.ATTENTION, Group.INACTIVE)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth / LocalDensity.current.fontScale < 240.dp) 2 else 4
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (line in order.chunked(columns)) {
                Row(Modifier.fillMaxWidth()) {
                    for (group in line) {
                        val count = groups[group].orEmpty().size
                        val tint = when {
                            count == 0 -> colors.labelSecondary
                            group == Group.ATTENTION -> colors.error
                            group == Group.RECEIVED -> colors.primaryText
                            else -> colors.labelPrimary
                        }
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                count.toString(), style = COUITheme.textStyles.headlineM,
                                fontWeight = FontWeight.Medium, color = tint,
                            )
                            val caption = if (group == Group.RECEIVED) R.string.diagnostics_called else group.title
                            Text(stringResource(caption), style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EnvironmentLine(label: Int, value: String) {
    val style = COUITheme.textStyles.bodyS
    val colors = COUITheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(label), Modifier.widthIn(min = 32.dp), color = colors.labelSecondary, style = style)
        Text(value, Modifier.weight(1f), style = style, color = colors.labelPrimary)
    }
}

@Composable
private fun DiagnosticRow(feature: Feature, option: String?, expanded: Boolean, onClick: () -> Unit) {
    val colors = COUITheme.colorScheme
    val hasIssues = feature.missing.isNotEmpty()
    Column {
        BasicComponent(
            title = feature.label,
            modifier = Modifier.cancelMovedTaps(),
            insideMargin = settingsRowInsets,
            summary = if (hasIssues) stringResource(R.string.diagnostics_missing, feature.installed, feature.missing.size) else null,
            onClick = onClick,
            endActions = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val status = when {
                        !hasIssues -> stringResource(R.string.diagnostics_entries, feature.installed)
                        feature.installed == 0 -> stringResource(R.string.diagnostics_failed)
                        else -> stringResource(R.string.diagnostics_partial)
                    }
                    Text(status, color = if (hasIssues) colors.error else colors.labelSecondary, style = COUITheme.textStyles.bodyS)
                    ModuleIcon(
                        if (expanded) Lucide.drawable.lucide_ic_chevron_up else Lucide.drawable.lucide_ic_chevron_down,
                        Modifier.size(18.dp), tint = colors.labelSecondary,
                    )
                }
            },
        )
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(180), expandFrom = Alignment.Top),
            exit = shrinkVertically(tween(150), shrinkTowards = Alignment.Top),
        ) {
            EntryDetails(feature, option)
        }
    }
}

@Composable
private fun EntryDetails(feature: Feature, option: String?) {
    val colors = COUITheme.colorScheme
    val style = COUITheme.textStyles.bodyS
    val called = stringResource(R.string.diagnostics_called)
    val pending = stringResource(R.string.diagnostics_pending)
    SelectionContainer {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            option?.let {
                Text(stringResource(R.string.diagnostics_saved, it), color = colors.labelSecondary, style = style)
            }
            feature.lastOperation()?.let {
                Text(stringResource(R.string.diagnostics_last, it), color = colors.labelPrimary, style = style)
            }
            if (feature.group == Group.INACTIVE) {
                Text(stringResource(R.string.diagnostics_no_entries), color = colors.labelSecondary, style = style)
            }
            for ((target, reason) in feature.missing) {
                val message = when (reason) {
                    "ClassNotFoundException" -> stringResource(R.string.diagnostics_class)
                    "NoSuchMethodException" -> stringResource(R.string.diagnostics_method)
                    "NoSuchFieldException" -> stringResource(R.string.diagnostics_field)
                    else -> reason
                }
                Text("${entryName(target)} · $message", color = colors.error, style = style)
            }
            for ((target, source) in feature.resolutions) {
                Text("${target.substringAfterLast(".novel.")} · $source", color = colors.labelSecondary, style = style)
            }
            for (entry in feature.entries) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(remember(entry.id) { entryName(entry.id) }, Modifier.weight(1f), color = colors.labelPrimary, style = style)
                    Text(
                        if (entry.receivedCallback) called else pending,
                        color = if (entry.receivedCallback) colors.primaryText else colors.labelSecondary,
                        style = style,
                    )
                }
            }
        }
    }
}

// hookId 使用「角色|声明类#方法(参数):返回值」。列表保留区分重载所需的参数，复制时使用原始签名。
private fun entryName(id: String): String {
    val target = id.substringAfterLast('|')
    if ('#' !in target || '(' !in target) return target.substringAfterLast('.')
    val method = target.substringBefore('(').substringAfterLast('.').replace('#', '.')
    val parameters = target.substringAfter('(').substringBefore(')').split(',').joinToString(", ") {
        val name = it.substringAfterLast('.')
        if (it.startsWith("[L")) name.removeSuffix(";") + "[]" else name
    }
    return "$method($parameters)"
}
