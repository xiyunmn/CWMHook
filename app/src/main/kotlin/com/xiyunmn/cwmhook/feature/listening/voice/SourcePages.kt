package com.xiyunmn.cwmhook.feature.listening.voice

import com.xiyunmn.cwmhook.feature.listening.PlayerIcon
import org.json.JSONObject

/** 进入子页时由当前页持有窗口，添加、编辑和删除只提交数据，不改变音色库筛选。 */
internal class SourcePages(private val manager: VoiceManager) {
    fun add(parent: VoiceSheet) {
        val menu = parent.page("添加来源")
        val editor = ProviderEditor(manager, menu)
        val custom = SourceManager(manager, menu)
        fun provider(kind: ProviderKind, detail: String) {
            val icon = when (kind) {
                ProviderKind.INDEXTTS -> PlayerIcon.HEADPHONES
                ProviderKind.AZURE -> PlayerIcon.VOICE
                ProviderKind.MIMO -> PlayerIcon.TEXT
                else -> PlayerIcon.AUDIO
            }
            menu.item(icon, kind.label, detail) { editor.edit(kind) }
        }
        menu.section("网络来源")
        provider(ProviderKind.INDEXTTS, "自建服务 · 参考音频")
        provider(ProviderKind.OPENAI, "标准语音 · 对话语音")
        provider(ProviderKind.AZURE, "区域与订阅密钥")
        menu.section("平台直连")
        provider(ProviderKind.MIMO, "预置、设计与参考音频")
        provider(ProviderKind.FISH, "按音色 ID 或链接添加")
        provider(ProviderKind.MINIMAX, "")
        provider(ProviderKind.COSYVOICE, "")
        provider(ProviderKind.DOUBAO, "")
        menu.section("本机应用")
        menu.item(PlayerIcon.VOICE, "Android 语音应用", "已安装的引擎") { apps(menu) }
        menu.item(PlayerIcon.HEADPHONES, "本机 HTTP 服务") { custom.local() }
        menu.item(PlayerIcon.LIST, "tts-server-android", "读取音色目录") { custom.localDirectory() }
        menu.section("自定义朗读源")
        menu.item(PlayerIcon.FILE, "导入朗读源", "文件或剪贴板") { custom.chooseImport() }
        menu.item(PlayerIcon.ADD, "手动填写", "表单或 JSON") { custom.edit() }
        menu.open()
    }

    fun manage(parent: VoiceSheet) {
        val menu = parent.page("管理来源")
        val editor = ProviderEditor(manager, menu)
        val custom = SourceManager(manager, menu)
        menu.headerAction("＋ 添加") { add(menu) }
        menu.bindList {
            section("网络来源")
            if (manager.profiles.isEmpty()) outline("添加网络来源") { add(menu) }
            for (profile in manager.profiles) {
                row(profile.name + "\n" + profile.detail,
                    "编辑" to { editor.edit(profile.kind, profile) },
                    "删除" to { manager.removeProfile(menu, profile) },
                ) { tones(menu, profile) }
            }
            section("本机应用")
            item(PlayerIcon.VOICE, "Android 语音应用", manager.engines.size.toString() + " 个应用") { apps(menu) }
            section("自定义朗读源")
            item(PlayerIcon.FILE, "管理朗读源", manager.sources.size.toString() + " 项") { custom.manageAll() }
            for ((id, raw) in manager.damaged) {
                val obj = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
                val name = obj.optString("name").ifBlank { "无法解析的朗读源" }
                row(name, "修复" to { custom.edit(id, obj) }, "删除" to {
                    confirm("删除朗读源？", name, "删除") { manager.update(mapOf(id to null)) {} }
                })
            }
        }
        menu.open()
    }

    private fun apps(parent: VoiceSheet) {
        val page = parent.page("本机语音应用")
        page.headerAction("刷新", manager::scanApps)
        page.bindList {
            if (manager.engines.isEmpty()) note("暂无可用的语音应用")
            for (engine in manager.engines) {
                val voices = manager.appVoices(engine.enginePackage)
                val detail = if (voices.isEmpty()) "应用默认音色" else voices.size.toString() + " 个音色"
                item(PlayerIcon.VOICE, engine.label, detail) {
                    val list = page.page(engine.label)
                    list.row("应用默认音色", "试听" to { manager.preview(engine, list) })
                    for (voice in voices) list.row(voice.label, "试听" to { manager.preview(voice, list) })
                    list.open()
                }
            }
        }
        page.open()
    }

    private fun tones(parent: VoiceSheet, profile: ProviderProfile) {
        val page = parent.page(profile.name)
        val editor = ProviderEditor(manager, page)
        page.headerAction("＋ 添加音色") { addTone(page, profile) }
        page.bindList {
            val voices = manager.managedTones(profile.id)
            val removed = manager.removed.filter { it.profileId == profile.id }
            if (voices.isEmpty()) outline("添加音色") { addTone(page, profile) }
            else section("已添加或使用的音色")
            for (voice in voices) {
                fun edit() {
                    if (voice.design.isNotBlank()) editor.design(profile, voice) else editor.link(profile, voice)
                }
                row(voice.label, "编辑" to ::edit, "删除" to { manager.removeTone(page, voice) }, select = ::edit)
            }
            if (removed.isNotEmpty()) section("已从平台目录隐藏")
            for (voice in removed) row(voice.label, "重新添加" to {
                VoiceTasks.run({ manager.store.saveTone(voice) }) { result ->
                    result.onSuccess { manager.addedTone(voice) }.onFailure { activity.notice(it.displayProblem()) }
                }
            })
        }
        page.open()
    }

    fun addTone(parent: VoiceSheet, source: ProviderProfile) {
        if (source.kind != ProviderKind.MIMO && source.kind != ProviderKind.INDEXTTS) {
            ProviderEditor(manager, parent).link(source)
            return
        }
        val menu = parent.page("添加音色")
        val editor = ProviderEditor(manager, menu)
        if (source.kind == ProviderKind.MIMO) {
            menu.item(PlayerIcon.TEXT, "文字设计", "描述声音和语气") { editor.design(source) }
            menu.item(PlayerIcon.FILE, "导入参考音频", "WAV、MP3 · 4 MB") { manager.chooseReference(source, menu) }
        } else {
            menu.item(PlayerIcon.FILE, "上传参考音频", "WAV、MP3") { manager.chooseReference(source, menu) }
            menu.item(PlayerIcon.ADD, "填写已有音色 ID") { editor.link(source) }
        }
        menu.open()
    }
}
