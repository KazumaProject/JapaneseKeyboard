package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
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
import java.io.File

/**
 * Full end-to-end integration test combining the real `kana_typo_v2` INT8 ONNX model,
 * [KanaTypoDecoder], production [KanaKanjiEngine] Viterbi conversion, and [ViterbiCorrectionVerifier].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KanaTypoViterbiEndToEndTest {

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

    private suspend fun convert(
        reading: String,
        omission: Boolean = true,
        flick: Boolean = true,
    ): List<Candidate> =
        engine.getCandidatesWithoutPrediction(
            input = reading,
            n = 20,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = omission,
            enableTypoCorrectionJapaneseFlick = flick,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
        )

    private suspend fun runFullPipeline(input: String, mode: KanaTypoMode): List<ViterbiCorrectionVerifier.VerifiedCandidate> {
        val originalConverted = convert(input)
        val topK = corrector.correctTopK(input, mode)
        val evaluated = topK.candidates.map { rc ->
            ViterbiCorrectionVerifier.EvaluatedReading(rc, convert(rc.reading, omission = true, flick = false))
        }
        val origTop = originalConverted.firstOrNull()
        println("=== [$mode] input=$input | orig=${origTop?.string}(${origTop?.score}) ===")
        for (ev in evaluated) {
            val top = ev.convertedCandidates.firstOrNull()
            println("  rc=${ev.readingCandidate.reading} conf=${"%.3f".format(ev.readingCandidate.confidence)} soft=${ev.readingCandidate.viaSoftRescue} -> ${top?.string}(${top?.score})")
        }
        val verified = ViterbiCorrectionVerifier.verifyAndSelect(
            originalInput = input,
            originalNormalized = topK.normalizedInput,
            originalConverted = originalConverted,
            evaluatedReadings = evaluated,
        )
        println("  ==> verified=${verified.map { "${it.candidate.string}(yomi=${it.candidate.yomi}, delta=${it.costImprovement})" }}")
        return verified
    }

    @Test
    fun properNounNakanoIsPreservedAndNotOverwrittenToNagano() = runBlocking {
        // Real device bug #1: `わたしのなまえはなかのてす` must resolve to `中野です` via OMIT+L2,
        // and clean `わたしのなまえはなかのです` MUST NOT be corrupted to `長野`/`なのです`!
        val base = convert("わたしのなまえはなかのてす", omission = true, flick = true)
        assertTrue("Expected 中野 for なかのてす, got ${base.firstOrNull()}", base.firstOrNull()?.string?.contains("中野") == true)

        val clean = runFullPipeline("わたしのなまえはなかのです", KanaTypoMode.FLICK)
        assertTrue("Clean なかのです must stay unchanged, got ${clean.map { it.candidate.string }}", clean.isEmpty())
    }

    @Test
    fun proverbEbiDeTaiWoTsuruIsHandledSafelyByLayer2WithoutFalsePositives() = runBlocking {
        val v1 = convert("えひてたいをつる", omission = true, flick = true)
        assertTrue("Expected 海老で鯛を釣る for えひてたいをつる, got ${v1.firstOrNull()}", v1.firstOrNull()?.string?.contains("海老で鯛") == true)

        // Clean `えびでたいをつる` must stay completely untouched
        val clean = runFullPipeline("えびでたいをつる", KanaTypoMode.FLICK)
        assertTrue("Clean えびでたいをつる must stay unchanged", clean.isEmpty())
    }

    @Test
    fun otherRealWorldCasesAndCleanSentencesWorkEndToEnd() = runBlocking {
        val park4 = convert("こうえんていぬかはしつたいる", omission = true, flick = true)
        assertTrue("Expected 公園で犬が走っている, got ${park4.firstOrNull()}", park4.firstOrNull()?.string?.contains("公園で犬が走っている") == true)

        val ari1 = convert("ありかたう", omission = true, flick = true)
        assertEquals("ありがとう", ari1.firstOrNull()?.string)

        val curry = runFullPipeline("きょうのゆうはんはかれーをつくます", KanaTypoMode.FLICK)
        assertTrue("Expected omission fix for つくます", curry.isNotEmpty())
        assertEquals("きょうのゆうはんはかれーをつくります", curry[0].candidate.yomi)

        val cleanCar = runFullPipeline("かれがくるまでまつ", KanaTypoMode.FLICK)
        assertTrue("Clean かれがくるまでまつ must stay unchanged", cleanCar.isEmpty())
    }

    @Test
    fun shortWordDakutenRescueHandlesLoanwordsWithoutTouchingCleanWords() = runBlocking {
        suspend fun runShortWordPipeline(input: String, expected: String): List<Candidate> {
            val orig = convert(input)
            if (orig.firstOrNull()?.string == expected) return orig
            if (!ShortWordDakutenRescue.isEligible(input, orig)) return emptyList()
            val cands = ShortWordDakutenRescue.generateCandidateReadings(input)
            val evaluated = cands.map { it to convert(it) }
            return ShortWordDakutenRescue.selectVerified(input, orig, evaluated)
        }

        suspend fun runShortRescueOnly(input: String): List<Candidate> {
            val orig = convert(input)
            if (!ShortWordDakutenRescue.isEligible(input, orig)) return emptyList()
            val cands = ShortWordDakutenRescue.generateCandidateReadings(input)
            val evaluated = cands.map { it to convert(it) }
            return ShortWordDakutenRescue.selectVerified(input, orig, evaluated)
        }

        val login = runShortWordPipeline("ろくいん", "ログイン")
        assertTrue("Expected ログイン for ろくいん, got $login", login.isNotEmpty() && login[0].string == "ログイン")

        val pass = runShortWordPipeline("はすわーと", "パスワード")
        assertTrue("Expected パスワード for はすわーと, got $pass", pass.isNotEmpty() && pass[0].string == "パスワード")

        val app = runShortWordPipeline("あふり", "アプリ")
        assertTrue("Expected アプリ for あふり, got $app", app.isNotEmpty() && app[0].string == "アプリ")

        val pc = runShortWordPipeline("はそこん", "パソコン")
        assertTrue("Expected パソコン for はそこん, got $pc", pc.isNotEmpty() && pc[0].string == "パソコン")

        // Clean short words must exit immediately and stay 100% untouched
        for (clean in listOf("ろくおん", "かめら", "はしる", "なかの", "たなか", "てすと", "さとう")) {
            val res = runShortRescueOnly(clean)
            assertTrue("Clean short word $clean must stay untouched, got $res", res.isEmpty())
        }
    }
}
