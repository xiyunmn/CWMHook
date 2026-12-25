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
        writer.write(lines)
        val bytes = ByteArrayOutputStream()
        writer.export { bytes }
        val output = ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            zip.nextEntry
            zip.readBytes().decodeToString()
        }
        assertFalse(output.contains("private"))
        assertTrue(output.trimEnd().endsWith(lines.last()))
        assertEquals(lines.joinToString("\n"), folder.root.resolve("cwmhook.log").readText().trimEnd())
    }

    @Test fun snapshotSurvivesRotationAndExcludesUnrelatedFiles() {
        val writer = ModuleLogFileWriter(folder.root, "cwmhook.log", 5, 2)
        folder.newFile("other.log").writeText("private")
        folder.newFile("cwmhook.log.8").writeText("expired")
        assertFalse(writer.hasLogs())
        assertEquals(0, writer.export { error("unexpected output") })
        writer.write(listOf("one"))
        writer.write(listOf("two"))
        val bytes = ByteArrayOutputStream()
        assertEquals(2, writer.export {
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
        assertEquals(mapOf("cwmhook.log.1" to "one", "cwmhook.log" to "two"), contents)
    }
}
