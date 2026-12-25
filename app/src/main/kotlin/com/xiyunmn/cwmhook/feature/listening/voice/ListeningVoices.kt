package com.xiyunmn.cwmhook.feature.listening.voice

import android.app.Activity
import android.content.Context
import com.xiyunmn.cwmhook.feature.listening.ListeningTheme
import com.xiyunmn.cwmhook.feature.listening.PlayerIcon

internal object ListeningVoices {
    private var manager: VoiceManager? = null

    fun current(context: Context, bookId: String?): ListeningVoice = VoiceStore(context).current(bookId)

    fun show(
        activity: Activity,
        bookId: String?,
        parent: VoiceSheet?,
        repair: String?,
        preview: (ListeningVoice?) -> Unit,
        onChanged: () -> Unit,
    ) {
        if (!activity.voiceReady()) return
        manager?.window?.close()
        val next = VoiceManager(activity, bookId, parent, repair, preview, onChanged)
        manager = next
        next.open { if (manager === next) manager = null }
    }

    fun previewEnded(reason: String?) { manager?.previewEnded(reason) }
    fun refreshTheme() { manager?.refreshTheme() }

    fun confirmOnline(activity: Activity, voice: ListeningVoice, owner: VoiceSheet? = null, onResult: (Boolean) -> Unit) {
        if (!activity.voiceReady()) return onResult(false)
        if (!voice.remote) return onResult(true)
        val store = VoiceStore(activity)
        if (!store.matches(voice)) {
            activity.notice("朗读源已变更，请重新选择")
            return onResult(false)
        }
        if (store.allowed(voice)) return onResult(true)
        val profile = voice.profileId?.let(store::profile)
        val destination = runCatching {
            if (profile != null) ProviderApi.host(profile) else OnlineSource.render(checkNotNull(voice.onlineJson), "文", 1f).url.authority
        }.getOrNull() ?: return onResult(false)
        val prompt = owner?.child("允许发送正文？") ?: VoiceSheet(activity, "允许发送正文？")
        prompt.section(destination)
        if (profile != null) prompt.note(listOf(profile.name, profile.detail).distinct().joinToString(" · "))
        if (profile?.kind == ProviderKind.MIMO && MiMoSpeech.isReference(voice)) {
            prompt.note("每次合成还会发送这段参考音频。")
        }
        val scope = if (profile == null) "当前正文片段" else "当前片段及本章后续最多两段文字"
        prompt.note("使用「${voice.label}」时会将${scope}发送给该服务，可能产生费用。")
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
        }, footer = true)
        prompt.open()
    }

    fun release() {
        VoiceSheet.releaseAll()
        manager = null
    }
}

internal class VoiceManager(
    private val activity: Activity,
    private val bookId: String?,
    private val owner: VoiceSheet?,
    private val repair: String?,
    private val playPreview: (ListeningVoice?) -> Unit,
    private val onChanged: () -> Unit,
) {
    val store = VoiceStore(activity)
    var full = bookId == null || repair != null
        private set
    lateinit var window: VoiceSheet
        private set
    private lateinit var picker: VoicePicker
    private lateinit var sourceEditor: SourceManager
    private lateinit var platform: ProviderEditor
    private var closed = false
    private lateinit var onClose: () -> Unit
    private var device: DeviceVoices? = null
    private val directory = VoiceDirectory(store) { render() }
    private var scope = bookId
    val local get() = scope != null
    val canChangeScope get() = bookId != null
    var current = store.current(scope)
        private set
    var selected = current
        private set
    var follows = store.followsGlobal(scope)
        private set
    var explicitPick = false
        private set
    val needsConfirmation get() = selected.remote && !store.allowed(selected)
    var group = if (full) VoiceGroup.ALL else VoiceGroup.RECENT
        private set
    var query = ""
        private set
    var saving = false
        private set
    var audition: String? = null
        private set
    private var previewProblem: Pair<ListeningVoice, String>? = null
    private var recent = emptyList<ListeningVoice>()
    private var favorites = emptyList<ListeningVoice>()
    private var saved = emptyList<ListeningVoice>()
    var removed = emptyList<ListeningVoice>()
        private set
    private var removedIds = emptySet<String>()
    var sources = emptyMap<String, OnlineSource>()
        private set
    var damaged = emptyMap<String, String>()
        private set
    var profiles = emptyList<ProviderProfile>()
        private set
    var starIds = emptySet<String>()
        private set
    var filter = ""
        private set
    val showingApps get() = filter == "system" || filter.startsWith("engine:")
    val engines get() = device?.engines.orEmpty()
    val showQuickDefaults get() = !full && recent.none { it.id != current.id }
    val appLabel get() = engines.find { it.id == filter }?.label ?: "所有应用"
    val activeProfile get() = profiles.firstOrNull { it.id == filter }
    val filters get() = buildMap {
        put("", "全部来源")
        put("system", "本机应用")
        for (profile in profiles) put(profile.id, profile.name)
        if (sources.isNotEmpty() || damaged.isNotEmpty()) put("custom", "自定义")
    }
    val canLoadMore get() = directory.hasMore
    val problem: String? get() {
        previewProblem?.let { return it.second + " · 检查设置" }
        if (showingApps) {
            val pkg = engines.find { it.id == filter }?.enginePackage
            return device?.error ?: pkg?.let { device?.problem(it) }
                ?: if (device?.loading == false && engines.isEmpty()) "没有发现语音应用，点此刷新" else null
        }
        val (profile, message) = directory.failure ?: return null
        return profile.name + " · " + message + " · 管理"
    }

    fun open(done: () -> Unit) {
        onClose = done
        showWindow()
        if (closed) return
        VoiceTasks.run({
            val valid = store.sources()
            valid to store.damagedSources(valid.keys)
        }) { result ->
            if (closed) return@run
            result.onSuccess { (valid, invalid) ->
                sources = valid
                damaged = invalid
                if (!full && store.favorites().any { it.id != current.id }) group = VoiceGroup.FAVORITES
                reload()
                if (repair != null && current.remote) {
                    previewProblem = current to repair
                    render()
                    statusAction()
                }
            }.onFailure { activity.notice(it.displayProblem()) }
        }
    }

    private fun showWindow() {
        val sheet = VoiceSheet(activity, if (full) "音色库" else "切换音色", owner, full)
        window = sheet
        sourceEditor = SourceManager(this)
        platform = ProviderEditor(this)
        picker = VoicePicker(this)
        sheet.onClose = {
            if (window === sheet && !closed) {
                closed = true
                directory.close()
                device?.close()
                if (audition != null) playPreview(null)
                onClose()
            }
        }
        render()
        if (!sheet.open()) return
        if (device == null) {
            device = DeviceVoices(activity.applicationContext, defaultsOnly = !full) {
                if (filter.startsWith("engine:") && device?.loading == false && engines.none { it.id == filter }) {
                    filter = "system"
                }
                render()
                window.refreshLists()
            }.also { it.load() }
        }
    }

    fun expand() {
        if (saving || full || closed) return
        val old = window
        full = true
        device?.close()
        device = null
        group = VoiceGroup.ALL
        selected = current
        showWindow()
        old.close()
        if (!closed) searchDirectories()
    }

    fun refreshTheme() {
        if (closed || !window.alive || window.hasChildren) return
        val next = ListeningTheme(activity)
        if (next.host == window.colors.host && next.skin == window.colors.skin) return
        val old = window
        val offset = picker.position()
        showWindow()
        old.close()
        if (!closed) picker.restore(offset)
    }

    private fun reload(discard: String? = null) {
        val previous = profiles
        val oldFilter = filter
        val candidate = selected.takeIf { explicitPick && it.id != discard }
        profiles = store.profiles()
        recent = store.recent()
        favorites = store.favorites()
        saved = store.savedTones()
        removed = store.removedTones()
        removedIds = removed.mapTo(hashSetOf()) { it.id }
        starIds = favorites.mapTo(hashSetOf()) { it.id }
        current = store.current(scope)
        follows = store.followsGlobal(scope)
        val pending = candidate?.takeIf { !it.remote || store.matches(it) }
        selected = pending?.let { choice -> saved.firstOrNull { it.id == choice.id } ?: choice } ?: current
        explicitPick = pending != null
        if (filter !in filters && !showingApps) filter = ""
        if (previous != profiles || oldFilter != filter) searchDirectories()
        render()
        window.refreshLists()
    }

    private fun searchDirectories(delay: Boolean = false) {
        val targets = if (full && group == VoiceGroup.ALL) profiles.filter {
            !it.fishAudio && (filter.isEmpty() || filter == it.id)
        } else emptyList()
        directory.reset(targets, query, delay)
    }

    fun managedTones(id: String): List<ListeningVoice> =
        (saved + current + favorites + recent).filter { it.profileId == id }.distinctBy { it.id }

    fun appVoices(pkg: String?) = device?.voices.orEmpty().filter { it.enginePackage == pkg }
    fun scanApps() { device?.reload() }

    fun search(text: String, immediate: Boolean = false) {
        if (closed || text == query && !immediate) return
        query = text
        searchDirectories(delay = !immediate)
        render(reset = true)
    }

    fun group(target: VoiceGroup) {
        if (group == target || closed) return
        group = target
        if (target == VoiceGroup.RECENT) recent = store.recent()
        searchDirectories()
        render(reset = true)
    }

    fun chooseEngine() {
        val sheet = window.child("本机语音应用")
        sheet.row("所有应用", selected = filter == "system") { sheet.close(); browse("system") }
        for (engine in engines) {
            val count = device?.voices.orEmpty().count { it.enginePackage == engine.enginePackage }
            val detail = if (count > 0) "$count 个音色" else "应用默认音色"
            sheet.item(PlayerIcon.VOICE, engine.label, detail, filter == engine.id) {
                sheet.close()
                browse(engine.id)
            }
        }
        sheet.outline("重新扫描应用") { sheet.close(); refreshSource() }
        sheet.open()
    }

    fun refreshSource() {
        previewProblem = null
        if (showingApps || filter.isEmpty()) device?.reload()
        if (filter.isEmpty() || activeProfile?.kind == ProviderKind.AZURE) AzureSpeech.clearDirectory()
        if (filter.isEmpty() || activeProfile?.kind == ProviderKind.MINIMAX) WesternSpeech.clearDirectory()
        searchDirectories()
        render(true)
    }

    fun addTone() {
        activeProfile?.let { SourcePages(this).addTone(window, it) }
    }

    fun editSource() {
        if (filter == "custom") sourceEditor.manageAll()
        else activeProfile?.let { platform.edit(it.kind, it) }
    }

    fun importSources() = sourceEditor.chooseImport()

    private fun sourceKey(voice: ListeningVoice): String = when {
        voice.profileId != null -> voice.profileId
        voice.enginePackage != null -> "engine:" + voice.enginePackage + ":"
        voice.onlineJson == null -> "system"
        else -> "custom"
    }

    fun origin(voice: ListeningVoice): String {
        if (voice.profileId != null) return profiles.firstOrNull { it.id == voice.profileId }?.name ?: "平台音色"
        if (voice.enginePackage != null) {
            if (voice.voiceName == null) return "引擎默认音色"
            return device?.engines?.find { it.enginePackage == voice.enginePackage }?.label
                ?: voice.engineName.ifBlank { "本机语音引擎" }
        }
        if (voice.onlineJson != null) return sources[voice.id]?.domain ?: "自定义朗读源"
        return "系统语音"
    }

    private fun matches(voice: ListeningVoice): Boolean {
        if (filter == "system") {
            if (voice.remote) return false
        } else if (filter.isNotEmpty() && filter != sourceKey(voice)) return false
        val term = query.trim()
        return term.isEmpty() || voice.label.contains(term, true) || voice.language.contains(term, true) ||
            voice.voiceName?.contains(term, true) == true || origin(voice).contains(term, true)
    }

    private fun render(reset: Boolean = false) {
        if (closed || !window.alive) return
        val catalog = directory.voices
        val all = when (group) {
            VoiceGroup.FAVORITES -> favorites.filter(::matches)
            VoiceGroup.RECENT -> if (showQuickDefaults) {
                saved + listOf(systemVoice) + engines + sources.map { it.value.voice(it.key) }
            } else recent.filter(::matches)
            VoiceGroup.ALL -> buildList {
                val fixed = listOf(systemVoice) + engines + sources.map { it.value.voice(it.key) }
                addAll(fixed.filter(::matches))
                addAll(saved.filter(::matches))
                if (filter.isEmpty() || activeProfile?.fishAudio == true) {
                    addAll((recent + favorites + current).filter(::matches))
                }
                addAll(catalog.filterNot { it.id in removedIds })
                addAll(device?.voices.orEmpty().filter(::matches))
            }
        }
        val samples = catalog.filter { it.sampleUrl != null }.associateBy { it.id }
        val visible = all.distinctBy { it.id }.filter { full || it.id != current.id }.map { voice ->
            val sample = samples[voice.id]?.sampleUrl
            if (sample != null && voice.sampleUrl == null) voice.copy(sampleUrl = sample) else voice
        }
        picker.render(visible, reset)
    }

    fun footer(empty: Boolean): String = when {
        showingApps && device?.loading == true -> "正在读取应用音色…"
        directory.loading -> "正在查找音色…"
        directory.hasMore -> "加载更多音色"
        !empty -> ""
        !full && group == VoiceGroup.RECENT -> if (device?.loading == true) "正在读取应用…" else "前往音色库添加来源"
        !full -> "暂无其他收藏音色"
        query.isNotBlank() -> "没有匹配的音色"
        group == VoiceGroup.FAVORITES -> "还没有收藏音色"
        group == VoiceGroup.RECENT -> "还没有使用记录"
        activeProfile?.fishAudio == true -> "尚未添加音色，点「添加音色」填写链接或 ID"
        activeProfile != null -> "没有可用目录，可点「添加音色」填写 ID"
        else -> "此来源暂无可用音色"
    }

    fun more() {
        if (full && directory.hasMore) directory.loadMore()
    }

    fun favorite(voice: ListeningVoice) {
        if (saving) return
        VoiceTasks.run({
            store.toggleFavorite(voice)
            store.favorites()
        }) { result ->
            if (closed) return@run
            result.onSuccess {
                favorites = it
                starIds = it.mapTo(hashSetOf()) { item -> item.id }
                render()
            }.onFailure { activity.notice(it.displayProblem()) }
        }
    }

    fun pick(voice: ListeningVoice) {
        if (saving || closed) return
        picker.finishEditing()
        explicitPick = true
        selected = voice
        if (full) render() else applyChoice()
    }

    fun chooseScope() {
        if (saving || bookId == null) return
        val sheet = window.child("应用范围")
        fun use(id: String?) {
            sheet.close()
            scope = id
            follows = store.followsGlobal(scope)
            current = store.current(scope)
            if (!explicitPick) selected = current
            render()
        }
        sheet.row("仅本书", selected = local) { use(bookId) }
        sheet.row("默认音色 · 影响所有跟随默认的书", selected = !local) { use(null) }
        if (local && !follows) sheet.outline("本书恢复默认音色") { sheet.close(); inheritance() }
        sheet.open()
    }

    fun inheritance() {
        if (saving || !local) return
        val label = store.current(null).label
        if (follows) {
            val info = window.child("跟随默认音色")
            info.note("当前为「$label」。修改默认音色后，这本书会一起切换。")
            info.primary("知道了") { info.close() }
            info.open()
        } else window.confirm("恢复跟随默认音色？", "这本书将使用「$label」。", "恢复跟随") { applyVoice(null) }
    }

    fun applyChoice() {
        if (saving || closed) return
        val choice = selected
        if (local) applyVoice(choice)
        else window.confirm("设为默认音色？", "所有跟随默认的书籍将使用「${choice.label}」。", "设为默认") {
            applyVoice(choice)
        }
    }

    private fun applyVoice(voice: ListeningVoice?) {
        if (saving || closed) return
        val target = scope
        val resolved = voice ?: store.current(null)
        saving = true
        render()
        ListeningVoices.confirmOnline(activity, resolved, window) { allowed ->
            if (!allowed || !window.alive) {
                saving = false
                if (!full) selected = current
                render()
                return@confirmOnline
            }
            VoiceTasks.run({ store.select(target, voice) }) { result ->
                saving = false
                if (result.isSuccess) {
                    onChanged()
                    if (!window.alive) return@run
                    current = store.current(target)
                    follows = store.followsGlobal(target)
                    selected = current
                    recent = store.recent()
                    explicitPick = false
                    previewProblem = null
                    if (!full) window.close() else render()
                } else {
                    activity.notice(result.exceptionOrNull()?.displayProblem() ?: "保存失败")
                    render()
                }
            }
        }
    }

    fun preview(voice: ListeningVoice, parent: VoiceSheet = window) {
        if (audition == voice.id) return playPreview(null)
        if (voice.onlineJson != null) {
            val source = sources[voice.id] ?: return activity.notice("朗读源已失效，请重新选择")
            sample(source, parent)
        } else if (voice.profileId != null && voice.sampleUrl == null) {
            val profile = store.profile(voice.profileId) ?: return activity.notice("服务已删除")
            val content = if (profile.kind == ProviderKind.MIMO && MiMoSpeech.isReference(voice)) "试听短句和参考音频" else "固定试听短句"
            parent.confirm("合成试听", "向 ${ProviderApi.host(profile)} 发送${content}，可能产生费用。", "合成试听") {
                play(voice)
            }
        } else play(voice)
    }

    fun sample(source: OnlineSource, parent: VoiceSheet = window) {
        parent.confirm("试听朗读源", "向 ${source.domain} 发送固定试听短句，可能产生费用。", "试听") {
            val saved = sources.entries.firstOrNull { it.value.json == source.json }
            play(source.voice(saved?.key ?: "sample:" + VoiceStore.newId()))
        }
    }

    private var previewVoice: ListeningVoice? = null
    private fun play(voice: ListeningVoice) {
        if (!window.alive) return
        previewProblem = null
        audition = voice.id
        previewVoice = voice
        render()
        playPreview(voice)
    }

    fun previewEnded(reason: String?) {
        val voice = previewVoice
        audition = null
        previewVoice = null
        if (closed) return
        if (reason != null && voice != null && voice.remote) {
            previewProblem = voice to reason
            if (!full && voice.profileId != null) {
                window.confirm("试听失败", reason, "检查设置") {
                    expand()
                    if (!closed) statusAction()
                }
            }
        }
        render()
    }

    fun statusAction() {
        val failed = previewProblem?.first
        if (failed != null) {
            val profile = profiles.find { it.id == failed.profileId }
            if (profile != null) platform.edit(profile.kind, profile) else options(failed)
            return
        }
        if (showingApps) return refreshSource()
        val (profile, message) = directory.failure ?: return
        val menu = window.child(profile.name)
        menu.bindList {
            if (profile !in profiles) return@bindList close()
            note(message)
            item(PlayerIcon.MANAGE, "检查服务设置") { ProviderEditor(this@VoiceManager, menu).edit(profile.kind, profile) }
            item(PlayerIcon.RETRY, "重新加载目录") { menu.close(); refreshSource() }
        }
        menu.open()
    }

    fun options(original: ListeningVoice) {
        if (original.id in sources) return sourceEditor.manage(original.id)
        val menu = window.child("音色操作")
        menu.bindList {
            val voice = saved.firstOrNull { it.id == original.id } ?: original
            if (voice.id in removedIds || voice.profileId != null && !store.matches(voice)) return@bindList close()
            val profile = profiles.find { it.id == voice.profileId }
            if (profile?.fishAudio == true && managedTones(profile.id).none { it.id == voice.id }) return@bindList close()
            section(voice.label)
            populateOptions(menu, voice)
        }
        menu.open()
    }

    private fun populateOptions(menu: VoiceSheet, voice: ListeningVoice) {
        val profile = profiles.find { it.id == voice.profileId }
        menu.note(listOf(origin(voice), voice.language).filter(String::isNotBlank).joinToString(" · "))
        menu.item(PlayerIcon.PLAY, if (voice.sampleUrl != null) "播放样音" else "试听") { menu.close(); preview(voice) }
        if (voice.sampleUrl != null) menu.item(PlayerIcon.AUDIO, "合成试听") {
            menu.close()
            preview(voice.copy(sampleUrl = null))
        }
        if (bookId != null) menu.item(PlayerIcon.CHECK, "设为默认音色") {
            menu.close()
            scope = null
            follows = false
            current = store.current(null)
            pick(voice)
            applyChoice()
        }
        if (profile != null) {
            val customMiMo = profile.kind == ProviderKind.MIMO &&
                (voice.design.isNotBlank() || MiMoSpeech.isReference(voice))
            if (!customMiMo) menu.note("音色 ID · " + voice.voiceName.orEmpty())
            menu.item(PlayerIcon.MANAGE, "编辑音色") {
                val editor = ProviderEditor(this, menu)
                if (voice.design.isNotBlank()) editor.design(profile, voice) else editor.link(profile, voice)
            }
            menu.item(PlayerIcon.AUDIO, "查看此来源", profile.name) { menu.close(); browse(profile.id) }
            menu.actions("删除音色" to { removeTone(menu, voice) { menu.close() } })
        }
        if (voice.enginePackage != null) menu.item(PlayerIcon.VOICE, "查看此引擎的音色") {
            menu.close()
            browse(sourceKey(voice))
        }
    }

    fun add() = SourcePages(this).add(window)
    fun manage() = SourcePages(this).manage(window)

    fun browse(key: String) {
        if (closed) return
        previewProblem = null
        picker.finishEditing()
        filter = key
        group = VoiceGroup.ALL
        query = ""
        picker.resetSearch()
        searchDirectories()
        render(true)
    }

    fun changedProfile() {
        onChanged()
        if (closed) return
        previewProblem = null
        reload()
    }

    fun removeProfile(parent: VoiceSheet, profile: ProviderProfile, done: () -> Unit = {}) {
        parent.confirm("删除「${profile.name}」？", "将删除本机配置、密钥和关联音色，使用它的书籍恢复默认音色。", "删除") {
            if (saving) return@confirm
            saving = true
            VoiceTasks.run({ store.removeProfile(profile) }) { result ->
                saving = false
                result.onSuccess {
                    done()
                    changedProfile()
                }.onFailure { activity.notice(it.displayProblem()) }
            }
        }
    }

    fun removeTone(parent: VoiceSheet, voice: ListeningVoice, done: () -> Unit = {}) {
        parent.confirm("删除「${voice.label}」？", "将从本机音色库、收藏和最近使用中删除，使用它的书籍恢复默认音色。", "删除") {
            if (saving) return@confirm
            saving = true
            VoiceTasks.run({ store.removeSavedTone(voice) }) { result ->
                saving = false
                result.onSuccess {
                    done()
                    onChanged()
                    if (!closed) {
                        previewProblem = null
                        reload(discard = voice.id)
                    }
                }.onFailure { activity.notice(it.displayProblem()) }
            }
        }
    }

    fun addedTone(voice: ListeningVoice, previous: ListeningVoice? = null) {
        if (previous != null && (previous.id != voice.id || previous.design != voice.design)) onChanged()
        if (closed) return
        previewProblem = null
        reload(discard = previous?.id)
        if (filter == voice.profileId) {
            selected = voice
            explicitPick = true
            render()
        }
    }

    fun update(changes: Map<String, OnlineSource?>, after: () -> Unit) {
        if (saving || changes.isEmpty()) return
        saving = true
        val previous = sources
        VoiceTasks.run({ store.change(previous, changes) }) { result ->
            saving = false
            result.onSuccess {
                onChanged()
                if (window.alive) {
                    sources = it
                    damaged = damaged - changes.keys
                    previewProblem = null
                    after()
                    reload()
                }
            }.onFailure { activity.notice(it.displayProblem()) }
        }
    }
}
