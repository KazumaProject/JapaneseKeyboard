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

    @Test
    fun editorBoundaryShrinksInsideFinalConvertedSegment() {
        assertEquals(3, resolveLiveConversionEditorBoundary(reading, display, segments, 1))
        assertEquals(3, resolveLiveConversionEditorBoundary(reading, display, segments, 2))
        assertEquals(4, resolveLiveConversionEditorBoundary(reading, display, segments, 3))
        // Offset 4 lands strictly inside the final segment "東京" (input 4..9), so it shrinks
        // into that segment rather than snapping back to reading.length.
        assertEquals(6, resolveLiveConversionEditorBoundary(reading, display, segments, 4))
        assertEquals(9, resolveLiveConversionEditorBoundary(reading, display, segments, 5))

        val single = listOf(CandidateConversionSegment(0, 3, "明日"))
        assertEquals(1, resolveLiveConversionEditorBoundary("あした", "明日", single, 1))
    }

    @Test
    fun editorBoundaryFallsBackWithoutSegmentsUsingCommonAffixesAndProportion() {
        // Common literal prefix preserved exactly.
        assertEquals(2, resolveLiveConversionEditorBoundary("あしたはとうきょう", "あしたは東京", emptyList(), 2))
        assertEquals(4, resolveLiveConversionEditorBoundary("あしたはとうきょう", "あしたは東京", emptyList(), 4))
        assertEquals(6, resolveLiveConversionEditorBoundary("あしたはとうきょう", "あしたは東京", emptyList(), 5))

        // Common literal suffix preserved exactly.
        assertEquals(3, resolveLiveConversionEditorBoundary("あしたはいく", "明日はいく", emptyList(), 2))
        assertEquals(4, resolveLiveConversionEditorBoundary("あしたはいく", "明日はいく", emptyList(), 3))
        assertEquals(1, resolveLiveConversionEditorBoundary("あしたはいく", "明日はいく", emptyList(), 1))

        // Purely converted display without segments still maps monotonically inside the reading.
        val boundaries = (0..display.length).map { offset ->
            resolveLiveConversionEditorBoundary(reading, display, emptyList(), offset)!!
        }
        assertEquals(0, boundaries.first())
        assertEquals(reading.length, boundaries.last())
        for (i in 1 until boundaries.size) {
            assert(boundaries[i] > boundaries[i - 1]) {
                "Expected strictly increasing boundaries, got $boundaries"
            }
        }

        // Single-character reading expanded by prediction collapses cleanly to 0 when swiped inside.
        assertEquals(0, resolveLiveConversionEditorBoundary("あ", "ありがとう", emptyList(), 2))
    }

    @Test
    fun editorBoundarySnapsAwayFromSplitSurrogatePairs() {
        // "😀い" has UTF-16 length 3 with valid character boundaries at 0, 2, 3.
        val emojiReading = "\uD83D\uDE00い"
        val valid = setOf(0, 2, 3)
        val boundary = resolveLiveConversionEditorBoundary(
            reading = emojiReading,
            display = "笑顔",
            segments = emptyList(),
            displayOffset = 1,
            isCharacterBoundary = { it in valid },
        )
        assert(boundary in valid && boundary != emojiReading.length) {
            "Expected valid grapheme boundary < ${emojiReading.length}, got $boundary"
        }
    }
}
