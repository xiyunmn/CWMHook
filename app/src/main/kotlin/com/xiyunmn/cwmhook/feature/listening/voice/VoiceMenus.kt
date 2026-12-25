package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleMenu
import io.github.suqi8.coui.kmp.basic.DropdownItem

/** 每次展开只挂载当前锚点的菜单，操作归属始终为打开它的页面。 */
@Composable
internal fun VoiceMenu(
    manager: VoiceManager,
    window: VoiceSheet,
    items: @Composable () -> List<DropdownItem>,
    anchor: @Composable (open: () -> Unit) -> Unit,
) {
    var visible by remember { mutableStateOf(false) }
    Box {
        anchor {
            if (window === manager.window && !manager.saving && window.alive && !window.hasChildren) {
                visible = true
            }
        }
        if (visible) {
            val choices = items()
            if (choices.isEmpty()) {
                SideEffect { visible = false }
                return@Box
            }
            ModuleMenu(
                show = true,
                items = choices,
                onDismissRequest = { visible = false },
            )
        }
    }
}

@Composable
internal fun VoiceManager.sourceMenuItems(): List<DropdownItem> = buildList {
    for ((id, name) in filters) {
        add(DropdownItem(name, icon = { SourceIcon(id, it, 20.dp) }, selected = id == filter, onClick = {
            if (id != filter) browse(id, keepGroup = true)
        }))
    }
    val source = activeSource
    if (source?.supports(VoiceSourceAction.ADD_TONE) == true || source?.supports(VoiceSourceAction.DESIGN_TONE) == true) {
        add(DropdownItem(stringResource(R.string.listening_voice_add_tone), onClick = ::addTone))
    }
    if (source?.supports(VoiceSourceAction.EDIT) == true) {
        add(DropdownItem(stringResource(R.string.listening_voice_edit_source), onClick = ::editSource))
    }
    if (source?.kind == VoiceSourceKind.HTTP) {
        add(DropdownItem(stringResource(R.string.listening_voice_import_source), onClick = ::importSources))
    } else if (filter.isEmpty() || showingApps || source?.supports(VoiceSourceAction.REFRESH) == true) {
        add(DropdownItem(stringResource(R.string.listening_voice_refresh), onClick = ::refreshSource))
    }
}

@Composable
internal fun VoiceManager.toneMenuItems(original: ListeningVoice): List<DropdownItem> {
    val voice = menuVoice(original) ?: return emptyList()
    val profile = profiles.find { it.id == voice.profileId }
    val options = mutableListOf<DropdownItem>()
    if (voice.sampleUrl != null && audition != voice.id) {
        options += DropdownItem(stringResource(R.string.listening_voice_synthesize_preview), onClick = {
            preview(voice.copy(sampleUrl = null))
        })
    }
    if (local) {
        val default = store.current(null)
        if (!voice.sameOutput(default) || voice.remote && !store.allowed(voice)) {
            options += DropdownItem(stringResource(R.string.listening_voice_apply_default), onClick = { setDefault(voice) })
        }
    }
    if (profile != null) {
        options += DropdownItem(stringResource(R.string.listening_voice_edit_tone), onClick = { editTone(profile, voice) })
    }
    val custom = profile?.kind == ProviderKind.MIMO && (voice.design.isNotBlank() || MiMoSpeech.isReference(voice))
    if (!custom && !voice.voiceName.isNullOrBlank()) options += copyIdItem(window, voice.voiceName)
    if (voice.onlineJson == null) {
        val target = voice.sourceId.takeIf { it in filters } ?: "system"
        val showingSource = target == filter || target == "system" && showingApps
        val label = when {
            showingSource -> R.string.listening_voice_view_all
            target == "system" -> R.string.listening_voice_view_local
            voice.enginePackage != null -> R.string.listening_voice_view_engine
            else -> R.string.listening_voice_view_source
        }
        options += DropdownItem(stringResource(label), onClick = { browse(if (showingSource) "" else target) })
    }
    if (voice.onlineJson != null || profile?.actions?.contains(VoiceSourceAction.EDIT) == true) {
        options += DropdownItem(stringResource(R.string.listening_voice_edit_source), onClick = { editVoiceSource(voice) })
    }
    if (profile != null) {
        val label = if (hidesTone(voice)) R.string.listening_voice_hide_tone else R.string.listening_voice_delete_tone
        options += DropdownItem(stringResource(label), alert = true, onClick = { removeTone(window, voice) })
    }
    return options
}

@Composable
private fun copyIdItem(window: VoiceSheet, id: String): DropdownItem {
    val label = stringResource(R.string.listening_voice_id)
    val copied = stringResource(R.string.listening_voice_id_copied)
    val failed = stringResource(R.string.listening_voice_copy_failed)
    return DropdownItem(stringResource(R.string.listening_voice_copy_id), summary = id, onClick = {
        val activity = window.activity
        runCatching {
            val clipboard = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
            clipboard.setPrimaryClip(ClipData.newPlainText(label, id))
        }.onFailure { activity.notice(failed) }.onSuccess {
            if (Build.VERSION.SDK_INT < 33) activity.notice(copied)
        }
    })
}
