package com.xiyunmn.cwmhook.core.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class ModuleLogExportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun exportMasksMultilinePayloadsAndCredentialsWithoutChangingTheOriginal() {
        val writer = ModuleLogFileWriter(folder.root, "cwmhook.log", 4096, 2)
        val header = "2026-12-26 05:44:00.321 314/1 I/CWMHook."
        val lines = listOf(
            header + "RewardNetCap: body=private\nprivate continuation",
            header + "LibraryActions: Enforced tag_and=1 for key=private tags=[]",
            header + "Test: Authorization: Bearer private",
            header + "Test: {\"api_key\":\"private\"}",
            header + "Test: request failed\n    at Test.run(Test.kt:10)",
        )
        // 旧版留下的文件未经过写入时过滤。
        folder.root.resolve("cwmhook.log").writeText(lines.joinToString("\n"))
        val bytes = ByteArrayOutputStream()
        writer.snapshot().export("诊断快照") { bytes }
        val output = ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            assertEquals("diagnostics.txt", zip.nextEntry.name)
            assertEquals("诊断快照", zip.readBytes().decodeToString())
            assertEquals("cwmhook.log", zip.nextEntry.name)
            zip.readBytes().decodeToString()
        }
        assertFalse(output.contains("private"))
        assertTrue(output.trimEnd().endsWith(lines.last()))
        assertEquals(lines.joinToString("\n"), folder.root.resolve("cwmhook.log").readText().trimEnd())
    }

    @Test fun filesExcludeSensitiveFieldsAndContinuationLinesBeforeExport() {
        val writer = ModuleLogFileWriter(folder.root, "cwmhook.log", 4096, 2)
        val header = "2026-12-31 05:44:00.321 314/1 I/CWMHook."
        writer.write(listOf(
            header + "RewardNetCap: payload=private\nprivate body",
            header + "Test: Cookie: private\nprivate continuation",
            header + "Test: output=内部存储/private file",
            header + "Test: request https://example.com/private",
            header + "Test: {\"refresh_token\":\"private\"}",
            header + "Test: readerId=private",
            header + "Test: book=123456 chapter=234567",
            header + "Test: /storage/emulated/0/private file",
            header + "Test: request failed\n    at Test.run(Test.kt:10)",
        ))
        val text = folder.root.resolve("cwmhook.log").readText()
        assertFalse("private" in text || "123456" in text || "234567" in text)
        assertTrue(text.contains("at Test.run(Test.kt:10)"))
    }

    @Test fun snapshotSurvivesRotationAndExcludesUnrelatedFiles() {
        val writer = ModuleLogFileWriter(folder.root, "cwmhook.log", 5, 2)
        folder.newFile("other.log").writeText("private")
        folder.newFile("cwmhook.log.8").writeText("expired")
        assertFalse(writer.hasLogs())
        assertEquals(0, writer.snapshot().export("诊断快照") { error("unexpected output") })
        writer.write(listOf("one"))
        writer.write(listOf("two"))
        val bytes = ByteArrayOutputStream()
        assertEquals(2, writer.snapshot().export("诊断快照") {
            writer.write(listOf("three"))
            bytes
        })
        val contents = mutableMapOf<String, String>()
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                contents[entry.name] = zip.readBytes().decodeToString().trimEnd()
            }
        }
        assertEquals(mapOf("diagnostics.txt" to "诊断快照", "cwmhook.log.1" to "one", "cwmhook.log" to "two"), contents)
        assertTrue(writer.clear())
        assertFalse(writer.hasLogs())
        assertTrue(folder.root.resolve("other.log").exists())
    }
}
