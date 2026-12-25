package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class ListeningVoice(
    val id: String,
    val label: String,
    val enginePackage: String? = null,
    val voiceName: String? = null,
    val onlineJson: String? = null,
) {
    override fun toString(): String = "ListeningVoice(id=$id)"
}

internal val systemVoice = ListeningVoice("system", "Android 系统默认")

internal fun engineVoice(pkg: String, label: String, name: String? = null) =
    ListeningVoice("engine:$pkg:" + name.orEmpty(), label, pkg, name)

internal class VoiceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("cwmhook_voices", Context.MODE_PRIVATE)

    private fun key(bookId: String?) = if (bookId == null) "global" else "book:$bookId"

    fun followsGlobal(bookId: String?): Boolean = bookId != null && !prefs.contains(key(bookId))

    fun current(bookId: String?): ListeningVoice {
        val selected = prefs.getString(key(bookId), null) ?: prefs.getString("global", null) ?: return systemVoice
        return runCatching {
            if (selected.startsWith("online:")) {
                val json = prefs.getString(selected, null) ?: return systemVoice
                ListeningVoice(selected, JSONObject(json).getString("name").trim(), onlineJson = json)
            } else {
                val obj = JSONObject(selected)
                val pkg = obj.opt("package") as? String ?: return systemVoice
                engineVoice(pkg, obj.getString("label"), obj.opt("voice") as? String)
            }
        }.getOrDefault(systemVoice)
    }

    fun sources(): Map<String, OnlineSource> = prefs.all.entries
        .filter { it.key.startsWith("online:") }
        .associate { it.key to OnlineSource.parse(parseVoiceJson(it.value as String) as JSONObject) }
        .toList().sortedBy { it.second.name }.toMap()

    fun matches(voice: ListeningVoice) = voice.id.startsWith("online:") &&
        voice.onlineJson != null && prefs.getString(voice.id, null) == voice.onlineJson

    fun allowed(voice: ListeningVoice): Boolean =
        matches(voice) && prefs.getString("allowed:" + voice.id, null) == fingerprint(voice)

    fun allow(voice: ListeningVoice) {
        if (!matches(voice)) invalid("朗读源已变更，请重新选择")
        save(mapOf("allowed:" + voice.id to fingerprint(voice)))
    }

    private fun fingerprint(voice: ListeningVoice): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(checkNotNull(voice.onlineJson).toByteArray())
        return java.util.Base64.getEncoder().encodeToString(bytes)
    }

    fun select(bookId: String?, voice: ListeningVoice?) {
        val value = when {
            voice == null -> null
            voice.onlineJson == null -> JSONObject().put("package", voice.enginePackage)
                .put("voice", voice.voiceName).put("label", voice.label).toString()
            matches(voice) && allowed(voice) -> voice.id
            else -> invalid("朗读源已更改或尚未确认")
        }
        save(mapOf(key(bookId) to value))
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
        fun newId(): String = "online:" + UUID.randomUUID()
    }
}

internal object VoiceTasks {
    val main by lazy { Handler(Looper.getMainLooper()) }
    private val worker = ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "CWMHook-Voices")
    }

    fun <T> run(action: () -> T, deliver: (Result<T>) -> Unit) {
        if (!ModuleLifetime.beginTask()) {
            deliver(Result.failure(VoiceProblem("模块正在重载")))
            return
        }
        try {
            worker.execute {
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
