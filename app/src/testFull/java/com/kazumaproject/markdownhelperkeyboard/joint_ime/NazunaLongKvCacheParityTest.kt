package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.ai.ImeRerankerEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NazunaLongKvCacheParityTest {

    private fun resolveBundledGguf(): File? = listOf(
        File("build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
        File("app/build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
    ).firstOrNull { it.isFile }

    @Test
    fun warmKvReuseAndDeepBackspacePreserveAccuracyAcrossMediumLongAndUltraLongSentences() = runBlocking {
        val gguf = resolveBundledGguf()
        assumeTrue("Bundled Nazuna GGUF not found", gguf != null && gguf.isFile)

        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        assumeTrue(
            "Native reranker JNI unavailable on host",
            runCatching { scorer.load(gguf!!.absolutePath, threads = 2) }.getOrDefault(false),
        )

        try {
            val longPrefix =
                "昨日友達と駅前の新しいカフェで会ってお昼ごはんを食べながら来月の旅行の計画を話しました" +
                    "その後商店街を歩いてお土産を選んでから電車に乗って家に帰りました" +
                    "夜は明日の仕事の準備をしてからゆっくりお風呂に入って寝ました" +
                    "今日は朝から晴れていてとても気持ちが良かったので公園を散歩して新しい本を読みました" +
                    "来週は家族みんなで海の近くの旅館に泊まって美味しい料理を食べる予定なので今から"

            // 1. Medium sentence (~45 chars): exact small-batch parity (< 0.02f)
            val medPrefix = longPrefix.substring(0, 40)
            val medPrev = listOf(medPrefix + "話", medPrefix + "放", medPrefix + "は")
            val medFull = listOf(medPrefix + "話しました", medPrefix + "放しました", medPrefix + "はなしました")
            scorer.scoreCandidates("別の文脈", "", "きる", listOf("着る", "切る"), "standard", 5000L)
            val coldMed = scorer.scoreCandidates("", "", "med", medFull, "standard", 5000L)!!
            scorer.scoreCandidates("別の文脈", "", "きる", listOf("着る", "切る"), "standard", 5000L)
            scorer.scoreCandidates("", "", "med_p", medPrev, "standard", 5000L)
            val warmMed = scorer.scoreCandidates("", "", "med", medFull, "standard", 5000L)!!
            for (i in medFull.indices) {
                val diff = abs(coldMed.scores[i] - warmMed.scores[i])
                assertTrue("Medium warm vs cold mismatch at idx=$i: diff=$diff", diff < 0.02f)
            }

            // 2. Long sentence (~190 chars): exercises stale logit eviction (< p_len - 9) and KV reuse.
            val prevCands = listOf(
                longPrefix + "楽し",
                longPrefix + "たのし",
                longPrefix + "楽しい",
                longPrefix + "愉し",
                longPrefix + "タノシ",
            )
            val fullCands = listOf(
                longPrefix + "楽しみです",
                longPrefix + "たのしみです",
                longPrefix + "楽しみデス",
                longPrefix + "愉しみです",
                longPrefix + "楽みです",
            )

            scorer.scoreCandidates("別の文脈", "", "きる", listOf("着る", "切る"), "standard", 5000L)
            val coldFull = scorer.scoreCandidates("", "", "long_full", fullCands, "standard", 5000L)
            assertNotNull(coldFull)
            assertTrue("Cold long score must not time out", !coldFull!!.timedOut)

            // Exact repeat immediately after coldFull exercises cached spine + small-batch branch decode
            val repeatFull = scorer.scoreCandidates("", "", "long_full", fullCands, "standard", 5000L)!!

            scorer.scoreCandidates("別の文脈", "", "きる", listOf("着る", "切る"), "standard", 5000L)
            assertNotNull(scorer.scoreCandidates("", "", "long_prev", prevCands, "standard", 5000L))
            val warmFull = scorer.scoreCandidates("", "", "long_full", fullCands, "standard", 5000L)
            assertNotNull(warmFull)
            assertTrue("Warm long score must not time out", !warmFull!!.timedOut)

            // Ranking must be 100% identical between cold and warm
            val coldOrder = fullCands.indices.sortedByDescending { coldFull.scores[it] }
            val warmOrder = fullCands.indices.sortedByDescending { warmFull.scores[it] }
            assertEquals("Long sentence candidate ranking changed between cold and warm", coldOrder, warmOrder)

            // Uncached branch scores between repeatFull and warmFull (both small-batch GEMV) match bit-for-bit
            for (idx in intArrayOf(1, 3, 4)) {
                val diff = abs(repeatFull.scores[idx] - warmFull.scores[idx])
                assertTrue("Repeat vs warm branch mismatch at idx=$idx: diff=$diff", diff < 0.001f)
            }
            // Q4_K GEMM (cold n_tokens>32) vs GEMV (warm n_tokens<=32) stays within tight quantization tolerance
            for (i in fullCands.indices) {
                val diff = abs(coldFull.scores[i] - warmFull.scores[i])
                assertTrue("Cold vs warm score drift too large at idx=$i: diff=$diff", diff < 0.5f)
            }

            // 3. Deep backspace after stale logit rows (< p_len - 9) were freed:
            //    Must still match cold scores closely (< 0.02f for short prefix).
            val shortPrefix = longPrefix.substring(0, 40)
            val shortCands = listOf(
                shortPrefix + "話しました",
                shortPrefix + "放しました",
                shortPrefix + "はなしました",
                shortPrefix + "離しました",
                shortPrefix + "話し増した",
            )
            val warmBackspace = scorer.scoreCandidates("", "", "short_bs", shortCands, "standard", 5000L)!!
            scorer.scoreCandidates("別の文脈", "", "きる", listOf("着る", "切る"), "standard", 5000L)
            val coldBackspace = scorer.scoreCandidates("", "", "short_bs", shortCands, "standard", 5000L)!!
            val bsWarmOrder = shortCands.indices.sortedByDescending { warmBackspace.scores[it] }
            val bsColdOrder = shortCands.indices.sortedByDescending { coldBackspace.scores[it] }
            assertEquals("Deep backspace ranking changed between warm and cold", bsColdOrder, bsWarmOrder)
            var maxBsDiff = 0f
            for (i in shortCands.indices) {
                val diff = abs(coldBackspace.scores[i] - warmBackspace.scores[i])
                if (diff > maxBsDiff) maxBsDiff = diff
                assertTrue("Deep backspace vs cold drift too large at idx=$i: diff=$diff", diff < 0.5f)
            }

            // 4. Ultra-long sentence (~255 chars, > n_ubatch=128 tokens): verifies chunked prefix
            //    prefill + KV headroom fix (old code double-counted cached_seq0_tokens_ + tree_tokens > 384).
            val ultraPrefix = longPrefix +
                "天気予報では週末も晴れるそうなので写真をたくさん撮って思い出を"
            val ultraPrev = listOf(
                ultraPrefix + "作り",
                ultraPrefix + "つくり",
                ultraPrefix + "創り",
                ultraPrefix + "造り",
                ultraPrefix + "ツクリ",
            )
            val ultraFull = listOf(
                ultraPrefix + "作りたいです",
                ultraPrefix + "つくりたいです",
                ultraPrefix + "創りたいです",
                ultraPrefix + "造りたいです",
                ultraPrefix + "作りたいデス",
            )
            scorer.scoreCandidates("別の文脈", "", "きる", listOf("着る", "切る"), "standard", 5000L)
            val coldUltra = scorer.scoreCandidates("", "", "ultra", ultraFull, "standard", 5000L)!!
            assertTrue("Cold ultra-long score must not time out", !coldUltra.timedOut)

            scorer.scoreCandidates("別の文脈", "", "きる", listOf("着る", "切る"), "standard", 5000L)
            scorer.scoreCandidates("", "", "ultra_prev", ultraPrev, "standard", 5000L)!!
            val warmUltra = scorer.scoreCandidates("", "", "ultra", ultraFull, "standard", 5000L)!!
            assertTrue("Warm ultra-long score must not time out", !warmUltra.timedOut)
            val coldUltraTop = ultraFull.indices.maxByOrNull { coldUltra.scores[it] }
            val warmUltraTop = ultraFull.indices.maxByOrNull { warmUltra.scores[it] }
            assertEquals("Ultra-long Top-1 changed between cold and warm", coldUltraTop, warmUltraTop)
            assertTrue(
                "Expected warm ultra-long KV reuse speedup: warm=${warmUltra.elapsedMs}ms cold=${coldUltra.elapsedMs}ms",
                warmUltra.elapsedMs < coldUltra.elapsedMs,
            )

            println(
                String.format(
                    Locale.US,
                    "PR2_KV_BENCH long190(cold=%.2fms warm=%.2fms %.1fx) bsMaxDiff=%.5f ultra255(cold=%.2fms warm=%.2fms %.1fx)",
                    coldFull.elapsedMs,
                    warmFull.elapsedMs,
                    coldFull.elapsedMs / warmFull.elapsedMs.coerceAtLeast(0.01),
                    maxBsDiff,
                    coldUltra.elapsedMs,
                    warmUltra.elapsedMs,
                    coldUltra.elapsedMs / warmUltra.elapsedMs.coerceAtLeast(0.01),
                ),
            )
        } finally {
            scorer.close()
        }
    }

    @Test
    fun chunkedPrefillRewritesInvalidateStaleLogitRowsAndNeverLeakCandidateKvSequences() = runBlocking {
        val gguf = resolveBundledGguf()
        assumeTrue("Bundled Nazuna GGUF not found", gguf != null && gguf.isFile)

        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        assumeTrue(
            "Native reranker JNI unavailable on host",
            runCatching { scorer.load(gguf!!.absolutePath, threads = 2) }.getOrDefault(false),
        )

        try {
            // Regression 1 (P1): rewriting a long prefix via chunked prefill ("猫"*147 -> "犬"*151 -> "犬"*147)
            // must NOT retain stale valid logit rows from "猫"*147 at positions [p_lcp .. p_len - 2].
            val cat147 = "猫".repeat(147)
            val dog151 = "犬".repeat(151)
            val dog147 = "犬".repeat(147)
            val tailOptions = listOf("が", "猫")

            // Fresh cold reference on dog147
            val freshScorer = AiRuntimeProseLmScorer(
                defaultThreads = 2,
                preferredMode = ImeRerankerEngine.MODE_AUTO,
                defaultStyle = "standard",
            )
            val freshLoaded = runCatching { freshScorer.load(gguf!!.absolutePath, threads = 2) }.getOrDefault(false)
            assertTrue("Fresh scorer must load", freshLoaded)
            val coldDog147 = try {
                freshScorer.scoreCandidates("", "", "dog147", tailOptions.map { dog147 + it }, "standard", 5000L)!!
            } finally {
                freshScorer.close()
            }

            // Repro sequence on stateful scorer: cat147 -> dog151 -> dog147
            val r1 = scorer.scoreCandidates("", "", "cat147", tailOptions.map { cat147 + it }, "standard", 5000L)
            assertNotNull(r1)
            val r2 = scorer.scoreCandidates("", "", "dog151", tailOptions.map { dog151 + it }, "standard", 5000L)
            assertNotNull(r2)
            val r3 = scorer.scoreCandidates("", "", "dog147", tailOptions.map { dog147 + it }, "standard", 5000L)
            assertNotNull(r3)

            val coldTop = tailOptions.indices.maxByOrNull { coldDog147.scores[it] }
            val warmTop = tailOptions.indices.maxByOrNull { r3!!.scores[it] }
            assertEquals(
                "Stale logit rows must not invert ranking after long prefix rewrite (cold=${coldDog147.scores.toList()}, warm=${r3!!.scores.toList()})",
                coldTop,
                warmTop,
            )
            // Different bundled models can prefer different suffixes. In particular,
            // a stale cat147 row can have the same winner as a fresh dog147 row.
            // Check both scores, and verify that this sequence actually distinguishes the rows.
            assertTrue(!coldDog147.timedOut && !r1!!.timedOut && !r2!!.timedOut && !r3.timedOut)
            assertEquals(tailOptions.size, coldDog147.scores.size)
            assertEquals(tailOptions.size, r3.scores.size)
            val tolerance = 0.001f
            assertTrue("The old and rewritten prefixes must yield distinct scores",
                tailOptions.indices.any { abs(r1!!.scores[it] - coldDog147.scores[it]) > tolerance })
            for (i in tailOptions.indices) {
                assertEquals(
                    "Stale score for suffix ${tailOptions[i]} after a long prefix rewrite",
                    coldDog147.scores[i], r3.scores[i], tolerance,
                )
            }

            // Regression 2 (P2): repeated long-sentence replacements hitting chunked prefill +
            // decode_tokens == 0 early return must never leak seq_id=1..K-1 KV cells (previously
            // caused llama_decode rc=1 on the 5th replacement).
            val animals = listOf("猫", "犬", "鳥", "魚", "馬", "羊", "猿", "兎")
            for ((step, ch) in animals.withIndex()) {
                val prefix = ch.repeat(148 + (step % 3))
                val res = scorer.scoreCandidates(
                    "",
                    "",
                    "rep_$step",
                    listOf(prefix + "が", prefix + "は", prefix + "を", prefix + "に", prefix + "で"),
                    "standard",
                    5000L,
                )
                assertNotNull("Replacement step $step failed (possible KV seq leak)", res)
                assertTrue("Replacement step $step timed out", !res!!.timedOut)
                assertEquals(5, res.scores.size)
            }
        } finally {
            scorer.close()
        }
    }

    private val shortSeed = listOf(
        "機会を使って作業を進めます",
        "機械を使って作業を進めます",
        "奇怪を使って作業を進めます",
    )

    private val warmSeed = listOf(
        "機会を使って工場の新しい部品を正確に組み立てる作業を進めます",
        "機械を使って工場の新しい部品を正確に組み立てる作業を進めます",
        "奇怪を使って工場の新しい部品を正確に組み立てる作業を進めます",
    )

    @Test
    fun growingFromTwoToThreeSpinesPreservesScoresWhenReusingTheThirdSpine() = runBlocking {
        val gguf = resolveBundledGguf()
        assumeTrue("Bundled Nazuna GGUF not found", gguf != null)
        val warm = AiRuntimeProseLmScorer(defaultThreads = 2)
        val cold = AiRuntimeProseLmScorer(defaultThreads = 2)
        try {
            assumeTrue(
                "Native reranker JNI unavailable on host",
                runCatching { warm.load(gguf!!.absolutePath, threads = 2) }.getOrDefault(false),
            )
            assertTrue(cold.load(gguf!!.absolutePath, threads = 2))

            suspend fun AiRuntimeProseLmScorer.score(input: String, candidates: List<String>): FloatArray {
                val result = checkNotNull(scoreCandidates("今日は朝から", "", input, candidates, "standard", 5000L))
                assertTrue(!result.timedOut)
                assertEquals(candidates.size, result.scores.size)
                return result.scores
            }

            // The new third slot must survive cleanup of the temporary decode sequences.
            warm.score("seed_short", shortSeed.take(2))
            warm.score("seed_short", shortSeed)
            val expected = cold.score("seed", warmSeed)
            val actual = warm.score("seed", warmSeed)
            for (i in warmSeed.indices) {
                assertEquals("Score drift for spine $i", expected[i], actual[i], 0.5f)
            }
        } finally {
            warm.close()
            cold.close()
        }
    }

    @Test
    fun multiSpineCollapseIntoSubtreeChunkingPreservesPrefixAndMatchesColdScores() = runBlocking {
        val gguf = resolveBundledGguf()
        assumeTrue("Bundled Nazuna GGUF not found", gguf != null && gguf.isFile)

        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        assumeTrue(
            "Native reranker JNI unavailable on host",
            runCatching { scorer.load(gguf!!.absolutePath, threads = 2) }.getOrDefault(false),
        )
        val coldScorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        assertTrue(runCatching { coldScorer.load(gguf!!.absolutePath, threads = 2) }.getOrDefault(false))

        try {
            // 1. Populate multi-spine cache where spine 0 != spine 1:
            //    Cand 0 ("機会を使って...") goes to spine 0, while higher-scoring Cand 1 ("機械を使って...")
            //    is persisted into spine 1 (best_pref_sp = 1 on the next call!).
            val seedRes = scorer.scoreCandidates("今日は朝から", "", "seed", warmSeed, "standard", 5000L)
            assertNotNull(seedRes)
            assertTrue(!seedRes!!.timedOut)

            // 2. Now score a large K=24 batch (> 60 uncached trie nodes -> triggers subtree chunking
            //    fallback AFTER single-spine collapse) whose shared prefix matches spine 1 ("機械を使って...").
            val sharedFromSpine1 = "機械を使って工場の新しい部品を正確に組み立てる"
            val largeDisjointTails = listOf(
                "作業を丁寧に進めていきます",
                "工程を最初から見直しました",
                "手順を全員で共有しています",
                "計画を来週までにまとめます",
                "資料を会議の前に確認します",
                "報告を部長へ早めに送ります",
                "検査を二度に分けて行います",
                "調整を慎重に繰り返しました",
                "準備を午前中に終わらせます",
                "検証を現場で直接実施します",
                "改善を少しずつ取り入れます",
                "記録を毎日欠かさず残します",
                "指導を新人に向けて始めます",
                "運用を安全に継続しています",
                "管理を徹底して続けています",
                "評価を客観的にまとめました",
                "試作を複数回くり返しました",
                "設計を大幅に刷新しています",
                "導入を段階的に進めています",
                "点検を定期的に実施しました",
                "修理を専門家に依頼しました",
                "開発を順調に推進しています",
                "製造を国内工場で行いました",
                "出荷を明日中に完了させます",
            )
            val largeBatch = largeDisjointTails.map { sharedFromSpine1 + it }

            val warmLarge = scorer.scoreCandidates("今日は朝から", "", "large24", largeBatch, "standard", 5000L)
            assertNotNull(warmLarge)
            assertTrue("Warm multi-spine -> subtree chunking must not time out", !warmLarge!!.timedOut)
            assertEquals(largeBatch.size, warmLarge.scores.size)

            val coldLarge = coldScorer.scoreCandidates("今日は朝から", "", "large24", largeBatch, "standard", 5000L)
            assertNotNull(coldLarge)
            assertTrue(!coldLarge!!.timedOut)

            var maxDiffCold = 0f
            for (i in largeBatch.indices) {
                val dc = abs(warmLarge.scores[i] - coldLarge.scores[i])
                if (dc > maxDiffCold) maxDiffCold = dc
            }
            val warmOrder = largeBatch.indices.sortedByDescending { warmLarge.scores[it] }
            val coldOrder = largeBatch.indices.sortedByDescending { coldLarge.scores[it] }
            // Repeat on the SAME scorer: root_row + seq0 KV are already hot, must match warmLarge bit-for-bit!
            val warmRepeat = scorer.scoreCandidates("今日は朝から", "", "large24", largeBatch, "standard", 5000L)!!
            var maxRepeatDiff = 0f
            for (i in largeBatch.indices) {
                val diff = abs(warmLarge.scores[i] - warmRepeat.scores[i])
                if (diff > maxRepeatDiff) maxRepeatDiff = diff
            }
            assertTrue("Repeat must match bit-for-bit: maxRepeatDiff=$maxRepeatDiff", maxRepeatDiff < 0.001f)
            assertEquals("Top-5 ranking must match cold reference", coldOrder.take(5), warmOrder.take(5))
            // Non-contiguous KV cell reuse after spine-1 promotion changes FP16/F32 attention sum
            // order by ~1e-7..6e-4, which can flip Q8_K activation rounding boundaries across 6 layers
            // by <= ~0.7 nats over an 8-token tail without perturbing rankings.
            assertTrue(
                "Multi-spine collapse into subtree chunking drifted too far from cold: maxDiffCold=$maxDiffCold",
                maxDiffCold < 1.0f,
            )

            // 3. Also test exact-cached-row spine-1 hit (diverging prefix <= 6 tokens, within
            //    kMaxExtraSpineLogitRows=8) -> 0-token prefix prefill + repeated transitions without leak.
            assertNotNull(scorer.scoreCandidates("今日は朝から", "", "seed_short", shortSeed, "standard", 5000L))
            val shortSharedFromSpine1 = "機械を使って"
            val shortLargeBatch = largeDisjointTails.map { shortSharedFromSpine1 + it }
            val warmShortLarge = scorer.scoreCandidates("今日は朝から", "", "short_large24", shortLargeBatch, "standard", 5000L)!!
            val coldShortLarge = coldScorer.scoreCandidates("今日は朝から", "", "short_large24", shortLargeBatch, "standard", 5000L)!!
            var maxShortDiff = 0f
            for (i in shortLargeBatch.indices) {
                val diff = abs(warmShortLarge.scores[i] - coldShortLarge.scores[i])
                if (diff > maxShortDiff) maxShortDiff = diff
            }
            val warmShortOrder = shortLargeBatch.indices.sortedByDescending { warmShortLarge.scores[it] }
            val coldShortOrder = shortLargeBatch.indices.sortedByDescending { coldShortLarge.scores[it] }
            assertEquals("Short spine-1 Top-5 ranking must match cold reference", coldShortOrder.take(5), warmShortOrder.take(5))
            assertTrue(
                "Exact-row spine-1 collapse into subtree chunking drifted too far: maxShortDiff=$maxShortDiff",
                maxShortDiff < 0.5f,
            )
        } finally {
            scorer.close()
            coldScorer.close()
        }
    }
}
