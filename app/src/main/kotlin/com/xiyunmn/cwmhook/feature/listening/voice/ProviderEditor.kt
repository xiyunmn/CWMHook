package com.xiyunmn.cwmhook.feature.listening.voice

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.suqi8.coui.kmp.basic.BasicComponent
import com.xiyunmn.cwmhook.core.compose.ModuleChoice
import com.xiyunmn.cwmhook.core.compose.ModuleToggleRow
import java.util.UUID

internal class ProviderEditor(private val manager: VoiceManager, private val window: VoiceSheet = manager.window) {
    private val store = manager.store

    fun edit(kind: ProviderKind, existing: ProviderProfile? = null) {
        val form = window.page(kind.label)
        val openAi = kind == ProviderKind.OPENAI
        val azure = kind == ProviderKind.AZURE
        val mimo = kind == ProviderKind.MIMO
        val customServer = openAi || kind == ProviderKind.INDEXTTS
        val choices = ProviderApi.models(kind)
        var base by mutableStateOf(existing ?: ProviderProfile(
            UUID.randomUUID().toString(), availableName(kind.label), kind,
            if (openAi) "tts-1" else choices.firstOrNull().orEmpty(),
            resource = ProviderApi.resource(kind), format = if (azure) "wav" else "mp3",
        ))
        val name = VoiceField(base.name, maxOf(base.name.length, 64), false)
        val endpoint = VoiceField(base.endpoint, maxOf(base.endpoint.length, 2048), false)
        val resource = VoiceField(base.resource, maxOf(255, base.resource.length), false)
        val model = VoiceField(base.model, maxOf(256, base.model.length), false)
        val instructions = VoiceField(base.instructions, maxOf(1024, base.instructions.length), false)
        var protocol by mutableStateOf(base.protocol)
        var format by mutableStateOf(base.format)
        var fallback by mutableStateOf(base.systemFallback)
        var clearKey by mutableStateOf(false)
        var hasKey by mutableStateOf(existing != null && store.hasKey(existing.id))
        var saving by mutableStateOf(false)
        var testing: ProviderHttp? = null
        val keyLabel = when {
            azure -> "订阅密钥"
            customServer -> "API Key（可选）"
            else -> "API Key"
        }
        // 注册敏感输入时由 VoiceSheet 设置安全窗口。刷新音色列表时复用同一个字段。
        val key = form.field("", keyLabel, limit = 4096, sensitive = true).apply { concealed = true }
        form.clearRows()
        val tones = ProviderTones(manager, form)
        fun draft() = base.copy(
            name = name.text.trim(), token = if (clearKey) "" else key.text.trim(),
            endpoint = endpoint.text.trim(), resource = resource.text.trim(), model = model.text.trim(),
            protocol = protocol, format = format, instructions = instructions.text.trim(), systemFallback = fallback,
        )
        fun changed() = draft() != base || clearKey
        fun cancelTest() {
            testing?.cancel()
            testing = null
        }
        form.onClose = {
            cancelTest()
            tones.close()
            key.replace("")
        }
        form.onBack = { saving || tones.busy }
        form.canPreviewBack = { !saving && !tones.busy }
        fun test() {
            if (saving || manager.saving || tones.busy) return
            cancelTest()
            val http = ProviderHttp()
            testing = http
            val params = draft()
            val keep = !clearKey
            form.report("正在检查来源…")
            VoiceTasks.fetch({ ProviderApi.test(http, store.withStoredKey(params, keep)) }) { result ->
                if (!form.alive || http !== testing) return@fetch
                testing = null
                form.report(if (params == draft() && keep == !clearKey) result.getOrElse { it.displayProblem() } else "")
            }
        }
        fun save() {
            if (saving || manager.saving || tones.busy) return
            val params = draft()
            val keep = !clearKey
            cancelTest()
            saving = true
            form.report("正在保存…")
            VoiceTasks.run({ store.saveProfile(params, keep) }) { result ->
                saving = false
                result.onSuccess { saved ->
                    if (form.alive) {
                        val unchanged = draft() == params && keep == !clearKey
                        base = saved
                        hasKey = store.hasKey(saved.id)
                        if (unchanged) {
                            key.replace("")
                            clearKey = false
                            key.enabled = true
                            key.concealed = true
                        }
                        if (saved.revision != params.revision) tones.reset()
                        form.report(if (unchanged) "已保存" else "仍有未保存的更改")
                    }
                    manager.changedProfile()
                }.onFailure { if (form.alive) form.report(it.displayProblem()) }
            }
        }
        fun remove() {
            if (base.revision.isEmpty() || saving || manager.saving || tones.busy) return
            cancelTest()
            manager.removeProfile(form, base) { form.close() }
        }
        if (existing != null) form.headerAction("删除", destructive = true, click = ::remove)
        form.bindList {
            section("连接")
            rowContent { name.Input("来源名称", "输入名称", "用于在音色库中区分不同来源") }
            if (customServer || kind == ProviderKind.COSYVOICE) {
                rowContent {
                    when {
                        openAi -> endpoint.Input("服务地址", "默认使用 https://api.openai.com/v1")
                        customServer -> endpoint.Input("服务地址", "例如 http://192.168.1.100:9966")
                        else -> endpoint.Input("北京业务空间域名（可选）")
                    }
                }
            }
            if (azure) {
                rowContent { resource.Input("服务区域", "例如 eastasia") }
                rowContent {
                    val regions = listOf("eastasia", "southeastasia", "japaneast", "westus", "eastus", "westeurope", "chinaeast2")
                    ModuleChoice(
                        title = "常用区域",
                        items = regions,
                        selectedIndex = regions.indexOf(resource.text),
                        showValue = false,
                        onSelectedIndexChange = { resource.replace(regions[it]) },
                    )
                }
            }
            rowContent {
                BasicComponent(
                    title = keyLabel,
                    endActions = {
                        if (key.text.isNotEmpty()) {
                            SheetLink(if (key.concealed) "显示" else "隐藏", { key.concealed = !key.concealed })
                        }
                    },
                )
            }
            rowContent {
                key.Input(null, if (hasKey) "已保存，留空保留原密钥" else "输入或粘贴密钥")
            }
            if (customServer) {
                rowContent {
                    if (hasKey) {
                        ModuleToggleRow(
                            title = "清除已保存的密钥",
                            checked = clearKey,
                            onCheckedChange = {
                                clearKey = it
                                key.enabled = !it
                            },
                        )
                    }
                }
                rowContent {
                    if (endpoint.text.trim().startsWith("http://", true)) {
                        BasicComponent(title = "HTTP 会明文传输密钥和正文")
                    }
                }
            }
            if (choices.isNotEmpty() || azure) section(when {
                azure || mimo -> "音频"
                openAi -> "模型与音频"
                else -> "语音合成"
            })
            if (openAi) {
                rowContent {
                    val protocols = listOf("标准语音", "对话语音")
                    ModuleChoice(
                        title = "接口协议",
                        items = protocols,
                        selectedIndex = if (protocol == "chat") 1 else 0,
                        onSelectedIndexChange = {
                            protocol = if (it == 0) "speech" else "chat"
                            if (base.revision.isEmpty()) {
                                if (it == 1 && model.text == "tts-1") model.replace("gpt-audio")
                                if (it == 0 && model.text == "gpt-audio") model.replace("tts-1")
                            }
                        },
                    )
                }
            }
            if (openAi) rowContent { model.Input("模型名称") }
            if (choices.isNotEmpty() && !mimo) {
                rowContent {
                    val models = when {
                        !openAi -> choices
                        draft().fishAudio -> ProviderApi.models(ProviderKind.FISH)
                        protocol == "chat" -> listOf("gpt-audio", MiMoSpeech.MODEL)
                        else -> choices.filterNot { it == "gpt-audio" || it == MiMoSpeech.MODEL }
                    }
                    ModuleChoice(
                        title = if (openAi) "常用模型" else "模型",
                        items = models,
                        selectedIndex = models.indexOf(model.text),
                        showValue = !openAi,
                        summary = if (kind == ProviderKind.FISH && model.text == "s3-pro-free") "免费开发档" else null,
                        onSelectedIndexChange = {
                            if (kind == ProviderKind.DOUBAO && model.text != models[it]) resource.replace(models[it])
                            model.replace(models[it])
                        },
                    )
                }
            }
            if (kind == ProviderKind.DOUBAO) rowContent { resource.Input("资源 ID", "填写所选模型对应的资源 ID") }
            if (openAi || azure || mimo) {
                rowContent {
                    ModuleChoice(
                        title = "音频格式",
                        items = if (azure) listOf("WAV 24 kHz", "MP3 48 kbps") else listOf("WAV", "MP3"),
                        selectedIndex = if (format == "wav") 0 else 1,
                        onSelectedIndexChange = { format = if (it == 0) "wav" else "mp3" },
                    )
                }
            }
            if (openAi || mimo) {
                rowContent {
                    if (mimo || !draft().fishAudio || instructions.text.isNotBlank()) {
                        instructions.Input("语气指令（可选）")
                    }
                }
            }
            section("播放")
            rowContent {
                ModuleToggleRow(
                    title = "连接失败时使用系统默认语音",
                    checked = fallback,
                    onCheckedChange = { fallback = it },
                )
            }
            section("音色")
            val managed = manager.managedTones(base.id)
            val hidden = manager.removed.filter { it.profileId == base.id }
            rowContent {
                if (base.revision.isEmpty()) {
                    BasicComponent(title = "保存来源后添加音色")
                } else {
                    tones.Managed(base, !changed() && !saving && !manager.saving, managed, hidden)
                }
            }
            if (existing == null && base.revision.isNotEmpty()) {
                section("来源操作")
                actions("删除来源" to ::remove, destructiveLast = true)
            }
        }
        val testTitle = if (kind == ProviderKind.COSYVOICE || kind == ProviderKind.DOUBAO) "检查目录" else "测试连接"
        form.actions(testTitle to ::test, "保存" to ::save, footer = true)
        form.open()
    }

    private fun availableName(label: String): String {
        val names = manager.profiles.map { it.name }.toSet()
        if (label !in names) return label
        return generateSequence(2) { it + 1 }.map { "$label $it" }.first { it !in names }
    }

    fun addTone(source: ProviderProfile) = tonePage(source, null)
    fun design(source: ProviderProfile, previous: ListeningVoice? = null) = tonePage(source, previous, true)
    fun link(source: ProviderProfile, previous: ListeningVoice? = null) = tonePage(source, previous)

    private fun tonePage(source: ProviderProfile, previous: ListeningVoice?, design: Boolean = false) {
        val page = window.dialog(if (previous == null) "添加音色" else "编辑音色")
        val tones = ProviderTones(manager, page)
        page.onClose = tones::close
        page.onBack = { tones.writing }
        if (design || previous != null) tones.edit(source, previous, design)
        else tones.start(source)
        page.content { tones.DialogFields(source) }
        page.modalActions = { tones.DialogActions(source) }
        page.open()
    }
}
