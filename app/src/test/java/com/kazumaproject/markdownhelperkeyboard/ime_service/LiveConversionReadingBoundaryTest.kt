package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveConversionReadingBoundaryTest {
    private val reading = "あしたはとうきょう"
    private val display = "明日は東京"
    private val segments = listOf(
        CandidateConversionSegment(0, 3, "明日"),
        CandidateConversionSegment(3, 4, "は"),
        CandidateConversionSegment(4, 9, "東京"),
    )

    @Test
    fun convertedUnitsUseTheEndOfTheirReading() {
        val boundaries = (0..display.length).map { offset ->
            resolveLiveConversionReadingBoundary(reading, display, segments, offset)
        }
        assertEquals(listOf(0, 3, 3, 4, 9, 9), boundaries)
    }

    @Test
    fun literalUnitsCanBeSplitAtTheCaret() {
        val path = listOf(
            CandidateConversionSegment(0, 3, "明日"),
            CandidateConversionSegment(3, 6, "までは"),
        )
        assertEquals(4, resolveLiveConversionReadingBoundary("あしたまでは", "明日までは", path, 3))
    }

    @Test
    fun incompleteOrMismatchedPathsDoNotMapEvenTheFirstUnit() {
        assertNull(resolveLiveConversionReadingBoundary(reading, display, segments.dropLast(1), 1))
        assertNull(resolveLiveConversionReadingBoundary(reading, display, segments.drop(1), 3))
        assertNull(resolveLiveConversionReadingBoundary(reading, "明日も東京", segments, 1))
    }
}
