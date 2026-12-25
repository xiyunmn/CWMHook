package com.xiyunmn.cwmhook.feature.listening.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class OpenAiSpeechTest {
    private val profile = ProviderProfile("local", "本机", ProviderKind.OPENAI, "demo", "http://127.0.0.1:8080")

    @Test fun speechAcceptsTokenlessLocalAndRetainsExistingProxyPrefix() {
        ProviderApi.validate(profile)
        val speech = OpenAiSpeech(profile.copy(instructions = "轻声", format = "wav"))
        assertEquals("http://127.0.0.1:8080/v1/audio/speech", speech.endpoint)
        val body = speech.requestBody("voice_demo", "正文")
        assertEquals("voice_demo", body.getString("voice"))
        assertEquals("轻声", body.getString("instructions"))
        assertEquals("wav", body.getString("response_format"))
        val proxy = "https://example.org/proxy/openai"
        for (address in listOf(proxy, "$proxy/audio/speech/")) {
            assertEquals("$proxy/audio/speech", OpenAiSpeech(profile.copy(endpoint = address)).endpoint)
        }
    }

    @Test fun chatSelectsTheRightTextRoleAndRejectsIncompleteAudio() {
        val chat = profile.copy(protocol = "chat", endpoint = "https://example.org/v1/chat/completions")
        assertEquals(chat.endpoint, OpenAiSpeech(chat).endpoint)
        val body = OpenAiSpeech(chat).requestBody("reader", "正文")
        assertEquals("mp3", body.getJSONObject("audio").getString("format"))
        assertEquals("user", body.getJSONArray("messages").getJSONObject(1).getString("role"))
        val mimo = OpenAiSpeech(chat.copy(model = "mimo-v2.5-tts", instructions = "轻声")).requestBody("reader", "正文")
        assertFalse(mimo.has("modalities"))
        assertEquals("assistant", mimo.getJSONArray("messages").getJSONObject(1).getString("role"))
        fun decode(data: String) = OpenAiSpeech.decodeChat(
            """{"choices":[{"message":{"audio":{"data":"$data"}}}]}""".toByteArray(), 2
        )
        assertArrayEquals(byteArrayOf(1, 2), decode("AQI="))
        assertThrows(VoiceProblem::class.java) { decode("AQID") }
        assertThrows(VoiceProblem::class.java) { decode("?") }
    }

    @Test fun acceptsBothStringAndObjectDirectoriesAndDeduplicates() {
        val result = parseVoiceJson("""{"data":{"voices":["a",{"id":"a"},{"voice_id":"b","name":"晴","lang":"zh"}]}}""")
        assertEquals(listOf(ProviderTone("a", "a"), ProviderTone("b", "晴", "zh")), OpenAiSpeech.parseVoices(result))
        assertThrows(VoiceProblem::class.java) { OpenAiSpeech.parseVoices(parseVoiceJson("""{"error":"bad"}""")) }
    }

    @Test fun fishUsesManualReferenceInsteadOfOfficialPresets() {
        val http = ProviderHttp()
        val fish = profile.copy(endpoint = "https://api.fish.audio", model = "s3-pro-free")
        assertEquals("https://api.fish.audio/compat/v1/audio/speech", OpenAiSpeech(fish).endpoint)
        val id = "a".repeat(32)
        assertEquals(id, ProviderApi.resolve(http, fish, "https://fish.audio/m/$id/").id)
        assertTrue(ProviderApi.list(http, fish, "", 1).tones.isEmpty())
        val official = profile.copy(endpoint = "", model = "tts-1")
        assertEquals(9, ProviderApi.list(http, official, "", 1).tones.size)
    }

    @Test fun repairsFishWavePlaceholderLengths() {
        val bytes = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(-220).put("WAVEfmt ".toByteArray()).putInt(16)
        bytes.position(36)
        bytes.put("data".toByteArray()).putInt(-256)
        OpenAiSpeech.fixWaveLength(bytes.array())
        assertEquals(48, bytes.getInt(4))
        assertEquals(12, bytes.getInt(40))
    }

    @Test fun mimoUsesTheOfficialEndpointAndBuildsEachVoiceMode() {
        val source = ProviderProfile("m", "小米", ProviderKind.MIMO, MiMoSpeech.MODEL, token = "test-only")
        assertEquals("https://api.xiaomimimo.com/v1/chat/completions", OpenAiSpeech(source).endpoint)
        assertEquals(9, ProviderApi.list(ProviderHttp(), source, "", 1).tones.size)
        assertEquals("茉莉", ProviderApi.list(ProviderHttp(), source, "茉莉", 1).tones.single().id)
        val design = OpenAiSpeech(source.copy(model = MiMoSpeech.DESIGN, instructions = "平静的女声"))
            .requestBody("", "正文")
        assertFalse(design.getJSONObject("audio").has("voice"))
        val messages = design.getJSONArray("messages")
        assertEquals("平静的女声", messages.getJSONObject(0).getString("content"))
        assertEquals("assistant", messages.getJSONObject(1).getString("role"))
        val ref = "data:audio/wav;base64,AQID"
        val clone = OpenAiSpeech(source.copy(model = MiMoSpeech.CLONE)).requestBody(ref, "正文")
        assertEquals(ref, clone.getJSONObject("audio").getString("voice"))
    }
}
