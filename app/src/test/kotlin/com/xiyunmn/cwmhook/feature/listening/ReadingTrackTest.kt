package com.xiyunmn.cwmhook.feature.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTrackTest {
    @Test fun changingRatePreservesElapsedAndPausedPositions() {
        val clock = ReadingTrack("本章语速调整测试").timeline
        clock.locate(0, 0)
        clock.begin(100, 1f, 12_000L)
        clock.changeSpeed(1_100, 2f)
        assertEquals(1_000L, clock.position(1_100))
        clock.pause(2_100)
        clock.changeSpeed(3_100, .5f)
        assertEquals(3_000L, clock.position(5_100))
        clock.resume(5_100)
        assertEquals(3_500L, clock.position(6_100))
        assertEquals(12_000L, clock.duration)
    }

    @Test fun chapterClockPreservesElapsedTimeAcrossPausesAndCalibratesLaterParts() {
        val track = ReadingTrack("第一段文字内容。\n第二段文字内容。\n第三段文字内容。")
        val clock = track.timeline
        clock.locate(0, 0)
        clock.begin(100, 2f, 4_000)
        assertEquals(1_000L, clock.position(600))
        clock.pause(600)
        assertEquals(1_000L, clock.position(5_000))
        clock.resume(5_000)
        clock.finish(6_500)
        assertEquals(4_000L, clock.position(6_500))
        assertEquals(track.parts[1].start, clock.offsetAt(4_000))
        clock.locate(1, track.parts[1].start)
        clock.begin(7_000, 1f, 0L)
        clock.finish(8_500)
        assertEquals(5_500L, clock.position(8_500))
        clock.locate(0, 0)
        clock.begin(9_000, 1f, 3_500)
        assertEquals(track.parts[2].start, clock.offsetAt(5_000))
    }

    @Test fun seekTimeUsesReadableOffsetsAndPreservesPartialStart() {
        val track = ReadingTrack("  甲🌊乙\n\n　　第二段")
        val clock = track.timeline
        clock.locate(0, 5)
        val offsetTime = clock.position(0)
        assertTrue(offsetTime > 0)
        clock.begin(10, 1f, 1_200)
        assertEquals(offsetTime, clock.position(10))
        assertEquals(track.parts.first().start, clock.offsetAt(-1))
        assertEquals(track.parts.last().end - 1, clock.offsetAt(Long.MAX_VALUE))
        for (time in 0L..clock.duration step 19L) assertTrue(clock.offsetAt(time) != 4)
    }

    @Test fun mediaCaptionGroupsWordsButKeepsUntimedSegmentsIntact() {
        val text = "“听见了吗？！” 远处传来钟声。海面上有🌊"
        assertEquals(text, spokenLine(text, 0, text.length))
        assertEquals("“听见了吗？！”", spokenLine(text, 2, 4))
        assertEquals("“听见了吗？！”", spokenLine(text, 7, 8))
        assertEquals("远处传来钟声。", spokenLine(text, 10, 11))
        assertEquals("海面上有🌊", spokenLine(text, text.length - 2, text.length))
    }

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
