package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.res.ColorStateList
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import com.xiyunmn.cwmhook.feature.listening.PlayerIcon
import java.util.UUID

/** 来源的连接参数在全屏页编辑，单个音色在当前来源内添加。 */
internal class ProviderEditor(private val manager: VoiceManager, private val window: VoiceSheet = manager.window) {
    private val activity = window.activity
    private val store = manager.store

    fun edit(kind: ProviderKind, existing: ProviderProfile? = null) {
        val form = window.page(kind.label)
        val openAi = kind == ProviderKind.OPENAI
        val azure = kind == ProviderKind.AZURE
        val mimo = kind == ProviderKind.MIMO
        val customServer = openAi || kind == ProviderKind.INDEXTTS
        val choices = ProviderApi.models(kind)
        val base = existing ?: ProviderProfile(
            UUID.randomUUID().toString(), availableName(kind.label), kind,
            if (openAi) "tts-1" else choices.firstOrNull().orEmpty(),
            resource = ProviderApi.resource(kind), format = if (azure) "wav" else "mp3",
        )
        val name = form.input("来源名称", base.name, "例如 家里的电脑")
        var protocol = base.protocol
        var format = base.format
        var keepKey = true
        val hasKey = existing != null && store.hasKey(existing.id)
        var saving = false
        if (existing != null) form.headerAction("删除") {
            if (!saving) manager.removeProfile(form, existing) { form.close() }
        }
        var modelField: EditText? = null
        if (openAi) {
            form.section("接口协议")
            form.choices(listOf("标准语音", "对话语音"), if (protocol == "chat") 1 else 0) {
                protocol = if (it == 0) "speech" else "chat"
                val field = modelField
                if (field != null && existing == null) {
                    if (it == 1 && field.value() == "tts-1") field.setText("gpt-audio")
                    if (it == 0 && field.value() == "gpt-audio") field.setText("tts-1")
                }
            }
        }
        val endpoint = when {
            customServer -> {
                val hint = if (openAi) "https://api.openai.com/v1" else "http://192.168.1.100:9966"
                form.input("服务器地址", base.endpoint, hint, 2048).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    setSingleLine()
                }
            }
            kind == ProviderKind.COSYVOICE -> form.input("北京业务空间域名（可选）", base.endpoint, "dashscope.aliyuncs.com", 255)
            else -> null
        }
        if (customServer) form.note("局域网 HTTP 会明文传输密钥与正文。")
        val resource = when (kind) {
            ProviderKind.AZURE -> {
                lateinit var field: EditText
                form.sectionAction("服务区域", "常用区域") {
                    val menu = form.child("选择区域")
                    for (region in listOf("eastasia", "southeastasia", "japaneast", "westus", "eastus", "westeurope", "chinaeast2")) {
                        menu.row(region, selected = field.value() == region) { field.setText(region); menu.close() }
                    }
                    menu.open()
                }
                field = form.field(base.resource, "例如 eastasia")
                field
            }
            ProviderKind.DOUBAO -> form.input("资源 ID", base.resource, "例如 seed-tts-2.0")
            else -> null
        }
        val keyTitle = when {
            azure -> "订阅密钥"
            customServer -> "API Key（可选）"
            else -> "API Key"
        }
        lateinit var key: EditText
        lateinit var reveal: TextView
        var visible = false
        reveal = form.sectionAction(keyTitle, "显示") {
            visible = !visible
            key.showContents(visible)
            reveal.text = if (visible) "隐藏" else "显示"
        }
        key = form.field("", if (hasKey) "已保存，留空保留原密钥" else "输入或粘贴密钥").apply {
            filters = arrayOf(InputFilter.LengthFilter(4096))
            setSingleLine()
            showContents(false)
        }
        if (customServer && hasKey) form.check("清除已保存的密钥", false) { checked ->
            keepKey = !checked
            key.isEnabled = !checked
        }
        if (choices.isNotEmpty() && !mimo) {
            lateinit var field: EditText
            fun chooseModel() {
                val menu = form.child("选择模型")
                val models = when {
                    !openAi -> choices
                    endpoint?.value()?.contains("api.fish.audio", true) == true -> ProviderApi.models(ProviderKind.FISH)
                    protocol == "chat" -> listOf("gpt-audio", MiMoSpeech.MODEL)
                    else -> choices.filterNot { it == "gpt-audio" || it == MiMoSpeech.MODEL }
                }
                for (value in models) {
                    menu.row(value, selected = value == field.text.toString()) {
                        if (kind == ProviderKind.DOUBAO && value != field.text.toString()) resource?.setText(value)
                        field.setText(value)
                        menu.close()
                    }
                }
                menu.open()
            }
            if (openAi) form.sectionAction("模型名称", "常用模型", ::chooseModel) else form.section("模型")
            field = form.field("", "输入服务端模型名").apply {
                filters = arrayOf(InputFilter.LengthFilter(maxOf(256, base.model.length)))
                setText(base.model)
                setSingleLine()
            }
            if (!openAi) {
                field.isFocusable = false
                field.isCursorVisible = false
                field.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, android.R.drawable.arrow_down_float, 0)
                field.setOnClickListener { chooseModel() }
            }
            modelField = field
        }
        if (kind == ProviderKind.FISH) form.note("s3-pro-free 为免费开发档，其他模型按量计费。")
        if (openAi || azure || mimo) {
            form.section("音频格式")
            val labels = if (azure) listOf("WAV 24 kHz", "MP3 48 kbps") else listOf("WAV", "MP3")
            form.choices(labels, if (format == "wav") 0 else 1) { format = if (it == 0) "wav" else "mp3" }
        }
        val instructions = if (openAi || mimo) form.input("语气指令（可选）", base.instructions, "例如 用温和的语调朗读", 1024) else null
        if (mimo) form.note("保存后可选用九种预置音色，也可添加文字描述或参考音频。")
        var fallback = base.systemFallback
        form.check("连接失败时改用系统默认语音", fallback) { fallback = it }
        fun draft() = base.copy(
            name = name.value(), token = if (keepKey) key.value() else "", model = modelField?.value() ?: base.model,
            endpoint = endpoint?.value().orEmpty(), resource = resource?.value().orEmpty(), protocol = protocol,
            format = format, instructions = instructions?.value().orEmpty(), systemFallback = fallback,
        )
        val status = form.footerNote()
        fun report(text: String) {
            status.visibility = View.VISIBLE
            status.text = text
        }
        var testing: ProviderHttp? = null
        form.onClose = { testing?.cancel() }
        fun test() {
            if (saving) return
            testing?.cancel()
            val http = ProviderHttp()
            testing = http
            val params = draft()
            val keep = keepKey
            report("正在检查来源…")
            VoiceTasks.fetch({ ProviderApi.test(http, store.withStoredKey(params, keep)) }) { result ->
                if (!form.alive || http !== testing) return@fetch
                testing = null
                if (params == draft() && keep == keepKey) report(result.getOrElse { it.displayProblem() })
                else status.visibility = View.GONE
            }
        }
        fun save() {
            if (saving) return
            val params = draft()
            val keep = keepKey
            testing?.cancel()
            testing = null
            saving = true
            report("正在保存…")
            VoiceTasks.run({ store.saveProfile(params, keep) }) { result ->
                saving = false
                result.onSuccess {
                    form.close()
                    manager.changedProfile()
                }.onFailure { if (form.alive) report(it.displayProblem()) }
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

    private fun EditText.value() = text.toString().trim()

    private fun VoiceSheet.input(title: String, value: String, hint: String, limit: Int = 64): EditText {
        section(title)
        return field("", hint).apply {
            filters = arrayOf(InputFilter.LengthFilter(maxOf(limit, value.length)))
            setText(value)
        }
    }

    private fun VoiceSheet.check(title: String, checked: Boolean, change: (Boolean) -> Unit) {
        body.addView(CheckBox(activity).apply {
            text = title
            textSize = 14f
            setTextColor(colors.text)
            buttonTintList = ColorStateList.valueOf(colors.link)
            isChecked = checked
            setOnCheckedChangeListener { _, value -> change(value) }
        })
    }

    fun design(source: ProviderProfile, previous: ListeningVoice? = null) {
        val form = window.page("文字设计音色")
        val name = form.input("显示名称", previous?.label.orEmpty(), "例如 夜读旁白")
        form.section("声音描述")
        val description = form.field(previous?.design.orEmpty(), "例如 成熟女声，音调较低，语气平静，语速舒缓", true).apply {
            minLines = 3
            filters = arrayOf(InputFilter.LengthFilter(1024))
        }
        var saving = false
        fun submit(save: Boolean) {
            if (saving) return
            val voice = try {
                MiMoSpeech.design(source, name.value(), description.value(), previous)
            } catch (problem: VoiceProblem) {
                return activity.notice(problem.displayProblem())
            }
            if (!save) return manager.preview(voice, form)
            saving = true
            VoiceTasks.run({ store.saveTone(voice, previous) }) { result ->
                saving = false
                result.onSuccess {
                    form.close()
                    manager.addedTone(voice, previous)
                }.onFailure { activity.notice(it.displayProblem()) }
            }
        }
        form.actions("试听" to { submit(false) }, "保存" to { submit(true) }, footer = true)
        form.open()
    }

    fun link(source: ProviderProfile, previous: ListeningVoice? = null) {
        val form = window.page(if (previous == null) "添加音色" else "编辑音色")
        val hint = when {
            source.fishAudio -> "Fish 官方链接或音色 ID"
            source.kind == ProviderKind.COSYVOICE -> "音色 ID 或官方样音链接"
            source.kind == ProviderKind.AZURE -> "例如 zh-CN-XiaoxiaoNeural"
            else -> "输入服务端音色 ID"
        }
        val input = if (source.kind == ProviderKind.MIMO) null else {
            form.input(source.name + " · 音色 ID", previous?.voiceName.orEmpty(), hint, 2048)
        }
        fun identifier() = input?.value() ?: previous?.voiceName.orEmpty()
        val alias = form.input("显示名称（可选）", previous?.label.orEmpty(), "默认使用音色原名")
        var candidate: ProviderTone? = null
        if (source.kind == ProviderKind.FISH && input != null) {
            form.headerAction("搜索音色") {
                searchFish(form, source) { tone ->
                    candidate = tone
                    input.setText(tone.id)
                    alias.setText(tone.name)
                }
            }
        }
        val codes = listOf("", "zh", "en")
        var language = previous?.previewLanguage.orEmpty()
        form.section("试听语言")
        form.choices(listOf("自动", "中文", "英语"), codes.indexOf(language)) { language = codes[it] }
        val status = form.footerNote()
        var active: ProviderHttp? = null
        form.onClose = { active?.cancel() }
        fun submit(save: Boolean) {
            if (active != null) return
            val id = identifier()
            val name = alias.value()
            val previewLanguage = language
            val http = ProviderHttp()
            active = http
            status.text = "正在读取音色…"
            status.visibility = View.VISIBLE
            val matched = candidate?.takeIf { it.id == id }
            VoiceTasks.fetch({
                val tone = when {
                    matched != null -> matched
                    previous != null && id == previous.voiceName ->
                        ProviderTone(id, previous.label, previous.language, previous.sampleUrl.orEmpty())
                    else -> ProviderApi.resolve(http, store.unlock(source), id)
                }
                source.voice(tone.copy(name = name.ifBlank { tone.name })).copy(previewLanguage = previewLanguage)
            }) { result ->
                if (!form.alive) return@fetch
                active = null
                status.visibility = View.GONE
                if (id != identifier() || name != alias.value() || previewLanguage != language) return@fetch
                result.onSuccess { voice ->
                    if (!save) {
                        manager.preview(voice.copy(sampleUrl = null), form)
                        return@onSuccess
                    }
                    active = http
                    VoiceTasks.run({ store.saveTone(voice, previous) }) { done ->
                        active = null
                        done.onSuccess {
                            form.close()
                            manager.addedTone(voice, previous)
                        }.onFailure { activity.notice(it.displayProblem()) }
                    }
                }.onFailure {
                    status.text = it.displayProblem()
                    status.visibility = View.VISIBLE
                }
            }
        }
        form.actions("试听" to { submit(false) }, "保存" to { submit(true) }, footer = true)
        form.open()
    }

    /** Fish 公共目录只供主动查找候选。填写音色 ID 或链接时无需读取目录。 */
    private fun searchFish(parent: VoiceSheet, source: ProviderProfile, choose: (ProviderTone) -> Unit) {
        val page = parent.page("搜索 Fish Audio 音色")
        val query = page.field("", "音色名称或语言，例如中文")
        val first = page.body.childCount
        var active: ProviderHttp? = null
        page.onClose = { active?.cancel() }
        fun search(term: String, index: Int) {
            if (term.isBlank()) return activity.notice("请填写音色名或语言")
            active?.cancel()
            val http = ProviderHttp()
            active = http
            page.body.removeViews(first, page.body.childCount - first)
            page.note("正在查找音色…")
            VoiceTasks.fetch({ WesternSpeech.searchFish(http, store.unlock(source), term, index) }) { result ->
                if (!page.alive || http !== active) return@fetch
                active = null
                page.body.removeViews(first, page.body.childCount - first)
                val data = result.getOrElse {
                    page.note(it.displayProblem())
                    return@fetch
                }
                if (data.tones.isEmpty()) page.note("没有匹配的音色")
                if (index > 1) page.outline("上一页") { search(term, index - 1) }
                for (tone in data.tones) {
                    val voice = source.voice(tone)
                    page.row(tone.name, "试听" to { manager.preview(voice, page) }, "选用" to {
                        choose(tone)
                        page.close()
                    })
                }
                if (data.more) page.outline("下一页") { search(term, index + 1) }
            }
        }
        page.headerAction("搜索") { search(query.value(), 1) }
        page.open()
    }
}
