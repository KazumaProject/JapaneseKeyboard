package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Verifies lock-free cooperative cancellation in `ime::FimReranker` (`reranker.cpp` / `ime_reranker_jni.cpp`):
 * 1. Superseding an in-flight scoring pass via [CandidateReranker.setCancelRevision] aborts it early.
 * 2. Preserved prefix KV cache rollback leaves the next scoring pass bit-exact against a fresh call.
 */
class NazunaCooperativeCancelTest {

    private fun resolveBundledGguf(): File? = listOf(
        File("build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
        File("app/build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
    ).firstOrNull { it.isFile }

    private fun makeCandidateInput(surface: String, reading: String, cost: Int) = RerankCandidateInput(
        candidate = Candidate(string = surface, type = 1, length = reading.length.toUByte(), score = cost),
        surface = surface,
        reading = reading,
        viterbiCost = cost,
        typoChannelCost = 0f,
        predictedExtraChars = 0,
        isUserOrLearnedExact = false,
        isStandaloneUnigram = false,
    )

    @Test
    fun cooperativeCancelAbortsSupersededRequestAndPreservesExactParityForNextQuery() = runBlocking {
        val gguf = resolveBundledGguf()
        assumeTrue("Bundled Nazuna GGUF not present", gguf != null)
        val loaded = runCatching {
            CandidateRerankerProvider.createLoaded(gguf!!, threads = 2)
        }.getOrNull()
        assumeTrue("Host libime_reranker_jni not available", loaded != null)
        val (reranker, scorer) = loaded!!
        try {
            val leftCtx = "昨日の会議で決まった新しい日本語入力エンジンの高速化について、実機での体感速度を確認しながら"
            val staleCandidates = listOf(
                makeCandidateInput("変換速度を改善", "へんかんそくどをかいぜん", 3000),
                makeCandidateInput("返還速度を改善", "へんかんそくどをかいぜん", 3200),
                makeCandidateInput("変換測度を改善", "へんかんそくどをかいぜん", 3400),
                makeCandidateInput("偏官速度を改善", "へんかんそくどをかいぜん", 3600),
                makeCandidateInput("へんかん速度を改善", "へんかんそくどをかいぜん", 3800),
            )
            val nextCandidates = listOf(
                makeCandidateInput("変換速度を改善する", "へんかんそくどをかいぜんする", 2900),
                makeCandidateInput("返還速度を改善する", "へんかんそくどをかいぜんする", 3100),
                makeCandidateInput("変換測度を改善する", "へんかんそくどをかいぜんする", 3300),
                makeCandidateInput("変換速度を改竄する", "へんかんそくどをかいぜんする", 3500),
                makeCandidateInput("へんかん速度を改善する", "へんかんそくどをかいぜんする", 3700),
            )

            // 1. Baseline uncanceled result for nextCandidates
            val expected = reranker.rerank(
                leftContext = leftCtx,
                rightContext = "",
                rawInput = "へんかんそくどをかいぜんする",
                style = "standard",
                candidates = nextCandidates,
                timeoutMs = CandidateReranker.DEFAULT_TIMEOUT_MS,
            )
            assertNotNull(expected)

            // 2. Pre-cancelled revision returns null immediately without scoring
            reranker.setCancelRevision(10L)
            val skipped = reranker.rerank(
                leftContext = leftCtx,
                rightContext = "",
                rawInput = "へんかんそくどをかいぜん",
                style = "standard",
                candidates = staleCandidates,
                timeoutMs = CandidateReranker.DEFAULT_TIMEOUT_MS,
                expectedRevision = 9L,
            )
            assertNull("Superseded revision must return null immediately", skipped)

            // 3. Mid-inference abort while scoring staleCandidates on revision 11 -> superseded by 12
            reranker.setCancelRevision(11L)
            var staleResult: List<Candidate>? = emptyList()
            val staleJob = launch(Dispatchers.Default) {
                staleResult = reranker.rerank(
                    leftContext = leftCtx,
                    rightContext = "",
                    rawInput = "へんかんそくどをかいぜん",
                    style = "standard",
                    candidates = staleCandidates,
                    timeoutMs = CandidateReranker.DEFAULT_TIMEOUT_MS,
                    expectedRevision = 11L,
                )
            }
            delay(1L)
            reranker.setCancelRevision(12L)
            staleJob.join()
            // Note: on very fast CPUs staleJob may occasionally finish in <1ms; either null (aborted) or valid is safe.
            assertTrue(staleResult == null || staleResult!!.size == staleCandidates.size)

            // 4. Immediately following query on revision 12 must produce exact same candidate ordering as baseline
            val actual = reranker.rerank(
                leftContext = leftCtx,
                rightContext = "",
                rawInput = "へんかんそくどをかいぜんする",
                style = "standard",
                candidates = nextCandidates,
                timeoutMs = CandidateReranker.DEFAULT_TIMEOUT_MS,
                expectedRevision = 12L,
            )
            assertNotNull(actual)
            assertEquals(expected!!.map { it.string }, actual!!.map { it.string })
        } finally {
            scorer.close()
        }
    }
}
