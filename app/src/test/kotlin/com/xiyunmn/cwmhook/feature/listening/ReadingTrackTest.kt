package com.xiyunmn.cwmhook.feature.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTrackTest {
    @Test fun layoutOffsetsIncludeBlankLinesAndParagraphIndentation() {
        val raw = "  甲乙\r\n\n　　丙丁\n"
        val track = ReadingTrack(raw)
        assertEquals(listOf("甲乙", "丙丁"), track.parts.map(track::text))
        assertEquals(raw.indexOf('丙'), track.parts.last().start)
        assertEquals(1, track.indexAt(raw.indexOf('\n')))
        assertTrue(ReadingTrack(" \n　").parts.isEmpty())
    }

    @Test fun splittingLongParagraphKeepsSurrogatesAndNavigationIntact() {
        val paragraph = "甲".repeat(199) + "🌊" + "乙".repeat(105)
        val track = ReadingTrack(paragraph + "\n下一段")
        assertEquals(199, track.parts.first().end)
        assertEquals(paragraph, track.parts.take(2).joinToString("") { track.text(it) })
        assertEquals(2, track.position(0, 1))
        assertEquals(0, track.position(2, -1))
        assertEquals(-1, track.position(1, -1))
        assertEquals(track.parts.size, track.position(2, 1))
    }
}
