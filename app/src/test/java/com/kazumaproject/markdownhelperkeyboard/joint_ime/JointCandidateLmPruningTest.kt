package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_EMOJI
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_LITERAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KATAKANA
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PREDICTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_SINGLE_KANJI
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_SYMBOL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TEXT_MACRO
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_TEMPLATE
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.WholeSentenceDisplayLimitPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassFlags
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
import com.sun.management.ThreadMXBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import java.util.Locale

class JointCandidateLmPruningTest {

    private fun cand(
        surface: String,
        score: Int,
        reading: String,
        type: Byte = CANDIDATE_TYPE_CONVERSION,
        leftId: Short? = 1,
        mask: Int = 0,
        standalone: Boolean = false,
        origins: Set<CandidateDictionaryOrigin> = emptySet(),
        fullLength: Int = reading.length,
    ) = Candidate(
        string = surface,
        type = type,
        length = reading.length.coerceAtMost(255).toUByte(),
        score = score,
        yomi = reading,
        leftId = leftId,
        rightId = leftId,
        correctionMask = mask,
        standaloneUnigramMatched = standalone,
        dictionaryOrigins = if (origins.isEmpty()) com.kazumaproject.markdownhelperkeyboard.converter.candidate.dictionaryOriginsForType(type) else origins,
        fullLength = fullLength,
    )

    private fun input(
        surface: String,
        score: Int,
        reading: String,
        type: Byte = CANDIDATE_TYPE_CONVERSION,
        leftId: Short? = 1,
        mask: Int = 0,
        userOrLearned: Boolean = false,
        standalone: Boolean = false,
        bucket: CandidatePoolBucket = CandidatePoolBucket.LAYER_A_BASE,
        typoCost: Float = 0f,
    ): RerankCandidateInput {
        val c = cand(surface, score, reading, type = type, leftId = leftId, mask = mask, standalone = standalone)
        return RerankCandidateInput(
            candidate = c,
            surface = surface,
            reading = reading,
            viterbiCost = score,
            typoChannelCost = typoCost,
            predictedExtraChars = 0,
            isUserOrLearnedExact = userOrLearned,
            isStandaloneUnigram = standalone,
            sourceBucket = bucket,
        )
    }

    @Test
    fun lmNaturalnessGate_prunesHardJointAndSuppressedGarbage_andRespectsDisableFlag() {
        val reading = "あしたのかいぎのしりょう" // len 12 -> hard=13.5, joint=6.5+0.20*12=8.9
        val good = input("明日の会議の資料", 5000, reading)
        val hardGarbage = input("明日の懐疑の死霊", 5100, reading) // lmGap = 15.0 >= 13.5, vit >= refVit - 500
        val jointGarbage = input("明日の階儀の飼料", 6800, reading) // lmGap = 9.5 >= 8.9, vitDelta = 1800 >= 1500
        val validHomophone = input("明日の会議の史料", 5400, reading) // lmGap = 2.0
        val longGraceHomophone = input("明日の会議の試料", 6600, reading) // lmGap = 7.5 < 8.9 (survives via length scaling!)
        val suppressedBad = input("明日の会議の誤字", 5500, reading, mask = ConversionCorrection.JAPANESE_FLICK, typoCost = 0.75f) // suppressed, lmGap=5.0 >= 4.0

        val pool = listOf(good, validHomophone, longGraceHomophone, hardGarbage, jointGarbage, suppressedBad)
        val scores = floatArrayOf(-8.0f, -10.0f, -15.5f, -23.0f, -17.5f, -13.0f)

        val result = JointCandidateFusion.fuseAndRankWithPruning(
            candidates = pool,
            lmScores = scores,
            rawInputLength = reading.length,
        )
        assertNotNull(result)
        val kept = result!!.ranked.map { it.input.surface }
        assertTrue("Expected Rank #1 kept", "明日の会議の資料" in kept)
        assertTrue("Expected close valid homophone kept", "明日の会議の史料" in kept)
        assertTrue("Expected length-scaled joint candidate kept on long sentence", "明日の会議の試料" in kept)
        assertFalse("Expected hard LM garbage pruned", "明日の懐疑の死霊" in kept)
        assertFalse("Expected joint LM+Viterbi garbage pruned", "明日の階儀の飼料" in kept)
        assertFalse("Expected suppressed typo with large LM gap pruned", "明日の会議の誤字" in kept)
        assertEquals(
            setOf("明日の懐疑の死霊", "明日の階儀の飼料", "明日の会議の誤字"),
            result.prunedSurfaces,
        )

        // When disabled, zero surfaces are pruned.
        val disabled = JointCandidateFusion.fuseAndRankWithPruning(
            candidates = pool,
            lmScores = scores,
            config = JointCandidateFusion.Config(enableLmNaturalnessGate = false),
            rawInputLength = reading.length,
        )!!
        assertTrue(disabled.prunedSurfaces.isEmpty())
        assertEquals(pool.size, disabled.ranked.size)
    }

    @Test
    fun lmNaturalnessGate_protectsAllMandatoryClasses() {
        val reading = "さんしゅうかんやすみます"
        val personPosTable = PosClassTable(
            flagsById = LongArray(10) { idx -> if (idx == 7) PosClassFlags.PROPER_NOUN_PERSON else 0L },
            baselineInCostById = ShortArray(10) { 500 },
        )
        val rank1 = input("三週間休みます", 5000, reading)
        val numeralTwin = input("3週間休みます", 6800, reading) // lmGap = 17 but twin of rank1
        val userEntry = input("カスタム登録", 8000, reading, type = CANDIDATE_TYPE_USER_DICTIONARY, userOrLearned = true)
        val learnedEntry = input("学習履歴語", 8000, reading, type = CANDIDATE_TYPE_LEARNED_DICTIONARY, userOrLearned = true)
        val templateEntry = input("定型文★", 8000, reading, type = CANDIDATE_TYPE_USER_TEMPLATE)
        val macroEntry = input("マクロ展開", 8000, reading, type = CANDIDATE_TYPE_TEXT_MACRO)
        val standalone = input("単独一致語", 8000, reading, standalone = true)
        val hiraEcho = input(reading, 8000, reading, type = CANDIDATE_TYPE_KANA_LITERAL)
        val kataEcho = input("サンシュウカンヤスミマス", 8000, reading, type = CANDIDATE_TYPE_KATAKANA)
        val personRare = input("珍苗字", 7000, reading, leftId = 7) // lmGap = 8.0 < joint(6.5+3.5=10.0) and !isPerson skips joint rule

        val pool = listOf(rank1, numeralTwin, userEntry, learnedEntry, templateEntry, macroEntry, standalone, hiraEcho, kataEcho, personRare)
        val scores = floatArrayOf(-8.0f, -25.0f, -30.0f, -30.0f, -30.0f, -30.0f, -30.0f, -30.0f, -30.0f, -16.0f)

        val result = JointCandidateFusion.fuseAndRankWithPruning(
            candidates = pool,
            lmScores = scores,
            rawInputLength = reading.length,
            posClassTable = personPosTable,
        )!!
        val kept = result.ranked.map { it.input.surface }.toSet()
        for (surface in listOf("三週間休みます", "3週間休みます", "カスタム登録", "学習履歴語", "定型文★", "マクロ展開", "単独一致語", reading, "サンシュウカンヤスミマス", "珍苗字")) {
            assertTrue("Protected candidate '$surface' must never be pruned! pruned=${result.prunedSurfaces}", surface in kept)
        }

        // Low-LM candidate with > 500 Viterbi advantage below non-pinned Rank #1 must be protected
        // by lmHardPruneMaxViterbiAdvantage (anchorVit = rank1.viterbiCost).
        val vitWinReading = "あしたのよてい"
        val vitWinTop = input("明日の予定", 6000, vitWinReading)
        val vitWinStrong = input("明日ノ予定", 4800, vitWinReading) // 1200 below rank1 (> 500 advantage)
        val vitWinRes = JointCandidateFusion.fuseAndRankWithPruning(
            candidates = listOf(vitWinTop, vitWinStrong),
            lmScores = floatArrayOf(-8.0f, -25.0f), // lmGap = 17.0 > hardThreshold(12.25)
            rawInputLength = vitWinReading.length,
        )!!
        assertTrue(
            "Candidate with >500 Viterbi advantage below Rank #1 must survive hard LM pruning",
            "明日ノ予定" !in vitWinRes.prunedSurfaces,
        )

        // Numeral twin of a non-Rank-#1 kept candidate must also survive LM pruning.
        val twinNonRank1Top = input("三週間休みです", 5000, reading)
        val twinNonRank1Kanji = input("三週間休みます", 5200, reading)
        val twinNonRank1Arabic = input("3週間休みます", 5200, reading)
        val twinNonRank1Res = JointCandidateFusion.fuseAndRankWithPruning(
            candidates = listOf(twinNonRank1Top, twinNonRank1Kanji, twinNonRank1Arabic),
            lmScores = floatArrayOf(-8.0f, -9.0f, -26.0f),
            rawInputLength = reading.length,
        )!!
        assertTrue(
            "Numeral twin of kept non-Rank-#1 candidate must survive LM pruning",
            "3週間休みます" !in twinNonRank1Res.prunedSurfaces,
        )

        // Low-LM pinned user-dict Rank #1 must NOT lower refLm (anchor uses maxOf(combined[0].lmScore, maxActiveLm))
        val userLowLm = input("超レア登録語", 9000, reading, type = CANDIDATE_TYPE_USER_DICTIONARY, userOrLearned = true)
        val normalGood = input("三週間休みます", 5000, reading)
        val badGarbage = input("三週間や住みます", 6800, reading)
        val anchorResult = JointCandidateFusion.fuseAndRankWithPruning(
            candidates = listOf(userLowLm, normalGood, badGarbage),
            lmScores = floatArrayOf(-40.0f, -8.0f, -18.0f), // lmGap = 10.0 >= 6.5 + 0.20 * 12 = 8.9
            rawInputLength = reading.length,
        )!!
        assertEquals("超レア登録語", anchorResult.ranked.first().input.surface)
        assertTrue("Garbage must still be pruned relative to maxActiveLm when Rank #1 is low-LM user dict", "三週間や住みます" in anchorResult.prunedSurfaces)

        // Short word (<= 3 chars) receives +3.5 nats extra grace margin.
        val shortReading = "はし"
        val shortGood = input("橋", 3000, shortReading)
        val shortValid = input("端", 4600, shortReading) // lmGap = 8.5 (pruned if > 6.5, kept because short extra = +3.5 -> 10.0)
        val shortRes = JointCandidateFusion.fuseAndRankWithPruning(
            candidates = listOf(shortGood, shortValid),
            lmScores = floatArrayOf(-5.0f, -13.5f),
            rawInputLength = shortReading.length,
        )!!
        assertTrue("Short word valid homophone must survive +3.5 nats grace margin", shortRes.prunedSurfaces.isEmpty())
    }

    @Test
    fun antiResurrection_mergeAndFinalizeDropOnlyPrunableExcludedSurfaces() {
        val reading = "りょういきです"
        val rerankedPool = listOf(cand("領域です", 5000, reading))
        val originals = listOf(
            cand("領域です", 5000, reading),
            cand("領域の誤変換", 6500, reading, type = CANDIDATE_TYPE_CONVERSION),
            cand("誤補正候補", 7000, reading, type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION),
            cand("ユーザー語", 9000, reading, type = CANDIDATE_TYPE_USER_DICTIONARY),
            cand("単独語", 8000, reading, type = CANDIDATE_TYPE_CONVERSION, standalone = true),
            cand(reading, 6000, reading, type = CANDIDATE_TYPE_KANA_LITERAL),
            cand("リョウイキデス", 6000, reading, type = CANDIDATE_TYPE_KATAKANA),
            cand("領域", 4000, "りょういき", type = CANDIDATE_TYPE_PARTIAL, fullLength = 4),
            cand("領域展開", 4500, "りょういきてんかい", type = CANDIDATE_TYPE_PREDICTION, fullLength = 7),
        )
        val excluded = setOf("領域の誤変換", "誤補正候補", "ユーザー語", "単独語", reading, "リョウイキデス", "領域", "領域展開")

        val finalized = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = reading,
            rerankedPool = rerankedPool,
            originalCandidates = originals,
            excludedSurfaces = excluded,
        )
        val surfaces = finalized.map { it.string }.toSet()
        assertFalse("Pruned conversion must NOT resurrect", "領域の誤変換" in surfaces)
        assertFalse("Pruned typo correction must NOT resurrect", "誤補正候補" in surfaces)
        for (protected in listOf("領域です", "ユーザー語", "単独語", reading, "リョウイキデス", "領域", "領域展開")) {
            assertTrue("Non-prunable remainder '$protected' must survive", protected in surfaces)
        }
    }

    @Test
    fun wholeSentenceDisplayLimitPolicy_capsLongConversionsAndPreservesProtectedItems() {
        // Short reading (<= 5 chars): unlimited
        val shortReading = "かみをきる"
        val shortList = (1..12).map { cand("候補$it", 5000 + it, shortReading) }
        assertEquals(12, WholeSentenceDisplayLimitPolicy.apply(shortReading, shortList).size)

        // Medium reading (6..9 chars): cap = 10
        val medReading = "りょういきです" // len 7
        val medList = (1..15).map { cand("領域候補$it", 5000 + it, medReading) }
        assertEquals(10, WholeSentenceDisplayLimitPolicy.apply(medReading, medList).size)

        // Long reading (>= 10 chars): cap = 12, preserving non-conversion/protected/numeral twins/sole exact non-pred
        val longReading = "さんしゅうかんやすみます" // len 12
        val mixed = buildList {
            repeat(15) { i ->
                add(
                    cand(
                        "予測文$i",
                        4000 + i,
                        longReading,
                        mask = ConversionCorrection.TAIL_PREDICTION,
                    )
                )
            }
            add(cand("三週間休みます", 5000, longReading)) // exact non-tail-pred beyond cap=12!
            add(cand("3週間休みます", 5001, longReading)) // numeral twin of kept 三週間休みます!
            add(cand("余分変換", 5500, longReading)) // MUST be dropped
            add(cand("ユーザー変換", 9000, longReading, type = CANDIDATE_TYPE_USER_DICTIONARY))
            add(cand("学習語", 9000, longReading, type = CANDIDATE_TYPE_LEARNED_DICTIONARY))
            add(cand("定型", 9000, longReading, type = CANDIDATE_TYPE_USER_TEMPLATE))
            add(cand(longReading, 6000, longReading)) // exact hiragana echo (even with type=CONVERSION)
            add(cand("サンシュウカンヤスミマス", 6000, longReading)) // exact katakana echo (even with type=CONVERSION)
            add(cand("単独一致", 7000, longReading, standalone = true))
            add(cand("三週間", 3000, "さんしゅうかん", type = CANDIDATE_TYPE_PARTIAL, fullLength = 7))
            add(cand("😀", 9999, longReading, type = CANDIDATE_TYPE_EMOJI))
            add(cand("★", 9999, longReading, type = CANDIDATE_TYPE_SYMBOL))
            add(cand("休", 9999, "やす", type = CANDIDATE_TYPE_SINGLE_KANJI, fullLength = 2))
        }
        val capped = WholeSentenceDisplayLimitPolicy.apply(longReading, mixed)
        val surfaces = capped.map { it.string }.toSet()
        assertEquals("Expected first 12 tail-pred conversions kept", 12, surfaces.count { it.startsWith("予測文") })
        assertTrue("Sole exact non-tail-pred must survive cap", "三週間休みます" in surfaces)
        assertTrue("Numeral twin of kept candidate must survive cap", "3週間休みます" in surfaces)
        assertFalse("Extra conversion past cap must be dropped", "余分変換" in surfaces)
        for (p in listOf("ユーザー変換", "学習語", "定型", longReading, "サンシュウカンヤスミマス", "単独一致", "三週間", "😀", "★", "休")) {
            assertTrue("Protected item '$p' must survive Layer 4 cap", p in surfaces)
        }
    }

    @Test
    fun benchmarkLayer3AndLayer4MicroLatencyAndAlloc() {
        val reading = "あしたのかいぎのしりょうをじゅんびしています"
        val pool = (0 until 20).map { i -> input("明日の会議の資料を準備候補$i", 5000 + i * 200, reading) }
        val scores = FloatArray(20) { i -> -8.0f - i * 0.9f }
        val displayCands = pool.map { it.candidate }

        repeat(2000) {
            JointCandidateFusion.fuseAndRankWithPruning(pool, scores, rawInputLength = reading.length)
            WholeSentenceDisplayLimitPolicy.apply(reading, displayCands)
        }
        val threadBean = ManagementFactory.getThreadMXBean() as? ThreadMXBean
        val iters = 10_000

        val aFuse0 = threadBean?.currentThreadAllocatedBytes ?: -1L
        val tFuse0 = System.nanoTime()
        repeat(iters) {
            JointCandidateFusion.fuseAndRankWithPruning(pool, scores, rawInputLength = reading.length)
        }
        val fuseUs = (System.nanoTime() - tFuse0).toDouble() / iters / 1000.0
        val fuseAlloc = if (aFuse0 >= 0L && threadBean != null) {
            (threadBean.currentThreadAllocatedBytes - aFuse0).toDouble() / iters
        } else -1.0

        val aCap0 = threadBean?.currentThreadAllocatedBytes ?: -1L
        val tCap0 = System.nanoTime()
        repeat(iters) {
            WholeSentenceDisplayLimitPolicy.apply(reading, displayCands)
        }
        val capUs = (System.nanoTime() - tCap0).toDouble() / iters / 1000.0
        val capAlloc = if (aCap0 >= 0L && threadBean != null) {
            (threadBean.currentThreadAllocatedBytes - aCap0).toDouble() / iters
        } else -1.0

        println(
            String.format(
                Locale.US,
                "BENCH_PR3_MICRO iters=%d fuseAndPruneUs=%.3f fuseAllocB=%.1f displayCapUs=%.3f displayCapAllocB=%.1f",
                iters,
                fuseUs,
                fuseAlloc,
                capUs,
                capAlloc,
            )
        )
    }
}
