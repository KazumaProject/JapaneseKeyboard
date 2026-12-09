package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidateFusion
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidatePoolBuilder
import com.kazumaproject.markdownhelperkeyboard.joint_ime.RerankCandidateInput
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
 * Regression tests guarding clean `XをY` phrases (notably `じをかく -> 字を書く`) against
 * `を -> ん` flick-typo hijacks (`人格`, `遠隔`, `進学`, `金額`, `半角`, `全角`) across both
 * Layer A (`LOUDSWithTermId`) and Layer C (`JointCandidateFusion`), while preserving genuine
 * `を -> ん` typos and spatially-supported flick slips.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlickTypoWoParticleGuardTest {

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

    private suspend fun convert(
        reading: String,
        flick: Boolean = true,
        omission: Boolean = true,
        spatialPriors: List<SpatialCharPrior?>? = null,
        n: Int = 8,
    ): List<Candidate> =
        engine.getCandidatesWithoutPrediction(
            input = reading,
            n = n,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = omission,
            enableTypoCorrectionJapaneseFlick = flick,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            spatialPriors = spatialPriors,
        )

    @Test
    fun cleanWoParticlePhrasesAreNotHijackedByFlickTypoNouns() = runBlocking {
        val cleanPhrases = listOf(
            "じをかく" to "人格",
            "えをかく" to "遠隔",
            "しをかく" to "進学",
            "きをかく" to "金額",
            "はをかく" to "半角",
            "せをかく" to "全角",
        )
        for ((input, hijackNoun) in cleanPhrases) {
            val nonSpatial = convert(input)
            val top = nonSpatial.firstOrNull()
            assertNotNull("Expected candidates for $input", top)
            assertEquals(
                "Expected clean exact-reading Rank #1 for $input, got ${nonSpatial.take(3)}",
                0,
                top!!.correctionMask and ConversionCorrection.JAPANESE_FLICK,
            )
            assertFalse(
                "Expected $hijackNoun not to hijack Rank #1 for $input, got ${nonSpatial.take(3)}",
                top.string == hijackNoun,
            )

            val cleanSpatial = List(input.length) {
                SpatialCharPrior(committedProb = 0.96f, alternatives = emptyMap(), isCleanCenter = true)
            }
            val withCleanSpatial = convert(input, spatialPriors = cleanSpatial)
            val topSpatial = withCleanSpatial.firstOrNull()
            assertNotNull(topSpatial)
            assertEquals(
                "Expected clean Rank #1 with clean spatial priors for $input, got ${withCleanSpatial.take(3)}",
                0,
                topSpatial!!.correctionMask and ConversionCorrection.JAPANESE_FLICK,
            )
        }

        // Specifically verify `じをかく` keeps `字を書く` ahead of `人格`.
        val jiWoKaku = convert("じをかく")
        val jiWoKakuIdx = jiWoKaku.indexOfFirst { it.string == "字を書く" }
        val jinkakuIdx = jiWoKaku.indexOfFirst { it.string == "人格" }
        assertTrue("Expected 字を書く in Layer A candidates: $jiWoKaku", jiWoKakuIdx >= 0)
        assertTrue(
            "Expected 字を書く (idx=$jiWoKakuIdx) ahead of 人格 (idx=$jinkakuIdx): ${jiWoKaku.take(6)}",
            jinkakuIdx < 0 || jiWoKakuIdx < jinkakuIdx,
        )
    }

    @Test
    fun genuineWoToNFlikTyposAndSpatialAmbiguityStillRecover() = runBlocking {
        val genuineTypos = listOf(
            "にほをご" to "日本語",
            "おをがく" to "音楽",
            "もをだい" to "問題",
            "でをわ" to "電話",
            "あをぜん" to "安全",
            "けをさく" to "検索",
            "かをじ" to "感じ",
        )
        for ((input, expected) in genuineTypos) {
            val res = convert(input)
            assertEquals(
                "Expected $expected at Rank #1 for genuine typo $input, got ${res.take(3)}",
                expected,
                res.firstOrNull()?.string,
            )
        }

        // When spatial touch explicitly records an ambiguous diagonal flick between `を` and `ん`,
        // `じをかく` can still surface `人格` with spatial discount.
        val clean = SpatialCharPrior(committedProb = 0.96f, alternatives = emptyMap(), isCleanCenter = true)
        val ambiguousWoTowardN = listOf(
            clean,
            SpatialCharPrior(committedProb = 0.55f, alternatives = mapOf("ん" to 0.40f), isCleanCenter = false),
            clean,
            clean,
        )
        val spatialRes = convert("じをかく", spatialPriors = ambiguousWoTowardN)
        assertEquals(
            "Expected spatially-supported 人格 to rank #1 on diagonal を/ん flick, got ${spatialRes.take(3)}",
            "人格",
            spatialRes.firstOrNull()?.string,
        )
    }

    @Test
    fun layerCSuppressesTypoAgainstBestCleanCandidateSoJiWoKakuRanksRankOne() = runBlocking {
        val layerA = convert("じをかく", n = 12)
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = "じをかく",
            layerACandidates = layerA,
        )
        assertTrue("Expected pool to include 字を書く: ${pool.map { it.surface }}", pool.any { it.surface == "字を書く" })
        assertTrue("Expected clean Layer A incumbent in pool: ${pool.first()}", pool.first().candidate.correctionMask == 0)

        // Include `人格` explicitly if Layer A pruned it from the top pool, matching the worst-case
        // where `人格` has score within +500 of `時を書く` and > +6.5 nats LM over `時を書く`.
        val effectivePool = if (pool.any { it.surface == "人格" }) {
            pool
        } else {
            val incumbentVit = pool.first().viterbiCost
            pool + RerankCandidateInput(
                candidate = Candidate(
                    string = "人格",
                    type = CANDIDATE_TYPE_CONVERSION,
                    length = 4u,
                    score = incumbentVit + 408,
                    yomi = "じんかく",
                    correctionMask = ConversionCorrection.JAPANESE_FLICK,
                ),
                surface = "人格",
                reading = "じんかく",
                viterbiCost = incumbentVit + 408,
                typoChannelCost = 1.4f,
                predictedExtraChars = 0,
                isUserOrLearnedExact = false,
                isStandaloneUnigram = false,
            )
        }

        // Simulate realistic Nazuna LM scores: `時を書く` is unnatural (-14.0), `字を書く` is natural (-6.5),
        // and `人格` is a common standalone noun (-7.0, i.e. +7.0 nats over `時を書く`!).
        val lmScores = FloatArray(effectivePool.size) { idx ->
            when (effectivePool[idx].surface) {
                "字を書く" -> -6.5f
                "人格" -> -7.0f
                else -> -14.0f
            }
        }
        val fused = JointCandidateFusion.fuseAndRank(
            candidates = effectivePool,
            lmScores = lmScores,
            hasExternalContext = false,
            rawInputLength = 4,
        )
        assertNotNull(fused)
        assertEquals("Expected 字を書く at Rank #1 after Layer C fusion", "字を書く", fused!!.first().input.surface)
        val jinkakuFused = fused.first { it.input.surface == "人格" }
        assertTrue(
            "Expected 人格 to be suppressed when natural clean candidate 字を書く is in pool, got finalScore=${jinkakuFused.finalScore}",
            jinkakuFused.finalScore <= -1000f,
        )
    }

    @Test
    fun layerCStillRescuesGenuinelyBrokenCleanSegmentation() {
        val broken1 = RerankCandidateInput(
            candidate = Candidate("て神を丁寧に書き目", CANDIDATE_TYPE_CONVERSION, 11u, 22000, yomi = "てがみをていねいにかきめ", correctionMask = 0),
            surface = "て神を丁寧に書き目",
            reading = "てがみをていねいにかきめ",
            viterbiCost = 22000,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val broken2 = RerankCandidateInput(
            candidate = Candidate("手紙を丁寧に書き目", CANDIDATE_TYPE_CONVERSION, 11u, 22200, yomi = "てがみをていねいにかきめ", correctionMask = 0),
            surface = "手紙を丁寧に書き目",
            reading = "てがみをていねいにかきめ",
            viterbiCost = 22200,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val rescued = RerankCandidateInput(
            candidate = Candidate("手紙を丁寧に書きます", CANDIDATE_TYPE_CONVERSION, 11u, 21800, yomi = "てがみをていねいにかきます", correctionMask = ConversionCorrection.JAPANESE_FLICK),
            surface = "手紙を丁寧に書きます",
            reading = "てがみをていねいにかきます",
            viterbiCost = 21800,
            typoChannelCost = 1.0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val fused = JointCandidateFusion.fuseAndRank(
            candidates = listOf(broken1, broken2, rescued),
            lmScores = floatArrayOf(-25.0f, -22.0f, -11.0f),
            hasExternalContext = false,
            rawInputLength = 11,
        )
        assertNotNull(fused)
        assertEquals("手紙を丁寧に書きます", fused!!.first().input.surface)
    }
}
