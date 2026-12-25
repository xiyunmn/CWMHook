package com.xiyunmn.cwmhook.feature.listening.voice

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.text.Editable
import android.text.TextWatcher
import java.util.Locale

internal object ListeningVoices {
    private var manager: VoiceSheet? = null

    fun current(context: Context, bookId: String?): ListeningVoice =
        VoiceStore(context).current(bookId)

    fun show(
        activity: Activity,
        bookId: String?,
        inPlayer: Boolean,
        preview: (ListeningVoice) -> Unit,
        onChanged: () -> Unit,
    ) {
        if (!activity.voiceReady()) return
        manager?.close()
        val window = VoiceSheet(activity, "语音来源", inPlayer = inPlayer)
        manager = window
        window.onClose = {
            if (manager === window) {
                manager = null
                onChanged()
            }
        }
        if (window.open()) VoiceManager(window, bookId, preview, onChanged).load()
    }

    fun confirmOnline(activity: Activity, voice: ListeningVoice, owner: VoiceSheet? = null, onResult: (Boolean) -> Unit) {
        if (!activity.voiceReady()) return onResult(false)
        val json = voice.onlineJson ?: return onResult(!voice.id.startsWith("online:"))
        val store = VoiceStore(activity)
        if (!store.matches(voice)) {
            activity.notice("朗读源已变更，请重新选择")
            return onResult(false)
        }
        if (store.allowed(voice)) return onResult(true)
        val host = runCatching { OnlineSource.render(json, "文", 1f).url.authority }.getOrNull()
            ?: return onResult(false)
        val prompt = owner?.child("允许发送正文？") ?: VoiceSheet(activity, "允许发送正文？")
        prompt.section("HTTPS · $host")
        prompt.note("使用此朗读源时，所读正文和语速将发给以上服务进行合成。确认后对此配置生效，编辑或覆盖后需重新确认。")
        var saving = false
        prompt.onClose = { if (!saving) onResult(false) }
        prompt.actions("取消" to { prompt.close() }, "允许发送" to {
            if (!saving) {
                saving = true
                prompt.close()
                VoiceTasks.run({ store.allow(voice) }) { result ->
                    result.exceptionOrNull()?.let { activity.notice(it.displayProblem()) }
                    onResult(result.isSuccess && activity.voiceReady() && store.allowed(voice))
                }
            }
        })
        prompt.open()
    }

    fun release() {
        VoiceSheet.releaseAll()
        manager = null
    }
}

internal class VoiceManager(
    val window: VoiceSheet,
    private val bookId: String?,
    private val preview: (ListeningVoice) -> Unit,
    private val onChanged: () -> Unit,
) {
    private val activity = window.activity
    private val store = VoiceStore(activity)
    private var scope = bookId
    private var engines = emptyList<ListeningVoice>()
    var sources = emptyMap<String, OnlineSource>()
        private set
    private var saving = false

    fun load() {
        window.note("正在读取语音来源…")
        val app = activity.applicationContext
        VoiceTasks.run({
            val installed = runCatching {
                val pm = app.packageManager
                pm.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
                    .filter { it.serviceInfo?.exported == true }
                    .distinctBy { it.serviceInfo.packageName }
                    .map { engineVoice(it.serviceInfo.packageName, it.loadLabel(pm).toString()) }
                    .sortedBy { it.label }
            }.getOrDefault(emptyList())
            installed to store.sources()
        }) { result ->
            if (!window.alive) return@run
            result.onSuccess {
                engines = it.first
                sources = it.second
                render()
            }.onFailure {
                window.body.removeAllViews()
                window.note(it.displayProblem())
            }
        }
    }

    private fun switchScope(target: String?) {
        if (saving || target == scope) return
        scope = target
        render()
    }

    private fun render() = with(window) {
        body.removeAllViews()
        if (bookId != null) {
            voiceScope(scope != null) { local -> switchScope(if (local) bookId else null) }
        }
        val current = store.current(scope)
        val follows = store.followsGlobal(scope)
        if (scope != null) {
            val global = store.current(null).label
            row("跟随全局 · $global", selected = follows) { select(null) }
        } else if (bookId != null) {
            val bookVoice = store.current(bookId).label
            val mode = if (store.followsGlobal(bookId)) "本书跟随全局" else "本书单独使用"
            row("$mode · $bookVoice") { switchScope(bookId) }
        }
        section("系统与本机引擎")
        row(systemVoice.label, "试听" to { preview(systemVoice) }, selected = !follows && current.id == systemVoice.id) {
            select(systemVoice)
        }
        for (engine in engines) {
            val selected = !follows && current.enginePackage == engine.enginePackage
            val active = if (selected) current else engine
            row(active.label, "音色" to { voices(engine) }, "试听" to { preview(active) }, selected = selected) {
                select(active)
            }
        }
        if (!follows && current.enginePackage != null && engines.none { it.enginePackage == current.enginePackage }) {
            note("未找到已选引擎 · " + current.label)
        }
        if (engines.isEmpty()) note("未发现可选的第三方引擎")
        section("在线朗读源")
        val editor = SourceManager(this@VoiceManager)
        actions("新增" to { editor.edit() }, "导入" to { editor.chooseImport() }, "导出" to { editor.export(sources.values.toList()) })
        for ((id, source) in sources) {
            val voice = source.voice(id)
            row(voice.label + "\n" + source.domain, "试听" to { sample(source) }, "管理" to { editor.manage(id, source) },
                selected = !follows && current.id == id) {
                select(voice)
            }
        }
        if (sources.isEmpty()) note("可导入 Legado 朗读源，支持静态 HTTPS 请求。")
    }

    fun sample(source: OnlineSource) {
        window.confirm("在线试听", "仅将固定试听短句发送至\n" + source.domain, "试听") {
            val saved = sources.entries.firstOrNull { it.value.json == source.json }
            preview(source.voice(saved?.key ?: "sample:" + VoiceStore.newId()))
        }
    }

    private fun select(voice: ListeningVoice?) {
        if (saving) return
        val target = scope
        fun applySelection() {
            if (!window.alive || saving) return
            saving = true
            VoiceTasks.run({ store.select(target, voice) }) { result ->
                saving = false
                result.onSuccess {
                    if (window.alive) window.close() else onChanged()
                }.onFailure { activity.notice(it.displayProblem()) }
            }
        }
        if (voice?.onlineJson == null) applySelection()
        else ListeningVoices.confirmOnline(activity, voice, window) { if (it) applySelection() }
    }

    fun update(changes: Map<String, OnlineSource?>, after: () -> Unit) {
        if (saving || changes.isEmpty()) return
        saving = true
        val previous = sources
        VoiceTasks.run({ store.change(previous, changes) }) { result ->
            saving = false
            result.onSuccess {
                // A committed edit invalidates playback even if the owner closed while saving.
                onChanged()
                if (window.alive) {
                    sources = it
                    after()
                    render()
                }
            }.onFailure { activity.notice(it.displayProblem()) }
        }
    }

    private fun voices(engine: ListeningVoice) {
        val sheet = window.child(engine.label)
        sheet.note("正在读取音色…")
        if (!sheet.open()) return
        var tts: TextToSpeech? = null
        fun shutdown() {
            val instance = tts
            tts = null
            runCatching { instance?.shutdown() }
        }
        val timeout = Runnable {
            if (sheet.alive) {
                sheet.body.removeAllViews()
                sheet.note("引擎响应超时")
            }
            shutdown()
        }
        sheet.onClose = {
            VoiceTasks.main.removeCallbacks(timeout)
            shutdown()
        }
        VoiceTasks.main.postDelayed(timeout, 10000)
        val listener = TextToSpeech.OnInitListener { status ->
            VoiceTasks.main.post {
                val instance = tts ?: return@post
                if (!sheet.alive) return@post
                VoiceTasks.run({
                    if (status != TextToSpeech.SUCCESS) invalid("引擎初始化失败")
                    instance.voices.orEmpty().sortedWith(
                        compareBy<Voice> { it.locale.language != Locale.getDefault().language }
                            .thenBy { it.locale.toLanguageTag() }.thenBy { it.name },
                    )
                }) { result ->
                    if (!sheet.alive || tts !== instance) return@run
                    VoiceTasks.main.removeCallbacks(timeout)
                    shutdown()
                    sheet.body.removeAllViews()
                    result.onSuccess { listVoices(sheet, engine, it) }
                        .onFailure { sheet.note(it.displayProblem()) }
                }
            }
        }
        try {
            tts = TextToSpeech(activity.applicationContext, listener, engine.enginePackage)
        } catch (_: Exception) {
            VoiceTasks.main.removeCallbacks(timeout)
            sheet.body.removeAllViews()
            sheet.note("无法连接引擎")
        }
    }

    private fun listVoices(sheet: VoiceSheet, engine: ListeningVoice, voices: List<Voice>) = with(sheet) {
        if (voices.isEmpty()) {
            note("引擎没有提供可选音色")
            return@with
        }
        val filter = field("", "筛选音色或语言")
        val active = store.current(scope)
        fun display(query: String, limit: Int) {
            body.removeViews(1, body.childCount - 1)
            if (query.isEmpty()) {
                row("引擎默认音色", "试听" to { preview(engine) }, selected = active.id == engine.id) { select(engine) }
            }
            val visible = voices.filter { it.name.contains(query, true) || it.locale.displayName.contains(query, true) }
            for (voice in visible.take(limit)) {
                val selected = engineVoice(checkNotNull(engine.enginePackage), engine.label + " · " + voice.name, voice.name)
                val network = if (voice.isNetworkConnectionRequired) " · 联网" else ""
                row(voice.name + "\n" + voice.locale.displayName + network, "试听" to { preview(selected) },
                    selected = active.id == selected.id) {
                    select(selected)
                }
            }
            if (visible.size > limit) actions("显示更多" to { display(query, limit + 40) })
            if (visible.isEmpty()) note("未找到匹配的音色")
        }
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = display(s.toString().trim(), 40)
        })
        display("", 40)
    }
}
