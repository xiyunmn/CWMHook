package com.xiyunmn.cwmhook.feature.listening.voice

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.xiyunmn.cwmhook.feature.listening.PlayerIcon
import com.xiyunmn.cwmhook.feature.listening.audio.SpeechWindow

internal object ListeningVoices {
    private var manager: VoiceManager? = null
    private var prepared: DeviceVoices? = null

    /** 在设置首帧之后读取本机目录，交给首次打开的音色库继续使用。 */
    fun prepareLibrary(context: Context): () -> Unit {
        val app = context.applicationContext
        if (manager != null || prepared != null || DeviceVoices.hasCachedVoices) return {}
        val devices = DeviceVoices(app, defaultsOnly = false)
        prepared = devices
        devices.attach {}
        VoiceTasks.list({ VoiceStore(app).warmLibrary() }) {}
        return {
            if (prepared === devices) {
                prepared = null
                devices.close()
            }
        }
    }

    fun takePreparedDevices(): DeviceVoices? = prepared.also { prepared = null }

    fun current(context: Context, bookId: String?): ListeningVoice = VoiceStore(context).current(bookId)

    fun show(
        activity: Activity,
        bookId: String?,
        parent: VoiceSheet?,
        repair: String?,
        usingFallback: Boolean,
        restore: VoiceLibraryState?,
        settingsHost: VoiceHost?,
        preview: (ListeningVoice?) -> Unit,
        onChanged: (Boolean) -> Boolean,
    ) {
        if (!activity.voiceReady()) return
        manager?.close()
        val next = VoiceManager(activity, bookId, parent, repair, usingFallback, preview, onChanged)
        manager = next
        next.open(restore, settingsHost) { if (manager === next) manager = null }
    }

    fun captureLibrary(activity: Activity) = manager?.captureLibrary(activity)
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
        val scope = if (profile == null) "仅发送当前正文片段。" else {
            "发送当前片段，默认预取本章后续 ${SpeechWindow.DEFAULT_AHEAD} 段，按语速和段落长度最多预取 ${SpeechWindow.MAX_AHEAD} 段。"
        }
        prompt.note("使用「${voice.label}」时，${scope}合成可能产生费用。")
        var saving by mutableStateOf(false)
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
        prepared?.close()
        prepared = null
        manager?.close()
        VoiceSheet.releaseAll()
        manager = null
    }
}

internal class VoiceManager(
    private val activity: Activity,
    private val bookId: String?,
    private val owner: VoiceSheet?,
    private val repair: String?,
    usingFallback: Boolean,
    private val playPreview: (ListeningVoice?) -> Unit,
    private val updatePlayback: (Boolean) -> Boolean,
) {
    val store = VoiceStore(activity)
    var full = bookId == null
        private set
    lateinit var window: VoiceSheet
        private set
    private lateinit var root: VoiceSheet
    private lateinit var picker: VoicePicker
    private lateinit var sourceEditor: SourceManager
    private lateinit var platform: ProviderEditor
    private var closed = false
    private lateinit var onClose: () -> Unit
    private var device: DeviceVoices? = null
    private val libraryDirectory = VoiceDirectory(store) { render() }
    private val resultDirectory = VoiceDirectory(store) { render() }
    private val directory get() = if (query.isEmpty()) libraryDirectory else resultDirectory
    private var scope by mutableStateOf(bookId)
    val local get() = scope != null
    val management get() = bookId == null
    private var initializing = management
    private var preference by mutableStateOf(if (management) VoicePreference(systemVoice, false) else store.preference(scope))
    private var fallback by mutableStateOf(usingFallback)
    val usingTemporaryVoice get() = local && fallback && preference.voice.profileId != null
    val current get() = if (usingTemporaryVoice) systemVoice else preference.voice
    var selected by mutableStateOf(current)
        private set
    val follows get() = preference.followsGlobal
    var explicitPick by mutableStateOf(false)
        private set
    val needsConfirmation get() = selected.remote && !store.allowed(selected)
    val pending get() = explicitPick && (selected.id != current.id || needsConfirmation || full && follows)
    var group by mutableStateOf(if (full) VoiceGroup.ALL else VoiceGroup.RECENT)
        private set
    var query by mutableStateOf("")
        private set
    var saving by mutableStateOf(false)
        private set
    var audition by mutableStateOf<String?>(null)
        private set
    private var recent by mutableStateOf(if (management) emptyList() else store.recent())
    private var favorites = if (management) emptyList() else store.favorites()
    private var saved = if (management) emptyList() else store.savedTones()
    var removed = emptyList<ListeningVoice>()
        private set
    private var removedIds = emptySet<String>()
    var sources by mutableStateOf(emptyMap<String, OnlineSource>())
        private set
    var damaged by mutableStateOf(emptyMap<String, String>())
        private set
    var profiles by mutableStateOf(store.cachedProfiles())
        private set
    var starIds by mutableStateOf(favorites.mapTo(hashSetOf()) { it.id })
        private set
    var filter by mutableStateOf("")
        private set
    val showingApps get() = filter == "system" || filter.startsWith("engine:")
    val engines get() = device?.engines.orEmpty()
    var engineIcons by mutableStateOf(emptyMap<String, ImageBitmap>())
        private set
    val showQuickDefaults get() = !full && recent.none { it.id != current.id }
    val activeProfile get() = profiles.firstOrNull { it.id == filter }
    private var instances by mutableStateOf(emptyList<VoiceSource>())
    val filters get() = buildMap {
        put("", "全部来源")
        put("system", "全部本机音色")
        for (engine in engines) put(engine.id, engine.label)
        for (source in instances) {
            if (source.kind == VoiceSourceKind.PLATFORM || source.kind == VoiceSourceKind.HTTP) {
                put(source.id, source.name)
            }
        }
    }
    val activeSource get() = instances.firstOrNull { it.id == filter }
    val canLoadMore get() = directory.hasMore
    val sourceLabel get() = filters[filter] ?: if (showingApps) "全部本机音色" else "全部来源"
    val problem: String? get() {
        if (group != VoiceGroup.ALL) return null
        if (showingApps) {
            val pkg = engines.find { it.id == filter }?.enginePackage
            return device?.error ?: pkg?.let { device?.problem(it) }
                ?: if (device?.loading == false && engines.isEmpty()) "没有发现语音应用，点此刷新" else null
        }
        val (profile, message) = directory.failureFor(filter) ?: return null
        return profile.name + " · " + message + " · 管理"
    }

    private var managingSources = false

    fun captureLibrary(host: Activity): VoiceLibraryState? {
        if (activity !== host || closed || !management || owner != null) return null
        return picker.capture(managingSources)
    }

    fun open(restore: VoiceLibraryState?, settingsHost: VoiceHost?, done: () -> Unit) {
        onClose = done
        if (restore != null) {
            filter = restore.filter
            group = restore.group
            query = restore.query
        }
        if (!full && favorites.any { it.id != current.id }) group = VoiceGroup.FAVORITES
        root = VoiceSheet(activity, if (full) "音色库" else "切换音色", owner, full)
        root.onClose = ::release
        showWindow(root, restore, settingsHost)
        if (closed) return
        VoiceTasks.list({
            if (management) store.warmLibrary()
            val valid = store.sources()
            valid to store.damagedSources(valid.keys)
        }) { result ->
            if (closed || !window.alive) return@list
            initializing = false
            result.onSuccess { (valid, invalid) ->
                sources = valid
                damaged = invalid
            }.onFailure { activity.notice(it.displayProblem()) }
            reload(initial = true)
            if (restore?.managingSources == true) manage()
            if (!repair.isNullOrBlank() && current.remote && !window.hasChildren) {
                showIssue(current, repair, window)
            }
        }
    }

    fun close() {
        root.close()
    }

    private fun release() {
        if (closed) return
        closed = true
        libraryDirectory.close()
        resultDirectory.close()
        device?.close()
        pendingList = null
        if (audition != null) playPreview(null)
        onClose()
    }

    private fun attach(sheet: VoiceSheet) {
        window = sheet
        sourceEditor = SourceManager(this)
        platform = ProviderEditor(this)
    }

    private fun showWindow(sheet: VoiceSheet, restore: VoiceLibraryState? = null, settingsHost: VoiceHost? = null) {
        attach(sheet)
        picker = VoicePicker(this, restore)
        if (!sheet.open(settingsHost)) return
        loadDevices()
        if (!initializing) render()
    }

    private fun loadDevices() {
        if (device != null) return
        val prepared = if (management) ListeningVoices.takePreparedDevices() else null
        val devices = prepared ?: DeviceVoices(activity.applicationContext, defaultsOnly = !full)
        device = devices
        engineIcons = devices.icons
        devices.attach {
            if (closed || device !== devices) return@attach
            engineIcons = devices.icons
            if (initializing) return@attach
            instances = store.sourceInstances(engines, sources, damaged)
            if (filter.startsWith("engine:") && device?.loading == false && engines.none { it.id == filter }) {
                filter = "system"
            }
            render()
            window.refreshLists(deviceOnly = true)
        }
    }

    fun expand() {
        if (saving || full || closed || window.hasChildren) return
        if (audition != null) playPreview(null)
        val quickPicker = picker
        val quickGroup = group
        val quickScope = scope
        val page = root.page("音色库")
        page.onClose = {
            if (root.alive && !closed) {
                if (audition != null) playPreview(null)
                libraryDirectory.close()
                resultDirectory.close()
                device?.close()
                device = null
                full = false
                group = quickGroup
                scope = quickScope
                filter = ""
                query = ""
                explicitPick = false
                attach(root)
                picker = quickPicker
                loadDevices()
                reload()
            }
        }
        full = true
        device?.close()
        device = null
        group = VoiceGroup.ALL
        selected = current
        explicitPick = false
        showWindow(page)
        if (page.alive) searchDirectories()
    }

    fun refreshTheme() {
        if (!closed) window.refreshTheme()
    }

    private fun reload(discard: String? = null, initial: Boolean = false) {
        val previous = profiles
        val oldFilter = filter
        val candidate = selected.takeIf { explicitPick && it.id != discard }
        profiles = store.profiles()
        instances = store.sourceInstances(engines, sources, damaged)
        removed = store.removedTones()
        removedIds = removed.mapTo(hashSetOf()) { it.id }
        saved = store.savedTones().filter(::isAvailable)
        recent = store.recent().filter(::isAvailable)
        loadFavorites()
        preference = store.preference(scope)
        val pending = candidate?.let(::reconcile)
        selected = pending ?: current
        explicitPick = pending != null
        if (filter !in filters && !showingApps) filter = ""
        if (initial || previous != profiles || oldFilter != filter) searchDirectories()
        render()
        window.refreshLists()
    }

    private fun loadFavorites() {
        favorites = store.favorites().filter(::isAvailable)
        starIds = favorites.mapTo(hashSetOf()) { it.id }
    }

    private fun isAvailable(voice: ListeningVoice): Boolean {
        if (voice.id in removedIds) return false
        if (voice.onlineJson != null) return sources[voice.id]?.json == voice.onlineJson
        if (voice.profileId == null) return true
        val profile = profiles.firstOrNull { it.id == voice.profileId } ?: return false
        return profile.revision == voice.revision && store.matches(voice)
    }

    /** 仅在同一来源版本内合并别名与样音。旧配置的待选项必须重新选择。 */
    private fun reconcile(voice: ListeningVoice): ListeningVoice? {
        if (!isAvailable(voice)) return null
        val savedVoice = saved.firstOrNull { it.id == voice.id && it.revision == voice.revision }
        val latest = savedVoice ?: voice
        return latest.withCatalogEntry(directory.voices.firstOrNull { it.id == latest.id })
    }

    private fun searchDirectories(delay: Boolean = false, queryOnly: Boolean = false) {
        val targets = if (full && group == VoiceGroup.ALL) profiles.filter {
            !it.fishAudio && (filter.isEmpty() || filter == it.id)
        } else emptyList()
        if (!queryOnly) libraryDirectory.reset(targets, "", delay = false)
        if (query.isNotEmpty()) resultDirectory.reset(targets, query, delay)
        else resultDirectory.close()
    }

    fun managedTones(id: String): List<ListeningVoice> =
        (saved + current + favorites + recent).filter { it.profileId == id }.distinctBy { it.id }

    fun appVoices(pkg: String?) = device?.voices.orEmpty().filter { it.enginePackage == pkg }
    fun scanApps() { device?.reload() }

    fun search(text: String, immediate: Boolean = false, reset: Boolean = true) {
        if (closed || text == query && !immediate) return
        query = text
        searchDirectories(delay = !immediate, queryOnly = true)
        render(reset = reset)
    }

    fun group(target: VoiceGroup) {
        if (group == target || closed || saving) return
        group = target
        if (target == VoiceGroup.RECENT) recent = store.recent().filter(::isAvailable)
        searchDirectories()
        render(reset = true)
    }

    fun refreshSource() {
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
        if (filter in sources) sourceEditor.manage(filter)
        else activeProfile?.let { platform.edit(it.kind, it) }
    }

    fun importSources() = sourceEditor.chooseImport()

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
        } else if (filter.isNotEmpty() && filter != voice.sourceId) return false
        val term = query.trim()
        return term.isEmpty() || voice.label.contains(term, true) || voice.language.contains(term, true) ||
            voice.gender?.label?.contains(term) == true || voice.voiceName?.contains(term, true) == true ||
            origin(voice).contains(term, true)
    }

    private var pendingList: VoiceRows? = null
    private var buildingList = false
    private var resetList = false

    private fun render(reset: Boolean = false) {
        if (closed || initializing || !window.alive) return
        if (group != VoiceGroup.ALL) {
            pendingList = null
            resetList = false
            val rows = when {
                group == VoiceGroup.FAVORITES -> favorites.filter(::matches)
                showQuickDefaults -> saved + systemVoice + engines + sources.map { it.value.voice(it.key) }
                else -> recent.filter(::matches)
            }
            picker.render(rows.distinctBy { it.id }.filter { full || it.id != current.id }, reset)
            return
        }
        resetList = resetList || reset
        val fixed = buildList {
            add(systemVoice)
            addAll(saved)
            if (filter.isEmpty() || activeProfile?.fishAudio == true) {
                addAll(recent)
                addAll(favorites)
                add(current)
            }
            addAll(engines)
            sources.forEach { (id, source) -> add(source.voice(id)) }
        }
        pendingList = VoiceRows(
            fixed.filter(::matches), device?.voices.orEmpty(), directory.voices,
            removedIds, filter, query.trim(), picker.previousRows(resetList),
        )
        buildLatestList()
    }

    /** 同一时刻只计算一份目录；搜索和引擎回调重叠时仅接收最新的页面快照。 */
    private fun buildLatestList() {
        if (buildingList) return
        val input = pendingList ?: return
        buildingList = true
        VoiceTasks.list(input::build) { result ->
            buildingList = false
            if (closed || !window.alive) return@list
            if (pendingList !== input) {
                buildLatestList()
                return@list
            }
            pendingList = null
            val reset = resetList
            resetList = false
            picker.render(result.getOrElse {
                activity.notice(it.displayProblem())
                emptyList()
            }, reset)
        }
    }

    fun footer(empty: Boolean): String = when {
        group == VoiceGroup.ALL && (showingApps || filter.isEmpty() && empty) && device?.loading == true -> "正在读取应用音色…"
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
        if (saving || closed) return
        val target = reconcile(voice) ?: return
        VoiceTasks.run({ store.toggleFavorite(target) }) { result ->
            if (closed) return@run
            loadFavorites()
            render()
            result.exceptionOrNull()?.let { activity.notice(it.displayProblem()) }
        }
    }

    fun pick(voice: ListeningVoice) {
        if (saving || closed) return
        if (voice.id == current.id && !full) {
            window.close()
            return
        }
        if (voice.id == current.id && voice.revision == current.revision && !follows &&
            (!voice.remote || store.allowed(voice))
        ) {
            clearChoice()
            return
        }
        val choice = reconcile(voice) ?: return
        explicitPick = true
        selected = choice
        if (!full) applyChoice()
    }

    fun clearChoice() {
        if (saving || closed) return
        selected = current
        explicitPick = false
    }

    fun selectScope(forBook: Boolean) {
        if (saving || closed || bookId == null) return
        val target = if (forBook) bookId else null
        if (scope == target) return
        scope = target
        preference = store.preference(scope)
        if (!explicitPick || selected.id == current.id && !follows && (!selected.remote || store.allowed(selected))) {
            selected = current
            explicitPick = false
        }
        render(reset = true)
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
        if (!pending) {
            if (!full) window.close()
            return
        }
        if (local) applyVoice(selected) else setDefault(selected)
    }

    /** 直接设默认只写全局键。取消确认时保留当前范围及尚未提交的选择。 */
    fun setDefault(voice: ListeningVoice) {
        if (saving || closed) return
        val previous = store.current(null)
        if (previous.id == voice.id && previous.revision == voice.revision && (!voice.remote || store.allowed(voice))) {
            if (!full) window.close()
            return
        }
        window.confirm("设为默认音色？", "所有跟随默认的书籍将使用「${voice.label}」。", "设为默认") {
            applyVoice(voice, target = null)
        }
    }

    private fun applyVoice(voice: ListeningVoice?, target: String? = scope) {
        if (saving || closed) return
        val resolved = voice ?: store.current(null)
        val previous = store.preference(target)
        val unchanged = voice != null && !previous.followsGlobal && previous.voice.id == voice.id &&
            previous.voice.revision == voice.revision
        saving = true
        render()
        ListeningVoices.confirmOnline(activity, resolved, window) { allowed ->
            if (!allowed || !window.alive) {
                saving = false
                if (!full) {
                    selected = current
                    explicitPick = false
                }
                render()
                return@confirmOnline
            }
            if (unchanged) {
                completeChoice(target)
                return@confirmOnline
            }
            VoiceTasks.run({ store.select(target, voice) }) { result ->
                if (result.isSuccess) completeChoice(target)
                else {
                    saving = false
                    if (!full) {
                        selected = current
                        explicitPick = false
                    }
                    activity.notice(result.exceptionOrNull()?.displayProblem() ?: "保存失败")
                    render()
                }
            }
        }
    }

    private fun onChanged(explicit: Boolean = false) {
        fallback = updatePlayback(explicit)
    }

    private fun completeChoice(target: String?) {
        saving = false
        onChanged(explicit = target != null || store.followsGlobal(bookId))
        if (!window.alive) return
        preference = store.preference(scope)
        if (target == scope || !explicitPick || selected.id == current.id && !follows) {
            selected = current
            explicitPick = false
        }
        recent = store.recent().filter(::isAvailable)
        if (!full) window.close() else render()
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
                play(voice, parent)
            }
        } else play(voice, parent)
    }

    fun sample(source: OnlineSource, parent: VoiceSheet = window) {
        parent.confirm("试听朗读源", "向 ${source.domain} 发送固定试听短句，可能产生费用。", "试听") {
            val saved = sources.entries.firstOrNull { it.value.json == source.json }
            play(source.voice(saved?.key ?: "sample:" + VoiceStore.newId()), parent)
        }
    }

    private var previewVoice: ListeningVoice? = null
    private var previewOwner: VoiceSheet? = null

    private fun play(voice: ListeningVoice, parent: VoiceSheet) {
        if (!window.alive) return
        previewOwner?.takeIf { it !== window && it.alive }?.report("")
        audition = voice.id
        previewVoice = voice
        previewOwner = parent
        if (parent !== window) parent.report("正在试听 · " + voice.label)
        playPreview(voice)
    }

    fun previewEnded(reason: String?) {
        val voice = previewVoice
        audition = null
        previewVoice = null
        val parent = previewOwner
        previewOwner = null
        if (parent != null && parent !== window && parent.alive) parent.report(reason.orEmpty())
        if (closed) return
        if (reason != null && voice != null && parent === window && window.alive && !window.hasChildren) {
            showIssue(voice, reason, window, auditionFailure = true)
        }
    }

    private fun showIssue(
        voice: ListeningVoice,
        message: String,
        parent: VoiceSheet,
        auditionFailure: Boolean = false,
    ) {
        val menu = parent.child(if (auditionFailure) "试听失败" else "检查朗读源")
        menu.section(voice.label)
        menu.note(message)
        val profile = profiles.find { it.id == voice.profileId }
        when {
            profile != null -> menu.item(PlayerIcon.MANAGE, "检查服务设置", profile.name) {
                ProviderEditor(this, menu).edit(profile.kind, profile)
            }
            voice.id in sources -> menu.item(PlayerIcon.MANAGE, "检查朗读源", origin(voice)) {
                SourceManager(this, menu).manage(voice.id)
            }
            !voice.remote -> menu.item(PlayerIcon.RETRY, "刷新本机应用") {
                menu.close()
                scanApps()
            }
        }
        if (voice.remote && !auditionFailure) {
            menu.item(PlayerIcon.PLAY, "试听") { menu.close(); preview(voice) }
        }
        menu.open()
    }

    fun statusAction() {
        if (showingApps) return refreshSource()
        val (profile, message) = directory.failureFor(filter) ?: return
        val menu = window.child(profile.name)
        menu.bindList {
            if (profile !in profiles) return@bindList close()
            note(message)
            item(PlayerIcon.MANAGE, "检查服务设置") { ProviderEditor(this@VoiceManager, menu).edit(profile.kind, profile) }
            item(PlayerIcon.RETRY, "重新加载目录") { menu.close(); refreshSource() }
        }
        menu.open()
    }

    fun menuVoice(original: ListeningVoice): ListeningVoice? {
        if (closed || saving || !window.alive || window.hasChildren) return null
        val voice = reconcile(original) ?: return null
        val profile = profiles.find { it.id == voice.profileId }
        if (profile?.fishAudio == true && managedTones(profile.id).none { it.id == voice.id }) return null
        return voice
    }

    fun editTone(profile: ProviderProfile, voice: ListeningVoice) {
        if (voice.design.isNotBlank()) platform.design(profile, voice) else platform.link(profile, voice)
    }

    fun editVoiceSource(voice: ListeningVoice) {
        if (voice.onlineJson != null) sourceEditor.manage(voice.id)
        else profiles.find { it.id == voice.profileId }?.let { platform.edit(it.kind, it) }
    }

    fun manage() {
        if (closed || !window.alive || window.hasChildren) return
        managingSources = true
        SourcePages(this).manage(window) { managingSources = false }
    }

    fun browse(key: String, keepGroup: Boolean = false) {
        if (closed || saving) return
        picker.leaveSearch()
        filter = key
        if (!keepGroup) group = VoiceGroup.ALL
        query = ""
        searchDirectories()
        render(true)
    }

    fun changedProfile() {
        onChanged()
        if (closed) return
        reload()
    }

    fun removeProfile(parent: VoiceSheet, profile: ProviderProfile, done: () -> Unit = {}) {
        val message = "将删除本机配置、密钥和关联音色，使用它的书籍恢复默认音色。" +
            if (profile.kind == ProviderKind.MIMO) "同时删除本机参考音频。" else ""
        parent.confirm("删除「${profile.name}」？", message, "删除", destructive = true) {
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

    fun hidesTone(voice: ListeningVoice): Boolean {
        val profile = profiles.firstOrNull { it.id == voice.profileId } ?: return false
        return !profile.fishAudio && voice.design.isBlank() &&
            !(profile.kind == ProviderKind.MIMO && MiMoSpeech.isReference(voice))
    }

    fun removeTone(parent: VoiceSheet, voice: ListeningVoice) {
        val profile = store.profile(voice.profileId.orEmpty())
        val reference = profile?.kind == ProviderKind.MIMO && MiMoSpeech.isReference(voice)
        val hidden = hidesTone(voice)
        val action = if (hidden) "从本机隐藏" else "删除"
        val details = buildString {
            append("将从本机音色库、收藏和最近使用中移除，使用它的书籍恢复默认音色。")
            if (reference) append("同时删除本机参考音频。")
            if (hidden) append("可在来源管理中重新添加。")
        }
        parent.confirm("移除「${voice.label}」？", details, action, destructive = true) {
            if (saving) return@confirm
            saving = true
            VoiceTasks.run({ store.removeSavedTone(voice) }) { result ->
                saving = false
                result.onSuccess {
                    onChanged()
                    if (!closed) {
                        reload(discard = voice.id)
                    }
                }.onFailure { activity.notice(it.displayProblem()) }
            }
        }
    }

    fun addedTone(voice: ListeningVoice, previous: ListeningVoice? = null) {
        if (previous != null && (previous.id != voice.id || previous.design != voice.design)) onChanged()
        if (closed) return
        reload(discard = previous?.id)
        if (filter == voice.profileId && !management && voice.id != current.id) {
            selected = reconcile(voice) ?: return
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
                    after()
                    reload()
                }
            }.onFailure { activity.notice(it.displayProblem()) }
        }
    }
}
