package com.kazumaproject.markdownhelperkeyboard.learning

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_EMOJI
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_EMOTICON
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_FULL_WIDTH_SYMBOL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_HALF_WIDTH_SYMBOL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_SYMBOL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.learning.session.ConversionLearningSession
import com.kazumaproject.markdownhelperkeyboard.learning.session.LearningFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpecialCandidateLearningTest {
    private val examples = listOf(
        LearningFragment("ほし", "★", 3000, 1, candidateType = CANDIDATE_TYPE_SYMBOL),
        LearningFragment("えがお", "😀", 3000, 1, candidateType = CANDIDATE_TYPE_EMOJI),
        LearningFragment("かお", "(^^)", 3000, 1, candidateType = CANDIDATE_TYPE_EMOTICON),
    )
    private val today = LearningFragment("きょう", "今日", 3000, 1)

    private fun complete(
        policy: LearningEligibilityPolicy,
        vararg fragments: LearningFragment,
        strength: LearningStrength = LearningStrength.HIGH,
        typed: String = fragments.joinToString("") { it.reading },
    ) = ConversionLearningSession().run {
        beginIfNeeded(typed)
        fragments.forEach(::record)
        finishWithContext(learnFirstCandidate = false, learningStrength = strength, policy = policy)
    }

    @Test
    fun independentModesApplyToExactAndReselectedCandidates() {
        for (fragment in examples) {
            val kind = SpecialCandidateKind.fromType(fragment.candidateType)!!
            val policy = LearningEligibilityPolicy(false, mapOf(kind to LearningMode.STANDALONE))
            for (other in examples) {
                val expected = if (other == fragment) LearningMode.STANDALONE else LearningMode.OFF
                assertEquals(expected, policy.mode(other.reading, other.output, other.candidateType))
                assertEquals(expected, policy.mode(other.reading, other.output))
            }
            assertNull(complete(policy, fragment, strength = LearningStrength.OFF))
            assertNull(complete(policy, fragment.copy(candidateIndex = 0)))
            val tapped = fragment.copy(candidateIndex = 0, explicitlySelected = true)
            assertEquals(fragment.output, complete(policy, tapped)!!.entries.single().out)
        }
    }

    @Test
    fun standaloneCreatesABoundaryOnBothSidesWithoutDroppingNeighbors() {
        val end = LearningFragment("です", "です", 3000, 1)
        for (fragment in examples) {
            val kind = SpecialCandidateKind.fromType(fragment.candidateType)!!
            for (mode in LearningMode.entries) {
                val policy = LearningEligibilityPolicy(modes = mapOf(kind to mode))
                val result = complete(policy, today, fragment, end)!!
                assertEquals(mode != LearningMode.OFF, result.entries.any { it.out == fragment.output })
                assertEquals(mode == LearningMode.CONTEXT, result.entries.any { it.isPhrase })
                assertEquals(mode == LearningMode.CONTEXT, result.canLearnPhraseContext)
                assertEquals(mode == LearningMode.CONTEXT, result.segmentPairs[1] != null)
                assertEquals("今日", result.segmentPairs.first()!!.second)
                assertEquals("です", result.segmentPairs.last()!!.second)
                if (mode == LearningMode.STANDALONE) {
                    assertNull(complete(policy, fragment, today)!!.segmentPairs.first())
                    assertNull(complete(policy, today, fragment)!!.segmentPairs.last())
                }
            }
        }
    }

    @Test
    fun completionsUseTheFullReadingForBothTheSegmentAndThePhrase() {
        val star = examples.first()
        val candidate = Candidate("★", CANDIDATE_TYPE_SYMBOL, 2u, 3000, yomi = "ほし")
        assertEquals("ほし", candidate.learningReading("ほ"))
        assertEquals("ほし", candidate.copy(yomi = null).learningReading("ほし"))
        assertNull(candidate.copy(yomi = null).learningReading("ほ"))
        assertNull(candidate.learningReading("あ"))
        assertNull(candidate.learningReading("あい"))
        assertNull(candidate.learningReading(""))
        val policy = LearningEligibilityPolicy(modes = mapOf(SpecialCandidateKind.SYMBOL to LearningMode.CONTEXT))
        val result = complete(policy, today, star, typed = "きょうほ")!!
        assertEquals("きょうほし", result.entries.single { it.isPhrase }.input)
        assertFalse(result.entries.any { it.input == "きょうほ" || it.input == "ほ" })
        assertFalse(complete(policy.copy(allowMixed = false), today, star)!!.entries.any { it.isPhrase })
    }

    @Test
    fun changingToStandaloneDoesNotReinforceEarlierMixedPhrases() {
        for (fragment in examples) {
            val kind = SpecialCandidateKind.fromType(fragment.candidateType)!!
            for (mode in LearningMode.entries) {
                val policy = LearningEligibilityPolicy(modes = mapOf(kind to mode))
                val phrase = policy.mode("よみ", "今日" + fragment.output, CANDIDATE_TYPE_LEARNED_DICTIONARY)
                assertEquals(mode == LearningMode.CONTEXT, phrase == LearningMode.CONTEXT)
            }
        }
    }

    @Test
    fun learnedSymbolsUseDictionaryReadingsToDistinguishOrdinaryWordsAndEmoji() {
        val learned = CANDIDATE_TYPE_LEARNED_DICTIONARY
        val readings = mapOf("火" to setOf("ひへん"), "°C" to setOf("せっし"), "©" to setOf("ちょさくけん"))
        for (mode in LearningMode.entries) {
            val policy = LearningEligibilityPolicy(
                modes = mapOf(SpecialCandidateKind.SYMBOL to mode),
                symbolReadings = readings,
            )
            for ((symbol, names) in readings) {
                val reading = names.single()
                assertEquals(mode, policy.mode(reading, symbol, learned))
                val phrase = policy.mode("きょう$reading", "今日$symbol", learned)
                assertEquals(mode == LearningMode.CONTEXT, phrase == LearningMode.CONTEXT)
            }
            assertEquals(LearningMode.CONTEXT, policy.mode("ひ", "火", learned))
            assertEquals(LearningMode.CONTEXT, policy.mode("かようび", "火曜日", learned))
        }
    }

    @Test
    fun unrelatedReadingsInsideMixedWordsDoNotTriggerTheSymbolSwitch() {
        val policy = LearningEligibilityPolicy(
            modes = mapOf(SpecialCandidateKind.EMOJI to LearningMode.CONTEXT),
            symbolReadings = mapOf("日" to setOf("ぶしゅ"), "+" to setOf("ぷらす")),
        )
        val learned = CANDIDATE_TYPE_LEARNED_DICTIONARY
        assertEquals(LearningMode.CONTEXT, policy.mode("きょうあらぶしゅちょうこくれんぽう", "今日🇦🇪", learned))
        assertEquals(LearningMode.CONTEXT, policy.mode("しーぷらぷら", "C++", learned))
        assertEquals(LearningMode.OFF, policy.mode("きょうぷらす", "今日+", learned))
    }

    @Test
    fun punctuationInLearnedPhrasesRespectsSymbolMode() {
        checkReselection(SpecialCandidateKind.SYMBOL, "！")
        checkReselection(SpecialCandidateKind.SYMBOL, "+")
    }

    @Test
    fun keycapAndLetterEmojiInLearnedPhrasesRespectEmojiMode() {
        checkReselection(SpecialCandidateKind.EMOJI, "1️⃣")
        checkReselection(SpecialCandidateKind.EMOJI, "ℹ️")
    }

    @Test
    fun emoticonsWithLetterEdgesKeepTheirOwnModeInLearnedPhrases() {
        checkReselection(SpecialCandidateKind.EMOTICON, "ʕ•ٹ•ʔ")
    }

    @Test
    fun uncategorizedDictionaryFacesDoNotBecomeOrdinaryMixedWords() {
        val faces = setOf("(o・ω・o)", "ʕº̫͡ºʔ")
        val learned = CANDIDATE_TYPE_LEARNED_DICTIONARY
        for (mode in LearningMode.entries) {
            val policy = LearningEligibilityPolicy(
                modes = mapOf(SpecialCandidateKind.EMOTICON to mode),
                emoticons = faces,
            )
            for (face in faces) {
                assertEquals(mode, policy.mode("かお", face, learned))
                val phrase = policy.mode("きょうかお", "今日$face", learned)
                assertEquals(mode == LearningMode.CONTEXT, phrase == LearningMode.CONTEXT)
            }
        }
    }

    private fun checkReselection(kind: SpecialCandidateKind, token: String) {
        val fragment = LearningFragment(
            "よみ", "今日$token", 3000, 1, candidateType = CANDIDATE_TYPE_LEARNED_DICTIONARY,
        )
        for (mode in LearningMode.entries) {
            val policy = LearningEligibilityPolicy(modes = mapOf(kind to mode))
            val result = complete(policy, fragment)
            assertEquals("$token $mode", mode == LearningMode.CONTEXT, result != null)
        }
    }

    @Test
    fun mixedNumberSegmentsStillFormWordsWithoutSavingTheBareNumber() {
        val parts = arrayOf(
            LearningFragment("れいわ", "令和", 3000, 1),
            LearningFragment("はち", "8", 3000, 1),
            LearningFragment("ねん", "年", 3000, 1),
        )
        val enabled = complete(LearningEligibilityPolicy(), *parts)!!
        assertEquals("令和8年", enabled.entries.single { it.isPhrase }.out)
        assertFalse(enabled.entries.any { it.out == "8" })
        assertFalse(complete(LearningEligibilityPolicy(false), *parts)!!.entries.any { it.isPhrase })
    }

    @Test
    fun unicodeAndNumbersDoNotLeakAcrossSwitches() {
        val symbols = LearningEligibilityPolicy(modes = mapOf(SpecialCandidateKind.SYMBOL to LearningMode.CONTEXT))
        val emoji = LearningEligibilityPolicy(modes = mapOf(SpecialCandidateKind.EMOJI to LearningMode.STANDALONE))
        for (output in listOf("😀", "👩🏽‍💻", "🇯🇵", "1️⃣", "❤️", "🦱", "ℹ️")) {
            assertEquals(output, LearningMode.OFF, symbols.mode("よみ", output))
            assertEquals(output, LearningMode.STANDALONE, emoji.mode("よみ", output))
        }
        for (output in listOf("123", "１２", "①", "𝟚", "😀😀", "(^^)", "(^o^)", " ")) {
            assertEquals(output, LearningMode.OFF, symbols.mode("よみ", output))
        }
        assertEquals(LearningMode.CONTEXT, symbols.mode("よみ", "！", CANDIDATE_TYPE_FULL_WIDTH_SYMBOL))
        assertEquals(LearningMode.CONTEXT, symbols.mode("よみ", "!", CANDIDATE_TYPE_HALF_WIDTH_SYMBOL))
        assertEquals(LearningMode.OFF, symbols.mode("いち", "①", CANDIDATE_TYPE_SYMBOL))
        assertTrue(LearningEligibilityPolicy.isEligible("しかる", "𠮟る", false))
        assertTrue(LearningEligibilityPolicy.isEligible("しー", "C++入門", true))
    }
}
