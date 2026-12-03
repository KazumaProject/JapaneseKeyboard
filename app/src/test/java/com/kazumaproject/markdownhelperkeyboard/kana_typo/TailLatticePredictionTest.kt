package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.TailPredictionPromotionPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit & integration verification for Phase 1-2 (Dual-Budget LOUDS) and
 * Phase 1-3 (Tail Lattice Prediction + ADR-2 confidence-gated Rank #1 promotion).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TailLatticePredictionTest {

    companion object {
        private lateinit var engine: KanaKanjiEngine
        private lateinit var userDict: UserDictionaryRepository

        @BeforeClass
        @JvmStatic
        fun setUpClass() = runBlocking {
            engine = TestEngineFactory.create()
            userDict = mock()
            whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
            Unit
        }
    }

    private suspend fun convertPred(
        input: String,
        aggressiveness: PredictionAggressiveness = PredictionAggressiveness.STANDARD,
        omission: Boolean = true,
        flick: Boolean = true,
        n: Int = 6,
    ): List<Candidate> =
        engine.getCandidates(
            input = input,
            n = n,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = omission,
            enableTypoCorrectionJapaneseFlick = flick,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            predictionConfig = PredictionConfig(
                japanesePredictionEnabled = true,
                aggressiveness = aggressiveness,
            ),
        )

    @Test
    fun dualBudgetLoudsRecoversDenseSingleWordCompoundTypos() = runBlocking {
        val cases = listOf(
            "かつこえ" to "学校",
            "はつひよえ" to "発表",
            "しゆつちよえ" to "出張",
            "ほつかいとえ" to "北海道",
            "ちゆえこく" to "中国",
        )
        for ((input, expected) in cases) {
            val cands = engine.getCandidatesWithoutPrediction(
                input = input,
                n = 5,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userDict,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = true,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
            )
            assertEquals("Expected $expected at Rank #1 for $input, got ${cands.take(3)}", expected, cands.first().string)
        }
    }

    @Test
    fun tailLatticePredictionCompletesMultiClauseTypoSentences() = runBlocking {
        // Core benchmark scenario: `かつこえにいつてきめ` -> `学校に(行/言)ってきました` or `...きます`
        val schoolCands = convertPred("かつこえにいつてきめ", PredictionAggressiveness.STANDARD)
        val top3Surfaces = schoolCands.take(3).map { it.string }
        assertTrue(
            "Expected 学校に...きました/きます in Top-3 for かつこえにいつてきめ, got $top3Surfaces",
            top3Surfaces.any { it.startsWith("学校に") && (it.endsWith("きました") || it.endsWith("きます")) },
        )
        // Commit contract: tail prediction candidate length equals raw input length
        val tailPred = schoolCands.first { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0 }
        assertEquals("かつこえにいつてきめ".length, tailPred.length.toInt())

        // Clean multi-clause prefix `がっこうにいってきま` -> `学校に...きました/きます`
        val cleanPrefix = convertPred("がっこうにいってきま", PredictionAggressiveness.STANDARD)
        assertTrue(
            "Expected tail prediction for clean prefix がっこうにいってきま, got ${cleanPrefix.take(4).map { it.string }}",
            cleanPrefix.take(4).any { it.string.endsWith("きました") || it.string.endsWith("きます") },
        )

        // Polite request `しりよえをかくにんしてくた` -> `資料を確認してください`
        val kudasai = convertPred("しりよえをかくにんしてくた", PredictionAggressiveness.STANDARD)
        assertTrue(
            "Expected 資料を確認してください in Top-3, got ${kudasai.take(3).map { it.string }}",
            kudasai.take(3).any { it.string == "資料を確認してください" || it.string == "資料を確認して下さい" },
        )
    }

    @Test
    fun conservativeModeNeverPromotesTailPredictionToRank1() = runBlocking {
        val cands = convertPred("かつこえにいつてきめ", PredictionAggressiveness.CONSERVATIVE)
        assertFalse(
            "CONSERVATIVE mode must never promote TAIL_PREDICTION to Rank #1, got ${cands.first()}",
            (cands.first().correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0,
        )
    }

    @Test
    fun cleanCompleteSentencesResistOverPredictionInStandardMode() = runBlocking {
        val cleanComplete = listOf(
            "きょうはあめ" to "今日は雨",
            "がっこうにいく" to "学校に行く",
            "これはほんです" to "これは本です",
            "おつかれさま" to "お疲れ様",
            "とうきょう" to "東京",
            "がっこう" to "学校",
        )
        for ((input, expected) in cleanComplete) {
            val cands = convertPred(input, PredictionAggressiveness.STANDARD)
            val top1 = cands.first()
            assertFalse(
                "Clean complete input '$input' must not be over-predicted at Rank #1: got $top1",
                (top1.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0,
            )
            assertEquals("Expected $expected at Rank #1 for '$input'", expected, top1.string)
        }
    }

    @Test
    fun promotionPolicyProtectsStandaloneUnigramAndUserDictionary() {
        val standalone = Candidate(
            string = "学校",
            type = 1,
            length = 4u,
            score = 8000,
            standaloneUnigramMatched = true,
            tailIncompleteSignal = true,
        )
        val tailPred = Candidate(
            string = "学校教育",
            type = 1,
            length = 4u,
            score = 3000,
            correctionMask = ConversionCorrection.TAIL_PREDICTION,
        )
        val resStandalone = TailPredictionPromotionPolicy.apply(
            input = "がっこう",
            candidates = listOf(standalone, tailPred),
            aggressiveness = PredictionAggressiveness.AGGRESSIVE,
            targetCount = 4,
        )
        assertEquals("学校", resStandalone.first().string)

        val userDictCand = Candidate(
            string = "推しキャラ",
            type = CANDIDATE_TYPE_USER_DICTIONARY,
            length = 5u,
            score = 9000,
            yomi = "おしきゃら",
            tailIncompleteSignal = true,
        )
        val resUser = TailPredictionPromotionPolicy.apply(
            input = "おしきゃら",
            candidates = listOf(userDictCand, tailPred),
            aggressiveness = PredictionAggressiveness.AGGRESSIVE,
            targetCount = 4,
        )
        assertEquals("推しキャラ", resUser.first().string)
    }
}
