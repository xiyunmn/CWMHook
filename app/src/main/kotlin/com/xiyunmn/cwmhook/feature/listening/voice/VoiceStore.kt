package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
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
) {
    val remote get() = onlineJson != null || profileId != null
    override fun toString(): String = "ListeningVoice(remote=$remote)"
}

internal fun ProviderProfile.voice(tone: ProviderTone) = ListeningVoice(
    "tone:$id:" + tone.id, tone.name, voiceName = tone.id, profileId = id, revision = revision,
    language = tone.language, sampleUrl = tone.sample.takeIf(String::isNotBlank),
)

internal val systemVoice = ListeningVoice("system", "Android 系统默认")

internal fun engineVoice(pkg: String, label: String, name: String? = null) =
    ListeningVoice("engine:$pkg:" + name.orEmpty(), label, pkg, name)

internal class VoiceStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("cwmhook_voices", Context.MODE_PRIVATE)

    private fun key(bookId: String?) = if (bookId == null) "global" else "book:$bookId"

    fun followsGlobal(bookId: String?): Boolean = bookId != null && !prefs.contains(key(bookId))

    private fun profileKey(id: String) = "provider:$id"

    fun profile(id: String): ProviderProfile? = runCatching {
        val json = JSONObject(prefs.getString(profileKey(id), null) ?: return null)
        ProviderProfile(id, json.getString("name"), ProviderKind.valueOf(json.getString("kind")),
            json.getString("model"), json.optString("endpoint"), json.optString("resource"),
            revision = json.getString("revision"), protocol = json.optString("protocol", "speech"),
            format = json.optString("format", "mp3"), instructions = json.optString("instructions"),
            systemFallback = json.optBoolean("systemFallback"))
    }.getOrNull()

    fun profiles(): List<ProviderProfile> = prefs.all.keys.filter { it.startsWith("provider:") }
        .mapNotNull { profile(it.substringAfter(':')) }.sortedBy { it.name }

    fun unlock(profile: ProviderProfile): ProviderProfile {
        val current = this.profile(profile.id) ?: invalid("语音服务已移除")
        if (current != profile.copy(token = "")) invalid("语音服务已更改，请重新选择")
        val secret = prefs.getString("secret:" + profile.id, null) ?: return current
        val token = runCatching { ProviderCredentials.decrypt(secret, current.id + current.revision) }
            .getOrElse { invalid("无法读取凭据，请重新填写 API Key") }
        return current.copy(token = token)
    }

    fun unlocked(voice: ListeningVoice): ProviderProfile {
        val current = voice.profileId?.let(::profile) ?: invalid("语音服务已移除")
        if (current.revision != voice.revision) invalid("语音服务已更改，请重新选择音色")
        return unlock(current)
    }

    fun hasKey(id: String) = prefs.contains("secret:$id")

    fun withStoredKey(draft: ProviderProfile, keepKey: Boolean = true): ProviderProfile {
        val old = profile(draft.id)
        if (old?.revision.orEmpty() != draft.revision) invalid("语音服务已更新，请重新打开设置")
        if (draft.token.isNotEmpty() || old == null || !keepKey || !hasKey(draft.id)) return draft
        if (draft.kind != old.kind || draft.endpoint != old.endpoint ||
            draft.kind == ProviderKind.AZURE && draft.resource != old.resource
        ) invalid("更改服务地址或区域后请重新填写密钥")
        return draft.copy(token = unlock(old).token)
    }

    fun saveProfile(draft: ProviderProfile, keepKey: Boolean = true): ProviderProfile {
        val value = withStoredKey(draft, keepKey)
        ProviderApi.validate(value)
        if (keepKey && draft.token.isEmpty() && draft == profile(draft.id)) return draft
        if (profiles().any { it.id != draft.id && it.name == draft.name }) invalid("已有同名服务，请更换名称")
        val next = value.copy(token = "", revision = UUID.randomUUID().toString())
        val secret = if (value.token.isEmpty()) null else runCatching { ProviderCredentials.encrypt(value.token, next.id + next.revision) }
            .getOrElse { invalid("本机无法安全保存 API Key") }
        val json = JSONObject().put("kind", next.kind.name).put("name", next.name).put("model", next.model)
            .put("endpoint", next.endpoint).put("resource", next.resource).put("revision", next.revision)
            .put("protocol", next.protocol).put("format", next.format).put("instructions", next.instructions)
            .put("systemFallback", next.systemFallback)
        save(mapOf(profileKey(next.id) to json.toString(), "secret:" + next.id to secret))
        return next
    }

    fun removeProfile(profile: ProviderProfile) {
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
            .put("design", voice.design).toString()
        voice.onlineJson != null -> voice.id
        else -> JSONObject().put("package", voice.enginePackage).put("voice", voice.voiceName)
            .put("label", voice.label).put("language", voice.language).put("engine", voice.engineName).toString()
    }

    private fun decode(value: String): ListeningVoice? = runCatching {
        if (value.startsWith("online:")) {
            val json = prefs.getString(value, null) ?: return null
            return ListeningVoice(value, JSONObject(json).getString("name").trim(), onlineJson = json)
        }
        val obj = JSONObject(value)
        val provider = obj.opt("provider") as? String
        if (provider != null) {
            val profile = profile(provider) ?: return null
            return profile.voice(ProviderTone(obj.getString("voice"), obj.getString("label"), obj.optString("language")))
                .copy(previewLanguage = obj.optString("previewLanguage"), design = obj.optString("design"))
        }
        val pkg = obj.opt("package") as? String ?: return systemVoice
        engineVoice(pkg, obj.getString("label"), obj.opt("voice") as? String)
            .copy(language = obj.optString("language"), engineName = obj.optString("engine"))
    }.getOrNull()

    fun current(bookId: String?): ListeningVoice {
        val value = prefs.getString(key(bookId), null) ?: prefs.getString("global", null) ?: return systemVoice
        return decode(value) ?: systemVoice
    }

    private fun readList(name: String): List<ListeningVoice> {
        val values = runCatching { JSONArray(prefs.getString(name, "[]")) }.getOrNull() ?: return emptyList()
        return (0 until values.length()).mapNotNull { decode(values.optString(it)) }.distinctBy { it.id }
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

    fun removedTones(): List<ListeningVoice> = prefs.all.entries.mapNotNull { (key, value) ->
        if (key.startsWith("removed:tone:") && value is String) decode(value) else null
    }.sortedBy { it.label }

    fun toggleFavorite(voice: ListeningVoice) {
        if (voice.remote && !matches(voice)) invalid("该音色已变更，请重新选择")
        val current = favorites()
        val others = current.filterNot { it.id == voice.id }
        val next = if (others.size == current.size) listOf(voice) + others else others
        save(mapOf(FAVORITES to JSONArray(next.map(::encode)).toString()))
    }

    fun saveTone(voice: ListeningVoice, previous: ListeningVoice? = null) {
        val profile = voice.profileId?.let(::profile) ?: invalid("语音服务已移除")
        if (profile.revision != voice.revision) invalid("语音服务已更改，请重新添加音色")
        val old = previous?.id ?: voice.id
        val saved = savedTones()
        if (old != voice.id && saved.any { it.id == voice.id }) invalid("音色 ID 已存在")
        val next = listOf(voice) + saved.filterNot { it.id == old }
        val changes = mutableMapOf<String, String?>("removed:" + voice.id to null)
        if (previous != null && old != voice.id) {
            // 新 ID 由用户另行确认使用，清理原 ID 的所有关联，避免在最近或收藏里重新出现。
            removeToneReferences(previous, profile, changes)
            changes[SAVED] = JSONArray(next.map(::encode)).toString()
            return save(changes)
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

    fun saveReference(voice: ListeningVoice, bytes: ByteArray) {
        if (voice.profileId?.let(::profile)?.kind != ProviderKind.MIMO || !matches(voice)) invalid("请重新打开小米 MiMo 来源")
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

    fun removeSavedTone(voice: ListeningVoice) {
        val profile = voice.profileId?.let(::profile) ?: invalid("语音服务已移除")
        if (profile.revision != voice.revision) invalid("语音服务已更改，请重新选择")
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

    fun sources(): Map<String, OnlineSource> = prefs.all.entries
        .filter { it.key.startsWith("online:") }
        .mapNotNull { (key, value) ->
            runCatching { key to OnlineSource.parse(parseVoiceJson(value as String) as JSONObject) }.getOrNull()
        }.sortedBy { it.second.name }.toMap()

    fun damagedSources(valid: Set<String>): Map<String, String> = prefs.all.entries
        .filter { it.key.startsWith("online:") && it.key !in valid }
        .associate { it.key to (it.value as? String).orEmpty() }

    fun matches(voice: ListeningVoice): Boolean {
        if (voice.profileId != null) return profile(voice.profileId)?.revision == voice.revision &&
            !prefs.contains("removed:" + voice.id)
        return voice.id.startsWith("online:") && voice.onlineJson != null && prefs.getString(voice.id, null) == voice.onlineJson
    }

    fun allowed(voice: ListeningVoice): Boolean =
        matches(voice) && prefs.getString("allowed:" + voice.id, null) == fingerprint(voice)

    fun allow(voice: ListeningVoice) {
        if (!matches(voice)) invalid("朗读源已变更，请重新选择")
        save(mapOf("allowed:" + voice.id to fingerprint(voice)))
    }

    private fun fingerprint(voice: ListeningVoice): String {
        if (voice.profileId != null) return voice.revision
        val bytes = MessageDigest.getInstance("SHA-256").digest(checkNotNull(voice.onlineJson).toByteArray())
        return java.util.Base64.getEncoder().encodeToString(bytes)
    }

    fun select(bookId: String?, voice: ListeningVoice?) {
        if (voice != null && voice.remote && !allowed(voice)) invalid("朗读源已更改或尚未确认")
        val chosen = voice ?: current(null)
        val history = listOf(chosen) + recent().filterNot { it.id == chosen.id }.take(29)
        save(mapOf(key(bookId) to voice?.let(::encode), RECENT to JSONArray(history.map(::encode)).toString()))
    }

    /** Store all confirmed changes together. An edit or deletion always revokes the old grant. */
    fun change(
        previous: Map<String, OnlineSource>,
        changes: Map<String, OnlineSource?>,
    ): Map<String, OnlineSource> {
        val current = sources()
        if (previous.mapValues { it.value.json } != current.mapValues { it.value.json }) {
            invalid("列表已更新，请重新打开语音来源")
        }
        val next = current.toMutableMap()
        val fields = mutableMapOf<String, String?>()
        for ((id, source) in changes) {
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
        return updated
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
            invalid("保存失败，请检查存储空间")
        }
    }

    companion object {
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
    private val directories = ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "CWMHook-VoiceCatalog")
    }.apply { allowCoreThreadTimeOut(true) }

    fun <T> run(action: () -> T, deliver: (Result<T>) -> Unit) = execute(worker, action, deliver)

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
