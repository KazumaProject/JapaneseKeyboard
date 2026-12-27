package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveCandidateContinuityTest {
    private val previous = "きのうのよる"
    private val reading = previous + "おそくまで"
    private val prefix = CandidateConversionSegment(0, 6, "昨日の夜")
    private val suffix = listOf(
        CandidateConversionSegment(6, 9, "遅く"),
        CandidateConversionSegment(9, 11, "まで"),
    )
    private val top = Candidate(
        "機能の夜遅くまで", 1, reading.length.toUByte(), 100,
        conversionSegments = listOf(
            CandidateConversionSegment(0, 3, "機能"),
            CandidateConversionSegment(3, 4, "の"),
            CandidateConversionSegment(4, 6, "夜"),
        ) + suffix,
    )
    private val matching = Candidate(
        "昨日の夜遅くまで", 1, reading.length.toUByte(), 200,
        conversionSegments = listOf(prefix) + suffix,
    )

    @Test
    fun shortReadingsKeepAnAlreadyConvertedWordWhenTheNextNodeStarts() {
        val oldPath = listOf(CandidateConversionSegment(0, 3, "昨日"))
        val converted = Candidate("昨日", 1, 3u, 100, conversionSegments = oldPath)
        val next = Candidate("機能の", 1, 4u, 100, conversionSegments = top.conversionSegments.take(2))
        val kept = continuingLiveCandidate("きのうの", listOf(next), "きのう", converted.string, oldPath, converted)
        assertEquals("昨日の", kept?.commitText)
    }

    @Test
    fun pendingRomajiAndKanaUseOneConvertedBaseAndMapBackToTheReading() {
        val path = listOf(prefix, CandidateConversionSegment(6, 8, "遅"))
        val candidate = Candidate("昨日の夜遅", 1, 8u, 100, conversionSegments = path)
        val old = LiveConversionDisplay(previous + "おそ", candidate.string, path, candidate)
        val partial = requireNotNull(old.withPendingReading(old.reading + "k"))
        assertEquals("昨日の夜遅k", partial.text)
        val kana = requireNotNull(partial.withPendingReading(old.reading + "く"))
        assertEquals("昨日の夜遅く", kana.text)
        assertEquals(old, kana.converted)
        assertEquals(8, resolveLiveConversionReadingBoundary(kana.reading, kana.text, kana.segments, 5))
        assertEquals(9, resolveLiveConversionReadingBoundary(kana.reading, kana.text, kana.segments, 6))
        assertNull(kana.withPendingReading(previous))
        assertNull(kana.withPendingReading("きのうのおそく"))
    }

    @Test
    fun skippedKeystrokesCanLeaveThePreviousEndAsTheOnlyCommonBoundary() {
        for (path in listOf(listOf(prefix), emptyList())) {
            val retained = continuingLiveCandidate(reading, listOf(top, matching), previous, prefix.output, path)
            assertEquals(matching, retained)
        }
    }

    @Test
    fun prunedAlternativeCanBeReconstructedOnlyFromExactNodes() {
        val path = listOf(prefix, suffix.first())
        val old = Candidate("昨日の夜遅く", 1, 9u, 100, conversionSegments = path)
        fun retain(candidate: Candidate) = continuingLiveCandidate(
            reading, listOf(candidate), previous + "おそく", old.string, path, old,
        )
        val result = requireNotNull(retain(top))
        assertEquals(matching.string, result.commitText)
        assertEquals(matching.conversionSegments, result.conversionSegments)
        assertEquals(listOf(result, top), listOf(top).withLiveCandidateFirst(result))
        assertNull(retain(top.copy(correctionMask = ConversionCorrection.OMISSION)))
        assertNull(retain(top.copy(isManualLearnedScore = true)))
        assertNull(retain(top.copy(conversionSegments = top.conversionSegments.drop(1))))
    }

    @Test
    fun predictionCanSupplyOnlyTheNewEndingEvenWhenTheOldSpellingWasPruned() {
        val old = "からいえにかえり"
        val path = listOf(
            CandidateConversionSegment(0, 2, "から"),
            CandidateConversionSegment(2, 4, "言え"),
            CandidateConversionSegment(4, 5, "に"),
            CandidateConversionSegment(5, 8, "帰り"),
        )
        val previous = Candidate("から言えに帰り", 1, 8u, 100, conversionSegments = path)
        val otherPath = path.toMutableList().apply { set(1, CandidateConversionSegment(2, 4, "家")) }
        val prediction = Candidate(
            "から家に帰ります", 1, 9u, 100, correctionMask = ConversionCorrection.TAIL_PREDICTION,
            conversionSegments = otherPath + CandidateConversionSegment(8, 9, "ます"),
        )
        val retained = requireNotNull(continuingLiveCandidate(
            old + "ま", listOf(prediction), old, previous.string, path, previous,
        ))
        assertEquals("から言えに帰ります", retained.commitText)
        assertEquals(ConversionCorrection.TAIL_PREDICTION, retained.correctionMask)
        val completed = Candidate(
            prediction.string, 1, 10u, 100,
            conversionSegments = otherPath + CandidateConversionSegment(8, 10, "ます"),
        )
        val result = requireNotNull(continuingLiveCandidate(
            old + "ます", listOf(completed), old + "ま", retained.string, retained.conversionSegments, retained,
        ))
        assertEquals(retained.commitText, result.commitText)
        assertEquals(ConversionCorrection.NONE, result.correctionMask)
        assertEquals(10, result.conversionSegments.last().inputEnd)
    }

    @Test
    fun addingDakutenKeepsTheChangedKanaOpen() {
        val old = "きのうのよるおそくまて"
        val path = listOf(prefix, suffix.first(), CandidateConversionSegment(9, 11, "まて"))
        val displayed = Candidate("昨日の夜遅くまて", 1, 11u, 100, conversionSegments = path)
        assertNull(continuingLiveCandidate(reading, listOf(matching), old, displayed.string, path, displayed))
    }

    @Test
    fun newWordSpanningThePreviousEndCanStillConvert() {
        val oldPath = top.conversionSegments.take(2)
        assertNull(continuingLiveCandidate(
            previous, listOf(Candidate(prefix.output, 1, 6u, 100, conversionSegments = listOf(prefix))),
            "きのうの", "機能の", oldPath, Candidate("機能の", 1, 4u, 100, conversionSegments = oldPath),
        ))
    }
}
