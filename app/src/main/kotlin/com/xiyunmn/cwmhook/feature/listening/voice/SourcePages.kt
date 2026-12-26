package com.xiyunmn.cwmhook.feature.listening.voice

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleActionRow
import com.xiyunmn.cwmhook.core.compose.RowAction
import com.xiyunmn.cwmhook.feature.listening.PlayerIcon
import io.github.suqi8.coui.kmp.basic.BasicComponent
import org.json.JSONObject

/** 同一平台的每个实例独立管理。来源列表只展示现有配置，新增时才展示供应商。 */
internal class SourcePages(private val manager: VoiceManager) {
    fun add(parent: VoiceSheet) {
        val menu = parent.page("添加来源")
        val editor = ProviderEditor(manager, menu)
        val custom = SourceManager(manager, menu)
        fun provider(kind: ProviderKind, summary: String) {
            menu.item(kind.label, summary, leading = { PlatformIcon(kind) }) { editor.edit(kind) }
        }
        menu.section("平台直连")
        provider(ProviderKind.FISH, "搜索公共音色或填写 ID")
        provider(ProviderKind.MIMO, "预置音色、文字设计、参考音频")
        provider(ProviderKind.MINIMAX, "平台目录或音色 ID")
        provider(ProviderKind.COSYVOICE, "百炼预置音色或账号音色")
        provider(ProviderKind.DOUBAO, "语音模型与资源 ID")
        provider(ProviderKind.AZURE, "服务区域与订阅密钥")
        menu.section("兼容接口与自建服务")
        provider(ProviderKind.OPENAI, "标准语音或对话语音")
        provider(ProviderKind.INDEXTTS, "服务端音色与参考音频")
        menu.section("本机")
        menu.item("Android 语音应用", "直接使用已安装的引擎", leading = { manager.SourceIcon("system") }) { apps(menu) }
        menu.item("本机 HTTP 服务", "回环地址与端口", leading = { LocalServiceIcon() }) { custom.local() }
        menu.item("tts-server-android", "从本机目录选择音色", leading = { LocalServiceIcon() }) { custom.localDirectory() }
        menu.section("自定义朗读源")
        menu.rowContent {
            ModuleActionRow(
                stringResource(R.string.listening_voice_import_source), Lucide.drawable.lucide_ic_file_text,
                RowAction.IMPORT, "文件或剪贴板", onAction = custom::chooseImport,
            )
        }
        menu.item(PlayerIcon.ADD, "手动填写", "请求参数或 JSON") { custom.edit() }
        menu.open()
    }

    fun manage(parent: VoiceSheet, onClose: () -> Unit) {
        val menu = parent.page("管理来源")
        menu.onClose = onClose
        val editor = ProviderEditor(manager, menu)
        val custom = SourceManager(manager, menu)
        menu.headerButton(R.string.listening_voice_add_source, Lucide.drawable.lucide_ic_plus) { add(menu) }
        menu.bindList(devices = true) {
            val instances = manager.store.sourceInstances(manager.engines, manager.sources, manager.damaged)
            val engines = manager.engines.associateBy { it.sourceId }
            fun group(kind: VoiceSourceKind, title: String, render: (VoiceSource) -> Unit) {
                val entries = instances.filter { it.kind == kind }
                if (entries.isEmpty()) return
                section(title)
                entries.forEach(render)
            }
            group(VoiceSourceKind.PLATFORM, "平台与服务") { source ->
                val kind = source.providerKind ?: return@group
                val details = listOf(kind.label, source.detail)
                    .filter { it.isNotBlank() && it != source.name }.distinct()
                item(source.name, details.joinToString(" · "), leading = { manager.SourceIcon(source.id) }) {
                    manager.profiles.firstOrNull { it.id == source.id }?.let { editor.edit(kind, it) }
                }
            }
            section("本机应用")
            rowContent {
                BasicComponent(
                    title = systemVoice.label,
                    startAction = { manager.SourceIcon(systemVoice.id) },
                    endActions = { PreviewAction(systemVoice, menu) },
                )
            }
            for (source in instances) {
                if (source.kind == VoiceSourceKind.ENGINE) engines[source.id]?.let { engineRow(menu, it) }
            }
            if (engines.isEmpty()) outline("刷新本机应用", manager::scanApps)
            val http = instances.filter { it.kind == VoiceSourceKind.HTTP }
            val local = http.filter { manager.sources[it.id]?.isLocal == true }
            val remote = http - local.toSet()
            fun httpRows(title: String, sources: List<VoiceSource>) {
                if (sources.isEmpty()) return
                section(title)
                for (source in sources) {
                    item(source.name, source.detail, leading = { manager.SourceIcon(source.id) }) {
                        custom.manage(source.id)
                    }
                }
            }
            httpRows("本机 HTTP 服务", local)
            httpRows("自定义朗读源", remote)
            if (manager.sources.isNotEmpty()) {
                section("导出")
                rowContent {
                    ModuleActionRow("脱敏导出全部", Lucide.drawable.lucide_ic_files, RowAction.EXPORT) {
                        custom.export(manager.sources.values.toList())
                    }
                }
            }
            group(VoiceSourceKind.DAMAGED_HTTP, "待修复") { source ->
                val raw = manager.damaged[source.id] ?: return@group
                row(source.name, "修复" to {
                    custom.edit(source.id, runCatching { JSONObject(raw) }.getOrDefault(JSONObject()))
                }, "删除" to {
                    confirm("删除朗读源？", source.name, "删除", destructive = true) {
                        manager.update(mapOf(source.id to null)) {}
                    }
                }, destructiveLast = true, leading = { manager.SourceIcon(source.id) })
            }
        }
        menu.open()
    }

    private fun apps(parent: VoiceSheet) {
        val page = parent.page("本机语音应用")
        page.headerAction("刷新", click = manager::scanApps)
        page.bindList(devices = true) {
            if (manager.engines.isEmpty()) note("暂无可用的语音应用")
            for (engine in manager.engines) engineRow(page, engine)
        }
        page.open()
    }

    private fun engineRow(parent: VoiceSheet, engine: ListeningVoice) {
        val count = manager.appVoices(engine.enginePackage).size
        val detail = if (count == 0) "应用默认音色" else "$count 个音色"
        parent.item(engine.label, detail, leading = { manager.SourceIcon(engine.sourceId) }) {
            val page = parent.page(engine.label)
            page.headerAction("刷新", click = manager::scanApps)
            page.bindList(devices = true) {
                val current = manager.engines.firstOrNull { it.id == engine.id }
                if (current == null) {
                    note("未找到该引擎")
                    return@bindList
                }
                rowContent {
                    BasicComponent(
                        title = "应用默认音色",
                        startAction = { manager.SourceIcon(current.sourceId) },
                        endActions = { PreviewAction(current, page) },
                    )
                }
                for (voice in manager.appVoices(current.enginePackage)) {
                    rowContent {
                        BasicComponent(
                            title = voice.label,
                            startAction = { manager.SourceIcon(voice.sourceId) },
                            summary = voice.language.ifBlank { null },
                            endActions = {
                                GenderMark(voice.displayGender)
                                PreviewAction(voice, page)
                            },
                        )
                    }
                }
            }
            page.open()
        }
    }

    @Composable
    private fun PreviewAction(voice: ListeningVoice, page: VoiceSheet) {
        val playing = manager.audition == voice.id
        val label = stringResource(if (playing) R.string.listening_voice_stop_preview else R.string.listening_voice_preview)
        SheetLink(label, { manager.preview(voice, page) })
    }

    fun addTone(parent: VoiceSheet, source: ProviderProfile) {
        ProviderEditor(manager, parent).addTone(source)
    }
}
