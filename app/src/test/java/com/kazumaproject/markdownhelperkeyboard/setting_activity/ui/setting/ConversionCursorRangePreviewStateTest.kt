package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversionCursorRangePreviewStateTest {

    @Test
    fun defaultOffModeCyclesCandidatesWithoutChangingRange() {
        val initial = ConversionCursorRangePreviewState.initial(cursorResizeRangeEnabled = false)
        assertEquals("きょうは", initial.input)
        assertEquals("", initial.tail)
        assertEquals("今日は", initial.activeCandidate)

        val afterRight = initial.pressRight()
        assertEquals("きょうは", afterRight.input)
        assertEquals("", afterRight.tail)
        assertEquals(1, afterRight.selectedCandidateIndex)
        assertEquals("きょうは", afterRight.activeCandidate)
        assertEquals(ConversionCursorRangePreviewAction.NEXT_CANDIDATE, afterRight.lastAction)

        val afterLeft = afterRight.pressLeft()
        assertEquals("きょうは", afterLeft.input)
        assertEquals(0, afterLeft.selectedCandidateIndex)
        assertEquals("今日は", afterLeft.activeCandidate)
        assertEquals(ConversionCursorRangePreviewAction.PREV_CANDIDATE, afterLeft.lastAction)
    }

    @Test
    fun enabledModeResizesRangeAndUpdatesCandidatesAndClampsAtBounds() {
        val s0 = ConversionCursorRangePreviewState.initial(cursorResizeRangeEnabled = true)
        assertFalse(s0.canExtendRight)
        assertTrue(s0.canShrinkLeft)

        val s1 = s0.pressLeft()
        assertEquals("きょう", s1.input)
        assertEquals("は", s1.tail)
        assertEquals("今日", s1.activeCandidate)
        assertEquals(ConversionCursorRangePreviewAction.SHRUNK, s1.lastAction)
        assertTrue(s1.canExtendRight)

        val s2 = s1.pressLeft()
        assertEquals("きょ", s2.input)
        assertEquals("うは", s2.tail)

        val s3 = s2.pressLeft()
        assertEquals("き", s3.input)
        assertEquals("ょうは", s3.tail)
        assertFalse(s3.canShrinkLeft)

        val clampedMin = s3.pressLeft()
        assertEquals("き", clampedMin.input)
        assertEquals("ょうは", clampedMin.tail)
        assertEquals(ConversionCursorRangePreviewAction.CLAMPED_MIN, clampedMin.lastAction)

        val extended = clampedMin.pressRight().pressRight().pressRight()
        assertEquals("きょうは", extended.input)
        assertEquals("", extended.tail)
        assertEquals("今日は", extended.activeCandidate)
        assertEquals(ConversionCursorRangePreviewAction.EXTENDED, extended.lastAction)

        val clampedMax = extended.pressRight()
        assertEquals("きょうは", clampedMax.input)
        assertEquals(ConversionCursorRangePreviewAction.CLAMPED_MAX, clampedMax.lastAction)
    }

    @Test
    fun convertCyclesCurrentRangeAndConfirmPromotesTail() {
        val narrowed = ConversionCursorRangePreviewState.initial(cursorResizeRangeEnabled = true)
            .pressLeft()
        assertEquals("今日", narrowed.activeCandidate)

        val cycled = narrowed.pressConvert()
        assertEquals("京", cycled.activeCandidate)
        assertEquals("きょう", cycled.input)
        assertEquals("は", cycled.tail)
        assertEquals(ConversionCursorRangePreviewAction.CONVERT_CYCLED, cycled.lastAction)

        val confirmedFirst = narrowed.pressConfirm()
        assertEquals("今日", confirmedFirst.committed)
        assertEquals("は", confirmedFirst.input)
        assertEquals("", confirmedFirst.tail)
        assertTrue(confirmedFirst.isHenkan)
        assertEquals(ConversionCursorRangePreviewAction.CONFIRMED_SEGMENT, confirmedFirst.lastAction)

        val confirmedAll = confirmedFirst.pressConfirm()
        assertEquals("今日は", confirmedAll.committed)
        assertEquals("", confirmedAll.input)
        assertFalse(confirmedAll.isHenkan)
        assertEquals(ConversionCursorRangePreviewAction.CONFIRMED_ALL, confirmedAll.lastAction)

        // Pressing left after complete commit restarts cleanly and shrinks
        val restarted = confirmedAll.pressLeft()
        assertEquals("", restarted.committed)
        assertEquals("きょう", restarted.input)
        assertEquals("は", restarted.tail)
        assertTrue(restarted.isHenkan)
    }

    @Test
    fun togglingOptionsResetsOnModeChangeAndPreservesRangeForVisualOptions() {
        val narrowed = ConversionCursorRangePreviewState.initial(cursorResizeRangeEnabled = true)
            .pressLeft()
        assertEquals("今日", narrowed.activeDisplaySegment)

        val keepReading = narrowed.withOptions(
            cursorResizeRangeEnabled = true,
            keepComposingTextOnConversion = true,
            bunsetsuCursorMoveTakesPriority = true,
        )
        assertEquals("きょう", keepReading.input)
        assertEquals("は", keepReading.tail)
        assertEquals("きょう", keepReading.activeDisplaySegment)
        assertTrue(keepReading.bunsetsuCursorMoveTakesPriority)

        val turnedOff = keepReading.withOptions(cursorResizeRangeEnabled = false)
        assertEquals("きょうは", turnedOff.input)
        assertEquals("", turnedOff.tail)
        assertFalse(turnedOff.cursorResizeRangeEnabled)
    }
}
