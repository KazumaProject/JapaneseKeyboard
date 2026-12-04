package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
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
 * End-to-end verification and benchmark of improved LOUDS Japanese Flick typo search
 * (per-depth pruning without short-word starvation, dakuten/omission + flick combo,
 * voiced flick slips, and Layer-2 SpatialKeyTouch penalty weighting) on production [KanaKanjiEngine].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlickDictionaryTypoLayer2Test {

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
        omission: Boolean = true,
        flick: Boolean = true,
        flickOffset: Int = 3000,
        spatialPriors: List<SpatialCharPrior?>? = null,
    ): List<Candidate> =
        engine.getCandidatesWithoutPrediction(
            input = reading,
            n = 5,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = omission,
            enableTypoCorrectionJapaneseFlick = flick,
            typoCorrectionOffsetScore = flickOffset,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            spatialPriors = spatialPriors,
        )

    @Test
    fun benchmark31CasesAndExtendedGeneralWords() = runBlocking {
        data class Case(val input: String, val label: String)
        val cases = listOf(
            // Basic flick slips (previously failed in old LOUDS due to maxResults starvation)
            Case("おはやう", "おはよう"),
            Case("おはよお", "おはよう"),
            Case("こんにとは", "こんにちは"),
            Case("ありがたう", "ありがとう"),
            Case("ありかたう", "ありがとう"),
            Case("すまません", "すみません"),
            Case("ごめんなさう", "ごめんなさい"),
            Case("おやすみなさう", "お休みなさい"),
            Case("だいじょうひ", "大丈夫"),
            Case("だいじょうび", "大丈夫"),
            Case("いまからいか", "今から行く"),
            Case("おつかれさみ", "お疲れ様"),
            Case("よろしくおねがいしみす", "よろしくお願いします"),
            Case("きょうはあめかふってろ", "今日は雨が降ってる"),
            // Dakuten / handakuten / small-kana omissions
            Case("ろくいん", "ログイン"),
            Case("はすわーと", "パスワード"),
            Case("あふり", "アプリ"),
            Case("はそこん", "パソコン"),
            Case("えひてたいをつる", "海老で鯛を釣る"),
            Case("わたしのなまえはなかのてす", "私の名前は中野です"),
            Case("こうえんていぬかはしっている", "公園で犬が走っている"),
            Case("こうえんていぬかはしつたいる", "公園で犬が走っている"),
            Case("しゆつちようのしゆんび", "出張の準備"),
            // Omission (missing char - neural handles these)
            Case("きょうのゆうはんはかれーをつくます", "[NEURAL]カレーを作ります"),
            Case("こんちは", "[NEURAL]こんにちは"),
            // Clean guard (must NOT be corrupted!)
            Case("わたしのなまえはなかのです", "[CLEAN]中野"),
            Case("かれがくるまでまつ", "[CLEAN]彼が来るまで待つ"),
            Case("えびでたいをつる", "[CLEAN]海老で鯛を釣る"),
            Case("ろくおん", "[CLEAN]録音"),
            Case("かめら", "[CLEAN]カメラ"),
            Case("たのしみ", "[CLEAN]楽しみ"),
            Case("なかの", "[CLEAN]中野"),
            Case("はしる", "[CLEAN]走る"),
            Case("はし", "[CLEAN2]橋/箸"),
            Case("あめ", "[CLEAN2]雨/飴"),
            Case("いぬ", "[CLEAN2]犬"),
            Case("ねこ", "[CLEAN2]猫"),
        )

        // Warmup
        convert("おはよう", omission = true, flick = true)

        var totalNs = 0L
        for (c in cases) {
            val t0 = System.nanoTime()
            val cands = convert(c.input, omission = true, flick = true, flickOffset = 3000)
            val dtNs = System.nanoTime() - t0
            totalNs += dtNs
            val top3 = cands.take(3).joinToString("/") { "${it.string}(${it.score})" }
            println("L2BENCH | ${c.input} (exp=${c.label}) [${"%.2f".format(dtNs / 1e6)}ms]: $top3")
        }
        println("L2BENCH_AVG_MS | ${"%.2f".format(totalNs / 1e6 / cases.size)}ms across ${cases.size} cases")

        // Core assertions: previously broken basic flick words MUST now rank #1 (or top-2)
        val ohayauTop1 = convert("おはやう").first().string
        assertTrue("Expected おはよう for おはやう, got $ohayauTop1", ohayauTop1 == "おはよう" || ohayauTop1 == "お早う")

        val konnitohaTop1 = convert("こんにとは").first().string
        assertTrue("Expected こんにちは for こんにとは, got $konnitohaTop1", konnitohaTop1 == "こんにちは" || konnitohaTop1 == "今日は")

        val arigatauTop1 = convert("ありがたう").first().string
        assertTrue("Expected ありがとう for ありがたう, got $arigatauTop1", arigatauTop1 == "ありがとう" || arigatauTop1 == "有難う")

        val arikatauTop1 = convert("ありかたう").first().string
        assertTrue("Expected ありがとう for ありかたう, got $arikatauTop1", arikatauTop1 == "ありがとう" || arikatauTop1 == "有難う")

        val otsukaresamiTop1 = convert("おつかれさみ").first().string
        assertTrue("Expected お疲れ様 for おつかれさみ, got $otsukaresamiTop1", otsukaresamiTop1 == "お疲れ様" || otsukaresamiTop1 == "おつかれさま")

        val daijouhiTop1 = convert("だいじょうひ").first().string
        assertTrue("Expected 大丈夫 for だいじょうひ, got $daijouhiTop1", daijouhiTop1 == "大丈夫")

        val daijoubiTop1 = convert("だいじょうび").first().string
        assertTrue("Expected 大丈夫 for だいじょうび, got $daijoubiTop1", daijoubiTop1 == "大丈夫")

        // Clean words MUST remain completely uncorrupted
        assertTrue(convert("わたしのなまえはなかのです").first().string.contains("中野"))
        assertTrue(convert("かれがくるまでまつ").first().string == "彼が来るまで待つ")
        assertTrue(convert("えびでたいをつる").first().string == "海老で鯛を釣る")
        assertTrue(convert("ろくおん").first().string == "録音")
        assertTrue(convert("かめら").first().string == "カメラ")
        assertTrue(convert("たのしみ").first().string == "楽しみ")
        assertTrue(convert("はしる").first().string == "走る")
    }

    @Test
    fun layer2SpatialTouchPriorDisambiguatesAmbiguousFlickSlips() = runBlocking {
        // Test 1: `おはやう` with spatial confirmation on `う -> い` (user meant `お早い`, swiped toward い)
        // vs spatial confirmation on `や -> よ` (user meant `おはよう`, swiped toward よ).
        val clean = SpatialCharPrior(committedProb = 0.95f, alternatives = emptyMap(), isCleanCenter = true)
        val priorTowardYo = listOf(
            clean,
            clean,
            SpatialCharPrior(committedProb = 0.52f, alternatives = mapOf("よ" to 0.42f), isCleanCenter = false),
            clean,
        )
        val priorTowardI = listOf(
            clean,
            clean,
            clean,
            SpatialCharPrior(committedProb = 0.50f, alternatives = mapOf("い" to 0.45f), isCleanCenter = false),
        )

        val resYo = convert("おはやう", spatialPriors = priorTowardYo)
        val resI = convert("おはやう", spatialPriors = priorTowardI)
        val ohayouScoreYo = resYo.firstOrNull { it.string == "おはよう" }?.score
        val ohayouScoreI = resI.firstOrNull { it.string == "おはよう" }?.score
        val ohayaiScoreI = resI.firstOrNull { it.string == "お早い" }?.score

        println("SPATIAL_L2 | toward よ: ${resYo.take(3).joinToString("/") { "${it.string}(${it.score})" }}")
        println("SPATIAL_L2 | toward い: ${resI.take(3).joinToString("/") { "${it.string}(${it.score})" }}")

        assertTrue("Expected おはよう #1 when swiped toward よ, got ${resYo.firstOrNull()}", resYo.firstOrNull()?.string == "おはよう")
        assertTrue(
            "Expected おはよう to have strictly lower cost when spatially confirmed toward よ ($ohayouScoreYo < $ohayouScoreI)",
            ohayouScoreYo != null && ohayouScoreI != null && ohayouScoreYo < ohayouScoreI
        )
        assertTrue(
            "Expected お早い to appear with spatial discount when swiped toward い, got $resI",
            ohayaiScoreI != null
        )

        // Test 2: Clean word `かめら` with all clean center taps stays #1 カメラ
        val cleanKamera = List(3) { clean }
        val resKamera = convert("かめら", spatialPriors = cleanKamera)
        assertTrue("Expected カメラ #1 on clean center taps, got ${resKamera.firstOrNull()}", resKamera.firstOrNull()?.string == "カメラ")
    }

    @Test
    fun uchimachikaiKeepsUchimachigaiAtRankOneAfterNeuralMerge() = runBlocking {
        val input = "うちまちかい"
        val baseOriginal = convert(input, omission = true, flick = true)
        assertTrue("Expected 打ち間違い #1 from OMIT+FLK, got ${baseOriginal.firstOrNull()}", baseOriginal.firstOrNull()?.string == "打ち間違い")

        val assetsDir = listOf(
            java.io.File("src/full/assets/kana_typo_flick_v4"),
            java.io.File("app/src/full/assets/kana_typo_flick_v4"),
        ).first { it.isDirectory }
        val corrector = KanaTypoCorrector.fromFiles(
            java.io.File(assetsDir, KanaTypoCorrector.MODEL_BIN_FILENAME),
            java.io.File(assetsDir, "char_vocab.json"),
            java.io.File(assetsDir, "tag_vocab.json"),
        )
        try {
            val topK = corrector.correctTopK(input, KanaTypoMode.FLICK)
            val evaluated = topK.candidates.map { rc ->
                ViterbiCorrectionVerifier.EvaluatedReading(
                    readingCandidate = rc,
                    convertedCandidates = convert(rc.reading, omission = true, flick = false),
                )
            }
            val verified = ViterbiCorrectionVerifier.verifyAndSelect(
                originalInput = input,
                originalNormalized = topK.normalizedInput,
                originalConverted = baseOriginal,
                evaluatedReadings = evaluated,
            ).map { it.candidate }

            val merged = KanaTypoCandidateMerger.mergeWithOriginal(baseOriginal, verified)
            assertTrue(
                "Expected 打ち間違い to remain #1 after merging neural corrections (verified=$verified, merged=${merged.take(3)})",
                merged.firstOrNull()?.string == "打ち間違い",
            )
        } finally {
            corrector.close()
        }
    }
}
