package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CleanOmissionQuotaPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.TailPredictionPromotionPolicy
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidatePoolBuilder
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

    @Test
    fun reserveTailPredictionsDoNotStarveBaseCandidatesAtTargetCount8() {
        val base = listOf(
            Candidate("おすすめで", 1, 5u, 5953, yomi = "おすすめで"),
            Candidate("オススメで", 1, 5u, 6775, yomi = "おすすめで"),
            Candidate("お勧めで", 1, 5u, 7649, yomi = "おすすめで"),
            Candidate("お薦めで", 1, 5u, 8226, yomi = "おすすめで"),
            Candidate("お進めで", 1, 5u, 9312, yomi = "おすすめで"),
        )
        val tails = listOf(
            Candidate("おすすめです", 1, 5u, 6999, yomi = "おすすめです", correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate("オススメです", 1, 5u, 7821, yomi = "おすすめです", correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate("おすすめでした", 1, 5u, 8272, yomi = "おすすめでした", correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate("お勧めです", 1, 5u, 8404, yomi = "おすすめです", correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate("オススメでした", 1, 5u, 9094, yomi = "おすすめでした", correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate("お薦めです", 1, 5u, 9272, yomi = "おすすめです", correctionMask = ConversionCorrection.TAIL_PREDICTION),
        )
        val combined = (base + tails).sortedBy { it.score }

        val res = TailPredictionPromotionPolicy.apply(
            input = "おすすめで",
            candidates = combined,
            aggressiveness = PredictionAggressiveness.STANDARD,
            targetCount = 8,
        )
        assertEquals(8, res.size)
        assertEquals("おすすめで", res.first().string)
        val nonPredInResult = res.filter { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0 }
        assertEquals(
            "Expected at least 5 exact-length base candidates preserved for reranking, got ${res.map { it.string }}",
            5,
            nonPredInResult.size,
        )
        assertTrue(
            "Expected お勧めで to survive alongside tail predictions, got ${res.map { it.string }}",
            nonPredInResult.any { it.string == "お勧めで" },
        )
    }

    @Test
    fun endToEndDefaultPredictionPreservesBaseVariantsForOsusumede() = runBlocking {
        val cands = engine.getCandidatesOriginal(
            input = "おすすめで",
            n = 8,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = true,
            enableTypoCorrectionJapaneseFlick = true,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            predictionConfig = PredictionConfig(
                japanesePredictionEnabled = true,
                aggressiveness = PredictionAggressiveness.STANDARD,
            ),
        )
        val baseCands = cands.filter {
            it.type == 1.toByte() && (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0
        }
        assertTrue(
            "Expected >= 5 base conversion candidates for おすすめで at n=8, got ${baseCands.map { it.string }}",
            baseCands.size >= 5,
        )
        assertTrue(
            "Expected お勧めで to remain in base conversion candidates for おすすめで, got ${baseCands.map { it.string }}",
            baseCands.any { it.string == "お勧めで" },
        )
    }

    @Test
    fun balancedQuotaPreservesCleanAndDiverseOmissionCandidatesForDaisude() {
        val combined = listOf(
            Candidate("ダイスで", 1, 4u, 8257, yomi = "だいすで", correctionMask = ConversionCorrection.NONE),
            Candidate("第ずで", 1, 4u, 8807, yomi = "だいずで", correctionMask = ConversionCorrection.OMISSION),
            Candidate("第ずデ", 1, 4u, 8807, yomi = "だいずで", correctionMask = ConversionCorrection.OMISSION),
            Candidate("第ず出", 1, 4u, 8845, yomi = "だいずで", correctionMask = ConversionCorrection.OMISSION),
            Candidate("ダイスです", 1, 4u, 9096, yomi = "だいすです", correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate("第ずです", 1, 4u, 9097, yomi = "だいずです", correctionMask = ConversionCorrection.TAIL_PREDICTION or ConversionCorrection.OMISSION),
            Candidate("大豆で", 1, 4u, 9264, yomi = "だいずで", correctionMask = ConversionCorrection.OMISSION),
            Candidate("第ずでした", 1, 4u, 9322, yomi = "だいずでした", correctionMask = ConversionCorrection.TAIL_PREDICTION or ConversionCorrection.OMISSION),
            Candidate("第ずでしょう", 1, 4u, 9843, yomi = "だいずでしょう", correctionMask = ConversionCorrection.TAIL_PREDICTION or ConversionCorrection.OMISSION),
            Candidate("台子で", 1, 4u, 9924, yomi = "だいすで", correctionMask = ConversionCorrection.NONE),
            Candidate("大素手", 1, 4u, 10111, yomi = "だいすで", correctionMask = ConversionCorrection.NONE),
            Candidate("大すで", 1, 4u, 10556, yomi = "だいすで", correctionMask = ConversionCorrection.NONE),
        )
        val res = TailPredictionPromotionPolicy.apply(
            input = "だいすで",
            candidates = combined,
            aggressiveness = PredictionAggressiveness.STANDARD,
            targetCount = 8,
        )
        val nonPred = res.filter { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0 }
        val cleanNonPred = nonPred.filter { it.correctionMask == ConversionCorrection.NONE }
        assertEquals(5, nonPred.size)
        assertEquals(
            "Expected >= 3 clean exact-reading candidates preserved, got ${nonPred.map { it.string }}",
            3,
            cleanNonPred.size,
        )
        assertTrue(cleanNonPred.any { it.string == "ダイスで" })
        assertTrue(cleanNonPred.any { it.string == "台子で" })
        assertTrue(cleanNonPred.any { it.string == "大素手" })
        assertTrue(
            "Expected diverse PURE_OMISSION rescue 大豆で to survive alongside clean quota, got ${nonPred.map { it.string }}",
            nonPred.any { it.string == "大豆で" },
        )

        // When Rank #1 itself is a non-clean omission (`学校`), original order must stay untouched.
        val nonCleanTop = listOf(
            Candidate("学校", 1, 4u, 6224, yomi = "がっこう", correctionMask = ConversionCorrection.OMISSION),
            Candidate("格好", 1, 4u, 7808, yomi = "かっこう", correctionMask = ConversionCorrection.OMISSION),
            Candidate("結構", 1, 4u, 8573, yomi = "けっこう", correctionMask = ConversionCorrection.JAPANESE_FLICK),
            Candidate("かつ高", 1, 4u, 8739, yomi = "かつこう", correctionMask = ConversionCorrection.NONE),
            Candidate("かつこう", 1, 4u, 9178, yomi = "かつこう", correctionMask = ConversionCorrection.NONE),
        )
        assertEquals(
            nonCleanTop.map { it.string },
            CleanOmissionQuotaPolicy.prioritize(nonCleanTop, targetSlots = 5).map { it.string },
        )

        // When Viterbi order already contains >= 3 clean + 1 omission (`こうけい`), preserve exact order.
        val koukei = listOf(
            Candidate("光景", 1, 4u, 5657, yomi = "こうけい", correctionMask = ConversionCorrection.NONE),
            Candidate("後継", 1, 4u, 5831, yomi = "こうけい", correctionMask = ConversionCorrection.NONE),
            Candidate("口径", 1, 4u, 6334, yomi = "こうけい", correctionMask = ConversionCorrection.NONE),
            Candidate("合計", 1, 4u, 7026, yomi = "ごうけい", correctionMask = ConversionCorrection.OMISSION),
            Candidate("後傾", 1, 4u, 7629, yomi = "こうけい", correctionMask = ConversionCorrection.NONE),
        )
        assertEquals(
            koukei.map { it.string },
            CleanOmissionQuotaPolicy.prioritize(koukei, targetSlots = 5).map { it.string },
        )
    }

    @Test
    fun endToEndDaisudePredictionOnPreservesCleanAndOmissionInNazunaPool() = runBlocking {
        val cands = engine.getCandidatesOriginal(
            input = "だいすで",
            n = 8,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = true,
            enableTypoCorrectionJapaneseFlick = true,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            predictionConfig = PredictionConfig(
                japanesePredictionEnabled = true,
                aggressiveness = PredictionAggressiveness.STANDARD,
            ),
        )
        val pool = JointCandidatePoolBuilder.buildPool("だいすで", cands, maxPoolSize = 5)
        val cleanInPool = pool.filter { it.candidate.correctionMask == ConversionCorrection.NONE }
        assertTrue(
            "Expected >= 3 clean exact-reading candidates in K=5 pool for だいすで, got ${pool.map { "${it.surface}(m=${it.candidate.correctionMask})" }}",
            cleanInPool.size >= 3,
        )
        assertTrue(
            "Expected 台子で to reach K=5 pool for だいすで, got ${pool.map { it.surface }}",
            pool.any { it.surface == "台子で" },
        )
        assertTrue(
            "Expected 大豆で omission rescue to remain in K=5 pool for だいすで, got ${pool.map { it.surface }}",
            pool.any { it.surface == "大豆で" },
        )
    }
}
