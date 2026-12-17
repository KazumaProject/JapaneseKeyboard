package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.reverse.EstimatedReadingResult
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCandidateCoordinatorTest {

    @Test
    fun protectsPrimaryTranscriptMergesNBestAndConvertedCandidatesWithNormalizedLengths() {
        val surface = "科学を学ぶ" // length = 5
        val reading = "かがくをまなぶ" // length = 7
        val converted = listOf(
            Candidate(string = "科学を学ぶ", type = 1, length = 7u, score = 1000, fullLength = 7),
            Candidate(string = "化学を学ぶ", type = 1, length = 7u, score = 1100, fullLength = 7),
            // Partial prefix fragment (length 3 < 7) must be skipped
            Candidate(string = "科学", type = 5, length = 3u, score = 900, fullLength = 3),
            Candidate(string = "価額を学ぶ", type = 1, length = 7u, score = 1200, fullLength = 7),
        )

        val merged = VoiceCandidateCoordinator.buildCandidates(
            primarySurface = surface,
            nBestSurfaces = listOf("科学を学ぶ", "課額を学ぶ"),
            estimatedReadingResult = EstimatedReadingResult(
                reading = reading,
                containsEstimatedKanji = true,
                hadUnknownKanji = false,
            ),
            convertedFromReading = converted,
        )

        assertEquals(
            listOf("科学を学ぶ", "課額を学ぶ", "化学を学ぶ", "価額を学ぶ", "かがくをまなぶ"),
            merged.map { it.string },
        )
        for (cand in merged) {
            assertEquals(surface.length, cand.effectiveLength)
            assertEquals(surface.length.toUByte(), cand.length)
            assertEquals(reading, cand.yomi)
        }
    }

    @Test
    fun respectsMaxCandidatesAndHandlesEmptySurface() {
        assertEquals(emptyList<Candidate>(), VoiceCandidateCoordinator.buildCandidates("", listOf("a")))
        val capped = VoiceCandidateCoordinator.buildCandidates(
            primarySurface = "一番",
            nBestSurfaces = listOf("一番", "1番", "一晩", "市場"),
            maxCandidates = 3,
        )
        assertEquals(listOf("一番", "1番", "一晩"), capped.map { it.string })
    }

    @Test
    fun prioritizesExactLengthHomophonesOverLongerPrefixPredictions() {
        val surface = "漢字"
        val reading = "かんじ" // length 3
        val converted = listOf(
            Candidate(string = "漢字", type = 1, length = 3u, score = 100, fullLength = 3),
            Candidate(string = "感じる", type = 5, length = 4u, score = 110, fullLength = 4),
            Candidate(string = "漢字検定", type = 5, length = 7u, score = 120, fullLength = 7),
            Candidate(string = "感じ", type = 1, length = 3u, score = 130, fullLength = 3),
            Candidate(string = "幹事", type = 1, length = 3u, score = 140, fullLength = 3),
            Candidate(string = "監事", type = 1, length = 3u, score = 150, fullLength = 3),
            Candidate(string = "カンジ", type = 3, length = 3u, score = 160, fullLength = 3),
        )

        val merged = VoiceCandidateCoordinator.buildCandidates(
            primarySurface = surface,
            nBestSurfaces = listOf(surface),
            estimatedReadingResult = EstimatedReadingResult(
                reading = reading,
                containsEstimatedKanji = true,
                hadUnknownKanji = false,
            ),
            convertedFromReading = converted,
        )

        assertEquals(
            listOf("漢字", "感じ", "幹事", "監事", "カンジ", "かんじ"),
            merged.map { it.string },
        )
    }

    @Test
    fun fallsBackToLongerCompletionsOnlyWhenExactCandidatesAreSparse() {
        val surface = "稀語"
        val reading = "まれご"
        val converted = listOf(
            Candidate(string = "稀語", type = 1, length = 3u, score = 100, fullLength = 3),
            Candidate(string = "稀語辞典", type = 5, length = 6u, score = 110, fullLength = 6),
        )

        val merged = VoiceCandidateCoordinator.buildCandidates(
            primarySurface = surface,
            nBestSurfaces = listOf(surface),
            estimatedReadingResult = EstimatedReadingResult(
                reading = reading,
                containsEstimatedKanji = true,
                hadUnknownKanji = false,
            ),
            convertedFromReading = converted,
        )

        assertEquals(
            listOf("稀語", "まれご", "稀語辞典"),
            merged.map { it.string },
        )
    }
}
