package com.xiyunmn.cwmhook.feature.listening.voice

/** 保留本地别名与试听语言，目录只补充同一版本的展示信息。 */
internal fun ListeningVoice.withCatalogEntry(entry: ListeningVoice?): ListeningVoice {
    if (entry == null || entry.revision != revision || entry.id != id) return this
    val sample = sampleUrl ?: entry.sampleUrl
    val resolvedGender = entry.gender ?: gender
    if (sample == sampleUrl && resolvedGender == gender) return this
    return copy(sampleUrl = sample, gender = resolvedGender)
}

internal class VoiceRows(
    private val fixed: List<ListeningVoice>,
    private val local: List<ListeningVoice>,
    private val catalog: List<ListeningVoice>,
    private val removed: Set<String>,
    private val filter: String,
    private val query: String,
    private val previous: List<ListeningVoice>,
) {
    fun build(): List<ListeningVoice> {
        val rows = LinkedHashMap<String, ListeningVoice>()
        for (voice in fixed) rows.putIfAbsent(voice.id, voice)
        for (voice in local) {
            if (filter.isNotEmpty() && filter != "system" && filter != voice.sourceId) continue
            if (query.isNotEmpty() && !voice.label.contains(query, true) && !voice.language.contains(query, true) &&
                voice.voiceName?.contains(query, true) != true && !voice.engineName.contains(query, true) &&
                voice.gender?.label?.contains(query) != true
            ) continue
            rows.putIfAbsent(voice.id, voice)
        }
        for (voice in catalog) {
            if (voice.id in removed) continue
            val existing = rows.putIfAbsent(voice.id, voice) ?: continue
            rows[voice.id] = existing.withCatalogEntry(voice)
        }
        if (previous.isEmpty()) return rows.values.toList()
        return buildList(rows.size) {
            for (old in previous) rows.remove(old.id)?.let { add(it) }
            addAll(rows.values)
        }
    }
}
