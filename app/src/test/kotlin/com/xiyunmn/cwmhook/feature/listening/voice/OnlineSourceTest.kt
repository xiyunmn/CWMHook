package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineSourceTest {
    private fun source(address: String) = JSONObject().put("name", "测试").put("url", address)

    @Test fun literalLoopbackRequiresPortAndKeepsScheme() {
        for (origin in listOf("http://127.0.0.1:1", "http://[::1]:65535", "https://example.org")) {
            val rule = OnlineSource.parse(source("$origin/tts?q={{java.encodeURI(speakText)}}&speed={{speakSpeed}}"))
            val payload = OnlineSource.render(rule.json, "a&b", 1.5f)
            assertEquals(origin, rule.domain)
            assertEquals("$origin/tts?q=a%26b&speed=15", payload.url.toString())
            assertNull(payload.body)
            val again = OnlineSource.parse(rule.exported())
            assertEquals(origin, again.domain)
        }
    }

    @Test fun rejectsNonLiteralLoopbackAndAuthorityTricks() {
        val addresses = listOf(
            "http://127.0.0.1", "http://[::1]", "http://127.0.0.1:0", "http://[::1]:65536",
            "http://localhost:80", "http://127.0.0.2:80", "http://127.1:80", "http://2130706433:80",
            "http://[::ffff:127.0.0.1]:80", "http://[::1%25lo]:80", "http://192.168.1.3:8080",
            "http://127.0.0.1.example.org:80", "http://127.0.0.1:80@example.org",
            "http://example.org@127.0.0.1:80", "https://@example.org", "https://user:pass@example.org",
            "http://127.0.0.1:80\\@example.org", "http://127.0.0.1:80#fragment", "https://example.org:0",
        )
        for (address in addresses) {
            val error = assertThrows(VoiceProblem::class.java) {
                OnlineSource.parse(source("$address/tts?t={{speakText}}&key=private"))
            }
            assertFalse(error.message.orEmpty().contains("private"))
        }
    }

    @Test fun legacyPostRetainsInlineOptionsAndBothHeaderLocations() {
        val original = source(
            """https://example.org/tts,{"method":"POST","charset":"UTF-8","headers":{"X-Voice":"v1"},"body":{"text":{{JSON.stringify(speakText)}},"rate":{{speakSpeed/10}}}}""",
        ).put("header", """{"Authorization":"Bearer test-only"}""")
            .put("concurrentRate", "2/500").put("metadata", JSONObject().put("note", "保留"))
        val form = SourceForm(original)
        val unchanged = form.assemble(form.name, form.address, form.method, form.body, form.headers.map { it.text }, form.response)
        assertEquals(original.getString("url"), unchanged.getString("url"))
        assertEquals(original.getString("header"), unchanged.getString("header"))
        val updated = form.assemble(
            "更新", "http://[::1]:8080/tts", form.method, form.body,
            listOf(form.headers.first().text, """{"X-Voice":"v2"}"""), "audio/wav",
        )
        assertEquals("保留", updated.getJSONObject("metadata").getString("note"))
        assertTrue(updated.get("header") is String)
        assertFalse(updated.has("headers"))
        val payload = OnlineSource.render(updated.toString(), "文\"字", 1.5f)
        assertEquals(250L, payload.intervalMillis)
        assertEquals("audio/wav", payload.responseType)
        assertEquals("v2", payload.headers["X-Voice"])
        assertEquals("Bearer test-only", payload.headers["Authorization"])
        val body = JSONObject(checkNotNull(payload.body).decodeToString())
        assertEquals("文\"字", body.getString("text"))
        assertEquals(1.5, body.getDouble("rate"), 0.0)
        assertTrue(body.get("rate") is Number)
    }

    @Test fun exportStripsStaticIdentityAndCredentials() {
        val config = source("http://127.0.0.1:9880/privatePath?key=privateKey&voice=privateVoice")
            .put("headers", JSONObject().put("Authorization", "privateHeader"))
            .put("extra", "privateMetadata")
            .put("body", JSONObject().put("text", "{{speakText}}").put("model", "privateModel"))
        val rule = OnlineSource.parse(config)
        val exported = rule.exported()
        assertFalse(exported.toString().contains("private"))
        assertTrue(exported.getString("url").startsWith("http://127.0.0.1:9880/"))
        assertThrows(VoiceProblem::class.java) { OnlineSource.parse(exported) }
    }

    @Test fun brokenOrRestrictedItemsDoNotBlockNeighbours() {
        val good = source("https://example.org/?q={{speakText}}")
        val proxy = source("http://127.0.0.1:80/tts?q={{text}}").put("proxy", "private")
        val header = JSONObject(good.toString()).put("header", JSONObject().put("Proxy-Authorization", "private"))
        val deep = "[".repeat(26) + "0" + "]".repeat(26)
        val items = importVoices("""[$good,{"name":},$proxy,$header,$deep,$good]""")
        assertEquals(listOf(true, false, false, false, false, true), items.map { it.source != null })
        assertTrue(items.none { it.error.orEmpty().contains("private") })
    }
}
