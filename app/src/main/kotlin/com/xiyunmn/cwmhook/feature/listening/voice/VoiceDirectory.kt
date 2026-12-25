package com.xiyunmn.cwmhook.feature.listening.voice

/** 每个配置独立分页。新检索、删除或更改凭据时丢弃上一轮的回调。 */
internal class VoiceDirectory(private val store: VoiceStore, private val refresh: () -> Unit) {
    private class Page(val profile: ProviderProfile) {
        var request: ProviderHttp? = null
        var next = 1
        var more = true
        var error: String? = null
        val voices = linkedMapOf<String, ListeningVoice>()
    }

    private val pages = mutableListOf<Page>()
    private var term = ""
    private val search = Runnable { loadMore() }
    private var snapshot: List<ListeningVoice>? = null
    val voices: List<ListeningVoice> get() = snapshot ?: pages.flatMap { it.voices.values }.also { snapshot = it }
    val loading get() = pages.any { it.request != null } || scheduled
    val hasMore get() = !loading && pages.any { it.more && it.error == null }
    fun failureFor(profileId: String): Pair<ProviderProfile, String>? {
        if (profileId.isEmpty()) return null
        val page = pages.firstOrNull { it.profile.id == profileId } ?: return null
        return page.error?.let { page.profile to it }
    }
    private var scheduled = false

    fun reset(profiles: List<ProviderProfile>, query: String, delay: Boolean) {
        close()
        term = query.trim()
        if (profiles.isEmpty()) return
        profiles.mapTo(pages) { Page(it) }
        scheduled = true
        VoiceTasks.main.postDelayed(search, if (delay) 450L else 0L)
    }

    fun loadMore() {
        scheduled = false
        for (page in pages) {
            if (page.request != null || !page.more || page.error != null) continue
            val http = ProviderHttp()
            val keyword = term
            val index = page.next
            page.request = http
            VoiceTasks.fetch({
                http.checkActive()
                val profile = store.unlock(page.profile)
                ProviderApi.list(http, profile, keyword, index)
            }) { result ->
                if (page.request !== http) return@fetch
                page.request = null
                if (store.profile(page.profile.id)?.revision != page.profile.revision) {
                    pages.remove(page)
                    snapshot = null
                    refresh()
                    return@fetch
                }
                result.onSuccess { data ->
                    for (tone in data.tones) {
                        val value = page.profile.voice(tone)
                        page.voices[value.id] = value
                    }
                    snapshot = null
                    page.next++
                    page.more = data.more
                }.onFailure { page.error = it.displayProblem() }
                refresh()
            }
        }
        refresh()
    }

    fun close() {
        VoiceTasks.main.removeCallbacks(search)
        scheduled = false
        pages.forEach { page ->
            page.request?.cancel()
            page.request = null
        }
        pages.clear()
        snapshot = null
    }
}
