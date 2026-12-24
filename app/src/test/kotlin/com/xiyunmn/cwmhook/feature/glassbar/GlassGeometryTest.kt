package com.xiyunmn.cwmhook.feature.glassbar

import com.xiyunmn.cwmhook.config.glassbar.GlassBarDimensions
import com.xiyunmn.cwmhook.config.glassbar.GlassBarsConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class GlassGeometryTest {
    @Test
    fun masterSwitchGatesAllLocationsAndKeepsTheirChoices() {
        val config = GlassBarsConfig(mainEnabled = true, catalogEnabled = true)
        val disabled = config.copy(enabled = false)
        assertEquals(emptyList<GlassBarKind>(), GlassBarKind.entries.filter { it.enabled(disabled) })
        assertEquals(listOf(GlassBarKind.MAIN, GlassBarKind.CATALOG), GlassBarKind.entries.filter { it.enabled(config) })
    }

    @Test
    fun automaticGapUsesStableNavigationBeforeSubtractingConsumedSpace() {
        val defaults = GlassBarDimensions()
        assertEquals(58, defaults.heightDp)
        assertEquals(20, GlassGeometry.bottomGapDp(defaults.bottomGapDp, 24))
        assertEquals(0, GlassGeometry.bottomGapDp(0, 24))
        assertEquals(28, GlassGeometry.bottomGapDp(-1, 0))
        val gap = GlassGeometry.bottomGapDp(-1, 24)
        assertEquals(8, gap)
        assertEquals(32, GlassGeometry.bottomMargin(0, 24, 0, gap))
        assertEquals(8, GlassGeometry.bottomMargin(0, 24, 24, gap))
    }

    @Test
    fun automaticAndPercentageWidthsRespectNativeColumnsAndSideInsets() {
        val defaults = GlassBarDimensions()
        assertEquals(20, GlassGeometry.widthSideMargin(400, 252, defaults.widthPercent, 252))
        assertEquals(74, GlassGeometry.widthSideMargin(400, 252, 0, 252))
        assertEquals(98, GlassGeometry.widthSideMargin(400, 204, 0, 204))
        assertEquals(0, GlassGeometry.widthSideMargin(400, 252, 100, 252))
        assertEquals(10, GlassGeometry.widthSideMargin(320, 300, 80, 288))
        assertEquals(0, GlassGeometry.widthSideMargin(0, 300, 0, -32))
        assertEquals(32, GlassGeometry.remainingInset(32, -80))
        assertEquals(16, GlassGeometry.remainingInset(32, 16))
        assertEquals(0, GlassGeometry.remainingInset(32, 64))
    }

    @Test
    fun clippedCatalogReservesItsOffscreenTailOnlyOnce() {
        val viewport = GlassGeometry.viewportBottom(880, 800)
        val consumed = GlassGeometry.consumedBottom(800, 800, viewport)
        val margin = GlassGeometry.bottomMargin(0, 24, consumed, 20, 880 - viewport)
        assertEquals(124, margin)
        assertEquals(182, GlassGeometry.occlusion(880, viewport, 880 - margin - 58, true))
        assertEquals(80, GlassGeometry.occlusion(880, viewport, 820, true))
    }

    @Test
    fun repeatedInsetsRebaseOnHostChangesAndReleaseOnlyOwnedPadding() {
        var padding = 7
        val owned = OwnedProperty({ padding }, { padding = it })
        repeat(3) { owned.update { it + 78 } }
        assertEquals(85, padding)
        padding = 20
        owned.update { it + 48 }
        assertEquals(68, padding)
        owned.close()
        assertEquals(20, padding)
        owned.update { it + 78 }
        padding = 12
        owned.close()
        assertEquals(12, padding)
    }

    @Test
    fun navigationSpaceIsReservedOnceAcrossFittedEdgeToEdgeAndKeyboardLayouts() {
        assertEquals(36, GlassGeometry.bottomMargin(0, 24, GlassGeometry.consumedBottom(800, 800, 800), 12))
        assertEquals(12, GlassGeometry.bottomMargin(0, 24, GlassGeometry.consumedBottom(800, 776, 776), 12))
        assertEquals(20, GlassGeometry.bottomMargin(0, 24, GlassGeometry.consumedBottom(800, 800, 784), 12))
        assertEquals(12, GlassGeometry.bottomMargin(0, 24, GlassGeometry.consumedBottom(800, 480, 480), 12))
        assertEquals(32, GlassGeometry.bottomMargin(20, 24, 24, 12))
    }

    @Test
    fun narrowScreensPrioritizeActionWidthAndInvisibleBarsReserveNoSpace() {
        assertEquals(16, GlassGeometry.widthSideMargin(400, 288, 0, 368))
        assertEquals(6, GlassGeometry.widthSideMargin(300, 288, 0, 268))
        assertEquals(0, GlassGeometry.widthSideMargin(240, 288, 0, 208))
        assertEquals(76, GlassGeometry.occlusion(800, 800, 724, true))
        assertEquals(156, GlassGeometry.occlusion(880, 800, 724, true))
        assertEquals(0, GlassGeometry.occlusion(600, 800, 724, true))
        assertEquals(0, GlassGeometry.occlusion(800, 800, 724, false))
    }
}
