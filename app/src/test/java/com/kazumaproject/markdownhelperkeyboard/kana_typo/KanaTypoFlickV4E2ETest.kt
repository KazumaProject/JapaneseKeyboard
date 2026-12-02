package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.google.gson.Gson
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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
 * End-to-end verification of `kana_typo_flick_v4` (`<BOS>` leading omissions + `$SWAP_NEXT`
 * transpositions + length-aware [ViterbiCorrectionVerifier] + Layer 2 LOUDS) against production
 * [KanaKanjiEngine] and the full 160-case curated Gold suite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KanaTypoFlickV4E2ETest {

    companion object {
        private lateinit var correctorV4: KanaTypoCorrector
        private lateinit var engine: KanaKanjiEngine
        private lateinit var userDict: UserDictionaryRepository

        private fun assetFile(dir: String, name: String): File {
            val candidates = listOf(
                File("src/main/assets/$dir/$name"),
                File("app/src/main/assets/$dir/$name"),
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Asset file not found: $dir/$name")
        }

        @BeforeClass
        @JvmStatic
        fun setUpClass() = runBlocking {
            correctorV4 = KanaTypoCorrector.fromFiles(
                modelFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, KanaTypoCorrector.MODEL_BIN_FILENAME),
                charVocabFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, "char_vocab.json"),
                tagVocabFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, "tag_vocab.json"),
                decodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
            )
            engine = TestEngineFactory.create()
            userDict = mock()
            whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
            Unit
        }

        @AfterClass
        @JvmStatic
        fun tearDownClass() {
            correctorV4.close()
        }
    }

    private suspend fun convert(
        reading: String,
        omission: Boolean = true,
        flick: Boolean = true,
        n: Int = 4,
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
        )

    private suspend fun hybridCorrect(input: String): Pair<List<Candidate>, List<ViterbiCorrectionVerifier.VerifiedCandidate>> {
        val base = convert(input, omission = true, flick = true, n = 4)
        val topK = correctorV4.correctTopK(input, KanaTypoMode.FLICK)
        if (!topK.hasCorrections) {
            return base to emptyList()
        }
        val evaluated = topK.candidates.map { rc ->
            ViterbiCorrectionVerifier.EvaluatedReading(
                readingCandidate = rc,
                convertedCandidates = convert(
                    rc.reading,
                    omission = true,
                    flick = false,
                    n = KanaTypoCandidateMerger.MAX_CORRECTION_CANDIDATES,
                ),
            )
        }
        val verified = ViterbiCorrectionVerifier.verifyAndSelect(
            originalInput = input,
            originalNormalized = topK.normalizedInput,
            originalConverted = base,
            evaluatedReadings = evaluated,
        )
        val merged = KanaTypoCandidateMerger.mergeWithOriginal(base, verified.map { it.candidate })
        return merged to verified
    }

    @Test
    fun applyTagsHandlesLeadingBosAppendAndSwapNext() {
        assertEquals(
            "ありがとう",
            KanaTypoDecoder.applyTags(
                listOf("り", "が", "と", "う"),
                listOf("\$APPEND_あ", "\$KEEP", "\$KEEP", "\$KEEP", "\$KEEP"),
            ),
        )
        assertEquals(
            "こんにちは",
            KanaTypoDecoder.applyTags(
                listOf("こ", "ん", "ち", "に", "は"),
                listOf("\$KEEP", "\$KEEP", "\$KEEP", "\$SWAP_NEXT", "\$KEEP", "\$KEEP"),
            ),
        )
        assertEquals(
            "ありがとう",
            KanaTypoDecoder.applyTags(
                listOf("あ", "り", "り", "が", "と", "う"),
                listOf("\$KEEP", "\$KEEP", "\$DELETE", "\$KEEP", "\$KEEP", "\$KEEP", "\$KEEP"),
            ),
        )
    }

    @Test
    fun v4HybridFixesOmissionsExtrasTranspositionsAndContextWhileGuardingClean() = runBlocking {
        // 1. Omissions (including leading <BOS>)
        val leadingRiga = hybridCorrect("りがとう").first.first().string
        assertTrue("Expected ありがとう for りがとう, got $leadingRiga", leadingRiga == "ありがとう" || leadingRiga == "有難う")

        val leadingMen = hybridCorrect("めんなさい").first.first().string
        assertTrue("Expected ごめんなさい for めんなさい, got $leadingMen", leadingMen == "ごめんなさい")

        val konchiha = hybridCorrect("こんちは").first.first().string
        assertTrue("Expected こんにちは for こんちは, got $konchiha", konchiha == "こんにちは" || konchiha == "今日は")

        val tsukumasu = hybridCorrect("きょうのゆうはんはかれーをつくます").first.first().string
        assertTrue("Expected カレーを作ります for つくます, got $tsukumasu", tsukumasu.contains("作ります"))

        // 2. Extra chars (double-tap bounce)
        val aririga = hybridCorrect("ありりがとう").first.first().string
        assertTrue("Expected ありがとう for ありりがとう, got $aririga", aririga == "ありがとう" || aririga == "有難う")

        val konnichi = hybridCorrect("こんんにちは").first.first().string
        assertTrue("Expected こんにちは for こんんにちは, got $konnichi", konnichi == "こんにちは" || konnichi == "今日は")

        // 3. Transpositions ($SWAP_NEXT)
        val oyohau = hybridCorrect("およはう").first.first().string
        assertTrue("Expected おはよう for およはう, got $oyohau", oyohau == "おはよう" || oyohau == "お早う")

        val konchiniha = hybridCorrect("こんちには").first.first().string
        assertTrue("Expected こんにちは for こんちには, got $konchiniha", konchiniha == "こんにちは" || konchiniha == "今日は")

        val agaritou = hybridCorrect("あがりとう").first.first().string
        assertTrue("Expected ありがとう for あがりとう, got $agaritou", agaritou == "ありがとう" || agaritou == "有難う")

        val uchichi = hybridCorrect("うちちまがい").first.first().string
        assertTrue("Expected 打ち間違い for うちちまがい, got $uchichi", uchichi == "打ち間違い")

        // 4. Context valid-word typos
        val okurimisu = hybridCorrect("しりょうをおくりみす").first.first().string
        assertTrue("Expected 資料を送ります for しりょうをおくりみす, got $okurimisu", okurimisu.contains("送ります"))

        val tabetau = hybridCorrect("いっしょにごはんをたべたう").first.first().string
        assertTrue("Expected 食べたい for いっしょにごはんをたべたう, got $tabetau", tabetau.contains("食べたい"))

        val futtetero = hybridCorrect("きょうはあめがふってろ").first.first().string
        assertTrue("Expected 降ってる for きょうはあめがふってろ, got $futtetero", futtetero.contains("降ってる") || futtetero.contains("振ってる"))

        // 4.5. Pillar 1 Top-1 promotion checks (まし->ました, high-conf trailing swap, trailing dakuten)
        val uketamawari = hybridCorrect("うけたまわりまし").first.first().string
        assertTrue("Expected 承りました for うけたまわりまし, got $uketamawari", uketamawari.endsWith("ました"))

        val henkouShisuma = hybridCorrect("かいぎのじかんをへんこうしすま").first.first().string
        assertTrue("Expected 変更します for へんこうしすま, got $henkouShisuma", henkouShisuma.endsWith("します"))

        val okudda = hybridCorrect("すくりーんしょっとをおくっだ").first.first().string
        assertTrue("Expected 送った for おくっだ, got $okudda", okudda.endsWith("った"))

        // 4.6. Paired block-transposition trailing $DELETE (`したま` -> `ました`)
        val uketorishitama = hybridCorrect("にもつをうけとりしたま").first.first().string
        assertTrue("Expected 受け取りました for にもつをうけとりしたま, got $uketorishitama", uketorishitama.endsWith("ました"))

        // 5. Clean & proper-noun protection (MUST remain 100% uncorrupted!)
        assertEquals("海老で鯛を釣る", hybridCorrect("えびでたいをつる").first.first().string)
        assertTrue(hybridCorrect("わたしのなまえはなかのです").first.first().string.contains("中野"))
        assertTrue(hybridCorrect("わたしのなまえはながのです").first.first().string.contains("長野"))
        assertEquals("彼が来るまで待つ", hybridCorrect("かれがくるまでまつ").first.first().string)
        assertTrue(hybridCorrect("わたなべくんにでんわする").first.first().string.contains("渡辺"))
        assertEquals("録音", hybridCorrect("ろくおん").first.first().string)
        assertEquals("カメラ", hybridCorrect("かめら").first.first().string)
    }

    @Test
    fun benchmarkFullGold160HybridE2E() = runBlocking {
        val goldFile = File("/Users/kazuma/JapaneseHoseiModel/data/kana_typo_flick_v4/gold_flick_v4.jsonl")
        if (!goldFile.isFile) return@runBlocking

        data class GoldRow(val input: String, val target: String, val category: String)
        val gson = Gson()
        val rows = goldFile.readLines().filter { it.isNotBlank() }.map { gson.fromJson(it, GoldRow::class.java) }

        val catTotal = LinkedHashMap<String, Int>()
        val catHit = LinkedHashMap<String, Int>()
        val misses = ArrayList<String>()
        var totalOnnxNs = 0L

        for (r in rows) {
            catTotal[r.category] = (catTotal[r.category] ?: 0) + 1
            val t0 = System.nanoTime()
            val topK = correctorV4.correctTopK(r.input, KanaTypoMode.FLICK)
            totalOnnxNs += (System.nanoTime() - t0)

            val base = convert(r.input, omission = true, flick = true, n = 4)
            val evaluated = topK.candidates.map { rc ->
                ViterbiCorrectionVerifier.EvaluatedReading(
                    readingCandidate = rc,
                    convertedCandidates = convert(rc.reading, omission = true, flick = false, n = 2),
                )
            }
            val verified = ViterbiCorrectionVerifier.verifyAndSelect(
                originalInput = r.input,
                originalNormalized = topK.normalizedInput,
                originalConverted = base,
                evaluatedReadings = evaluated,
            )
            val merged = KanaTypoCandidateMerger.mergeWithOriginal(base, verified.map { it.candidate })

            val targetTopSurface = convert(r.target, omission = false, flick = false, n = 1).firstOrNull()?.string ?: r.target
            val top1 = merged.firstOrNull()
            val top1Yomi = top1?.yomi
            val top1Str = top1?.string

            val ok = if (r.category.startsWith("clean")) {
                verified.isEmpty() || top1Str == targetTopSurface
            } else {
                top1Str == targetTopSurface ||
                    top1Yomi == r.target ||
                    verified.any { it.readingCandidate.reading == r.target && it.candidate.string == top1Str }
            }

            if (ok) {
                catHit[r.category] = (catHit[r.category] ?: 0) + 1
            } else {
                val topKs = topK.candidates.joinToString(",") { "${it.reading}(${"%.2f".format(it.confidence)})" }
                misses.add("[${r.category}] ${r.input} -> exp=${r.target}($targetTopSurface) | got=${top1Str}(y=${top1Yomi}) | hyps=[$topKs]")
            }
        }

        val totalOk = catHit.values.sum()
        val avgMs = totalOnnxNs / 1e6 / rows.size
        println("GOLD160_HYBRID | TOTAL=$totalOk/${rows.size} (${"%.1f".format(totalOk * 100.0 / rows.size)}%) | avgOnnx=${"%.2f".format(avgMs)}ms")
        for ((cat, tot) in catTotal) {
            val h = catHit[cat] ?: 0
            println("  $cat: $h/$tot (${"%.1f".format(h * 100.0 / tot)}%)")
        }
        for (m in misses) {
            println("  MISS | $m")
        }

        // Detailed score inspection for key borderline cases
        for (probe in listOf(
            "わたしのなまえはなかのです" to listOf("わたしのなまえはなのです"),
            "わたしのなまえはながのです" to listOf("わたしのなまえはながいのです"),
            "いまからいか" to listOf("いまからいく", "いまからいかの"),
            "でんしゃがおくてます" to listOf("でんしゃがおくれてます", "でんしゃがおおくてます"),
            "おつかれさまでし" to listOf("おつかれさまでした", "おつかれさまです"),
        )) {
            val baseC = convert(probe.first, omission = true, flick = true, n = 2)
            val altList = ArrayList<String>()
            for (alt in probe.second) {
                val c = convert(alt, omission = true, flick = false, n = 2)
                altList.add("$alt=${c.firstOrNull()?.string}(${c.firstOrNull()?.score})")
            }
            println("PROBE | orig=${probe.first} -> ${baseC.firstOrNull()?.string}(${baseC.firstOrNull()?.score}) || ${altList.joinToString(" | ")}")
        }

        // Strict zero false positives on Clean & Proper Noun Gold (40/40)
        assertEquals("Expected 20/20 on clean gold", 20, catHit["clean"] ?: 0)
        assertEquals("Expected 20/20 on clean_proper gold", 20, catHit["clean_proper"] ?: 0)
    }
}
