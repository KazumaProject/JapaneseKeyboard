package com.kazumaproject.markdownhelperkeyboard.learning.session

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversionLearningSessionTest {
    private val prediction = Candidate(
        "行きます", CANDIDATE_TYPE_CONVERSION, 3u, 3000, yomi = "いきます",
        correctionMask = ConversionCorrection.TAIL_PREDICTION, fullLength = 3,
    )

    private fun selected(candidate: Candidate, explicit: Boolean = true) =
        LearningFragment.fromCandidate("いきま", candidate.commitText, candidate, 0, explicit)

    @Test
    fun tailPredictionLearnsCompletedReadingWithoutChangingConsumptionOrFirstCandidatePolicy() {
        for (explicit in listOf(true, false)) {
            val session = ConversionLearningSession()
            session.beginIfNeeded("いきま")
            session.record(selected(prediction, explicit))
            val result = session.finishWithContext(learnFirstCandidate = !explicit)!!
            assertEquals("いきます", result.originalReading)
            assertEquals("いきます", result.entries.single().input)
            assertEquals(listOf("いきます" to "行きます"), result.segmentPairs)
            assertEquals(if (explicit) 1 else 0, result.entries.single().explicitCount)
            assertEquals(3, prediction.effectiveLength)
        }
        val session = ConversionLearningSession()
        session.beginIfNeeded("いきま")
        session.record(selected(prediction, explicit = false))
        assertTrue(session.finish(learnFirstCandidate = false).isEmpty())
    }

    @Test
    fun tailCompletionExpandsThePhraseEvenIfTheFirstSegmentWasAlreadyRecorded() {
        val session = ConversionLearningSession()
        session.beginIfNeeded("みせにいきま")
        session.record(fragment("みせに", "店に", index = 1))
        session.record(selected(prediction))
        val result = session.finishWithContext(learnFirstCandidate = false)!!
        assertEquals("みせにいきます", result.originalReading)
        assertEquals("みせにいきます", result.entries.single { it.isPhrase }.input)
        assertEquals("いきます" to "行きます", result.segmentPairs.last())
        assertFalse(result.entries.any { it.input.endsWith("いきま") })
    }

    @Test
    fun invalidTailReadingIsABoundaryAndDoesNotDiscardPreviousLearning() {
        for (candidate in listOf(
            prediction.copy(yomi = null), prediction.copy(yomi = "いきま"),
            prediction.copy(yomi = "かきます"), prediction.copy(fullLength = 2),
        )) {
            val session = ConversionLearningSession()
            session.beginIfNeeded("みせにいきま")
            session.record(fragment("みせに", "店に", index = 1))
            session.record(selected(candidate))
            val result = session.finishWithContext(learnFirstCandidate = false)!!
            assertEquals("みせに", result.entries.single().input)
            assertEquals(listOf("みせに" to "店に", null), result.segmentPairs)
            assertFalse(result.canLearnPhraseContext)
        }
        val ordinary = prediction.copy(correctionMask = ConversionCorrection.JAPANESE_FLICK)
        assertEquals("いきま", selected(ordinary).reading)
    }

    @Test
    fun separatedConversionLearnsSegmentsAndCompletePhraseWithoutIntermediateCumulatives() {
        val session = ConversionLearningSession()
        session.beginIfNeeded("しうんすみか")
        session.record(fragment("しうん", "紫雲", index = 2))
        session.record(fragment("すみ", "清", index = 1))
        session.record(fragment("か", "夏", index = 3))

        val entries = session.finish(learnFirstCandidate = false, timestamp = 123L)

        assertTrue(entries.any { it.input == "しうん" && it.out == "紫雲" && !it.isPhrase })
        assertTrue(entries.any { it.input == "すみ" && it.out == "清" && !it.isPhrase })
        assertTrue(entries.any { it.input == "か" && it.out == "夏" && !it.isPhrase })
        assertFalse(entries.any { it.input == "しうんすみ" && it.out == "紫雲清" })
        assertTrue(
            entries.any {
                it.input == "しうんすみか" && it.out == "紫雲清夏" && it.isPhrase
            }
        )
    }

    @Test
    fun longMultiSegmentSentenceSkipsCompletePhraseButKeepsIndividualSegments() {
        val session = ConversionLearningSession()
        session.beginIfNeeded("きょうはいいてんきなのでさんぽにいきます")
        session.record(fragment("きょうは", "今日は", index = 1))
        session.record(fragment("いい", "良い", index = 1))
        session.record(fragment("てんき", "天気", index = 0))
        session.record(fragment("なので", "なので", index = 0))
        session.record(fragment("さんぽにいきます", "散歩に行きます", index = 1))

        val entries = session.finish(learnFirstCandidate = false)

        assertTrue(entries.any { it.input == "きょうは" && it.out == "今日は" && !it.isPhrase })
        assertTrue(entries.any { it.input == "いい" && it.out == "良い" && !it.isPhrase })
        assertTrue(entries.any { it.input == "さんぽにいきます" && it.out == "散歩に行きます" && !it.isPhrase })
        assertFalse(entries.any { it.isPhrase })
    }

    @Test
    fun unselectedSingleCharIdentityIsSkippedWhenLearningFirstCandidate() {
        val session = ConversionLearningSession()
        session.beginIfNeeded("あ")
        session.record(fragment("あ", "あ", index = 0))

        val entries = session.finish(learnFirstCandidate = true)

        assertTrue(entries.isEmpty())
    }

    @Test
    fun firstCandidatesFollowDedicatedPreference() {
        fun finished(learnFirst: Boolean): List<com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity> {
            val session = ConversionLearningSession()
            session.beginIfNeeded("しうんすみか")
            session.record(fragment("しうん", "紫雲", index = 0))
            session.record(fragment("すみか", "清夏", index = 0))
            return session.finish(learnFirstCandidate = learnFirst)
        }

        assertTrue(finished(learnFirst = false).isEmpty())
        assertEquals("紫雲清夏", finished(learnFirst = true).single { it.isPhrase }.out)
    }

    private fun fragment(reading: String, output: String, index: Int) = LearningFragment(
        reading = reading,
        output = output,
        candidateScore = 40_000,
        candidateIndex = index,
    )
}
