package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.feature.listening.audio.SpeechWindow
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class ListeningVoice(
    val id: String,
    val label: String,
    val enginePackage: String? = null,
    val voiceName: String? = null,
    val onlineJson: String? = null,
    val engineName: String = "",
    val profileId: String? = null,
    val revision: String = "",
    val language: String = "",
    val sampleUrl: String? = null,
    val previewLanguage: String = "",
    val design: String = "",
    val gender: VoiceGender? = null,
) {
    val remote get() = onlineJson != null || profileId != null
    val displayGender get() = gender ?: VoiceGender.fromLabel(label)
    // Labels, catalog samples and preview language never change the book's synthesized audio.
    fun sameOutput(other: ListeningVoice): Boolean = id == other.id && revision == other.revision &&
        design == other.design && onlineJson == other.onlineJson

    val sourceId get() = when {
        profileId != null -> profileId
        enginePackage != null -> "engine:$enginePackage:"
        else -> id
    }
    val sourceKey get() = if (onlineJson != null) "custom" else sourceId
    // 自定义源的授权仍使用原始 JSON 的摘要，重复检查同一音色时只计算一次。
    val fingerprint: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        // 旧确认只覆盖后两段。扩大正文预取范围时，复用首次朗读的确认流程。
        if (profileId != null) return@lazy "$revision:ahead=${SpeechWindow.MAX_AHEAD}"
        val json = onlineJson ?: return@lazy revision
        val bytes = MessageDigest.getInstance("SHA-256").digest(json.toByteArray())
        java.util.Base64.getEncoder().encodeToString(bytes)
    }
    override fun toString(): String = "ListeningVoice(remote=$remote)"
}

internal fun ProviderProfile.voice(tone: ProviderTone) = ListeningVoice(
    "tone:$id:" + tone.id, tone.name, voiceName = tone.id, profileId = id, revision = revision,
    language = tone.language, sampleUrl = tone.sample.takeIf(String::isNotBlank),
    gender = tone.gender ?: VoiceGender.preset(kind, tone.id),
)

internal val systemVoice = ListeningVoice("system", "Android 系统默认")

internal fun engineVoice(pkg: String, label: String, name: String? = null) =
    ListeningVoice("engine:$pkg:" + name.orEmpty(), label, pkg, name, gender = name?.let(VoiceGender::fromId))

internal class VoiceStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("cwmhook_voices", Context.MODE_PRIVATE)

    // 各窗口、会话及预取线程共用宿主的同一份偏好。索引只保存公开平台参数和音色引用。
    private val shared = synchronized(stores) { stores.getOrPut(prefs) { SharedState() } }

    private class SharedState {
        val writes = Any()
        @Volatile var index = Index()
    }

    private class Index {
        val profiles = ConcurrentHashMap<String, ProfileEntry>()
        @Volatile var catalog: List<ProviderProfile>? = null
        val http = ConcurrentHashMap<String, WeakReference<OnlineSource>>()
        val choices = ConcurrentHashMap<String, Choice>()
        val lists = ConcurrentHashMap<String, VoiceList>()
        @Volatile var removed: List<ListeningVoice>? = null
    }

    private class ProfileEntry(val raw: String, val profile: ProviderProfile?)
    private class Choice(val raw: String, val voice: ListeningVoice?)
    private class VoiceList(val raw: String, val voices: List<ListeningVoice>)

    private fun key(bookId: String?) = if (bookId == null) "global" else "book:$bookId"

    fun followsGlobal(bookId: String?): Boolean = bookId != null && !prefs.contains(key(bookId))

    private fun profileKey(id: String) = "provider:$id"

    fun profile(id: String): ProviderProfile? {
        val index = shared.index
        val raw = runCatching { prefs.getString(profileKey(id), null) }.getOrNull() ?: return null
        val cached = index.profiles[id]
        if (cached?.raw == raw) return cached.profile
        val parsed = runCatching {
            val json = JSONObject(raw)
            ProviderProfile(
                id, json.getString("name"), ProviderKind.valueOf(json.getString("kind")),
                json.getString("model"), json.optString("endpoint"), json.optString("resource"),
                revision = json.getString("revision"), protocol = json.optString("protocol", "speech"),
                format = json.optString("format", "mp3"), instructions = json.optString("instructions"),
                systemFallback = json.optBoolean("systemFallback"),
            )
        }.getOrNull()
        index.profiles[id] = ProfileEntry(raw, parsed)
        return parsed
    }

    fun warmLibrary() {
        profiles()
        preference(null)
        savedTones()
        recent()
        favorites()
        removedTones()
    }

    fun cachedProfiles(): List<ProviderProfile> = shared.index.catalog.orEmpty()

    fun profiles(): List<ProviderProfile> {
        val index = shared.index
        index.catalog?.let { return it }
        val result = prefs.all.keys.filter { it.startsWith("provider:") }
            .mapNotNull { profile(it.substringAfter(':')) }.sortedWith(compareBy({ it.name }, { it.id }))
        index.catalog = result
        return result
    }

    fun unlock(profile: ProviderProfile): ProviderProfile {
        val current = this.profile(profile.id) ?: invalid("语音服务已移除")
        if (current != profile.copy(token = "")) invalid("语音服务已更改，请重新选择")
        val secret = prefs.getString("secret:" + profile.id, null) ?: return current
        val token = runCatching { ProviderCredentials.decrypt(secret, current.id + current.revision) }
            .getOrElse { invalid("无法读取凭据，请重新填写 API Key") }
        if (this.profile(current.id) != current) invalid("语音服务已更改，请重新选择")
        return current.copy(token = token)
    }

    fun unlocked(voice: ListeningVoice): ProviderProfile {
        val current = voice.profileId?.let(::profile) ?: invalid("语音服务已移除")
        if (current.revision != voice.revision || !validToneId(voice) || prefs.contains("removed:" + voice.id)) {
            invalid("语音服务已更改，请重新选择音色")
        }
        return unlock(current)
    }

    /** 正文队列使用已解封的实例。试听草稿不要求正文授权，但仍需校验来源及版本。 */
    fun checkSnapshot(voice: ListeningVoice, profile: ProviderProfile) {
        if (profile.id != voice.profileId || profile.revision != voice.revision ||
            this.profile(profile.id) != profile.copy(token = "") || !allowed(voice)
        ) invalid("语音服务或授权已更改，请重新选择音色")
    }

    private fun validToneId(voice: ListeningVoice): Boolean =
        voice.profileId != null && !voice.voiceName.isNullOrBlank() &&
            voice.id == "tone:${voice.profileId}:${voice.voiceName}" && voice.onlineJson == null &&
            voice.enginePackage == null

    private fun checkDraft(draft: ProviderProfile): ProviderProfile? {
        val old = profile(draft.id)
        if (old?.revision.orEmpty() != draft.revision || old != null && old.kind != draft.kind) {
            invalid("语音服务已更新，请重新打开设置")
        }
        if (old == null && prefs.contains(profileKey(draft.id))) invalid("语音服务配置已损坏，请重新创建")
        return old
    }

    fun hasKey(id: String) = prefs.contains("secret:$id")

    fun withStoredKey(draft: ProviderProfile, keepKey: Boolean = true): ProviderProfile {
        val old = checkDraft(draft)
        if (draft.token.isNotEmpty() || old == null || !keepKey || !hasKey(draft.id)) return draft
        if (draft.kind != old.kind || draft.endpoint != old.endpoint ||
            draft.kind == ProviderKind.AZURE && draft.resource != old.resource
        ) invalid("更改服务地址或区域后请重新填写密钥")
        return draft.copy(token = unlock(old).token)
    }

    fun saveProfile(draft: ProviderProfile, keepKey: Boolean = true): ProviderProfile = synchronized(shared.writes) {
        val old = checkDraft(draft)
        if (old == draft && keepKey) return@synchronized draft
        if (old == null && (draft.id.isBlank() || ':' in draft.id || draft.id == "system" || draft.id == "custom")) {
            invalid("语音服务标识无效")
        }
        val others = profiles().filterNot { it.id == draft.id }
        if (others.any { it.name == draft.name }) invalid("已有同名服务，请更换名称")
        val value = withStoredKey(draft, keepKey)
        ProviderApi.validate(value)
        // 只对连接参数相同的候选解封比较，允许同一平台使用不同账号、模型或服务地址。
        if (old == null) {
            val config = value.copy(token = "")
            val duplicate = others.any { other ->
                if (other.copy(id = value.id, name = value.name, revision = value.revision) != config ||
                    hasKey(other.id) != value.token.isNotEmpty()
                ) return@any false
                // 旧凭据失效时跳过这一项，继续检查其他实例。实际使用旧实例仍须成功解封。
                try {
                    unlock(other).token == value.token
                } catch (_: VoiceProblem) {
                    false
                }
            }
            if (duplicate) invalid("已有相同配置的语音服务，请使用已有来源")
        }
        val next = value.copy(token = "", revision = UUID.randomUUID().toString())
        val secret = if (value.token.isEmpty()) null else runCatching { ProviderCredentials.encrypt(value.token, next.id + next.revision) }
            .getOrElse { invalid("本机无法安全保存 API Key") }
        val json = JSONObject().put("kind", next.kind.name).put("name", next.name).put("model", next.model)
            .put("endpoint", next.endpoint).put("resource", next.resource).put("revision", next.revision)
            .put("protocol", next.protocol).put("format", next.format).put("instructions", next.instructions)
            .put("systemFallback", next.systemFallback)
        save(mapOf(profileKey(next.id) to json.toString(), "secret:" + next.id to secret))
        next
    }

    fun removeProfile(profile: ProviderProfile) = synchronized(shared.writes) {
        if (this.profile(profile.id) != profile) invalid("服务已更改，请重新打开设置")
        val changes = mutableMapOf<String, String?>(profileKey(profile.id) to null, "secret:" + profile.id to null)
        for ((key, value) in prefs.all) {
            if (key.startsWith("allowed:tone:" + profile.id + ":") ||
                key.startsWith("removed:tone:" + profile.id + ":")
            ) changes[key] = null
            if ((key == "global" || key.startsWith("book:")) && value is String &&
                decode(value)?.profileId == profile.id
            ) changes[key] = null
        }
        val samples = if (profile.kind == ProviderKind.MIMO) savedTones().filter {
            it.profileId == profile.id && MiMoSpeech.isReference(it)
        } else emptyList()
        removeFromLists(changes) { it.profileId == profile.id }
        save(changes)
        samples.forEach { MiMoSpeech.referenceFile(app, it).delete() }
    }

    private fun encode(voice: ListeningVoice): String = when {
        voice.profileId != null -> JSONObject().put("provider", voice.profileId).put("voice", voice.voiceName)
            .put("label", voice.label).put("language", voice.language).put("previewLanguage", voice.previewLanguage)
            .put("design", voice.design).put("gender", voice.gender?.name).toString()
        voice.onlineJson != null -> voice.id
        else -> JSONObject().put("package", voice.enginePackage).put("voice", voice.voiceName)
            .put("label", voice.label).put("language", voice.language).put("engine", voice.engineName)
            .put("gender", voice.gender?.name).toString()
    }

    private fun decode(value: String): ListeningVoice? = runCatching {
        if (value.startsWith("online:")) {
            val json = prefs.getString(value, null) ?: return null
            val source = JSONObject(json)
            return ListeningVoice(value, source.getString("name").trim(), gender = VoiceGender.parse(source.optString("gender")))
        }
        val obj = JSONObject(value)
        val gender = VoiceGender.parse(obj.optString("gender"))
        val provider = obj.opt("provider") as? String
        if (provider != null) {
            val profile = profile(provider) ?: return null
            val language = obj.optString("language")
            // 旧版 Azure 将性别拼在语言与风格之间。
            val fields = if (profile.kind == ProviderKind.AZURE) language.split(" · ") else emptyList()
            val legacy = fields.firstOrNull { it == "女声" || it == "男声" }?.let(VoiceGender::parse)
            val detail = if (legacy == null) language else fields.filterNot { it == legacy.label }.joinToString(" · ")
            val tone = ProviderTone(obj.getString("voice"), obj.getString("label"), detail, gender = gender ?: legacy)
            return profile.voice(tone)
                .copy(previewLanguage = obj.optString("previewLanguage"), design = obj.optString("design"))
        }
        val pkg = obj.opt("package") as? String ?: return systemVoice
        val voice = engineVoice(pkg, obj.getString("label"), obj.opt("voice") as? String)
        voice.copy(
            language = obj.optString("language"), engineName = obj.optString("engine"),
            gender = gender ?: voice.gender,
        )
    }.getOrNull()

    // 只在返回给调用方时读取自定义 HTTP 的原始配置。索引中仅保留来源 ID 与名称。
    private fun resolve(voice: ListeningVoice): ListeningVoice? {
        if (!voice.id.startsWith("online:")) return voice
        val json = runCatching { prefs.getString(voice.id, null) }.getOrNull() ?: return null
        return voice.copy(onlineJson = json)
    }

    fun preference(bookId: String?): VoicePreference {
        val index = shared.index
        val local = bookId?.let { prefs.getString(key(it), null) }
        val follows = bookId != null && local == null
        val field = if (local != null) key(bookId) else "global"
        val raw = local ?: prefs.getString("global", null) ?: return VoicePreference(systemVoice, follows)
        val cached = index.choices[field]
        val choice = if (cached?.raw == raw) cached else Choice(raw, decode(raw)).also { index.choices[field] = it }
        return VoicePreference(choice.voice?.let(::resolve) ?: systemVoice, follows)
    }

    fun current(bookId: String?): ListeningVoice = preference(bookId).voice

    private fun readList(name: String): List<ListeningVoice> {
        val index = shared.index
        val raw = prefs.getString(name, null) ?: return emptyList()
        val cached = index.lists[name]
        val records = if (cached?.raw == raw) cached else {
            val values = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            val voices = (0 until values.length()).mapNotNull { decode(values.optString(it)) }.distinctBy { it.id }
            VoiceList(raw, voices).also { index.lists[name] = it }
        }
        return if (records.voices.any { it.id.startsWith("online:") }) records.voices.mapNotNull(::resolve)
        else records.voices
    }

    private fun removeFromLists(changes: MutableMap<String, String?>, drop: (ListeningVoice) -> Boolean) {
        for (name in listOf(FAVORITES, RECENT, SAVED)) {
            val keep = readList(name).filterNot(drop)
            changes[name] = JSONArray(keep.map(::encode)).toString()
        }
    }

    fun favorites() = readList(FAVORITES)
    fun recent() = readList(RECENT)
    fun savedTones() = readList(SAVED)

    fun removedTones(): List<ListeningVoice> {
        val index = shared.index
        index.removed?.let { return it }
        val removed = prefs.all.entries.mapNotNull { (key, value) ->
            if (key.startsWith("removed:tone:") && value is String) decode(value) else null
        }.sortedBy { it.label }
        index.removed = removed
        return removed
    }

    fun toggleFavorite(voice: ListeningVoice) = synchronized(shared.writes) {
        if (voice.remote && !matches(voice)) invalid("该音色已变更，请重新选择")
        val current = favorites()
        val others = current.filterNot { it.id == voice.id }
        val next = if (others.size == current.size) listOf(voice) + others else others
        save(mapOf(FAVORITES to JSONArray(next.map(::encode)).toString()))
    }

    fun saveTone(voice: ListeningVoice, previous: ListeningVoice? = null) = synchronized(shared.writes) {
        val profile = voice.profileId?.let(::profile) ?: invalid("语音服务已移除")
        if (profile.revision != voice.revision) invalid("语音服务已更改，请重新添加音色")
        val old = previous?.id ?: voice.id
        val saved = savedTones()
        if (!validToneId(voice) || previous != null &&
            (previous.profileId != profile.id || !matches(previous) || !validToneId(previous))
        ) invalid("原音色已变更，请重新打开设置")
        val existing = saved.firstOrNull { it.id == voice.id }
        if (existing != null && (previous == null || old != voice.id)) invalid("音色 ID 已存在")
        val next = listOf(voice) + saved.filterNot { it.id == old }
        val changes = mutableMapOf<String, String?>("removed:" + voice.id to null)
        if (previous != null && previous.design != voice.design) changes["allowed:" + voice.id] = null
        if (previous != null && old != voice.id) {
            // 新 ID 由用户另行确认使用，清理原 ID 的所有关联，避免在最近或收藏里重新出现。
            removeToneReferences(previous, profile, changes)
            changes[SAVED] = JSONArray(next.map(::encode)).toString()
            return@synchronized save(changes)
        }
        changes[SAVED] = JSONArray(next.map(::encode)).toString()
        for (list in listOf(RECENT, FAVORITES)) {
            val items = readList(list)
            if (items.none { it.id == old }) continue
            val updated = items.map { if (it.id == old) voice else it }
            changes[list] = JSONArray(updated.map(::encode)).toString()
        }
        for ((key, value) in prefs.all) {
            if ((key == "global" || key.startsWith("book:")) && value is String && decode(value)?.id == old) {
                changes[key] = encode(voice)
            }
        }
        save(changes)
    }

    fun saveReference(voice: ListeningVoice, bytes: ByteArray): Unit = synchronized(shared.writes) {
        val source = voice.profileId?.let(::profile) ?: invalid("请重新打开小米 MiMo 来源")
        if (source.kind != ProviderKind.MIMO || source.revision != voice.revision || !validToneId(voice)) {
            invalid("请重新打开小米 MiMo 来源")
        }
        if (bytes.size !in 1..MiMoSpeech.MAX_REFERENCE) invalid("请选择 4 MB 以内的参考音频")
        val file = MiMoSpeech.referenceFile(app, voice)
        file.parentFile?.mkdirs()
        if (!file.createNewFile()) invalid("无法保存参考音频")
        try {
            file.writeBytes(bytes)
            saveTone(voice)
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    fun removeSavedTone(voice: ListeningVoice): Unit = synchronized(shared.writes) {
        val profile = voice.profileId?.let(::profile) ?: invalid("语音服务已移除")
        if (!matches(voice)) invalid("语音服务已更改，请重新选择")
        val changes = mutableMapOf<String, String?>()
        removeToneReferences(voice, profile, changes)
        save(changes)
        if (profile.kind == ProviderKind.MIMO && MiMoSpeech.isReference(voice)) {
            MiMoSpeech.referenceFile(app, voice).delete()
        }
    }

    private fun removeToneReferences(
        voice: ListeningVoice, profile: ProviderProfile, changes: MutableMap<String, String?>,
    ) {
        val id = voice.id
        val custom = profile.kind == ProviderKind.MIMO &&
            (voice.design.isNotBlank() || MiMoSpeech.isReference(voice))
        // 平台目录重新拉取时仍会包含此 ID。只隐藏本机列表，不删除服务端资源。
        if (!custom && !profile.fishAudio) changes["removed:$id"] = encode(voice)
        changes["allowed:$id"] = null
        removeFromLists(changes) { it.id == id }
        for ((key, value) in prefs.all) {
            if ((key == "global" || key.startsWith("book:")) && value is String && decode(value)?.id == id) {
                changes[key] = null
            }
        }
    }

    fun sources(): Map<String, OnlineSource> {
        val index = shared.index
        return prefs.all.entries.mapNotNull { (id, raw) ->
            if (!id.startsWith("online:") || raw !is String) return@mapNotNull null
            // HTTP 配置可能含自定义请求头，仅复用仍由页面持有的已验证对象。
            val cached = index.http[id]?.get()
            if (cached?.json == raw) return@mapNotNull id to cached
            val source = runCatching { OnlineSource.parse(parseVoiceJson(raw) as JSONObject) }.getOrNull()
                ?: return@mapNotNull null
            index.http[id] = WeakReference(source)
            id to source
        }.sortedBy { it.second.name }.toMap()
    }

    fun damagedSources(valid: Set<String>): Map<String, String> = prefs.all.entries
        .filter { it.key.startsWith("online:") && it.key !in valid }
        .associate { it.key to (it.value as? String).orEmpty() }

    /** 本机引擎来自本次扫描。HTTP 配置可复用管理页已校验的结果，避免重复解析。 */
    fun sourceInstances(
        engines: List<ListeningVoice> = emptyList(),
        http: Map<String, OnlineSource> = sources(),
        damaged: Map<String, String> = damagedSources(http.keys),
    ): List<VoiceSource> = buildList {
        val preview = setOf(VoiceSourceAction.PREVIEW)
        add(VoiceSource(systemVoice.id, systemVoice.label, VoiceSourceKind.SYSTEM, preview))
        for (engine in engines.filter { it.enginePackage != null }.distinctBy { it.sourceId }) {
            add(VoiceSource(
                engine.sourceId, engine.engineName.ifBlank { engine.label }, VoiceSourceKind.ENGINE,
                preview + VoiceSourceAction.REFRESH, detail = engine.enginePackage.orEmpty(),
            ))
        }
        for (profile in profiles()) {
            add(VoiceSource(
                profile.id, profile.name, VoiceSourceKind.PLATFORM, profile.actions, profile.kind, profile.detail,
            ))
        }
        val httpActions = preview + setOf(
            VoiceSourceAction.TEST, VoiceSourceAction.EDIT, VoiceSourceAction.DELETE,
            VoiceSourceAction.COPY, VoiceSourceAction.EXPORT,
        )
        for ((id, source) in http) {
            add(VoiceSource(id, source.name, VoiceSourceKind.HTTP, httpActions, detail = source.domain))
        }
        for ((id, raw) in damaged) {
            val name = runCatching { JSONObject(raw).optString("name") }.getOrNull().orEmpty()
            add(VoiceSource(
                id, name.ifBlank { "无法解析的朗读源" }, VoiceSourceKind.DAMAGED_HTTP,
                setOf(VoiceSourceAction.REPAIR, VoiceSourceAction.DELETE),
            ))
        }
    }

    fun matches(voice: ListeningVoice): Boolean {
        if (voice.profileId != null) {
            val current = profile(voice.profileId) ?: return false
            if (!validToneId(voice) || current.revision != voice.revision ||
                prefs.contains("removed:" + voice.id)
            ) return false
            // 同一设计音色可保留 ID 修改描述，旧选择及在途请求必须随之失效。
            if (current.kind == ProviderKind.MIMO &&
                (voice.design.isNotBlank() || voice.voiceName?.startsWith("design:") == true ||
                    MiMoSpeech.isReference(voice))
            ) {
                return savedTones().any { it.id == voice.id && it.design == voice.design }
            }
            return true
        }
        return voice.id.startsWith("online:") && voice.onlineJson != null && prefs.getString(voice.id, null) == voice.onlineJson
    }

    fun allowed(voice: ListeningVoice): Boolean =
        matches(voice) && prefs.getString("allowed:" + voice.id, null) == voice.fingerprint

    fun allow(voice: ListeningVoice) = synchronized(shared.writes) {
        if (!matches(voice)) invalid("朗读源已变更，请重新选择")
        save(mapOf("allowed:" + voice.id to voice.fingerprint))
    }

    fun select(bookId: String?, voice: ListeningVoice?) = synchronized(shared.writes) {
        if (voice != null && voice.remote && !allowed(voice)) invalid("朗读源已更改或尚未确认")
        if (voice != null && !voice.remote && voice.id != systemVoice.id &&
            (voice.enginePackage.isNullOrBlank() || voice.id != "engine:${voice.enginePackage}:${voice.voiceName.orEmpty()}")
        ) invalid("本机音色标识无效")
        val chosen = voice ?: current(null)
        val history = listOf(chosen) + recent().filterNot { it.id == chosen.id }.take(29)
        save(mapOf(key(bookId) to voice?.let(::encode), RECENT to JSONArray(history.map(::encode)).toString()))
    }

    /** Store all confirmed changes together. An edit or deletion always revokes the old grant. */
    fun change(
        previous: Map<String, OnlineSource>,
        changes: Map<String, OnlineSource?>,
    ): Map<String, OnlineSource> = synchronized(shared.writes) {
        val current = sources()
        if (previous.mapValues { it.value.json } != current.mapValues { it.value.json }) {
            invalid("列表已更新，请重新打开语音来源")
        }
        val next = current.toMutableMap()
        val fields = mutableMapOf<String, String?>()
        for ((id, source) in changes) {
            if (!id.startsWith("online:")) invalid("朗读源标识无效")
            if (source == null) {
                next.remove(id)
                prefs.all.forEach { (key, value) ->
                    if ((key == "global" || key.startsWith("book:")) && value == id) fields[key] = null
                }
            } else {
                next[id] = source
            }
            fields[id] = source?.json
            fields["allowed:$id"] = null
        }
        if (next.size > OnlineSource.MAX_COUNT || next.values.sumOf { it.json.toByteArray().size } > OnlineSource.MAX_BYTES) {
            invalid("最多保存 100 个朗读源，合计不超过 512 KB")
        }
        if (next.values.distinctBy { it.name }.size != next.size) invalid("名称重复，请修改名称")
        val updated = next.toList().sortedBy { it.second.name }.toMap()
        val removed = changes.filterValues { it == null }.keys
        if (removed.isNotEmpty()) removeFromLists(fields) { it.id in removed }
        save(fields)
        updated
    }

    private fun save(fields: Map<String, String?>) {
        val old = fields.keys.associateWith { prefs.getString(it, null) }
        fun commit(values: Map<String, String?>): Boolean {
            val editor = prefs.edit()
            values.forEach { (field, value) -> editor.putString(field, value) }
            return editor.commit()
        }
        if (!runCatching { commit(fields) }.getOrDefault(false)) {
            runCatching { commit(old) }
            shared.index = Index()
            invalid("保存失败，请检查存储空间")
        }
        if (fields.keys.any { it.startsWith("provider:") || it.startsWith("online:") }) {
            shared.index = Index()
        } else if (fields.keys.any { it.startsWith("removed:") }) {
            shared.index.removed = null
        }
    }

    companion object {
        private val stores = WeakHashMap<SharedPreferences, SharedState>()
        private const val FAVORITES = "favorites"
        private const val RECENT = "recent"
        private const val SAVED = "saved_tones"
        fun newId(): String = "online:" + UUID.randomUUID()
    }
}

internal object VoiceTasks {
    val main by lazy { Handler(Looper.getMainLooper()) }
    private val worker = ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "CWMHook-Voices")
    }
    // 本地音色整理不与引擎连接、网络目录或写入任务互相排队。
    private val catalog = ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "CWMHook-VoiceRows")
    }
    private val directories = ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "CWMHook-VoiceCatalog")
    }.apply { allowCoreThreadTimeOut(true) }

    fun <T> run(action: () -> T, deliver: (Result<T>) -> Unit) = execute(worker, action, deliver)

    fun <T> list(action: () -> T, deliver: (Result<T>) -> Unit) = execute(catalog, action, deliver)

    fun <T> fetch(action: () -> T, deliver: (Result<T>) -> Unit) = execute(directories, action, deliver)

    private fun <T> execute(executor: Executor, action: () -> T, deliver: (Result<T>) -> Unit) {
        if (!ModuleLifetime.beginTask()) {
            deliver(Result.failure(VoiceProblem("模块正在重载")))
            return
        }
        try {
            executor.execute {
                var posted = false
                try {
                    val result = runCatching(action)
                    posted = main.post {
                        try {
                            deliver(result)
                        } finally {
                            ModuleLifetime.finishTask()
                        }
                    }
                } finally {
                    if (!posted) ModuleLifetime.finishTask()
                }
            }
        } catch (_: Exception) {
            ModuleLifetime.finishTask()
            deliver(Result.failure(VoiceProblem("无法启动语音任务")))
        }
    }
}
