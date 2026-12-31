package com.kazumaproject.markdownhelperkeyboard.keyboard_pet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PetMotionTest {
    @Test fun overlappingGesturesKeepTheirOwnPawsAndReleaseIndependently() {
        val motion = PetMotion()
        motion.reach(500, 10f, 20f, 320f, false, 7)
        motion.reach(1200, 15f, 50f, 320f, false, 3)
        motion.reach(1400, 90f, 90f, 320f, false, 4)
        motion.move(3, 100f, 40f)
        motion.move(7, 96f, 120f)
        motion.update(3800, true, 320f, 2f)
        assertEquals(-112f, motion.pose.leftX, .001f)
        assertEquals(60f, motion.pose.leftY, .001f)
        assertEquals(-110f, motion.pose.rightX, .001f)
        assertEquals(20f, motion.pose.rightY, .001f)
        assertEquals(1f, motion.pose.follow, 0f)
        motion.release(3810, 3)
        motion.update(4050, true, 320f, 2f)
        assertEquals(1f, motion.pose.leftAmount, 0f)
        assertEquals(0f, motion.pose.rightAmount, 0f)
        motion.release(4060)
        motion.update(4300, true, 320f, 2f)
        assertEquals(0f, motion.pose.leftAmount, 0f)
    }

    @Test fun quickTapsUseBothPawsAndReturnToTheRim() {
        val motion = PetMotion()
        motion.reach(2000, 50f, 100f, 320f, false)
        motion.reach(2060, 190f, 220f, 320f, false)
        motion.update(2170, false, 320f, 2f)
        with(motion.pose) {
            assertEquals(-135f, leftX, .001f)
            assertEquals(50f, leftY, .001f)
            assertEquals(-65f, rightX, .001f)
            assertEquals(110f, rightY, .001f)
        }
        motion.update(2450, false, 320f, 2f)
        assertEquals(motion.left.homeX, motion.pose.leftX, .001f)
        assertEquals(motion.right.homeY, motion.pose.rightY, .001f)
        assertTrue(motion.pose.follow > 0f)
    }

    @Test fun muzzleAndEarsReactToPatAndDeleteWithoutStayingClosed() {
        val motion = PetMotion()
        motion.reach(2000, 363f, 80f, 320f, true)
        motion.update(2125, true, 320f, 1f)
        assertTrue(motion.pose.deleting)
        assertTrue(motion.pose.rise > .8f)
        assertEquals(1f, motion.pose.blink, 0f)
        motion.pat(2400)
        motion.update(2800, true, 320f, 1f)
        assertFalse(motion.pose.deleting)
        assertTrue(motion.pose.lick > .8f)
        assertTrue(motion.pose.cuddle > .8f)
        val idleDelay = motion.update(4100, true, 320f, 1f)
        assertEquals(0f, motion.pose.cuddle, 0f)
        assertEquals(0f, motion.pose.blink, 0f)
        assertTrue(idleDelay > 100)
    }
}
