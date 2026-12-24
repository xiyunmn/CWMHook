package com.xiyunmn.cwmhook.feature.statusbar

import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class StatusBarCompositionTest {
    @Test fun maskStrengthComesFromTheDrawableAndTintIsPreserved() {
        val page = Color.rgb(200, 150, 100)
        assertEquals(Color.rgb(107, 80, 53), StatusBarComposition.over(0x77000000, page))
        assertEquals(Color.rgb(100, 75, 50), StatusBarComposition.over(0x80000000.toInt(), page))
        assertEquals(Color.rgb(93, 70, 47), StatusBarComposition.over(0x88000000.toInt(), page))
        assertEquals(Color.rgb(228, 75, 50), StatusBarComposition.over(0x80ff0000.toInt(), page))
        assertEquals(page, StatusBarComposition.over(Color.TRANSPARENT, page))
    }

    @Test fun nestedAndOutOfOrderDismissalsAlwaysRecomposeTheUndimmedBase() {
        val stack = StatusBarOverlayStack()
        val first = stack.open(Any())
        val second = stack.open(Any())
        stack.update(first, 0x80000000.toInt())
        stack.update(second, 0x88000000.toInt())
        assertEquals(196, Color.alpha(stack.composite()))
        stack.close(first)
        assertEquals(0x88000000.toInt(), stack.composite())
        stack.close(second)
        assertEquals(Color.TRANSPARENT, stack.composite())
        assertFalse(stack.close(second))
    }

    @Test fun aDismissalFromAnOlderShowCannotRemoveOrUpdateTheReopenedPopup() {
        val stack = StatusBarOverlayStack()
        val popup = Any()
        val old = stack.open(popup)
        val current = stack.open(popup)
        stack.update(current, 0x77000000)
        assertFalse(stack.close(old))
        assertFalse(stack.update(old, Color.BLACK))
        assertEquals(0x77000000, stack.composite())
        assertEquals(1, stack.size)
    }

    @Test fun propertyRestorationTracksHostWritesAndRebasesTheNextOverride() {
        var property = 10
        val owner = StatusBarOwnedValue({ property }, { property = it })
        owner.set(20)
        property = 30
        owner.close()
        assertEquals(30, property)
        owner.set(40)
        property = 50
        owner.set(60)
        owner.close()
        assertEquals(50, property)
        owner.close()
        assertEquals(50, property)
    }
}
