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

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class IndexAzureProtocolTest {
    @Test fun indexUploadHasOneBinaryAudioPartAndUsesOnlyDecodableExtensions() {
        val data = byteArrayOf(0, 13, 10, -1, 127)
        for ((ext, mime) in mapOf("wav" to "audio/wav", "mp3" to "audio/mpeg")) {
            val (type, body) = IndexSpeech.uploadBody(".${ext.uppercase()}", data)
            val boundary = type.removePrefix("multipart/form-data; boundary=")
            val prefix = ("--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"audio\"; filename=\"reference.$ext\"\r\n" +
                "Content-Type: $mime\r\n\r\n").toByteArray()
            assertArrayEquals(prefix + data + "\r\n--$boundary--\r\n".toByteArray(), body)
        }
        for (ext in listOf("flac", "ogg", "m4a", "mp3\r\nX-Test: 1")) {
            assertThrows(VoiceProblem::class.java) { IndexSpeech.uploadBody(ext, data) }
        }
        assertThrows(VoiceProblem::class.java) { IndexSpeech.uploadBody("wav", byteArrayOf()) }
    }

    @Test fun indexUsesRefIdsAndFiltersBeforePaging() {
        val entries = (1..31).joinToString(",") { """{"id":"朗读$it","filename":"朗读$it.wav"}""" }
        val data = """{"refs":[{"id":"朗读0","filename":"朗读0.m4a"},$entries,{"id":"朗读1"}]}""".toByteArray()
        val first = IndexSpeech.parseDirectory(data, "朗读", 1)
        assertEquals(30, first.tones.size)
        assertTrue(first.more)
        val second = IndexSpeech.parseDirectory(data, "朗读", 2)
        assertEquals("朗读31", second.tones.single().id)
        assertFalse(second.more)
        assertEquals("朗读31", IndexSpeech.parseDirectory(data, "31.wav", 1).tones.single().id)
    }

    @Test fun azureUsesRegionOnlyAndKeepsTheRemoteShortName() {
        val profile = ProviderProfile("1", "Azure", ProviderKind.AZURE, "", resource = "EastAsia", token = "test-only")
        assertEquals("eastasia.tts.speech.microsoft.com", AzureSpeech.host(profile))
        assertEquals("chinaeast2.tts.speech.azure.cn", AzureSpeech.host(profile.copy(resource = "chinaeast2")))
        assertThrows(VoiceProblem::class.java) { AzureSpeech.validate(profile.copy(resource = "eastasia.example/")) }
        assertThrows(VoiceProblem::class.java) { AzureSpeech.validate(profile.copy(token = "")) }
        val tones = AzureSpeech.parseDirectory(
            """[
                {"ShortName":"en-US-Andrew:DragonHDLatestNeural","DisplayName":"Andrew"},
                {"ShortName":"zh-CN-liaoning-XiaobeiNeural","LocalName":"晓北","Gender":"Female"},
                {"ShortName":"<voice>","DisplayName":"错误"}
            ]""",
        )
        assertEquals(listOf("晓北", "Andrew"), tones.map { it.name })
        assertEquals("zh-CN-liaoning-XiaobeiNeural", tones.first().id)
        assertTrue(tones.first().language.contains("女声"))
    }

    @Test fun azureEscapesBookTextAndPreservesDialectAndHdModelNames() {
        val body = AzureSpeech.ssml("zh-CN-liaoning-XiaobeiNeural", "甲\u0000<&>乙🙂")
        assertTrue(body.contains("xml:lang=\"zh-CN-liaoning\""))
        assertTrue(body.contains(">甲&lt;&amp;&gt;乙🙂</voice>"))
        assertTrue(AzureSpeech.ssml("zh-CN-Lan:MAI-Voice-2", "正文").contains("xml:lang=\"zh-CN\""))
        assertThrows(VoiceProblem::class.java) { AzureSpeech.ssml("zh-CN-A\"/><audio src=\"x", "正文") }
        assertEquals("audio-24khz-48kbitrate-mono-mp3", AzureSpeech.outputFormat("mp3"))
        assertEquals("riff-24khz-16bit-mono-pcm", AzureSpeech.outputFormat("wav"))
    }
}
