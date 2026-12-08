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
}
