package com.xiyunmn.cwmhook.core.glass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassSelectionMotionTest {
    @Test
    fun rapidTabChangesRetargetTheSameDropletAndStopRequestingFramesWhenSettled() {
        val motion = GlassSelectionMotion()
        val interaction = GlassInteractionMotion()
        fun frame() {
            motion.advance(1f / 120f)
            interaction.advance(1f / 120f, motion.velocity, !motion.running)
        }
        motion.target(0.01f, 0.08f, 0.24f, 0.92f, true)
        assertFalse(motion.running)
        motion.target(0.76f, 0.08f, 0.99f, 0.92f, true, speed = 0.6f)
        interaction.press(interactive = false)
        interaction.release()
        repeat(4) { frame() }
        assertTrue(motion.left in 0.01f..0.76f)
        assertTrue(interaction.scaleX > 1f)
        motion.target(0.26f, 0.08f, 0.49f, 0.92f, true)
        repeat(240) { frame() }
        assertEquals(0.26f, motion.left, 0f)
        assertEquals(0.49f, motion.right, 0f)
        assertEquals(1f, interaction.scaleX, 0f)
        assertEquals(1f, interaction.scaleY, 0f)
        assertFalse(interaction.running)
        assertFalse(motion.running)
    }

    @Test
    fun disabledAnimationsAndLifecycleSuspensionLeaveAnAccurateStaticSelection() {
        val motion = GlassSelectionMotion()
        motion.target(0f, 0.1f, 0.2f, 0.9f, true)
        motion.target(0.4f, 0.1f, 0.6f, 0.9f, true)
        motion.advance(0.2f) // A stalled frame is subdivided and clamped.
        assertTrue(motion.left.isFinite())
        motion.settle()
        assertEquals(0.4f, motion.left, 0f)
        assertFalse(motion.running)
        motion.target(0.8f, 0.1f, 1f, 0.9f, false)
        assertEquals(0.8f, motion.left, 0f)
        assertFalse(motion.running)
        motion.clear()
        assertFalse(motion.visible)
        assertFalse(motion.running)
    }
}
