package com.xiyunmn.cwmhook.feature.listening.voice

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.core.compose.ModuleActionRow
import com.xiyunmn.cwmhook.core.compose.RowAction
import com.xiyunmn.cwmhook.R
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.TextButton
import com.xiyunmn.cwmhook.core.compose.ModuleChoice

/** 共享来源详情和音色库的添加入口。目录候选只在用户确认保存后进入音色库。 */
internal class ProviderTones(
    private val manager: VoiceManager,
    private val sheet: VoiceSheet,
) {
    private val store = manager.store
    private val languages = listOf("", "zh", "en")
    private var editor by mutableStateOf<ToneDraft?>(null)
    private var request by mutableStateOf<ProviderHttp?>(null)
    var writing by mutableStateOf(false)
        private set
    val busy get() = request != null || writing

    private class ToneDraft(val previous: ListeningVoice?, val design: Boolean) {
        val identifier = VoiceField(previous?.voiceName.orEmpty(), 2048, false)
        val name = VoiceField(previous?.label.orEmpty(), maxOf(64, previous?.label.orEmpty().length), false)
        val description = VoiceField(previous?.design.orEmpty(), 1024, true)
        var language by mutableStateOf(previous?.previewLanguage.orEmpty())
        var candidate by mutableStateOf<ProviderTone?>(null)
        val query = VoiceField("", 128, false)
        var term by mutableStateOf("")
        var page by mutableStateOf(1)
        var results by mutableStateOf<ProviderPage?>(null)
    }

    fun start(source: ProviderProfile) {
        if (VoiceSourceAction.ADD_TONE in source.actions) edit(source, null, false)
    }

    fun edit(source: ProviderProfile, previous: ListeningVoice?, design: Boolean) {
        if (busy || source.revision.isEmpty()) return
        editor = ToneDraft(previous, design)
        sheet.report("")
    }

    fun referenceAdded() = sheet.close()

    fun close() {
        request?.cancel()
        request = null
    }

    fun reset() {
        close()
        editor = null
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    fun DialogFields(source: ProviderProfile) {
        val draft = editor
        val available = !manager.saving && !writing
        val target = remember { BringIntoViewRequester() }
        LaunchedEffect(draft?.candidate) {
            if (draft?.candidate != null) target.bringIntoView()
        }
        Column(Modifier.fillMaxWidth()) {
            if (VoiceSourceAction.DESIGN_TONE in source.actions && draft == null) {
                BasicComponent(title = "预置音色", onClick = { edit(source, null, false) }, enabled = available)
                BasicComponent(title = "文字设计", onClick = { edit(source, null, true) }, enabled = available)
            }
            if (draft == null || source.kind == ProviderKind.INDEXTTS && draft.previous == null) {
                if (VoiceSourceAction.IMPORT_REFERENCE in source.actions || VoiceSourceAction.UPLOAD_REFERENCE in source.actions) {
                    val mimo = source.kind == ProviderKind.MIMO
                    ModuleActionRow(
                        title = if (mimo) "导入参考音频" else "上传参考音频",
                        summary = if (mimo) "WAV、MP3 · 4 MB 以内" else "WAV、MP3 · 20 MB 以内",
                        icon = Lucide.drawable.lucide_ic_file_music,
                        action = if (mimo) RowAction.IMPORT else RowAction.UPLOAD,
                        enabled = available && !busy,
                        onAction = { manager.chooseReference(source, sheet, this@ProviderTones) },
                    )
                }
            }
            if (draft != null) {
                Column(Modifier.fillMaxWidth().bringIntoViewRequester(target)) { Editor(source, draft) }
                if (!draft.design && draft.previous == null &&
                    (!source.fishAudio || VoiceSourceAction.SEARCH_TONES in source.actions)
                ) Directory(source, draft, available)
            }
        }
    }

    @Composable
    fun Managed(
        source: ProviderProfile,
        enabled: Boolean,
        voices: List<ListeningVoice>,
        hidden: List<ListeningVoice>,
    ) {
        val editor = remember { ProviderEditor(manager, sheet) }
        CardListGroup {
            item {
                BasicComponent(
                    title = "添加音色",
                    summary = if (!enabled && !manager.saving) "请先保存连接修改" else null,
                    enabled = enabled && !busy,
                    onClick = { editor.addTone(source) },
                )
            }
            for (voice in voices) {
                item(key = voice.id) {
                    val playing = manager.audition == voice.id
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BasicComponent(
                            modifier = Modifier.weight(1f),
                            title = voice.label,
                            startAction = { manager.SourceIcon(voice.sourceId, size = 22.dp) },
                            summary = voice.language.ifBlank { voice.voiceName.orEmpty() }.ifBlank { null },
                            enabled = enabled && !busy,
                            onClick = {
                                if (voice.design.isNotBlank()) editor.design(source, voice) else editor.link(source, voice)
                            },
                        )
                        GenderMark(voice.displayGender)
                        val label = stringResource(if (playing) R.string.listening_voice_stop_preview else R.string.listening_voice_preview)
                        SheetLink(label, { manager.preview(voice, sheet) }, enabled = enabled)
                        SheetLink("移除", { manager.removeTone(sheet, voice) }, enabled = enabled && !busy, destructive = true)
                    }
                }
            }
            for (voice in hidden) {
                item(key = "hidden:" + voice.id) {
                    BasicComponent(
                        title = voice.label,
                        startAction = { manager.SourceIcon(voice.sourceId, size = 22.dp) },
                        summary = "已隐藏",
                        endActions = {
                            GenderMark(voice.displayGender)
                            SheetLink("重新添加", { save(voice, null) }, enabled = enabled && !busy)
                        },
                    )
                }
            }
        }
    }

    @Composable
    private fun Editor(source: ProviderProfile, draft: ToneDraft) {
        val previous = draft.previous
        val mimo = source.kind == ProviderKind.MIMO
        if (draft.design) {
            draft.name.Input("显示名称")
            draft.description.Input("声音描述", "描述音色、语气和语速")
        } else {
            when {
                mimo -> BasicComponent(
                    title = "预置音色",
                    summary = draft.candidate?.name ?: previous?.label ?: "从下方列表选用音色",
                )
                source.fishAudio -> draft.identifier.Input("音色 ID", "输入 ID 或链接", "支持粘贴 Fish 官方音色链接")
                source.kind == ProviderKind.COSYVOICE -> draft.identifier.Input("音色 ID", "输入 ID 或官方样音链接")
                source.kind == ProviderKind.AZURE -> draft.identifier.Input("音色短名称", "例如 zh-CN-XiaoxiaoNeural")
                else -> draft.identifier.Input("音色 ID", "填写平台提供的音色 ID")
            }
            draft.name.Input("显示名称（可选）", "留空使用原名")
            ModuleChoice(
                title = "试听语言",
                items = listOf("自动", "中文", "英语"),
                summary = "仅用于试听短句",
                selectedIndex = languages.indexOf(draft.language).coerceAtLeast(0),
                onSelectedIndexChange = { draft.language = languages[it] },
            )
        }
    }

    @Composable
    fun DialogActions(source: ProviderProfile) {
        val draft = editor
        val enabled = !manager.saving && !busy
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SheetLink(stringResource(R.string.listening_voice_cancel), sheet::close, Modifier.weight(1f), !writing)
            if (draft == null) return@Row
            SheetLink(stringResource(R.string.listening_voice_preview), { submit(source, draft, false) }, Modifier.weight(1f), enabled)
            TextButton(
                text = if (draft.previous == null) "添加" else "保存",
                onClick = { submit(source, draft, true) },
                enabled = enabled,
                modifier = Modifier.weight(1.3f),
                pressScaleEnabled = false,
                minWidth = 0.dp,
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }

    @Composable
    private fun Directory(source: ProviderProfile, draft: ToneDraft, enabled: Boolean) {
        val fish = VoiceSourceAction.SEARCH_TONES in source.actions
        if (source.kind == ProviderKind.MIMO) {
            for (tone in MiMoSpeech.presets) Candidate(source, draft, tone, enabled)
            return
        }
        Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                draft.query.Input("搜索音色", if (fish) "名称或语言" else "名称、语言或 ID")
            }
            SheetLink(if (fish || draft.query.text.isNotBlank()) "搜索" else "读取目录", {
                search(source, draft, draft.query.text.trim(), 1)
            }, enabled = enabled && !writing)
        }
        val results = draft.results ?: return
        if (results.tones.isEmpty()) BasicComponent(title = "没有匹配的音色")
        for (tone in results.tones) Candidate(source, draft, tone, enabled)
        if (draft.page > 1 || results.more) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                if (draft.page > 1) {
                    SheetLink("上一页", { search(source, draft, draft.term, draft.page - 1) }, enabled = enabled && !busy)
                }
                if (results.more) {
                    SheetLink("下一页", { search(source, draft, draft.term, draft.page + 1) }, enabled = enabled && !busy)
                }
            }
        }
    }

    @Composable
    private fun Candidate(source: ProviderProfile, draft: ToneDraft, tone: ProviderTone, enabled: Boolean) {
        val voice = source.voice(tone)
        val playing = manager.audition == voice.id
        BasicComponent(
            title = tone.name,
            startAction = { manager.SourceIcon(voice.sourceId, size = 22.dp) },
            summary = tone.language.ifBlank { tone.id },
            selected = draft.candidate?.id == tone.id,
            endActions = {
                GenderMark(voice.displayGender)
                val label = stringResource(if (playing) R.string.listening_voice_stop_preview else R.string.listening_voice_preview)
                SheetLink(label, { manager.preview(voice, sheet) }, enabled = enabled)
                SheetLink("选用", {
                    draft.candidate = tone
                    draft.identifier.replace(tone.id)
                    draft.name.replace(tone.name)
                    draft.results = null
                    sheet.report("已选用「${tone.name}」，确认后添加")
                }, enabled = enabled && !busy)
            },
        )
    }

    private fun search(source: ProviderProfile, draft: ToneDraft, term: String, page: Int) {
        if (source.kind == ProviderKind.FISH && term.isBlank()) return sheet.activity.notice("请填写音色名或语言")
        close()
        val http = ProviderHttp()
        request = http
        draft.results = null
        sheet.report("正在读取目录…")
        VoiceTasks.fetch({
            val profile = store.unlock(source)
            if (VoiceSourceAction.SEARCH_TONES in source.actions) WesternSpeech.searchFish(http, profile, term, page)
            else ProviderApi.list(http, profile, term, page)
        }) { result ->
            if (!sheet.alive || request !== http || editor !== draft) return@fetch
            request = null
            sheet.report("")
            if (page == 1 && term != draft.query.text.trim()) return@fetch
            result.onSuccess {
                draft.term = term
                draft.page = page
                draft.results = it
            }.onFailure { sheet.report(it.displayProblem()) }
        }
    }

    private fun submit(source: ProviderProfile, draft: ToneDraft, save: Boolean) {
        if (busy || manager.saving) return
        val previous = draft.previous
        val name = draft.name.text.trim()
        val id = draft.identifier.text.trim()
        val language = draft.language
        if (draft.design) {
            val voice = try {
                MiMoSpeech.design(source, name, draft.description.text.trim(), previous)
            } catch (problem: VoiceProblem) {
                return sheet.activity.notice(problem.displayProblem())
            }
            if (save) save(voice, previous) else manager.preview(voice, sheet)
            return
        }
        val candidate = draft.candidate?.takeIf { it.id == id }
        val http = ProviderHttp()
        request = http
        sheet.report("正在读取音色…")
        VoiceTasks.fetch({
            val tone = when {
                candidate != null -> candidate
                previous != null && id == previous.voiceName ->
                    ProviderTone(id, previous.label, previous.language, previous.sampleUrl.orEmpty(), previous.gender)
                else -> ProviderApi.resolve(http, store.unlock(source), id)
            }
            source.voice(tone.copy(name = name.ifBlank { tone.name })).copy(previewLanguage = language)
        }) { result ->
            if (!sheet.alive || request !== http || editor !== draft) return@fetch
            request = null
            sheet.report("")
            if (draft.identifier.text.trim() != id || draft.name.text.trim() != name || draft.language != language) return@fetch
            result.onSuccess { voice ->
                if (save) save(voice, previous) else manager.preview(voice.copy(sampleUrl = null), sheet)
            }.onFailure { sheet.report(it.displayProblem()) }
        }
    }

    private fun save(voice: ListeningVoice, previous: ListeningVoice?) {
        if (busy || manager.saving) return
        if (previous == null && manager.managedTones(voice.profileId.orEmpty()).any { it.id == voice.id }) {
            sheet.report("该音色已在当前来源中，请直接编辑")
            return
        }
        writing = true
        sheet.report("正在保存音色…")
        VoiceTasks.run({ store.saveTone(voice, previous) }) { result ->
            writing = false
            result.onSuccess {
                if (sheet.alive) {
                    if (sheet.modal) sheet.close() else sheet.report("已重新添加「${voice.label}」")
                }
                manager.addedTone(voice, previous)
            }.onFailure { if (sheet.alive) sheet.report(it.displayProblem()) }
        }
    }
}
