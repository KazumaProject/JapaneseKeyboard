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
        motion.update(3800, PetKind.DOG, 320f, 2f)
        assertEquals(-112f, motion.pose.leftX, .001f)
        assertEquals(60f, motion.pose.leftY, .001f)
        assertEquals(-110f, motion.pose.rightX, .001f)
        assertEquals(20f, motion.pose.rightY, .001f)
        assertEquals(1f, motion.pose.follow, 0f)
        motion.release(3810, 3)
        motion.update(4050, PetKind.DOG, 320f, 2f)
        assertEquals(1f, motion.pose.leftAmount, 0f)
        assertEquals(0f, motion.pose.rightAmount, 0f)
        motion.release(4060)
        motion.update(4300, PetKind.DOG, 320f, 2f)
        assertEquals(0f, motion.pose.leftAmount, 0f)
        assertEquals(-13f, motion.pose.leftX, 0f)
        assertEquals(13f, motion.pose.rightX, 0f)
        assertEquals(1.3f, motion.pose.leftY, 0f)
        assertEquals(1.3f, motion.pose.rightY, 0f)
    }

    @Test fun quickTapsUseBothPawsAndReturnToTheRim() {
        val motion = PetMotion()
        motion.reach(2000, 50f, 100f, 320f, false)
        motion.reach(2060, 190f, 220f, 320f, false)
        motion.update(2170, PetKind.CAT, 320f, 2f)
        with(motion.pose) {
            assertEquals(-135f, leftX, .001f)
            assertEquals(50f, leftY, .001f)
            assertEquals(-65f, rightX, .001f)
            assertEquals(110f, rightY, .001f)
        }
        motion.update(2450, PetKind.CAT, 320f, 2f)
        assertEquals(motion.left.homeX, motion.pose.leftX, .001f)
        assertEquals(motion.right.homeY, motion.pose.rightY, .001f)
        assertTrue(motion.pose.follow > 0f)
    }

    @Test fun chameleonTracksOneFingerAtATimeWithoutMovingItsFeet() {
        val motion = PetMotion()
        fun assertTip(time: Long, x: Float, y: Float) {
            motion.update(time, PetKind.CHAMELEON, 320f, 2f)
            with(motion.pose) {
                assertEquals(1f, tongueAmount, 0f)
                assertEquals(x, tongueX, .001f)
                assertEquals(y, tongueY, .001f)
                assertEquals(motion.left.homeX, leftX, 0f)
                assertEquals(motion.left.homeY, leftY, 0f)
                assertEquals(motion.right.homeX, rightX, 0f)
                assertEquals(motion.right.homeY, rightY, 0f)
            }
        }
        motion.reach(500, 350f, 90f, 320f, false, 7)
        assertTip(1000, 15f, 45f)
        motion.reach(1001, 10f, 30f, 320f, false, 3)
        assertTip(1010, -155f, 15f)
        motion.reach(1011, 210f, 75f, 320f, false, 12)
        motion.release(1012, 12)
        motion.move(3, 50f, 40f)
        motion.move(7, 120f, 100f)
        assertTip(1030, -135f, 20f)
        motion.release(1040, 3)
        assertTip(1041, -100f, 50f)
        motion.release(1050)
        motion.update(1300, PetKind.CHAMELEON, 320f, 2f)
        assertEquals(0f, motion.pose.tongueAmount, 0f)
    }

    @Test fun quickTapReachesTheKeyAndRetractsWithoutAnotherTouch() {
        val motion = PetMotion()
        motion.reach(1000, 100f, 20f, 320f, false, 9)
        motion.release(1010, 9)
        motion.update(1150, PetKind.CHAMELEON, 320f, 2f)
        assertEquals(1f, motion.pose.tongueAmount, 0f)
        motion.update(1300, PetKind.CHAMELEON, 320f, 2f)
        assertTrue(motion.pose.tongueAmount > 0f && motion.pose.tongueAmount < 1f)
        motion.update(1450, PetKind.CHAMELEON, 320f, 2f)
        assertEquals(0f, motion.pose.tongueAmount, 0f)
    }

    @Test fun muzzleAndEarsReactToPatAndDeleteWithoutStayingClosed() {
        val motion = PetMotion()
        motion.reach(2000, 363f, 80f, 320f, true)
        motion.update(2125, PetKind.DOG, 320f, 1f)
        assertTrue(motion.pose.deleting)
        assertTrue(motion.pose.rise > .8f)
        assertEquals(1f, motion.pose.blink, 0f)
        motion.pat(2400)
        motion.update(2800, PetKind.DOG, 320f, 1f)
        assertFalse(motion.pose.deleting)
        assertTrue(motion.pose.lick > .8f)
        assertTrue(motion.pose.cuddle > .8f)
        val idleDelay = motion.update(4100, PetKind.DOG, 320f, 1f)
        assertEquals(0f, motion.pose.cuddle, 0f)
        assertEquals(0f, motion.pose.blink, 0f)
        assertTrue(idleDelay > 100)
    }
}
