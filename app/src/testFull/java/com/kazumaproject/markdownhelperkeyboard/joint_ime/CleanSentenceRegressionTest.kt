package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.ai.ImeRerankerEngine
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.Int8BilinearLexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CleanSentenceRegressionTest {

    companion object {
        private lateinit var engine: KanaKanjiEngine
        private lateinit var userDict: UserDictionaryRepository

        private fun resolveBundledGguf(): File? = listOf(
            File("build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
            File("app/build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
            File("/Users/kazuma/JapaneseReranker/artifacts/gguf/nazuna-xsmall-q4_k_m.gguf"),
        ).firstOrNull { it.isFile }

        private fun resolveLexFile(): File? = listOf(
            File("src/full/assets/${Int8BilinearLexicalEdgeScorer.ASSET_PATH}"),
            File("app/src/full/assets/${Int8BilinearLexicalEdgeScorer.ASSET_PATH}"),
        ).firstOrNull { it.isFile }

        @BeforeClass
        @JvmStatic
        fun setUpClass() = runBlocking {
            engine = TestEngineFactory.create()
            userDict = mock()
            whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
            Unit
        }
    }

    @Test
    fun lexicalScorerPreservesEverydayCleanSentencesOnJvm() = runBlocking {
        val lexFile = resolveLexFile()
        org.junit.Assume.assumeTrue("Lexical scorer asset not found", lexFile != null && lexFile.isFile)
        val lexScorer = Int8BilinearLexicalEdgeScorer.fromFile(lexFile!!)
        val predCfg = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )
        try {
            engine.configureLexicalEdgeScorer(lexScorer)
            val expectedTop1s = listOf(
                "わたしのなまえはなかのです" to "私の名前は中野です",
                "わたしはなかのです" to "私は中野です",
                "わたしはうえのです" to "私は上野です",
                "わたしのなまえはたなかです" to "私の名前は田中です",
                "わたしのなまえはすずきです" to "私の名前は鈴木です",
                "わたしのなまえはやまだです" to "私の名前は山田です",
                "きょうはいいてんきですね" to "今日はいい天気ですね",
                "あめがふってきました" to "雨が降ってきました",
            )
            for ((reading, expected) in expectedTop1s) {
                val cands = engine.getCandidates(
                    input = reading,
                    n = 16,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = predCfg,
                )
                org.junit.Assert.assertEquals("Layer A+Lex Rank #1 mismatch for $reading", expected, cands.firstOrNull()?.string)
            }
        } finally {
            engine.configureLexicalEdgeScorer(LexicalEdgeScorer.NO_OP)
        }
    }

    @Test
    fun truncatedPos1924NoFragmentsAreExcludedAcrossPredictionAndExactPaths() = runBlocking {
        val predCfg = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )
        val sakuraCandidates = engine.getCandidates(
            input = "さくら",
            n = 16,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = true,
            enableTypoCorrectionJapaneseFlick = true,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            predictionConfig = predCfg,
        )
        org.junit.Assert.assertFalse(
            "Truncated POS 1924 fragment 桜の must not appear in さくら predictions",
            sakuraCandidates.any { it.string == "桜の" && it.leftId == 1924.toShort() && it.rightId == 1924.toShort() },
        )
        for ((reading, forbiddenSurface) in listOf("なかの" to "仲の", "うえの" to "上の")) {
            val predCands = engine.getCandidates(
                input = reading,
                n = 16,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userDict,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = true,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
                predictionConfig = predCfg,
            )
            org.junit.Assert.assertFalse(
                "Truncated POS 1924 fragment $forbiddenSurface must not appear in $reading prediction candidates",
                predCands.any { it.string == forbiddenSurface && it.leftId == 1924.toShort() && it.rightId == 1924.toShort() },
            )
            val convCands = engine.getCandidatesWithoutPrediction(
                input = reading,
                n = 16,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userDict,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = true,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
                predictionConfig = predCfg.copy(japanesePredictionEnabled = false),
            )
            org.junit.Assert.assertFalse(
                "Truncated POS 1924 fragment $forbiddenSurface must not appear in $reading conversion candidates",
                convCands.any { it.string == forbiddenSurface && it.leftId == 1924.toShort() && it.rightId == 1924.toShort() },
            )
        }
    }

    @Test
    fun diagnoseCleanSentencesAcrossPipelineStages() = runBlocking {
        val lexFile = resolveLexFile()
        org.junit.Assume.assumeTrue("Lexical scorer asset not found", lexFile != null && lexFile.isFile)
        val gguf = resolveBundledGguf()
        org.junit.Assume.assumeTrue("GGUF model not found", gguf != null && gguf.isFile)
        val lexScorer = Int8BilinearLexicalEdgeScorer.fromFile(lexFile!!)
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 4,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        org.junit.Assume.assumeTrue(
            "Native reranker JNI unavailable on host",
            runCatching { scorer.load(gguf!!.absolutePath, threads = 4) }.getOrDefault(false),
        )
        val reranker = ProseBayesianCandidateReranker(scorer, JointCandidateFusion.Config())

        val cases = listOf(
            // Dakuten omission sentences (pure omission without external context)
            "わたしのなまえはなかのてす" to setOf("私の名前は中野です"),
            "きょうはいいてんきてすね" to setOf("今日はいい天気ですね", "今日は良い天気ですね"),
            "よろしくおねかいします" to setOf("よろしくお願いします", "宜しくお願いします"),
            "あしたかいきかあります" to setOf("明日会議があります"),
            "あめかふってきました" to setOf("雨が降ってきました"),
            "てんしゃかおくれました" to setOf("電車が遅れました"),

            // Proper names & self-introductions
            "わたしのなまえはなかのです" to setOf("私の名前は中野です"),
            "わたしのなまえはたなかです" to setOf("私の名前は田中です"),
            "わたしのなまえはさとうです" to setOf("私の名前は佐藤です"),
            "わたしのなまえはすずきです" to setOf("私の名前は鈴木です"),
            "わたしのなまえはやまだです" to setOf("私の名前は山田です"),
            "わたしのなまえはたかはしです" to setOf("私の名前は高橋です"),
            "わたしのなまえはわたなべです" to setOf("私の名前は渡辺です"),
            "わたしのなまえはいとうです" to setOf("私の名前は伊藤です"),
            "わたしのなまえはなかむらです" to setOf("私の名前は中村です"),
            "わたしのなまえはこばやしです" to setOf("私の名前は小林です"),
            "とうきょうとちよだく" to setOf("東京都千代田区"),
            "おおさかしきたく" to setOf("大阪市北区"),
            "かながわけんよこはまし" to setOf("神奈川県横浜市"),
            // Everyday greetings & business
            "きょうはいいてんきですね" to setOf("今日はいい天気ですね", "今日は良い天気ですね"),
            "よろしくおねがいします" to setOf("よろしくお願いします", "宜しくお願いします"),
            "あしたかいぎがあります" to setOf("明日会議があります"),
            "でんしゃがおくれました" to setOf("電車が遅れました"),
            "おつかれさまです" to setOf("お疲れ様です", "お疲れさまです"),
            "ありがとうございます" to setOf("ありがとうございます"),
            "もうしわけありません" to setOf("申し訳ありません"),
            "ごかくにんおねがいします" to setOf("ご確認お願いします", "ご確認をお願いします"),
            "しょうしょうおまちください" to setOf("少々お待ちください", "少々お待ち下さい"),
            "いつもおせわになっております" to setOf("いつもお世話になっております"),
            "ほんじつはありがとうございました" to setOf("本日はありがとうございました"),
            "またれんらくします" to setOf("また連絡します"),
            // Daily life & Sumire regression inputs
            "けいたいでにほんごをへんかんする" to setOf("携帯で日本語を変換する"),
            "わたしはきのうともだちとえきまえであいました" to setOf("私は昨日友達と駅前で会いました", "私は昨日友だちと駅前で会いました"),
            "このあぷりのへんかんこうほをこうそくにしたい" to setOf("このアプリの変換候補を高速にしたい"),
            "にほんごにゅうりょくのてすとです" to setOf("日本語入力のテストです"),
            "あさごはんをたべました" to setOf("朝ごはんを食べました", "朝ご飯を食べました"),
            "いまからかえります" to setOf("今から帰ります"),
            "きのうはえいがをみました" to setOf("昨日は映画を見ました"),
            "あめがふってきました" to setOf("雨が降ってきました"),
            "かぜぐすりがよくききます" to setOf("風邪薬がよく効きます"),
            "かいしゃにいってきます" to setOf("会社に行ってきます"),
            "ともだちとごはんをたべる" to setOf("友達とご飯を食べる", "友達とごはんを食べる"),
            "らいしゅうのげつようびにあいましょう" to setOf("来週の月曜日に会いましょう"),
            "しゃしんをとりました" to setOf("写真を撮りました"),
            "でんわをかけました" to setOf("電話をかけました", "電話を掛けました"),
            "えきまであるいていきます" to setOf("駅まで歩いていきます", "駅まで歩いて行きます"),
            "あたらしいすまほをかいました" to setOf("新しいスマホを買いました"),
            "こんばんのゆうはんはかれーです" to setOf("今晩の夕飯はカレーです"),
            "しゅくだいをわすれました" to setOf("宿題を忘れました"),
            "じかんがたりません" to setOf("時間が足りません"),
            "てんきよほうをみました" to setOf("天気予報を見ました"),
            "へやをそうじしました" to setOf("部屋を掃除しました"),
            "おんがくをきいています" to setOf("音楽を聴いています", "音楽を聞いています"),
            "ほんをよんでいます" to setOf("本を読んでいます"),
            "にほんごのべんきょうをしています" to setOf("日本語の勉強をしています"),
            "かれがくるまでまつ" to setOf("彼が来るまで待つ"),
        )

        var baseAOk = 0
        var baseCOk = 0
        var lexAOk = 0
        var lexCOk = 0
        var regressedByC = 0
        var improvedByC = 0
        var regressedByLex = 0
        var improvedByLex = 0

        try {
            val predCfg = PredictionConfig(
                japanesePredictionEnabled = true,
                aggressiveness = PredictionAggressiveness.STANDARD,
            )

            for ((reading, expected) in cases) {
                engine.configureLexicalEdgeScorer(LexicalEdgeScorer.NO_OP)
                val baseA = engine.getCandidates(
                    input = reading,
                    n = 16,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = predCfg,
                )
                val basePool = JointCandidatePoolBuilder.buildPool(reading, baseA, maxPoolSize = 8)
                val baseReranked = reranker.rerank("", "", reading, "standard", basePool, timeoutMs = 500L)
                val baseFinal = if (baseReranked != null) {
                    JointCandidatePoolBuilder.mergeRerankedWithRemainder(baseReranked, baseA)
                } else baseA

                engine.configureLexicalEdgeScorer(lexScorer)
                val lexA = engine.getCandidates(
                    input = reading,
                    n = 16,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = predCfg,
                )
                val lexPool = JointCandidatePoolBuilder.buildPool(reading, lexA, maxPoolSize = 8)
                val lexReranked = reranker.rerank("", "", reading, "standard", lexPool, timeoutMs = 500L)
                val lexFinal = if (lexReranked != null) {
                    JointCandidatePoolBuilder.mergeRerankedWithRemainder(lexReranked, lexA)
                } else lexA

                val bA1 = baseA.firstOrNull()?.string.orEmpty()
                val bC1 = baseFinal.firstOrNull()?.string.orEmpty()
                val lA1 = lexA.firstOrNull()?.string.orEmpty()
                val lC1 = lexFinal.firstOrNull()?.string.orEmpty()

                val bAOk = bA1 in expected
                val bCOk = bC1 in expected
                val lAOk = lA1 in expected
                val lCOk = lC1 in expected
                if (bAOk) baseAOk++
                if (bCOk) baseCOk++
                if (lAOk) lexAOk++
                if (lCOk) lexCOk++
                if (lAOk && !lCOk) regressedByC++
                if (!lAOk && lCOk) improvedByC++
                if (bAOk && !lAOk) regressedByLex++
                if (!bAOk && lAOk) improvedByLex++

                if (!lCOk || (bAOk && !lAOk) || (lAOk && !lCOk) || (!lAOk && lCOk)) {
                    val tag = when {
                        lAOk && !lCOk -> "REGRESS_C"
                        bAOk && !lAOk -> "REGRESS_LEX"
                        !lAOk && lCOk -> "WIN_C"
                        !bAOk && lAOk -> "WIN_LEX"
                        else -> "MISS_ALL"
                    }
                    println("DIAG | $tag | $reading | exp=$expected | BaseA=$bA1 | LexA=$lA1 | LexC=$lC1")
                    val lmRes = scorer.scoreCandidates("", "", reading, lexPool.map { it.surface }, timeoutMs = 500L)
                    if (lmRes != null) {
                        val fused = JointCandidateFusion.fuseAndRank(lexPool, lmRes.scores, hasExternalContext = false, rawInputLength = reading.length)
                        println("  FusedTop4: ${fused?.take(4)?.map { "${it.input.surface}(lm=${"%.2f".format(it.lmScore)},vit=${"%.2f".format(it.zVit)},fin=${"%.2f".format(it.finalScore)})" }}")
                    }
                }
            }
            println("SUMMARY | N=${cases.size} | BaseA=$baseAOk | BaseC=$baseCOk | LexA=$lexAOk | LexC=$lexCOk | C_win=$improvedByC C_reg=$regressedByC | Lex_win=$improvedByLex Lex_reg=$regressedByLex")
            // Hard regression guards: critical everyday conversions must stay Rank #1.
            org.junit.Assert.assertTrue("Expected LexC ($lexCOk) > BaseA ($baseAOk)", lexCOk > baseAOk)
            org.junit.Assert.assertEquals("Expected zero LexicalEdgeScorer clean regressions", 0, regressedByLex)
            // Verify user-reported surname sentences explicitly stay Rank #1
            for ((reading, expectedTop1) in listOf(
                "わたしのなまえはなかのです" to "私の名前は中野です",
                "わたしのなまえはなかのてす" to "私の名前は中野です",
                "わたしはなかのです" to "私は中野です",
                "わたしはうえのです" to "私は上野です",
                "わたしのなまえはたなかです" to "私の名前は田中です",
                "わたしのなまえはすずきです" to "私の名前は鈴木です",
                "わたしのなまえはやまだです" to "私の名前は山田です",
            )) {
                val cands = engine.getCandidates(
                    input = reading,
                    n = 16,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = predCfg,
                )
                val pool = JointCandidatePoolBuilder.buildPool(reading, cands, maxPoolSize = 8)
                val reranked = reranker.rerank("", "", reading, "standard", pool, timeoutMs = 500L)
                val finalTop1 = (if (reranked != null) {
                    JointCandidatePoolBuilder.mergeRerankedWithRemainder(reranked, cands)
                } else cands).firstOrNull()?.string
                org.junit.Assert.assertEquals("Rank #1 mismatch for $reading", expectedTop1, finalTop1)
            }

            // Verify contextual stability across editor variations, OOV emoji/rare kanji, and
            // right-boundary cursor splits.
            data class ContextualCase(
                val left: String,
                val right: String,
                val reading: String,
                val expected: String,
            )
            val contextualCases = listOf(
                ContextualCase("私は", "", "なかのです", "中野です"),
                ContextualCase("だから複数のフレームにすれば", "", "れんぶんせつ", "連文節"),
                ContextualCase("だから複数のフレームにすれば", "", "れんぶんせつを", "連文節を"),
                ContextualCase(" だから複数のフレームにすれば", "", "れんぶんせつを", "連文節を"),
                ContextualCase("- だから複数のフレームにすれば", "", "れんぶんせつを", "連文節を"),
                ContextualCase("だから複数のフレームにすれば", "。", "れんぶんせつを", "連文節を"),
                ContextualCase("単一フレームでは難しい。だから複数のフレームにすれば", "", "れんぶんせつを", "連文節を"),
                ContextualCase("フレームにすれば", "", "れんぶんせつを", "連文節を"),
                ContextualCase("", "😊", "きのうはえいがをみました", "昨日は映画を見ました"),
                ContextualCase("間違って", "会場に行ってしまった", "ひろうえんの", "披露宴の"),
                ContextualCase("弊社が", "生き残るには", "このさき", "この先"),
            )
            for (tc in contextualCases) {
                val cands = engine.getCandidates(
                    input = tc.reading,
                    n = 16,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = predCfg,
                )
                val pool = JointCandidatePoolBuilder.buildPool(tc.reading, cands, maxPoolSize = 5)
                val reranked = reranker.rerank(tc.left, tc.right, tc.reading, "standard", pool, timeoutMs = 500L)
                val finalTop1 = (if (reranked != null) {
                    JointCandidatePoolBuilder.mergeRerankedWithRemainder(reranked, cands)
                } else cands).firstOrNull()?.string
                org.junit.Assert.assertEquals(
                    "Contextual Rank #1 mismatch for L='${tc.left}' in='${tc.reading}' R='${tc.right}'",
                    tc.expected,
                    finalTop1,
                )
            }

            // Verify real-GGUF notation stability across zero-context and left contexts for
            // standard / formal / kana styles.
            val styleContexts = listOf("", "これは", "東京の", "ランチの", "本当に", "ここ")
            val osusumeNoCands = engine.getCandidatesWithoutPrediction(
                input = "おすすめの",
                n = 16,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userDict,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = true,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
                predictionConfig = predCfg.copy(japanesePredictionEnabled = false),
            )
            val osusumeNoPool = JointCandidatePoolBuilder.buildPool("おすすめの", osusumeNoCands, maxPoolSize = 5)
            for ((style, expectedSurface) in listOf("standard" to "おすすめの", "formal" to "お勧めの", "kana" to "おすすめの")) {
                for (left in styleContexts) {
                    val reranked = reranker.rerank(left, "", "おすすめの", style, osusumeNoPool, timeoutMs = 500L)
                    val top1 = (if (reranked != null) {
                        JointCandidatePoolBuilder.mergeRerankedWithRemainder(reranked, osusumeNoCands)
                    } else osusumeNoCands).firstOrNull()?.string
                    org.junit.Assert.assertEquals(
                        "Style wobble on おすすめの (style=$style, left='$left')",
                        expectedSurface,
                        top1,
                    )
                }
            }

            // Regression: standard-style hiragana stability guard must not suppress contextual
            // katakana (`目元に` + `ますから` -> `マスカラ`) or katakana+particle phrases
            // (`動物園で` + `いるかの` -> `イルカの`), both prediction ON and OFF.
            data class ContextualKatakanaCase(val left: String, val input: String, val expected: String)
            val contextualKatakanaCases = listOf(
                ContextualKatakanaCase("目元に", "ますから", "マスカラ"),
                ContextualKatakanaCase("動物園で", "いるかの", "イルカの"),
            )
            for (kc in contextualKatakanaCases) {
                for (predEnabled in listOf(false, true)) {
                    val cands = if (predEnabled) {
                        engine.getCandidates(
                            input = kc.input,
                            n = 16,
                            enabledDictionaryCategories = emptySet(),
                            userDictionaryRepository = userDict,
                            learnRepository = null,
                            isOmissionSearchEnable = true,
                            enableTypoCorrectionJapaneseFlick = true,
                            typoCorrectionOffsetScore = 3000,
                            omissionSearchOffsetScore = 1900,
                            beamWidth = 20,
                            predictionConfig = predCfg.copy(japanesePredictionEnabled = true),
                        )
                    } else {
                        engine.getCandidatesWithoutPrediction(
                            input = kc.input,
                            n = 16,
                            enabledDictionaryCategories = emptySet(),
                            userDictionaryRepository = userDict,
                            learnRepository = null,
                            isOmissionSearchEnable = true,
                            enableTypoCorrectionJapaneseFlick = true,
                            typoCorrectionOffsetScore = 3000,
                            omissionSearchOffsetScore = 1900,
                            beamWidth = 20,
                            predictionConfig = predCfg.copy(japanesePredictionEnabled = false),
                        )
                    }
                    val pool = JointCandidatePoolBuilder.buildPool(kc.input, cands, maxPoolSize = 5)
                    val reranked = reranker.rerank(kc.left, "", kc.input, "standard", pool, timeoutMs = 500L)
                    val top1 = (if (reranked != null) {
                        JointCandidatePoolBuilder.mergeRerankedWithRemainder(reranked, cands)
                    } else cands).firstOrNull()?.string
                    org.junit.Assert.assertEquals(
                        "Standard style must not suppress katakana conversion for ${kc.left}+${kc.input} (pred=$predEnabled)",
                        kc.expected,
                        top1,
                    )
                }
            }

            // Regression: explicit `formal` style must preserve semantic homophone disambiguation
            // (`贅沢で` + `りっち` -> `リッチ`, `ほんの` + `さっき` -> `さっき`) while still
            // applying consistent kanji orthography at line-start and in context (`ばら` -> `薔薇`).
            data class FormalCheck(val left: String, val input: String, val expected: String)
            for (fc in listOf(
                FormalCheck("贅沢で", "りっち", "リッチ"),
                FormalCheck("ほんの", "さっき", "さっき"),
                FormalCheck("", "ばら", "薔薇"),
                FormalCheck("庭に", "ばら", "薔薇"),
            )) {
                val cands = engine.getCandidatesWithoutPrediction(
                    input = fc.input,
                    n = 16,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = predCfg.copy(japanesePredictionEnabled = false),
                )
                if (fc.input == "ばら" && fc.left.isEmpty()) {
                    org.junit.Assert.assertTrue(
                        "Expected IME line-start short-word helper to allow reranking ばら under formal",
                        JointCandidateFusion.hasExplicitStyleScriptPairInTopCandidates(
                            candidates = cands,
                            style = "formal",
                            reading = "ばら",
                            limit = 5,
                        ),
                    )
                }
                val pool = JointCandidatePoolBuilder.buildPool(fc.input, cands, maxPoolSize = 5)
                val reranked = reranker.rerank(fc.left, "", fc.input, "formal", pool, timeoutMs = 500L)
                val top1 = (if (reranked != null) {
                    JointCandidatePoolBuilder.mergeRerankedWithRemainder(reranked, cands)
                } else cands).firstOrNull()?.string
                org.junit.Assert.assertEquals(
                    "Formal style mismatch for L='${fc.left}' in='${fc.input}'",
                    fc.expected,
                    top1,
                )
            }
        } finally {
            engine.configureLexicalEdgeScorer(LexicalEdgeScorer.NO_OP)
            scorer.close()
        }
    }
}
