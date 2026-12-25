package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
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
        assertEquals(original.toString(), unchanged.toString())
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

    @Test fun newPostAcceptsJsonAndFormTemplates() {
        for (template in listOf("""{"text":"{{speakText}}","speed":{{speed}}}""", "text={{speakText}}&speed={{speed}}")) {
            val form = SourceForm(JSONObject())
            val obj = form.assemble("本机", "http://127.0.0.1:8888/tts", "POST", template, listOf(""), "")
            val payload = OnlineSource.render(obj.toString(), "a&b", 1.5f)
            val content = checkNotNull(payload.body).decodeToString()
            if (template.startsWith('{')) assertEquals("a&b", JSONObject(content).getString("text"))
            else assertEquals("text=a%26b&speed=1.5", content)
            assertTrue(payload.usesSpeed)
        }
    }

    @Test fun switchingToGetRequiresExplicitBodyRemoval() {
        val original = source("http://127.0.0.1:8080/tts")
            .put("body", JSONObject().put("text", "{{speakText}}"))
            .put("method", "POST").put("custom", 17)
        val form = SourceForm(original)
        val address = form.address + "?q={{speakText}}"
        val draft = form.assemble(form.name, address, "GET", form.body, listOf(""), "")
        assertTrue(draft.has("body"))
        assertThrows(VoiceProblem::class.java) { OnlineSource.parse(draft) }
        val updated = form.assemble(form.name, address, "GET", "", listOf(""), "")
        assertEquals(17, updated.getInt("custom"))
        assertNull(OnlineSource.render(updated.toString(), "测试", 1f).body)
        assertEquals("POST", original.getString("method"))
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

    @Test fun directoryUsesOnlyTheSelectedLocalOrigin() {
        val directory = LocalTtsDirectory("http://[::1]:1221/")
        assertEquals("http://[::1]:1221/api/engines", directory.url(null).toString())
        assertEquals("http://[::1]:1221/api/voices?engine=a%26b%20c", directory.url("a&b c").toString())
        for (base in listOf("http://localhost:1221", "https://example.org", "http://127.0.0.1:1221/tts",
            "http://127.0.0.1:1221?key=test", "http://user@127.0.0.1:1221")) {
            assertThrows(VoiceProblem::class.java) { LocalTtsDirectory(base) }
        }
    }

    @Test fun directoryBuildsPostWithoutTextInTheAddress() {
        val directory = LocalTtsDirectory("http://127.0.0.1:1221")
        val engine = directory.entries("""[{},{"name":"org.example.speech","label":"朗读"}]""", false).single()
        val voice = directory.entries(
            """[null,{"name":"{{text}}","locale":"en"},{"name":"voice-1","locale":"zh-CN","localeName":"中文"}]""", true,
        ).single()
        val rule = OnlineSource.parse(directory.source(engine, voice))
        assertTrue(rule.isLocal)
        assertFalse(rule.exported().toString().contains("voice-1"))
        assertFalse(rule.exported().toString().contains("org.example.speech"))
        val payload = OnlineSource.render(rule.json, "测试文本", 1.5f)
        assertEquals("http://127.0.0.1:1221/api/tts", payload.url.toString())
        val body = JSONObject(checkNotNull(payload.body).decodeToString())
        assertEquals("org.example.speech", body.getString("engine"))
        assertEquals("voice-1", body.getString("voice"))
        assertEquals("zh-CN", body.getString("locale"))
        assertEquals("测试文本", body.getString("text"))
        assertEquals(50, body.getInt("speed"))
        assertEquals(100, body.getInt("pitch"))
        assertEquals("audio/x-wav", payload.responseType)
        val legacy = source("http://127.0.0.1:1221/api/tts?engine=test&text={{java.encodeURI(speakText)}}&rate={{speakSpeed * 2}}")
        assertTrue(OnlineSource.render(legacy.toString(), "a", 1f).url.query.endsWith("rate=20"))
        val online = source("https://example.org/?q={{text}}").put("note", "http://127.0.0.1:1221")
        assertFalse(OnlineSource.parse(online).isLocal)
    }

    @Test fun authenticationAndRedirectsHaveRecognisableErrors() {
        assertTrue("401" in speechHttpFailure(401))
        assertTrue("认证" in speechHttpFailure(403))
        assertTrue("重定向" in speechHttpFailure(307))
    }
}
