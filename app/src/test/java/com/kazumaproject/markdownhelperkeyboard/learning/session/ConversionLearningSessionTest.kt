package com.kazumaproject.markdownhelperkeyboard.learning.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversionLearningSessionTest {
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
