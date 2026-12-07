package com.kazumaproject.markdownhelperkeyboard.learning

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateDisplayMerger
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidateFusion
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidatePoolBuilder
import com.kazumaproject.markdownhelperkeyboard.learning.session.ConversionLearningSession
import com.kazumaproject.markdownhelperkeyboard.learning.session.LearnedCandidateRejectionDetector
import com.kazumaproject.markdownhelperkeyboard.learning.session.LearningFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GboardStyleLearningRefinementsTest {

    @Test
    fun rejectionDetectorFindsSkippedTopLearnedCandidateAndProtectsUserDict() {
        val learnedTop = Candidate("校正", CANDIDATE_TYPE_LEARNED_DICTIONARY, 4u, 1500, yomi = "こうせい")
        val selected = Candidate("構成", CANDIDATE_TYPE_CONVERSION, 4u, 2200, yomi = "こうせい")

        assertEquals(
            "こうせい" to "校正",
            LearnedCandidateRejectionDetector.findSkippedTopLearnedCandidate(
                reading = "こうせい",
                selectedOutput = "構成",
                selectedIndex = 1,
                displayedCandidates = listOf(learnedTop, selected),
            ),
        )

        // Selecting rank #1 itself never triggers rejection
        assertNull(
            LearnedCandidateRejectionDetector.findSkippedTopLearnedCandidate(
                reading = "こうせい",
                selectedOutput = "校正",
                selectedIndex = 0,
                displayedCandidates = listOf(learnedTop, selected),
            ),
        )

        // User dictionary top candidate is never demoted
        val userDictTop = Candidate(
            string = "校正",
            type = CANDIDATE_TYPE_USER_DICTIONARY,
            length = 4u,
            score = 1000,
            yomi = "こうせい",
            dictionaryOrigins = setOf(
                CandidateDictionaryOrigin.USER_DICTIONARY,
                CandidateDictionaryOrigin.LEARNED_DICTIONARY,
            ),
        )
        assertNull(
            LearnedCandidateRejectionDetector.findSkippedTopLearnedCandidate(
                reading = "こうせい",
                selectedOutput = "構成",
                selectedIndex = 1,
                displayedCandidates = listOf(userDictTop, selected),
            ),
        )

        // Prefix prediction at top-1 with a different reading length is ignored
        val prefixTop = Candidate("構成案", CANDIDATE_TYPE_LEARNED_DICTIONARY, 6u, 1200, yomi = "こうせいあん")
        assertNull(
            LearnedCandidateRejectionDetector.findSkippedTopLearnedCandidate(
                reading = "こうせい",
                selectedOutput = "構成",
                selectedIndex = 1,
                displayedCandidates = listOf(prefixTop, selected),
            ),
        )
    }

    @Test
    fun nazunaFusionUnpinsLearnedExactInContextUnderMediumWhileKeepingUserDictPinned() {
        val learnedBridge = Candidate("橋", CANDIDATE_TYPE_LEARNED_DICTIONARY, 2u, 2200, yomi = "はし")
        val contextChopsticks = Candidate("箸", CANDIDATE_TYPE_CONVERSION, 2u, 2800, yomi = "はし")

        // Under HIGH, learned exact stays pinned even when context strongly prefers "箸"
        val highPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "はし",
            layerACandidates = listOf(learnedBridge, contextChopsticks),
            learningStrength = LearningStrength.HIGH,
            hasExternalContext = true,
        )
        assertTrue(highPool.first { it.surface == "橋" }.isUserOrLearnedExact)
        val highFused = JointCandidateFusion.fuseAndRank(
            candidates = highPool,
            lmScores = floatArrayOf(-8.0f, -1.0f),
            hasExternalContext = true,
            rawInputLength = 2,
            learningStrength = LearningStrength.HIGH,
        )!!
        assertEquals("橋", highFused.first().input.surface)

        // Under MEDIUM with external context, learned exact is unpinned so Nazuna can pick "箸"
        val mediumCtxPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "はし",
            layerACandidates = listOf(learnedBridge, contextChopsticks),
            learningStrength = LearningStrength.MEDIUM,
            hasExternalContext = true,
        )
        assertFalse(mediumCtxPool.first { it.surface == "橋" }.isUserOrLearnedExact)
        assertTrue(mediumCtxPool.first { it.surface == "橋" }.isLearnedExactOnly)
        val mediumCtxFused = JointCandidateFusion.fuseAndRank(
            candidates = mediumCtxPool,
            lmScores = floatArrayOf(-8.0f, -1.0f),
            hasExternalContext = true,
            rawInputLength = 2,
            learningStrength = LearningStrength.MEDIUM,
        )!!
        assertEquals("箸", mediumCtxFused.first().input.surface)

        // Under MEDIUM with NO external context, established learned exact stays pinned
        val mediumNoCtxPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "はし",
            layerACandidates = listOf(learnedBridge, contextChopsticks),
            learningStrength = LearningStrength.MEDIUM,
            hasExternalContext = false,
        )
        assertTrue(mediumNoCtxPool.first { it.surface == "橋" }.isUserOrLearnedExact)

        // User dictionary exact candidate ALWAYS remains pinned even with external context
        val userDictCandidate = Candidate("橋", CANDIDATE_TYPE_USER_DICTIONARY, 2u, 2200, yomi = "はし")
        val userPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "はし",
            layerACandidates = listOf(userDictCandidate, contextChopsticks),
            learningStrength = LearningStrength.LOW,
            hasExternalContext = true,
        )
        assertTrue(userPool.first { it.surface == "橋" }.isUserOrLearnedExact)
        assertFalse(userPool.first { it.surface == "橋" }.isLearnedExactOnly)
        val userFused = JointCandidateFusion.fuseAndRank(
            candidates = userPool,
            lmScores = floatArrayOf(-8.0f, -1.0f),
            hasExternalContext = true,
            rawInputLength = 2,
            learningStrength = LearningStrength.LOW,
        )!!
        assertEquals("橋", userFused.first().input.surface)
    }

    @Test
    fun unconfirmedAllHiraganaAutoLearningIsSuppressedInMediumAndLowButAllowedWhenExplicit() {
        fun runSession(explicitlySelected: Boolean, strength: LearningStrength) =
            ConversionLearningSession().run {
                beginIfNeeded("きょう")
                record(
                    LearningFragment(
                        reading = "きょう",
                        output = "きょう",
                        candidateScore = 3000,
                        candidateIndex = 0,
                        explicitlySelected = explicitlySelected,
                    )
                )
                finish(learnFirstCandidate = true, learningStrength = strength)
            }

        assertTrue(runSession(explicitlySelected = false, strength = LearningStrength.HIGH).isNotEmpty())
        assertTrue(runSession(explicitlySelected = false, strength = LearningStrength.MEDIUM).isEmpty())
        assertTrue(runSession(explicitlySelected = false, strength = LearningStrength.LOW).isEmpty())
        assertEquals(
            listOf("きょう"),
            runSession(explicitlySelected = true, strength = LearningStrength.MEDIUM).map { it.out },
        )
    }

    @Test
    fun phraseNoiseTrimmingTightensSegmentLimitAndSkipsPunctuationPhrasesInMediumAndLow() {
        // 4 segments: recorded as phrase on HIGH, segments-only on MEDIUM
        fun runFourSegments(strength: LearningStrength) = ConversionLearningSession().run {
            beginIfNeeded("きょうはいいてんき")
            record(LearningFragment("きょう", "今日", 3000, candidateIndex = 1))
            record(LearningFragment("は", "は", 3000, candidateIndex = 0))
            record(LearningFragment("いい", "良い", 3000, candidateIndex = 1))
            record(LearningFragment("てんき", "天気", 3000, candidateIndex = 1))
            finish(learnFirstCandidate = true, learningStrength = strength)
        }
        assertTrue(runFourSegments(LearningStrength.HIGH).any { it.isPhrase })
        val mediumFour = runFourSegments(LearningStrength.MEDIUM)
        assertFalse(mediumFour.any { it.isPhrase })
        assertTrue(mediumFour.any { it.out == "今日" && !it.isPhrase })
        assertTrue(mediumFour.any { it.out == "天気" && !it.isPhrase })

        // Punctuation-bridged multi-segment phrase: skipped as phrase on MEDIUM, kept on HIGH
        fun runPunctuated(strength: LearningStrength) = ConversionLearningSession().run {
            beginIfNeeded("こんにちは、すみれ")
            record(LearningFragment("こんにちは、", "こんにちは、", 3000, candidateIndex = 1))
            record(LearningFragment("すみれ", "スミレ", 3000, candidateIndex = 1))
            finish(learnFirstCandidate = true, learningStrength = strength)
        }
        assertTrue(runPunctuated(LearningStrength.HIGH).any { it.isPhrase })
        assertFalse(runPunctuated(LearningStrength.MEDIUM).any { it.isPhrase })

        // Clean 2-segment phrase is still learned on MEDIUM
        val cleanPhrase = ConversionLearningSession().run {
            beginIfNeeded("よろしくおねがい")
            record(LearningFragment("よろしく", "よろしく", 3000, candidateIndex = 1))
            record(LearningFragment("おねがい", "お願い", 3000, candidateIndex = 1))
            finish(learnFirstCandidate = true, learningStrength = LearningStrength.MEDIUM)
        }
        assertTrue(cleanPhrase.any { it.isPhrase && it.out == "よろしくお願い" })
    }

    @Test
    fun manualScoredExactLearnedCandidateStaysPinnedInNazunaUnderLowAndMedium() {
        val manualEmblem = Candidate(
            string = "徽章",
            type = CANDIDATE_TYPE_LEARNED_DICTIONARY,
            length = 4u,
            score = 1500,
            yomi = "きしょう",
            isManualLearnedScore = true,
        )
        val weather = Candidate("気象", CANDIDATE_TYPE_CONVERSION, 4u, 2200, yomi = "きしょう")

        for (strength in listOf(LearningStrength.LOW, LearningStrength.MEDIUM)) {
            val pool = JointCandidatePoolBuilder.buildPool(
                rawInput = "きしょう",
                layerACandidates = listOf(manualEmblem, weather),
                learningStrength = strength,
                hasExternalContext = true,
            )
            val emblemInput = pool.first { it.surface == "徽章" }
            assertTrue("Manual-scored learned exact must stay pinned under $strength", emblemInput.isUserOrLearnedExact)
            assertFalse("Manual-scored learned exact must not be treated as auto-learned-only", emblemInput.isLearnedExactOnly)

            val fused = JointCandidateFusion.fuseAndRank(
                candidates = pool,
                lmScores = floatArrayOf(-9.0f, -1.0f),
                hasExternalContext = true,
                rawInputLength = 4,
                learningStrength = strength,
            )!!
            assertEquals("徽章", fused.first().input.surface)
        }

        // Manual-scored learned candidate must also not be implicitly demoted on skip.
        assertNull(
            LearnedCandidateRejectionDetector.findSkippedTopLearnedCandidate(
                reading = "きしょう",
                selectedOutput = "気象",
                selectedIndex = 1,
                displayedCandidates = listOf(manualEmblem, weather),
            ),
        )
    }

    @Test
    fun multiSegmentUnconfirmedHiraganaIdentityIsNotLearnedAsConcatenatedPhrase() {
        fun runMultiSegmentHiragana(strength: LearningStrength, explicitlySelected: Boolean = false) =
            ConversionLearningSession().run {
                beginIfNeeded("かさです")
                record(
                    LearningFragment(
                        reading = "かさ",
                        output = "かさ",
                        candidateScore = 3000,
                        candidateIndex = 0,
                        explicitlySelected = explicitlySelected,
                    ),
                )
                record(
                    LearningFragment(
                        reading = "です",
                        output = "です",
                        candidateScore = 3000,
                        candidateIndex = 0,
                        explicitlySelected = false,
                    ),
                )
                finish(learnFirstCandidate = true, learningStrength = strength)
            }

        assertTrue(runMultiSegmentHiragana(LearningStrength.MEDIUM).isEmpty())
        assertTrue(runMultiSegmentHiragana(LearningStrength.LOW).isEmpty())
        assertTrue(runMultiSegmentHiragana(LearningStrength.HIGH).any { it.input == "かさです" && it.out == "かさです" })
        assertTrue(
            runMultiSegmentHiragana(LearningStrength.MEDIUM, explicitlySelected = true)
                .any { it.input == "かさです" && it.out == "かさです" },
        )
    }

    @Test
    fun manualScoreOnDifferentReadingDoesNotPinSameSurfaceInNazuna() {
        val nipponKata = Candidate("ニッポン", CANDIDATE_TYPE_CONVERSION, 4u, 2200, yomi = "にっぽん")
        val japanNormal = Candidate("日本", CANDIDATE_TYPE_CONVERSION, 4u, 2400, yomi = "にっぽん")
        val japanManualOtherReading = Candidate(
            string = "日本",
            type = CANDIDATE_TYPE_LEARNED_DICTIONARY,
            length = 6u,
            score = 500,
            yomi = "にっぽんこく",
            isManualLearnedScore = true,
        )

        val merged = CandidateDisplayMerger.merge(listOf(nipponKata, japanNormal, japanManualOtherReading))
        val mergedJapan = merged.first { it.string == "日本" }
        assertFalse(mergedJapan.isManualLearnedScore)

        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = "にっぽん",
            layerACandidates = merged,
            learningStrength = LearningStrength.LOW,
            hasExternalContext = true,
        )
        assertFalse(pool.first { it.surface == "日本" }.isUserOrLearnedExact)
        val fused = JointCandidateFusion.fuseAndRank(
            candidates = pool,
            lmScores = floatArrayOf(-2.0f, -5.0f),
            hasExternalContext = true,
            rawInputLength = 4,
            learningStrength = LearningStrength.LOW,
        )!!
        assertEquals("ニッポン", fused.first().input.surface)
    }
}
