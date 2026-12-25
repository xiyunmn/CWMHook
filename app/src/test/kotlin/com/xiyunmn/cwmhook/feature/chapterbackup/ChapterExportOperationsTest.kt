package com.xiyunmn.cwmhook.feature.chapterbackup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterExportOperationsTest {
    private val operations = ChapterBackupExporter.Operations()

    private class Request : ChapterBackupExporter.Callback {
        override fun onStarted() = Unit
        override fun onSuccess(result: ChapterBackupResult) = Unit
        override fun onFailure(message: String) = Unit
    }

    @Test fun catalogReadsCanOverlapAnExclusiveExport() {
        val export = Request()
        assertTrue(operations.begin())
        assertTrue(operations.begin(export))
        assertTrue(operations.begin())
        assertFalse(operations.begin(Request()))
        assertFalse(operations.stopIfIdle())
        operations.finish()
        assertTrue(operations.finish(export))
        assertFalse(operations.isIdle())
        operations.finish()
        assertTrue(operations.isIdle())
    }

    @Test fun lateCompletionCannotReleaseANewExport() {
        val old = Request()
        val next = Request()
        assertTrue(operations.begin(old))
        assertTrue(operations.finish(old))
        assertFalse(operations.finish(old))
        assertTrue(operations.begin(next))
        assertFalse(operations.finish(old))
        assertFalse(operations.begin(Request()))
        assertFalse(operations.stopIfIdle())
        assertTrue(operations.finish(next))
        assertTrue(operations.stopIfIdle())
        assertFalse(operations.begin())
        assertFalse(operations.begin(Request()))
    }
}
