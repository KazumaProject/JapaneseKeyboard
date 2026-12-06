package com.kazumaproject.markdownhelperkeyboard.converter.glide

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RomajiGlideSegmentTrackerTest {
    @Test
    fun multiSwipeRenbunsetsuDeletesTrailingSegmentPerBackspaceTap() {
        val tracker = RomajiGlideSegmentTracker()
        tracker.recordAppendedSegment(0, "きょうは", listOf("きゅうは"))
        tracker.recordAppendedSegment(4, "てんき", listOf("でんき"))

        val firstPop = tracker.popTrailingSegmentIfMatches("きょうはてんき")
        assertEquals("てんき", firstPop?.text)

        val secondPop = tracker.popTrailingSegmentIfMatches("きょうは")
        assertEquals("きょうは", secondPop?.text)

        assertNull(tracker.popTrailingSegmentIfMatches(""))
    }

    @Test
    fun tappedCharAfterGlideDeletesSingleCharBeforePoppingGlidedSegment() {
        val tracker = RomajiGlideSegmentTracker()
        tracker.recordAppendedSegment(0, "ありがとう")

        // User tapped 'ね' after glided 'ありがとう'
        assertNull(tracker.popTrailingSegmentIfMatches("ありがとうね"))

        // After normal 1-char backspace removes 'ね', next backspace deletes entire glided word
        val popped = tracker.popTrailingSegmentIfMatches("ありがとう")
        assertEquals("ありがとう", popped?.text)
    }

    @Test
    fun singleCharGlidedSegmentFallsBackToNormalSingleCharDelete() {
        val tracker = RomajiGlideSegmentTracker()
        tracker.recordAppendedSegment(0, "は")
        assertNull(tracker.popTrailingSegmentIfMatches("は"))
    }

    @Test
    fun dualHitEnglishCandidatesAreInjectedNearTopAndDeduplicated() {
        val tracker = RomajiGlideSegmentTracker()
        tracker.recordAppendedSegment(
            prefixLength = 0,
            text = "まけ",
            alternatives = listOf("まき"),
            englishAlternatives = listOf("make"),
        )
        val base = listOf(
            Candidate("負け", 1, 2u, 100),
            Candidate("まけ", 2, 2u, 200),
            Candidate("マケ", 3, 2u, 300),
            Candidate("make", 31, 2u, 29001),
            Candidate("Make", 31, 2u, 29003),
        )

        val merged = tracker.injectDualHitEnglishCandidates("まけ", base)
        assertEquals(listOf("負け", "まけ", "make", "Make", "マケ"), merged.map { it.string })
        assertEquals(2, merged[2].length.toInt())
        assertEquals(2, merged[3].length.toInt())
    }
}
