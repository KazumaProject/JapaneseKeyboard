package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.core.domain.spatial.SpatialCharProb
import com.kazumaproject.core.domain.spatial.SpatialInputSource
import com.kazumaproject.core.domain.spatial.SpatialKeyTouch
import com.kazumaproject.core.domain.spatial.SpatialTouchEstimator
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.io.File

/**
 * Verifies Layer 1 Spatial Touch Estimation, [SpatialTouchBuffer] alignment,
 * and Neural x Spatial Bayesian Fusion with the real ONNX model + production [KanaKanjiEngine].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpatialTouchFusionTest {

    companion object {
        private lateinit var corrector: KanaTypoCorrector
        private lateinit var engine: KanaKanjiEngine
        private lateinit var userDict: UserDictionaryRepository

        private fun assetFile(name: String): File {
            val candidates = listOf(
                File("src/full/assets/kana_typo_flick_v4/$name"),
                File("app/src/full/assets/kana_typo_flick_v4/$name"),
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Asset file not found: $name")
        }

        @BeforeClass
        @JvmStatic
        fun setUpClass() = runBlocking {
            corrector = KanaTypoCorrector.fromFiles(
                modelFile = assetFile(KanaTypoCorrector.MODEL_BIN_FILENAME),
                charVocabFile = assetFile("char_vocab.json"),
                tagVocabFile = assetFile("tag_vocab.json"),
            )
            engine = TestEngineFactory.create()
            userDict = mock()
            whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
            Unit
        }

        @AfterClass
        @JvmStatic
        fun tearDownClass() {
            corrector.close()
        }
    }

    private suspend fun convert(reading: String): List<Candidate> =
        engine.getCandidatesWithBunsetsuSeparation(
            input = reading,
            n = 20,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = false,
            enableTypoCorrectionJapaneseFlick = false,
            enableTypoCorrectionQwertyEnglish = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
        ).candidates

    @Test
    fun flickEstimatorDistinguishesCleanTapFromShallowFlickBoundary() {
        val cleanTap = SpatialTouchEstimator.estimateFlick12Key(
            deltaX = 2f,
            deltaY = -1f,
            thresholdPx = 100f,
            tapChar = 'た',
            leftChar = 'ち',
            topChar = 'つ',
            rightChar = 'て',
            bottomChar = 'と',
            committedChar = 'た',
        )
        assertTrue("Dead-center tap should be clean", cleanTap.isCleanCenter)
        assertTrue(cleanTap.committedProb >= 0.88f)
        assertTrue(cleanTap.alternatives.isEmpty())

        // Shallow downward flick (deltaY = +78px vs 100px threshold) -> committed as 'た', strong alt 'と'
        val shallowDown = SpatialTouchEstimator.estimateFlick12Key(
            deltaX = 4f,
            deltaY = 78f,
            thresholdPx = 100f,
            tapChar = 'た',
            leftChar = 'ち',
            topChar = 'つ',
            rightChar = 'て',
            bottomChar = 'と',
            committedChar = 'た',
        )
        assertFalse(shallowDown.isCleanCenter)
        val toAlt = shallowDown.alternatives.firstOrNull { it.char == 'と' }
        assertNotNull("Shallow downward flick should surface 'と' as spatial alternative", toAlt)
        assertTrue("Expected 'と' prob >= 0.25, got ${toAlt?.prob}", (toAlt?.prob ?: 0f) >= 0.25f)
    }

    @Test
    fun qwerty2DEstimatorDetectsKeyBorderAndBufferProjectsToHiragana() {
        val keys = listOf(
            Triple('u', 700f, 100f),
            Triple('i', 800f, 100f),
            Triple('o', 900f, 100f),
            Triple('h', 650f, 200f),
        )
        // Touch right near the border between 'i' (800) and 'u' (700)
        val borderTouch = SpatialTouchEstimator.estimateQwerty2D(
            touchX = 760f,
            touchY = 100f,
            keyCenters = keys,
            avgKeyWidth = 100f,
            committedChar = 'i',
        )
        assertFalse(borderTouch.isCleanCenter)
        val uAlt = borderTouch.alternatives.firstOrNull { it.char == 'u' }
        assertNotNull("Border tap between i and u should surface 'u'", uAlt)
        assertTrue((uAlt?.prob ?: 0f) >= 0.25f)

        // Feed QWERTY strokes for `きょうはあめがひってる` where 'i' in `hi` was the u/i border touch
        val buf = SpatialTouchBuffer()
        val romaji = "kyouhaamegahitteru"
        val now = 10_000L
        for ((idx, ch) in romaji.withIndex()) {
            val touch = if (idx == 12) {
                borderTouch.copy(timestampMs = now + idx * 50L)
            } else {
                SpatialKeyTouch(
                    source = SpatialInputSource.QWERTY,
                    committedChar = ch,
                    committedProb = 0.96f,
                    alternatives = emptyList(),
                    isCleanCenter = true,
                    timestampMs = now + idx * 50L,
                )
            }
            buf.record(touch)
        }
        val priors = buf.buildPriorsForReading("きょうはあめがひってる", KanaTypoMode.QWERTY, nowMs = now + 2000L)
        assertNotNull(priors)
        val hiPrior = priors!![7] // 'ひ' at index 7
        assertNotNull("Expected aligned prior at 'ひ'", hiPrior)
        assertTrue(
            "Expected 'ふ' projected onto 'ひ', got ${hiPrior?.alternatives}",
            (hiPrior?.alternatives?.get("ふ") ?: 0f) >= 0.25f,
        )
    }

    @Test
    fun spatialLayer1And2RescuesArigatauEndToEndWithRealEngine() = runBlocking {
        // 12-key Flick shallow downward flick (`た`->`と`) on `ありがたう` -> Layer 2 LOUDS + Spatial rescues `ありがとう`!
        val bufFlick = SpatialTouchBuffer()
        val now = 20_000L
        bufFlick.record(SpatialKeyTouch(SpatialInputSource.FLICK_12KEY, 'あ', 0.95f, emptyList(), true, now))
        bufFlick.record(SpatialKeyTouch(SpatialInputSource.FLICK_12KEY, 'り', 0.95f, emptyList(), true, now + 40))
        bufFlick.record(SpatialKeyTouch(SpatialInputSource.FLICK_12KEY, 'か', 0.95f, emptyList(), true, now + 80)) // later voiced to が
        bufFlick.record(
            SpatialTouchEstimator.estimateFlick12Key(
                deltaX = 0f,
                deltaY = 78f,
                thresholdPx = 100f,
                tapChar = 'た',
                leftChar = 'ち',
                topChar = 'つ',
                rightChar = 'て',
                bottomChar = 'と',
                committedChar = 'た',
                timestampMs = now + 140,
            )
        )
        bufFlick.record(SpatialKeyTouch(SpatialInputSource.FLICK_12KEY, 'う', 0.95f, emptyList(), true, now + 180))

        val priorsFlick = bufFlick.buildPriorsForReading("ありがたう", KanaTypoMode.FLICK, nowMs = now + 300)
        assertNotNull(priorsFlick)
        val res = engine.getCandidatesWithoutPrediction(
            input = "ありがたう",
            n = 5,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = true,
            enableTypoCorrectionJapaneseFlick = true,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            spatialPriors = priorsFlick,
        )
        assertTrue("Expected ありがとう at rank #1 with Spatial+Layer2, got ${res.firstOrNull()}", res.firstOrNull()?.string == "ありがとう")
    }

    @Test
    fun multiPositionSpatialDecoderCombinesTwoAmbiguousFlicksAndBracketSmallKana() {
        // Synthetic logits where model predicts $KEEP everywhere on `し）うまつはうちでのんびるします`
        // while Spatial Layer 1 carries two ambiguous touches: `）`->`ゆ` (prob 0.30, expands to `ゅ`)
        // and `る`->`り` (prob 0.32). Decoder must emit the joint 2-edit reading `しゅうまつはうちでのんびりします`.
        val input = "し）うまつはうちでのんびるします"
        val chars = input.map { it.toString() }
        val idToTag = arrayOf("\$KEEP", "\$REPLACE_ゅ", "\$REPLACE_り", "\$REPLACE_ゆ")
        val seqLen = input.length + 1
        val logits = Array(seqLen) { floatArrayOf(4.0f, 0.0f, 0.0f, 0.0f) }
        val priors = List(input.length) { idx ->
            when (idx) {
                1 -> SpatialCharPrior(committedProb = 0.50f, alternatives = mapOf("ゆ" to 0.34f), isCleanCenter = false)
                12 -> SpatialCharPrior(committedProb = 0.48f, alternatives = mapOf("り" to 0.36f), isCleanCenter = false)
                else -> SpatialCharPrior(committedProb = 0.96f, alternatives = emptyMap(), isCleanCenter = true)
            }
        }
        val decoded = KanaTypoDecoder.decodePass(
            chars = chars,
            inputText = input,
            mode = KanaTypoMode.FLICK,
            logits = logits,
            idToTag = idToTag,
            config = KanaTypoDecodeConfig.v4FlickPreset(),
            spatialPriors = priors,
            isV4BosFormat = true,
        )
        assertTrue(
            "Expected joint multi-position spatial candidate しゅうまつはうちでのんびりします, got ${decoded.candidates}",
            decoded.candidates.any { it.reading == "しゅうまつはうちでのんびりします" && it.viaSpatialRescue },
        )
    }

    @Test
    fun veryShallowSubThresholdFlickAndDualSlipRescuedEndToEnd() = runBlocking {
        // 1. Very shallow flick (u = 0.38: e.g. 20px vs 52.5px TenKey threshold) must surface >= 0.30 prob
        val veryShallowUp = SpatialTouchEstimator.estimateFlick12Key(
            deltaX = 0f,
            deltaY = -20f,
            thresholdPx = 52.5f,
            tapChar = 'ら',
            leftChar = 'り',
            topChar = 'る',
            rightChar = 'れ',
            bottomChar = 'ろ',
            committedChar = 'ら',
        )
        assertFalse(veryShallowUp.isCleanCenter)
        val ruAlt = veryShallowUp.alternatives.firstOrNull { it.char == 'る' }
        assertNotNull("Expected 'る' alt for shallow upward flick on 'ら'", ruAlt)
        assertTrue("Expected 'る' prob >= 0.30, got ${ruAlt?.prob}", (ruAlt?.prob ?: 0f) >= 0.30f)

        // 2. Dual shallow flick `しゃしんをとったのであくら` (`あ->お` + trailing `ら->る`) -> `しゃしんをとったのでおくる`
        val input1 = "しゃしんをとったのであくら"
        val priors1 = List(input1.length) { idx ->
            when (idx) {
                10 -> SpatialCharPrior(committedProb = 0.58f, alternatives = mapOf("お" to 0.36f), isCleanCenter = false)
                12 -> SpatialCharPrior(committedProb = 0.58f, alternatives = mapOf("る" to 0.35f), isCleanCenter = false)
                else -> SpatialCharPrior(committedProb = 0.96f, alternatives = emptyMap(), isCleanCenter = true)
            }
        }
        val topK1 = corrector.correctTopK(input1, KanaTypoMode.FLICK, spatialPriors = priors1)
        assertTrue(
            "Expected しゃしんをとったのでおくる in topK, got ${topK1.candidates.map { it.reading }}",
            topK1.candidates.any { it.reading == "しゃしんをとったのでおくる" },
        )

        // 3. Dual angled flick `し）うまつはうちでのんびるします` (`）->ゆ/ゅ` + `る->り`) -> `しゅうまつはうちでのんびりします`
        val input2 = "し）うまつはうちでのんびるします"
        val priors2 = List(input2.length) { idx ->
            when (idx) {
                1 -> SpatialCharPrior(committedProb = 0.48f, alternatives = mapOf("ゆ" to 0.38f), isCleanCenter = false)
                12 -> SpatialCharPrior(committedProb = 0.50f, alternatives = mapOf("り" to 0.36f), isCleanCenter = false)
                else -> SpatialCharPrior(committedProb = 0.96f, alternatives = emptyMap(), isCleanCenter = true)
            }
        }
        val topK2 = corrector.correctTopK(input2, KanaTypoMode.FLICK, spatialPriors = priors2)
        assertTrue(
            "Expected しゅうまつはうちでのんびりします in topK, got ${topK2.candidates.map { it.reading }}",
            topK2.candidates.any { it.reading == "しゅうまつはうちでのんびりします" },
        )
    }

    @Test
    fun cacheSeparatesTouchesWhenTheSameReadingHasDifferentDecodes() {
        val buf = SpatialTouchBuffer()
        fun priors(dx: Float, dy: Float, neighbor: Char? = null, probability: Float = 0f): List<SpatialCharPrior?> {
            buf.clear()
            buf.record(SpatialTouchEstimator.estimateFlick12Key(
                dx, dy, 100f, 'か', 'き', 'く', 'け', 'こ', 'か', neighbor, probability, timestampMs = 10L,
            ))
            return requireNotNull(buf.buildPriorsForReading("かえる", KanaTypoMode.FLICK, nowMs = 100L))
        }
        fun checkPair(a: List<SpatialCharPrior?>, b: List<SpatialCharPrior?>, replace: Char, keep: Float, alt: Float) {
            val tags = arrayOf("\$KEEP", "\$REPLACE_$replace")
            fun decode(p: List<SpatialCharPrior?>) = KanaTypoDecoder.decodePass(
                chars = listOf("か", "え", "る"), inputText = "かえる", mode = KanaTypoMode.FLICK,
                logits = Array(4) { if (it == 1) floatArrayOf(keep, alt) else floatArrayOf(5f, -5f) },
                idToTag = tags, config = KanaTypoDecodeConfig.v4FlickPreset(),
                spatialPriors = p, isV4BosFormat = true,
            ).candidates.map { it.reading }
            assertNotEquals(decode(a), decode(b))
            assertNotEquals(buf.spatialCacheSignature(a), buf.spatialCacheSignature(b))
        }
        // Same probability bucket, same leading alternative with a different runner-up,
        // and the same neighboring key with a different likelihood ratio, respectively.
        checkPair(priors(0f, 26f), priors(0f, 29f), 'こ', 5f, -4f)
        checkPair(priors(0f, 39f), priors(-48f, 50f), 'き', 3f, 0.1f)
        checkPair(priors(0f, 0f, 'な', 0.235f), priors(23.8f, 0f, 'な', 0.248f), 'な', 2.8f, 0f)
    }

    @Test
    fun spatialCacheSignatureKeepsCleanCenterTapsEquivalentDespiteJitter() {
        val buf = SpatialTouchBuffer()
        buf.record(SpatialTouchEstimator.estimateFlick12Key(0f, 0f, 100f, 'あ', 'い', 'う', 'え', 'お', 'あ', timestampMs = 10L))
        buf.record(SpatialTouchEstimator.estimateFlick12Key(2f, -1f, 100f, 'か', 'き', 'く', 'け', 'こ', 'か', timestampMs = 40L))
        val pCenterA = buf.buildPriorsForReading("あか", KanaTypoMode.FLICK, nowMs = 100L)!!
        buf.clear()
        buf.record(SpatialTouchEstimator.estimateFlick12Key(11f, -9f, 100f, 'あ', 'い', 'う', 'え', 'お', 'あ', timestampMs = 210L))
        buf.record(SpatialTouchEstimator.estimateFlick12Key(-12f, 8f, 100f, 'か', 'き', 'く', 'け', 'こ', 'か', timestampMs = 240L))
        val pCenterB = buf.buildPriorsForReading("あか", KanaTypoMode.FLICK, nowMs = 300L)!!

        assertNotEquals(pCenterA[0]!!.committedProb, pCenterB[0]!!.committedProb)
        assertEquals("0C1C", buf.spatialCacheSignature(pCenterA))
        assertEquals(buf.spatialCacheSignature(pCenterA), buf.spatialCacheSignature(pCenterB))
    }
}
