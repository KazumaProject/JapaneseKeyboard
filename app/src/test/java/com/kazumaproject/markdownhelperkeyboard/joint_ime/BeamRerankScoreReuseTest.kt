package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BeamRerankScoreReuseTest {

    private class RecordingProseLmScorer(
        private val scoreBySurface: Map<String, Float>,
    ) : ProseLmScorer {
        override val isLoaded: Boolean = true
        val calls = mutableListOf<List<String>>()

        override suspend fun scoreCandidates(
            leftContext: String,
            rightContext: String,
            rawInput: String,
            candidates: List<String>,
            style: String,
            timeoutMs: Long,
        ): ProseScoreResult {
            calls += candidates
            val scores = FloatArray(candidates.size) { i ->
                scoreBySurface[candidates[i]] ?: (-10.0f - i)
            }
            return ProseScoreResult(scores = scores, elapsedMs = 1.0, timedOut = false)
        }
    }

    private fun makeCandidate(surface: String, score: Int, yomi: String) = Candidate(
        string = surface,
        type = CANDIDATE_TYPE_CONVERSION,
        length = yomi.length.toUByte(),
        score = score,
        yomi = yomi,
    )

    @Test
    fun beamDecodeExposesFinalStepScoresAndRerankerSkipsRescoringThem() = runBlocking {
        val rawInput = "きかいをこうにゅうします"
        val chunk0 = listOf(
            ChunkCandidate(
                surface = "機会を",
                yomi = "きかいを",
                internalCost = 2000,
                leftId = 1,
                rightId = 1,
                correctionMask = 0,
                sourceMask = 0,
                categories = emptySet(),
                tailIncompleteSignal = false,
                isTailPred = false,
            ),
            ChunkCandidate(
                surface = "機械を",
                yomi = "きかいを",
                internalCost = 2100,
                leftId = 1,
                rightId = 1,
                correctionMask = 0,
                sourceMask = 0,
                categories = emptySet(),
                tailIncompleteSignal = false,
                isTailPred = false,
            ),
        )
        val chunk1 = listOf(
            ChunkCandidate(
                surface = "購入します",
                yomi = "こうにゅうします",
                internalCost = 2000,
                leftId = 1,
                rightId = 1,
                correctionMask = 0,
                sourceMask = 0,
                categories = emptySet(),
                tailIncompleteSignal = false,
                isTailPred = false,
            ),
            ChunkCandidate(
                surface = "購入し増す",
                yomi = "こうにゅうします",
                internalCost = 2500,
                leftId = 1,
                rightId = 1,
                correctionMask = 0,
                sourceMask = 0,
                categories = emptySet(),
                tailIncompleteSignal = false,
                isTailPred = false,
            ),
        )
        val lattice = ChunkLattice(
            length = rawInput.length,
            tailPredActive = false,
            chunks = listOf(chunk0, chunk1),
            bosCosts = intArrayOf(100, 100),
            eosCosts = intArrayOf(100, 100),
            boundaryCosts = arrayOf(intArrayOf(50, 50, 50, 50)),
        )

        val scores = mapOf(
            "機械を購入します" to -4.2f,
            "機会を購入します" to -6.5f,
            "機械を購入し増す" to -12.0f,
            "機会を購入し増す" to -13.0f,
            "機器を購入します" to -5.1f,
        )

        val scorerForReuse = RecordingProseLmScorer(scores)
        val rerankerWithReuse = ProseBayesianCandidateReranker(scorerForReuse)
        val beamResult = rerankerWithReuse.decodeChunkLatticeWithScores(
            leftContext = "工場で",
            rightContext = "",
            rawInput = rawInput,
            style = "standard",
            chunkLattice = lattice,
        )
        assertTrue("Expected beam candidates", beamResult.candidates.isNotEmpty())
        assertTrue(
            "Expected finalStepLmScores to include final beam surfaces",
            beamResult.finalStepLmScores.containsKey("機械を購入します") &&
                beamResult.finalStepLmScores.containsKey("機会を購入します"),
        )

        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = rawInput,
            layerACandidates = listOf(
                makeCandidate("機会を購入します", 4250, rawInput),
                makeCandidate("機械を購入します", 4350, rawInput),
                makeCandidate("機器を購入します", 4500, rawInput),
            ),
            layerBVerified = emptyList(),
            beamCandidates = beamResult.candidates,
            maxPoolSize = 12,
        )

        val callsBeforeRerank = scorerForReuse.calls.size
        val reusedReranked = rerankerWithReuse.rerankWithPrecomputedScores(
            leftContext = "工場で",
            rightContext = "",
            rawInput = rawInput,
            style = "standard",
            candidates = pool,
            precomputedLmScores = beamResult.finalStepLmScores,
        )
        assertNotNull(reusedReranked)
        assertEquals(callsBeforeRerank + 1, scorerForReuse.calls.size)
        // One anchor from the reused batch + only the unscored surface ("機器を購入します") are queried.
        val lastCall = scorerForReuse.calls.last()
        assertEquals(2, lastCall.size)
        assertTrue(lastCall[0] in beamResult.finalStepLmScores)
        assertEquals("機器を購入します", lastCall[1])

        // Verify bit-exact identical ranking compared to scoring every candidate fresh.
        val freshScorer = RecordingProseLmScorer(scores)
        val freshReranker = ProseBayesianCandidateReranker(freshScorer)
        val freshReranked = freshReranker.rerank(
            leftContext = "工場で",
            rightContext = "",
            rawInput = rawInput,
            style = "standard",
            candidates = pool,
        )
        assertEquals(freshReranked?.map { it.string }, reusedReranked?.map { it.string })
    }

    @Test
    fun anchorCalibrationCompensatesForBatchCommonPrefixHoistingOffset() = runBlocking {
        val rawInput = "きかいをこうにゅうします"
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = rawInput,
            layerACandidates = listOf(
                makeCandidate("機会を購入します", 4250, rawInput),
                makeCandidate("機械を購入します", 4350, rawInput),
                makeCandidate("機器を購入します", 4200, rawInput),
            ),
            layerBVerified = emptyList(),
        )
        // True full log-probs: "機器を購入します" (-3.0) > "機械を購入します" (-4.2) > "機会を購入します" (-6.5).
        // Precomputed beam batch hoisted a shared prefix worth -10.0 nats, shifting its scores by +10.0.
        val fullScores = mapOf(
            "機会を購入します" to -6.5f,
            "機械を購入します" to -4.2f,
            "機器を購入します" to -3.0f,
        )
        val shiftedPrecomputed = mapOf(
            "機会を購入します" to (-6.5f + 10.0f),
            "機械を購入します" to (-4.2f + 10.0f),
        )
        val freshReranked = ProseBayesianCandidateReranker(RecordingProseLmScorer(fullScores)).rerank(
            leftContext = "工場で",
            rightContext = "",
            rawInput = rawInput,
            style = "standard",
            candidates = pool,
        )
        val reusedReranked = ProseBayesianCandidateReranker(RecordingProseLmScorer(fullScores)).rerankWithPrecomputedScores(
            leftContext = "工場で",
            rightContext = "",
            rawInput = rawInput,
            style = "standard",
            candidates = pool,
            precomputedLmScores = shiftedPrecomputed,
        )
        assertNotNull(freshReranked)
        assertNotNull(reusedReranked)
        assertEquals(freshReranked?.map { it.string }, reusedReranked?.map { it.string })
        assertEquals("機器を購入します", reusedReranked?.first()?.string)
    }

    @Test
    fun rerankWithPrecomputedScoresMakesZeroScorerCallsWhenAllSurfacesAreAlreadyScored() = runBlocking {
        val rawInput = "きょうはいいてんき"
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = rawInput,
            layerACandidates = listOf(
                makeCandidate("今日はいい天気", 3000, rawInput),
                makeCandidate("今日は良い天気", 3100, rawInput),
            ),
            layerBVerified = emptyList(),
        )
        val precomputed = mapOf(
            "今日はいい天気" to -3.5f,
            "今日は良い天気" to -3.2f,
        )
        val scorer = RecordingProseLmScorer(precomputed)
        val reranker = ProseBayesianCandidateReranker(scorer)

        val reranked = reranker.rerankWithPrecomputedScores(
            leftContext = "",
            rightContext = "",
            rawInput = rawInput,
            style = "standard",
            candidates = pool,
            precomputedLmScores = precomputed,
        )

        assertNotNull(reranked)
        assertEquals("Expected zero scorer calls when all surfaces are precomputed", 0, scorer.calls.size)
    }

    @Test
    fun scoreReuseFallsBackToSingleBatchWhenLongContextOrCandidateCouldTriggerNativeTruncation() = runBlocking {
        val rawInput = "きょうははれました"
        val longLeft = "これは非常に長い左文脈でありトークン上限に近づくためネイティブ側で切り詰めが発生する可能性がある文章です。"
        val longCandidate = "今日は晴れましたそしてそのまま長い追加の文章が続いていく候補テキストです"
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = rawInput,
            layerACandidates = listOf(
                makeCandidate("今日は晴れました", 3000, rawInput),
                makeCandidate("今日は腫れました", 3100, rawInput),
                makeCandidate(longCandidate, 3200, rawInput),
            ),
            layerBVerified = emptyList(),
        )
        val precomputed = mapOf(
            "今日は晴れました" to -4.0f,
            "今日は腫れました" to -2.0f,
        )
        val fullBatchScores = mapOf(
            "今日は晴れました" to -2.0f,
            "今日は腫れました" to -5.0f,
            longCandidate to -8.0f,
        )
        val scorer = RecordingProseLmScorer(fullBatchScores)
        val reranker = ProseBayesianCandidateReranker(scorer)

        val reranked = reranker.rerankWithPrecomputedScores(
            leftContext = longLeft,
            rightContext = "",
            rawInput = rawInput,
            style = "standard",
            candidates = pool,
            precomputedLmScores = precomputed,
        )

        assertNotNull(reranked)
        assertEquals("Expected single full-batch scorer call when truncation is possible", 1, scorer.calls.size)
        assertEquals(pool.map { it.surface }, scorer.calls.single())
        assertEquals("今日は晴れました", reranked?.first()?.string)
    }

    @Test
    fun defaultNazunaThreadsAdaptsToCpuCoreCount() {
        assertEquals(2, CandidateReranker.defaultNazunaThreads(availableProcessors = 2))
        assertEquals(2, CandidateReranker.defaultNazunaThreads(availableProcessors = 4))
        assertEquals(4, CandidateReranker.defaultNazunaThreads(availableProcessors = 6))
        assertEquals(4, CandidateReranker.defaultNazunaThreads(availableProcessors = 8))
    }
}
