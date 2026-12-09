package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.kazumaproject.ai.ImeRerankerEngine
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.Int8BilinearLexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoCandidateMerger
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoCorrector
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoDecodeConfig
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoMode
import com.kazumaproject.markdownhelperkeyboard.kana_typo.ViterbiCorrectionVerifier
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Full Edition end-to-end JNI test and Suite D Layer C benchmark using real `ime::FimReranker`
 * (`libime_reranker_jni.dylib` on JVM / `libkeyboard_ai.so` on Android) + real GGUF weights.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SuiteDFullRerankerTest {

    data class SuiteDCase(
        val id: String,
        val subsuite: String,
        val left_context: String = "",
        val right_context: String = "",
        val raw_input: String,
        val clean_prefix_reading: String,
        val target_reading: String,
        val expected_surfaces: List<String> = emptyList(),
        val acceptable_surfaces: List<String> = emptyList(),
        val homophone_traps: List<String> = emptyList(),
        val is_clean_complete: Boolean = false,
        val error_count: Int = 0,
        val predicted_extra_chars: Int = 0,
    )

    data class PoolFeatureSnap(
        val surface: String,
        val reading: String,
        val viterbiCost: Int,
        val typoChannelCost: Float,
        val predictedExtraChars: Int,
        val isUserOrLearnedExact: Boolean,
        val isStandaloneUnigram: Boolean,
        val sourceBucket: String,
        val lmScore: Float,
    )

    data class CandidateSnap(
        val surface: String,
        val yomi: String,
        val type: Int,
        val length: Int,
        val score: Int,
        val correctionMask: Int,
        val standaloneUnigramMatched: Boolean,
    )

    data class CaseRecord(
        val id: String,
        val subsuite: String,
        val rawInput: String,
        val cleanPrefixReading: String,
        val targetReading: String,
        val expectedSurfaces: List<String>,
        val acceptableSurfaces: List<String>,
        val homophoneTraps: List<String>,
        val isCleanComplete: Boolean,
        val oracleSurface: String,
        val top5: List<CandidateSnap>,
        val poolFeatures: List<PoolFeatureSnap> = emptyList(),
        val layerAMs: Double,
        val rerankMs: Double,
        val totalMs: Double,
    )

    companion object {
        private const val DEFAULT_FALLBACK_GGUF =
            "/Users/kazuma/JapaneseReranker/artifacts/gguf/v5_xsmall-q4_k_m.gguf"

        private lateinit var engine: KanaKanjiEngine
        private lateinit var userDict: UserDictionaryRepository
        private var correctorCurrent: KanaTypoCorrector? = null

        private fun resolveGgufFile(): File {
            val prop = System.getProperty("sumire.reranker.gguf")
            return File(if (!prop.isNullOrBlank()) prop else DEFAULT_FALLBACK_GGUF)
        }

        private fun assetFile(dir: String, name: String): File {
            val candidates = listOf(
                File("src/full/assets/$dir/$name"),
                File("app/src/full/assets/$dir/$name"),
                File("src/main/assets/$dir/$name"),
                File("app/src/main/assets/$dir/$name"),
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Asset file not found: $dir/$name")
        }

        @BeforeClass
        @JvmStatic
        fun setUpClass() = runBlocking {
            engine = TestEngineFactory.create()
            userDict = mock()
            whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
            if (System.getProperty("sumire.suited.enable") == "true") {
                if (System.getProperty("sumire.lexical.enable") != "false") {
                    val lexFile = listOf(
                        File("src/full/assets/${Int8BilinearLexicalEdgeScorer.ASSET_PATH}"),
                        File("app/src/full/assets/${Int8BilinearLexicalEdgeScorer.ASSET_PATH}"),
                    ).firstOrNull { it.isFile }
                    if (lexFile != null) {
                        val costScale = System.getProperty("sumire.lexical.scale")?.toFloatOrNull()
                            ?: Int8BilinearLexicalEdgeScorer.DEFAULT_COST_SCALE
                        val neutralBias = System.getProperty("sumire.lexical.bias")?.toFloatOrNull()
                            ?: Int8BilinearLexicalEdgeScorer.DEFAULT_NEUTRAL_BIAS
                        val maxBonus = System.getProperty("sumire.lexical.maxBonus")?.toIntOrNull()
                            ?: Int8BilinearLexicalEdgeScorer.DEFAULT_MAX_BONUS_COST
                        val maxPenalty = System.getProperty("sumire.lexical.maxPenalty")?.toIntOrNull()
                            ?: Int8BilinearLexicalEdgeScorer.DEFAULT_MAX_PENALTY_COST
                        val lexScorer = Int8BilinearLexicalEdgeScorer.fromFile(
                            file = lexFile,
                            neutralBias = neutralBias,
                            costScale = costScale,
                            maxBonusCost = maxBonus,
                            maxPenaltyCost = maxPenalty,
                        )
                        engine.configureLexicalEdgeScorer(lexScorer)
                        println("SUITE_D_LEXICAL | loaded=${lexFile.name} V=${lexScorer.vocabSize} D=${lexScorer.dim} scale=$costScale bias=$neutralBias")
                    }
                }
                val curBin = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, KanaTypoCorrector.MODEL_BIN_FILENAME)
                correctorCurrent = KanaTypoCorrector.fromFiles(
                    modelFile = curBin,
                    charVocabFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, "char_vocab.json"),
                    tagVocabFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, "tag_vocab.json"),
                    decodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
                )
            }
            Unit
        }

        @AfterClass
        @JvmStatic
        fun tearDownClass() {
            correctorCurrent?.close()
            correctorCurrent = null
        }
    }

    @Test
    fun realGgufRerankerScoresHomophonesEndToEnd() = runBlocking {
        val gguf = resolveGgufFile()
        assumeTrue("GGUF artifact not found at ${gguf.absolutePath}", gguf.isFile)

        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 4,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = System.getProperty("sumire.reranker.style") ?: "",
        )
        try {
            assertTrue("Failed to load GGUF: ${gguf.absolutePath}", scorer.load(gguf.absolutePath, threads = 4))
            val effMode = scorer.effectiveMode()
            println("RERANKER_SMOKE | model=${gguf.name} effectiveMode=$effMode")

            val pairs = listOf(
                Triple("きのうは", "がっこうにいってきました", listOf("学校に行ってきました", "学校に言ってきました", "学校に言って決め")),
                Triple("", "かめらでしゃしんをとります", listOf("カメラで写真を撮ります", "カメラで写真を取ります")),
                Triple("", "かぜぐすりがよくききます", listOf("風邪薬がよく効きます", "風邪薬がよく聞きます")),
                Triple("", "だいきぼなじしんがおきた", listOf("大規模な地震が起きた", "大規模な自信が起きた")),
                Triple("服を", "きる", listOf("着る", "切る")),
                Triple("紙を", "きる", listOf("切る", "着る")),
            )

            for ((left, reading, cands) in pairs) {
                val res = scorer.scoreCandidates(
                    leftContext = left,
                    rightContext = "",
                    rawInput = reading,
                    candidates = cands,
                    timeoutMs = 200L,
                )
                assertNotNull("Expected non-null score result for $reading", res)
                assertEquals(cands.size, res!!.scores.size)
                val pairsStr = cands.indices.joinToString(", ") { "${cands[it]}=${"%.3f".format(res.scores[it])}" }
                println("RERANKER_SMOKE | $reading [${"%.2f".format(res.elapsedMs)}ms]: $pairsStr")
                // Expected target (index 0) must strictly beat homophone trap (index 1)
                assertTrue(
                    "Expected '${cands[0]}' (${res.scores[0]}) > '${cands[1]}' (${res.scores[1]})",
                    res.scores[0] > res.scores[1],
                )
            }
        } finally {
            scorer.close()
        }
    }

    @Test
    fun contextSensitivityEndToEndAcrossLeftLongAndRightContexts() = runBlocking {
        val gguf = resolveGgufFile()
        assumeTrue("GGUF artifact not found at ${gguf.absolutePath}", gguf.isFile)

        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 4,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        try {
            assertTrue("Failed to load GGUF: ${gguf.absolutePath}", scorer.load(gguf.absolutePath, threads = 4))
            val reranker = ProseBayesianCandidateReranker(scorer, JointCandidateFusion.Config())

            data class ContextCase(
                val category: String,
                val left: String,
                val reading: String,
                val right: String,
                val expected: String,
            )

            val cases = listOf(
                // Short left context (直前語)
                ContextCase("LEFT_SHORT", "服を", "きる", "", "着る"),
                ContextCase("LEFT_SHORT", "紙を", "きる", "", "切る"),
                ContextCase("LEFT_SHORT", "", "ろぐいん", "", "ログイン"),
                ContextCase("LEFT_SHORT", "", "ろく", "", "録"),
                ContextCase("LEFT_SHORT", "布でフルートを", "ふく", "", "拭く"),
                ContextCase("LEFT_SHORT", "ステージでフルートを", "ふく", "", "吹く"),
                ContextCase("LEFT_SHORT", "布で", "ふるーとを", "", "フルートを"),
                ContextCase("LEFT_SHORT", "", "ぬのでふるーとをふく", "", "布でフルートを拭く"),
                ContextCase("LEFT_SHORT", "", "ぬのて", "", "布で"),
                ContextCase("LEFT_SHORT", "", "ぬので", "", "布で"),
                ContextCase("LEFT_SHORT", "写真を", "とる", "", "撮る"),
                ContextCase("LEFT_SHORT", "席を", "とる", "", "取る"),
                ContextCase("LEFT_SHORT", "ギターを", "ひく", "", "弾く"),
                ContextCase("LEFT_SHORT", "風邪を", "ひく", "", "引く"),
                ContextCase("LEFT_SHORT", "犬を", "かう", "", "飼う"),
                ContextCase("LEFT_SHORT", "本を", "かう", "", "買う"),
                ContextCase("LEFT_SHORT", "電車に", "のる", "", "乗る"),
                ContextCase("LEFT_SHORT", "記事に", "のる", "", "載る"),
                ContextCase("LEFT_SHORT", "ご飯を", "たく", "", "炊く"),
                ContextCase("LEFT_SHORT", "患者を", "みる", "", "診る"),
                ContextCase("LEFT_SHORT", "映画を", "みる", "", "見る"),
                ContextCase("LEFT_SHORT", "薬が", "きく", "", "効く"),
                ContextCase("LEFT_SHORT", "音楽を", "きく", "", "聴く"),
                ContextCase("LEFT_SHORT", "話を", "きく", "", "聞く"),
                // Long / multi-clause left context (遠距離文脈: 20-50文字前)
                ContextCase("LEFT_LONG", "昨日デパートで新しいコートを買ったので今日さっそく", "きる", "", "着る"),
                ContextCase("LEFT_LONG", "工作の授業ではさみを使って画用紙をきれいに", "きる", "", "切る"),
                ContextCase("LEFT_LONG", "旅行先で一眼レフカメラを持って行ったので風景をたくさん", "とる", "", "撮る"),
                ContextCase("LEFT_LONG", "人気のレストランなので早めに電話して席を", "とる", "", "取る"),
                ContextCase("LEFT_LONG", "小学生のころからピアノ教室に通っていて毎日練習して", "ひく", "", "弾く"),
                // Right context (カーソル右側の文脈)
                ContextCase("RIGHT_CTX", "", "はし", "を渡る", "橋"),
                ContextCase("RIGHT_CTX", "", "はし", "で食べる", "箸"),
                ContextCase("RIGHT_CTX", "", "あめ", "が降る", "雨"),
                ContextCase("RIGHT_CTX", "", "あめ", "を舐める", "飴"),
                ContextCase("RIGHT_CTX", "", "きしゃ", "に乗る", "汽車"),
                ContextCase("RIGHT_CTX", "", "きしゃ", "会見", "記者"),
                ContextCase("RIGHT_CTX", "", "こうじ", "現場", "工事"),
                ContextCase("RIGHT_CTX", "", "こうじ", "菌", "麹"),
            )

            var hits = 0
            var poolMisses = 0
            for (c in cases) {
                val layerA = engine.getCandidates(
                    input = c.reading,
                    n = 16,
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
                val pool = JointCandidatePoolBuilder.buildPool(
                    rawInput = c.reading,
                    layerACandidates = layerA,
                    maxPoolSize = 8,
                )
                val inPool = pool.any { it.surface == c.expected }
                val inLayerA = layerA.any { it.string == c.expected }
                val reranked = reranker.rerank(
                    leftContext = c.left,
                    rightContext = c.right,
                    rawInput = c.reading,
                    style = "standard",
                    candidates = pool,
                    timeoutMs = 200L,
                )
                val finalList = if (reranked != null) {
                    JointCandidatePoolBuilder.mergeRerankedWithRemainder(reranked, layerA)
                } else {
                    layerA
                }
                val top1Before = layerA.firstOrNull()?.string ?: ""
                val top1After = finalList.firstOrNull()?.string ?: ""
                val ok = top1After == c.expected
                if (ok) hits++
                if (!inPool) poolMisses++
                val poolStr = pool.joinToString(",") { it.surface }
                println(
                    "CTX_E2E | ${if (ok) "PASS" else "MISS"} | ${c.category} | [${c.left}]${c.reading}[${c.right}] | exp=${c.expected} | A1=$top1Before -> C1=$top1After | inPool=$inPool(inA=$inLayerA) | pool=[$poolStr]"
                )
                if (!ok) {
                    val rawScores = scorer.scoreCandidates(c.left, c.right, c.reading, pool.map { it.surface }, "standard", 200L)
                    val fused = if (rawScores != null) {
                        JointCandidateFusion.fuseAndRank(
                            pool,
                            rawScores.scores,
                            hasExternalContext = c.left.isNotEmpty() || c.right.isNotEmpty(),
                        )
                    } else null
                    val detail = fused?.take(5)?.joinToString(" | ") { f ->
                        "${f.input.surface}(lm=${"%.2f".format(f.lmScore)},vit=${f.input.viterbiCost},zP=${"%.2f".format(f.zProse)},zV=${"%.2f".format(f.zVit)},S=${"%.2f".format(f.finalScore)})"
                    }
                    println("CTX_E2E_MISS_DETAIL | $detail")
                }
            }
            println("CTX_E2E_SUMMARY | hits=$hits/${cases.size} poolMisses=$poolMisses")
            assertTrue("Expected >= 75% context hit rate, got $hits/${cases.size}", hits * 4 >= cases.size * 3)
        } finally {
            scorer.close()
        }
    }

    @Test
    fun benchmarkTaku910Gboard40CasesAndLoginOnGetCandidatesOriginal() = runBlocking {
        val gguf = resolveGgufFile()
        assumeTrue("GGUF artifact not found at ${gguf.absolutePath}", gguf.isFile)

        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 4,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        try {
            assertTrue("Failed to load GGUF: ${gguf.absolutePath}", scorer.load(gguf.absolutePath, threads = 4))
            val reranker = ProseBayesianCandidateReranker(scorer, JointCandidateFusion.Config())

            // First: test EXACT production path (`getCandidatesOriginal` -> `CandidateDisplayMerger.merge` -> `JointCandidatePoolBuilder` -> Layer C)
            val loginRaw = com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateDisplayMerger.merge(
                engine.getCandidatesOriginal(
                    input = "ろぐいん",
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
            )
            println(
                "LOGIN_ORIG_TOP12 | " + loginRaw.take(12).joinToString(" | ") {
                    "${it.string}(type=${it.type},score=${it.score},len=${it.length},mask=${it.correctionMask},leftId=${it.leftId})"
                }
            )
            val loginPool = JointCandidatePoolBuilder.buildPool("ろぐいん", loginRaw, maxPoolSize = 8)
            val loginReranked = reranker.rerank("", "", "ろぐいん", "standard", loginPool, 200L)
            val loginFinal = if (loginReranked != null) {
                JointCandidatePoolBuilder.mergeRerankedWithRemainder(loginReranked, loginRaw)
            } else loginRaw
            println("LOGIN_POOL | " + loginPool.joinToString(" | ") { "${it.surface}(type=${it.candidate.type},vit=${it.viterbiCost},typo=${it.typoChannelCost})" })
            println("LOGIN_FINAL_TOP1 | ${loginFinal.firstOrNull()?.string}")
            assertEquals("Production CandidateDisplayMerger path MUST keep ログイン at Rank #1 for ろぐいん", "ログイン", loginFinal.firstOrNull()?.string)

            // Verify clean katakana words are NEVER broken through CandidateDisplayMerger + Layer C
            for ((reading, expectedKata) in listOf(
                "ぱそこん" to "パソコン",
                "すまほ" to "スマホ",
                "かめら" to "カメラ",
                "こーひー" to "コーヒー",
                "ふるーと" to "フルート",
            )) {
                val mergedOrig = com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateDisplayMerger.merge(
                    engine.getCandidatesOriginal(
                        input = reading,
                        n = 8,
                        enabledDictionaryCategories = emptySet(),
                        userDictionaryRepository = userDict,
                        learnRepository = null,
                        isOmissionSearchEnable = true,
                        enableTypoCorrectionJapaneseFlick = true,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        beamWidth = 20,
                        predictionConfig = PredictionConfig(japanesePredictionEnabled = true, aggressiveness = PredictionAggressiveness.STANDARD),
                    )
                )
                val p = JointCandidatePoolBuilder.buildPool(reading, mergedOrig, maxPoolSize = 8)
                val rr = reranker.rerank("", "", reading, "standard", p, 200L)
                val top1 = (if (rr != null) JointCandidatePoolBuilder.mergeRerankedWithRemainder(rr, mergedOrig) else mergedOrig).firstOrNull()?.string
                assertEquals("Katakana word '$reading' must remain '$expectedKata'", expectedKata, top1)
            }

            // Verify 5x repeated deterministic execution produces identical Top-1
            val wearOrig = com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateDisplayMerger.merge(
                engine.getCandidatesOriginal(
                    input = "きる", n = 8, enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict, learnRepository = null,
                    isOmissionSearchEnable = true, enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000, omissionSearchOffsetScore = 1900, beamWidth = 20,
                    predictionConfig = PredictionConfig(japanesePredictionEnabled = true, aggressiveness = PredictionAggressiveness.STANDARD),
                )
            )
            val wearPool = JointCandidatePoolBuilder.buildPool("きる", wearOrig, maxPoolSize = 8)
            val repeatedTop1s = (1..5).map { reranker.rerank("服を", "", "きる", "standard", wearPool, 200L)?.firstOrNull()?.string }
            assertEquals("5x repeated execution must be 100% deterministic", listOf("着る", "着る", "着る", "着る", "着る"), repeatedTop1s)

            data class TakuCase(val group: String, val left: String, val reading: String, val right: String, val expected: String)
            val takuCases = listOf(
                // 1. いどう
                TakuCase("いどう", "転勤で福岡支店に", "いどう", "", "異動"),
                TakuCase("いどう", "教室に友達と", "いどう", "", "移動"),
                // 2. しんく (dakuten omission: しんく/しんぐ)
                TakuCase("しんく", "", "しんく", "のカーペット", "深紅"),
                TakuCase("しんく", "", "しんく", "の工事", "シンク"),
                TakuCase("しんく", "", "しんく", "はベッドと布団", "寝具"),
                // 3. しかん (dakuten omission: しかん/じかん)
                TakuCase("しかん", "", "しかん", "ブラシ", "歯間"),
                TakuCase("しかん", "", "しかん", "が足りない", "時間"),
                TakuCase("しかん", "自衛隊の", "しかん", "", "士官"),
                // 4. いった
                TakuCase("いった", "彼にゆっくり", "いった", "", "言った"),
                TakuCase("いった", "北にゆっくり", "いった", "", "行った"),
                // 5. こうけい (dakuten omission: こうけい/ごうけい)
                TakuCase("こうけい", "", "こうけい", "金額", "合計"),
                TakuCase("こうけい", "", "こうけい", "の大きなピストル", "口径"),
                TakuCase("こうけい", "", "こうけい", "品の展示販売", "工芸"),
                TakuCase("こうけい", "展望台からの", "こうけい", "", "光景"),
                // 6. ほんき
                TakuCase("ほんき", "", "ほんき", "はまもなく着陸", "本機"),
                TakuCase("ほんき", "", "ほんき", "の発言", "本気"),
                // 7. しんこう
                TakuCase("しんこう", "前に", "しんこう", "", "進行"),
                TakuCase("しんこう", "仏教を", "しんこう", "", "信仰"),
                TakuCase("しんこう", "敵陣地に", "しんこう", "", "侵攻"),
                // 8. きん
                TakuCase("きん", "", "きん", "の器", "金"),
                TakuCase("きん", "", "きん", "に汚染", "菌"),
                // 9. かんそう
                TakuCase("かんそう", "映画の", "かんそう", "", "感想"),
                TakuCase("かんそう", "", "かんそう", "すると喉が痛くなる", "乾燥"),
                TakuCase("かんそう", "マラソン大会は絶対", "かんそう", "", "完走"),
                TakuCase("かんそう", "この曲の長い", "かんそう", "", "間奏"),
                // 10. しかく
                TakuCase("しかく", "三角と", "しかく", "", "四角"),
                TakuCase("しかく", "", "しかく", "があるので注意", "死角"),
                TakuCase("しかく", "", "しかく", "と聴覚", "視覚"),
                TakuCase("しかく", "危険物を扱う", "しかく", "", "資格"),
                // 11. こうてい
                TakuCase("こうてい", "三国時代の", "こうてい", "", "皇帝"),
                TakuCase("こうてい", "", "こうてい", "に休み時間集合", "校庭"),
                TakuCase("こうてい", "首相の", "こうてい", "", "公邸"),
                TakuCase("こうてい", "検査の厳密な", "こうてい", "", "工程"),
                TakuCase("こうてい", "旅行の厳密な", "こうてい", "", "行程"),
                // 12. てんか
                TakuCase("てんか", "責任を彼に", "てんか", "", "転嫁"),
                TakuCase("てんか", "食品に香料を", "てんか", "", "添加"),
                TakuCase("てんか", "戦国時代に", "てんか", "を治めた", "天下"),
                TakuCase("てんか", "炭火をなんとか", "てんか", "", "点火"),
                // 13. なんこう
                TakuCase("なんこう", "議論が１時間", "なんこう", "", "難航"),
                TakuCase("なんこう", "", "なんこう", "を傷口に塗る", "軟膏"),
                TakuCase("なんこう", "大阪", "なんこう", "", "南港"),
                // 14. かつこう (sokuon + dakuten omission)
                TakuCase("かつこう", "英語のきれいな", "かつこう", "", "学校"),
                TakuCase("かつこう", "奇抜できれいな", "かつこう", "", "格好"),
            )

            var hits = 0
            var poolMisses = 0
            for (c in takuCases) {
                val orig = com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateDisplayMerger.merge(
                    engine.getCandidatesOriginal(
                        input = c.reading,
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
                )
                val pool = JointCandidatePoolBuilder.buildPool(c.reading, orig, maxPoolSize = 8)
                val inOrig = orig.any { it.string == c.expected }
                val inPool = pool.any { it.surface == c.expected }
                val reranked = reranker.rerank(
                    leftContext = c.left,
                    rightContext = c.right,
                    rawInput = c.reading,
                    style = "standard",
                    candidates = pool,
                    timeoutMs = 200L,
                )
                val merged = if (reranked != null) {
                    JointCandidatePoolBuilder.mergeRerankedWithRemainder(reranked, orig)
                } else orig
                val a1 = orig.firstOrNull()?.string ?: ""
                val c1 = merged.firstOrNull()?.string ?: ""
                val ok = c1 == c.expected
                if (ok) hits++
                if (!inPool) poolMisses++
                println("TAKU910 | ${if (ok) "PASS" else "MISS"} | [${c.left}]${c.reading}[${c.right}] | exp=${c.expected} | A1=$a1 -> C1=$c1 | inPool=$inPool(inOrig=$inOrig) | pool=[${pool.joinToString(",") { it.surface }}]")
            }
            println("TAKU910_SUMMARY | hits=$hits/${takuCases.size} poolMisses=$poolMisses")
        } finally {
            scorer.close()
        }
    }

    @Test
    fun runSuiteDWithRealLayerCReranker() = runBlocking {
        assumeTrue(
            "Skipping Full Suite D Layer C benchmark unless -Dsumire.suited.enable=true",
            System.getProperty("sumire.suited.enable") == "true",
        )
        val gguf = resolveGgufFile()
        require(gguf.isFile) { "GGUF model not found: ${gguf.absolutePath}" }

        val inputPath = System.getProperty("sumire.suited.file")
            ?: "/Users/kazuma/JapaneseJointIME/benchmarks/suite_d/suite_d_v1.jsonl"
        val outPath = System.getProperty("sumire.suited.out")
            ?: "/Users/kazuma/JapaneseJointIME/benchmarks/suite_d/reports/phase2_preview_raw.json"
        val tag = System.getProperty("sumire.suited.tag") ?: "layer_c_${gguf.nameWithoutExtension}"
        val style = System.getProperty("sumire.reranker.style") ?: "standard"
        val alpha = System.getProperty("sumire.reranker.alpha")?.toFloatOrNull() ?: 0.0f
        val modeInt = when ((System.getProperty("sumire.reranker.mode") ?: "auto").lowercase()) {
            "fim" -> ImeRerankerEngine.MODE_FIM
            "prose" -> ImeRerankerEngine.MODE_PROSE
            else -> ImeRerankerEngine.MODE_AUTO
        }

        val gson = Gson()
        val cases = File(inputPath).readLines()
            .filter { it.isNotBlank() }
            .map { gson.fromJson(it, SuiteDCase::class.java) }

        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 4,
            preferredMode = modeInt,
            defaultStyle = style,
            lengthPenalty = alpha,
        )
        require(scorer.load(gguf.absolutePath, threads = 4)) {
            "Failed to load GGUF: ${gguf.absolutePath}"
        }
        val effectiveMode = scorer.effectiveMode()
        println("SUITE_D_LAYER_C | model=${gguf.name} effectiveMode=$effectiveMode style='$style' alpha=$alpha")

        try {
            val oracleCache = HashMap<String, String>()
            for (c in cases) {
                if (c.target_reading !in oracleCache) {
                    oracleCache[c.target_reading] = engine.getCandidatesWithoutPrediction(
                        input = c.target_reading,
                        n = 1,
                        enabledDictionaryCategories = emptySet(),
                        userDictionaryRepository = userDict,
                        learnRepository = null,
                        isOmissionSearchEnable = false,
                        enableTypoCorrectionJapaneseFlick = false,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        beamWidth = 20,
                        predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
                    ).firstOrNull()?.string ?: c.target_reading
                }
            }

            val aRows = ArrayList<CaseRecord>(cases.size)
            val acRows = ArrayList<CaseRecord>(cases.size)
            val abcRows = ArrayList<CaseRecord>(cases.size)

            // Warmup
            for (w in cases.take(3)) {
                scorer.scoreCandidates(w.left_context, w.right_context, w.raw_input, w.expected_surfaces.ifEmpty { listOf(w.raw_input) }, style, 200L)
            }

            val fusionCfg = JointCandidateFusion.Config()

            for (c in cases) {
                val tA0 = System.nanoTime()
                // Ask for n=16 (matching production IME candidate strip) so homophone variants reach the K=12 rerank pool.
                var capturedChunkLattice: ChunkLattice? = null
                val layerACands = engine.getCandidates(
                    input = c.raw_input,
                    n = 16,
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
                    chunkLatticeCollector = { capturedChunkLattice = it },
                )
                val aMs = (System.nanoTime() - tA0) / 1e6

                // Phase 1b (+0 MB): Run Nazuna chunk-lattice beam search on ambiguous multi-clause inputs.
                val beamRes = if (capturedChunkLattice != null) {
                    BunsetsuNazunaBeamDecoder.decode(
                        scorer = scorer,
                        lattice = capturedChunkLattice!!,
                        leftContext = c.left_context,
                        rightContext = c.right_context,
                        rawInput = c.raw_input,
                        style = style,
                        timeoutMs = 150L,
                    )
                } else {
                    BunsetsuNazunaBeamDecoder.BeamDecodeResult(emptyList(), 0.0, false)
                }
                val beamCands = beamRes.candidates
                val beamMs = beamRes.elapsedMs

                val oracleSurf = oracleCache[c.target_reading] ?: c.target_reading
                aRows.add(
                    CaseRecord(
                        id = c.id,
                        subsuite = c.subsuite,
                        rawInput = c.raw_input,
                        cleanPrefixReading = c.clean_prefix_reading,
                        targetReading = c.target_reading,
                        expectedSurfaces = c.expected_surfaces,
                        acceptableSurfaces = c.acceptable_surfaces,
                        homophoneTraps = c.homophone_traps,
                        isCleanComplete = c.is_clean_complete,
                        oracleSurface = oracleSurf,
                        top5 = layerACands.take(5).map { it.toSnap() },
                        layerAMs = round3(aMs),
                        rerankMs = 0.0,
                        totalMs = round3(aMs),
                    )
                )

                // --- Mode AC: Layer A Pool + Phase 1b Beam + Layer C Reranker ---
                val poolA = JointCandidatePoolBuilder.buildPool(
                    rawInput = c.raw_input,
                    layerACandidates = layerACands,
                    layerBVerified = emptyList(),
                    beamCandidates = beamCands,
                )
                val acRes = if (poolA.size > 1) {
                    val rawScores = scorer.scoreCandidates(
                        leftContext = CandidateReranker.clipLeftContext(c.left_context),
                        rightContext = CandidateReranker.clipRightContext(c.right_context),
                        rawInput = c.raw_input,
                        candidates = poolA.map { it.surface },
                        style = style,
                        timeoutMs = 150L,
                    )
                    if (rawScores != null && !rawScores.timedOut && rawScores.scores.size == poolA.size) {
                        val fused = JointCandidateFusion.fuseAndRank(
                            poolA,
                            rawScores.scores,
                            fusionCfg,
                            hasExternalContext = c.left_context.isNotEmpty() || c.right_context.isNotEmpty(),
                            rawInputLength = c.raw_input.length,
                        )
                        val merged = if (fused != null) {
                            JointCandidatePoolBuilder.mergeRerankedWithRemainder(fused.map { it.input.candidate }, layerACands)
                        } else layerACands
                        val snaps = poolA.indices.map { i -> poolA[i].toFeatureSnap(rawScores.scores[i]) }
                        Triple(merged, snaps, rawScores.elapsedMs)
                    } else {
                        Triple(layerACands, emptyList(), rawScores?.elapsedMs ?: 0.0)
                    }
                } else {
                    Triple(layerACands, emptyList(), 0.0)
                }
                acRows.add(
                    CaseRecord(
                        id = c.id,
                        subsuite = c.subsuite,
                        rawInput = c.raw_input,
                        cleanPrefixReading = c.clean_prefix_reading,
                        targetReading = c.target_reading,
                        expectedSurfaces = c.expected_surfaces,
                        acceptableSurfaces = c.acceptable_surfaces,
                        homophoneTraps = c.homophone_traps,
                        isCleanComplete = c.is_clean_complete,
                        oracleSurface = oracleSurf,
                        top5 = acRes.first.take(5).map { it.toSnap() },
                        poolFeatures = acRes.second,
                        layerAMs = round3(aMs),
                        rerankMs = round3(beamMs + acRes.third),
                        totalMs = round3(aMs + beamMs + acRes.third),
                    )
                )

                // --- Mode ABC: Layer A + Layer B Neural + Layer C Reranker ---
                val corr = correctorCurrent
                val verified = if (corr != null) {
                    val topK = corr.correctTopK(c.raw_input, KanaTypoMode.FLICK)
                    if (!topK.hasCorrections) emptyList() else {
                        val baseNoPred = engine.getCandidatesWithoutPrediction(
                            input = c.raw_input,
                            n = 1,
                            enabledDictionaryCategories = emptySet(),
                            userDictionaryRepository = userDict,
                            learnRepository = null,
                            isOmissionSearchEnable = true,
                            enableTypoCorrectionJapaneseFlick = true,
                            typoCorrectionOffsetScore = 3000,
                            omissionSearchOffsetScore = 1900,
                            beamWidth = 20,
                            predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
                        )
                        val evaluated = topK.candidates.map { rc ->
                            ViterbiCorrectionVerifier.EvaluatedReading(
                                readingCandidate = rc,
                                convertedCandidates = engine.getCandidatesWithoutPrediction(
                                    input = rc.reading,
                                    n = KanaTypoCandidateMerger.MAX_CORRECTION_CANDIDATES,
                                    enabledDictionaryCategories = emptySet(),
                                    userDictionaryRepository = userDict,
                                    learnRepository = null,
                                    isOmissionSearchEnable = true,
                                    enableTypoCorrectionJapaneseFlick = false,
                                    typoCorrectionOffsetScore = 3000,
                                    omissionSearchOffsetScore = 1900,
                                    beamWidth = 20,
                                    predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
                                ),
                            )
                        }
                        ViterbiCorrectionVerifier.verifyAndSelect(
                            originalInput = c.raw_input,
                            originalNormalized = topK.normalizedInput,
                            originalConverted = baseNoPred,
                            evaluatedReadings = evaluated,
                        )
                    }
                } else emptyList()

                val baseAB = if (verified.isNotEmpty()) {
                    KanaTypoCandidateMerger.mergeWithOriginal(layerACands, verified.map { it.candidate })
                } else layerACands

                val poolABC = JointCandidatePoolBuilder.buildPool(
                    rawInput = c.raw_input,
                    layerACandidates = layerACands,
                    layerBVerified = verified,
                    beamCandidates = beamCands,
                )
                val abcRes = if (poolABC.size > 1) {
                    val rawScores = scorer.scoreCandidates(
                        leftContext = CandidateReranker.clipLeftContext(c.left_context),
                        rightContext = CandidateReranker.clipRightContext(c.right_context),
                        rawInput = c.raw_input,
                        candidates = poolABC.map { it.surface },
                        style = style,
                        timeoutMs = 150L,
                    )
                    if (rawScores != null && !rawScores.timedOut && rawScores.scores.size == poolABC.size) {
                        val fused = JointCandidateFusion.fuseAndRank(
                            poolABC,
                            rawScores.scores,
                            fusionCfg,
                            hasExternalContext = c.left_context.isNotEmpty() || c.right_context.isNotEmpty(),
                            rawInputLength = c.raw_input.length,
                        )
                        val merged = if (fused != null) {
                            JointCandidatePoolBuilder.mergeRerankedWithRemainder(fused.map { it.input.candidate }, baseAB)
                        } else baseAB
                        val snaps = poolABC.indices.map { i -> poolABC[i].toFeatureSnap(rawScores.scores[i]) }
                        Triple(merged, snaps, rawScores.elapsedMs)
                    } else {
                        Triple(baseAB, emptyList(), rawScores?.elapsedMs ?: 0.0)
                    }
                } else {
                    Triple(baseAB, emptyList(), 0.0)
                }
                abcRows.add(
                    CaseRecord(
                        id = c.id,
                        subsuite = c.subsuite,
                        rawInput = c.raw_input,
                        cleanPrefixReading = c.clean_prefix_reading,
                        targetReading = c.target_reading,
                        expectedSurfaces = c.expected_surfaces,
                        acceptableSurfaces = c.acceptable_surfaces,
                        homophoneTraps = c.homophone_traps,
                        isCleanComplete = c.is_clean_complete,
                        oracleSurface = oracleSurf,
                        top5 = abcRes.first.take(5).map { it.toSnap() },
                        poolFeatures = abcRes.second,
                        layerAMs = round3(aMs),
                        rerankMs = round3(beamMs + abcRes.third),
                        totalMs = round3(aMs + beamMs + abcRes.third),
                    )
                )
            }

            val isoNow = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date())

            val payload = linkedMapOf<String, Any>(
                "benchmark" to "Sumire Joint IME Suite D v1 (Layer C Full Reranker)",
                "tag" to tag,
                "gguf_model" to gguf.name,
                "effective_mode" to effectiveMode,
                "generated_at_utc" to isoNow,
                "case_count" to cases.size,
                "modes" to linkedMapOf(
                    "A_pred_standard" to aRows,
                    "AC_rerank_standard" to acRows,
                    "ABC_rerank_standard" to abcRows,
                ),
            )
            val outFile = File(outPath)
            outFile.parentFile?.mkdirs()
            outFile.writeText(GsonBuilder().disableHtmlEscaping().create().toJson(payload), Charsets.UTF_8)
            println("SUITE_D_FULL_RAW_JSON=${outFile.absolutePath}")
        } finally {
            scorer.close()
        }
    }

    private fun Candidate.toSnap() = CandidateSnap(
        surface = string,
        yomi = yomi ?: "",
        type = type.toInt(),
        length = length.toInt(),
        score = score,
        correctionMask = correctionMask,
        standaloneUnigramMatched = standaloneUnigramMatched,
    )

    private fun RerankCandidateInput.toFeatureSnap(lmScore: Float) = PoolFeatureSnap(
        surface = surface,
        reading = reading,
        viterbiCost = viterbiCost,
        typoChannelCost = typoChannelCost,
        predictedExtraChars = predictedExtraChars,
        isUserOrLearnedExact = isUserOrLearnedExact,
        isStandaloneUnigram = isStandaloneUnigram,
        sourceBucket = sourceBucket.name,
        lmScore = lmScore,
    )

    private fun round3(v: Double): Double = kotlin.math.round(v * 1000.0) / 1000.0
}
