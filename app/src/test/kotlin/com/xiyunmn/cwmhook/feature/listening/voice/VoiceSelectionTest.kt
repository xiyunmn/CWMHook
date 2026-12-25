package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class VoiceSelectionTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    @Test fun bookOverrideSurvivesGlobalChangesAndRestoresInheritance() {
        val store = VoiceStore(app)
        val first = engineVoice("reader.one", "轻语", "one")
        val second = engineVoice("reader.two", "清风", "two")
        store.select(null, first)
        store.select("a", systemVoice)
        store.select(null, second)
        assertEquals(systemVoice, store.current("a"))
        assertEquals(second, store.current("b"))
        assertFalse(store.followsGlobal("a"))
        store.select("a", null)
        assertEquals(second, store.current("a"))
        assertTrue(store.followsGlobal("a"))
        assertEquals(listOf(second, systemVoice, first), store.recent())
        store.toggleFavorite(first)
        store.toggleFavorite(second)
        store.toggleFavorite(first)
        assertEquals(listOf(second), store.favorites())
    }

    @Test fun changedProviderRequiresFreshConsentAndSampleLinkStaysOutOfPreferences() {
        val store = VoiceStore(app)
        val prefs = app.getSharedPreferences("cwmhook_voices", Context.MODE_PRIVATE)
        val record = JSONObject().put("kind", "FISH").put("name", "示例").put("model", "s3-pro-free")
        fun version(id: String) {
            prefs.edit().putString("provider:example", record.put("revision", id).toString()).commit()
        }
        version("first")
        val voice = store.profile("example")!!.voice(ProviderTone("a", "晓晴", "zh", "https://sample.invalid/only-preview"))
        store.allow(voice)
        store.select("a", voice)
        store.toggleFavorite(voice)
        store.saveTone(voice)
        assertFalse(prefs.all.toString().contains("only-preview"))
        version("second")
        assertFalse(store.allowed(voice))
        assertFalse(store.allowed(store.current("a")))
        assertThrows(VoiceProblem::class.java) { store.allow(voice) }
        store.removeProfile(store.profile("example")!!)
        assertTrue(store.followsGlobal("a"))
        assertTrue(store.favorites().isEmpty() && store.recent().isEmpty() && store.savedTones().isEmpty())
    }

    @Test fun oldSourceAndBrokenNeighbourAreIsolated() {
        val prefs = app.getSharedPreferences("cwmhook_voices", Context.MODE_PRIVATE)
        val old = JSONObject().put("name", "旧音色").put("url", "https://example.org/tts?q={{speakText}}")
        prefs.edit().putString("online:a", old.toString()).putString("online:b", "{").putString("book:b", "online:a").commit()
        val store = VoiceStore(app)
        assertEquals("旧音色", store.current("b").label)
        val sources = store.sources()
        assertEquals(setOf("online:a"), sources.keys)
        assertEquals(setOf("online:b"), store.damagedSources(sources.keys).keys)
        store.allow(store.current("b"))
        val updated = OnlineSource.parse(old.put("url", "http://127.0.0.1:9880/tts?q={{speakText}}"))
        store.change(sources, mapOf("online:a" to updated))
        assertFalse(store.allowed(store.current("b")))
        assertEquals("online:a", store.current("b").id)
    }

    @Test fun invalidModelAndCredentialBearingEndpointAreRejectedBeforeTransport() {
        val fish = ProviderProfile("fish", "Fish", ProviderKind.FISH, "typo", token = "test-only")
        assertThrows(VoiceProblem::class.java) { ProviderApi.validate(fish) }
        val endpoint = fish.copy(kind = ProviderKind.OPENAI, model = "tts-1", endpoint = "https://example.org/v1?token=sample")
        assertThrows(VoiceProblem::class.java) { ProviderApi.validate(endpoint) }
        assertThrows(VoiceProblem::class.java) { ProviderApi.validate(endpoint.copy(endpoint = "http://example.org/")) }
    }

    @Test fun optionalKeyAndNewSettingsSurviveSavingAndRenaming() {
        val store = VoiceStore(app)
        val source = ProviderProfile("pc", "电脑", ProviderKind.OPENAI, "tts-demo", "http://192.168.1.40:8080",
            protocol = "chat", format = "wav", instructions = "平静", systemFallback = true)
        val profile = store.saveProfile(source)
        assertFalse(store.hasKey(profile.id))
        assertEquals(source, store.unlock(store.profile(profile.id)!!).copy(revision = ""))
        val voice = profile.voice(ProviderTone("reader", "晴"))
        store.allow(voice)
        store.select("book", voice)
        store.toggleFavorite(voice)
        val renamed = voice.copy(label = "晓晴", previewLanguage = "zh")
        store.saveTone(renamed, voice)
        assertEquals(renamed, store.current("book"))
        assertEquals(listOf(renamed), store.favorites())
        assertEquals(listOf(renamed), store.recent())
        assertTrue(store.allowed(renamed))
    }

    @Test fun removingMiMoToneClearsReferencesAndLocalAudio() {
        val store = VoiceStore(app)
        val record = JSONObject().put("kind", "MIMO").put("name", "小米").put("model", MiMoSpeech.MODEL).put("revision", "one")
        app.getSharedPreferences("cwmhook_voices", Context.MODE_PRIVATE).edit().putString("provider:m", record.toString()).commit()
        val profile = store.profile("m")!!
        val tone = MiMoSpeech.reference(profile, "旁白", "wav")
        val file = MiMoSpeech.referenceFile(app, tone)
        store.saveReference(tone, byteArrayOf(1, 2, 3))
        assertTrue(file.exists())
        store.allow(tone)
        store.select("a", tone)
        store.toggleFavorite(tone)
        store.removeSavedTone(tone)
        assertFalse(file.exists())
        assertTrue(store.followsGlobal("a"))
        assertTrue(store.savedTones().isEmpty() && store.recent().isEmpty() && store.favorites().isEmpty())
    }
}
