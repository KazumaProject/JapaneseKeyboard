package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice

/** Provenance bucket inside the unified Layer A + Layer B candidate pool (max K=12). */
enum class CandidatePoolBucket {
    LAYER_A_BASE,
    LAYER_A_TAIL_PREDICTION,
    LAYER_B_NEURAL,
}

/**
 * Unified candidate feature record passed to Layer C ([CandidateReranker]) and [JointCandidateFusion].
 */
data class RerankCandidateInput(
    val candidate: Candidate,
    val surface: String,
    val reading: String,
    val viterbiCost: Int,
    /** Normalized edit + spatial typo channel cost (clean exact = 0f). */
    val typoChannelCost: Float,
    /** Extra predicted characters beyond raw input length (non-prediction = 0). */
    val predictedExtraChars: Int,
    val isUserOrLearnedExact: Boolean,
    val isStandaloneUnigram: Boolean,
    val sourceBucket: CandidatePoolBucket = CandidatePoolBucket.LAYER_A_BASE,
    /** True when exact protection comes solely from automatic learned history (not user dict/template/macro). */
    val isLearnedExactOnly: Boolean = false,
    /**
     * Alternate hypotheses sharing the same [surface] from another reading/channel (e.g. a
     * verified Layer B correction coinciding with a CLEAN dictionary entry). Scored with the same
     * LM score under each hypothesis's own `(reading, viterbiCost, channel, typoChannelCost)` pair
     * inside [JointCandidateFusion.fuseAndRank], keeping the best evaluation per surface.
     */
    val alternateHypotheses: List<RerankCandidateInput> = emptyList(),
)

/** Raw batch log-likelihood result returned by a PROSE LM scorer backend. */
data class ProseScoreResult(
    val scores: FloatArray,
    val elapsedMs: Double,
    val timedOut: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProseScoreResult) return false
        return scores.contentEquals(other.scores) &&
            elapsedMs == other.elapsedMs &&
            timedOut == other.timedOut
    }

    override fun hashCode(): Int {
        var result = scores.contentHashCode()
        result = 31 * result + elapsedMs.hashCode()
        result = 31 * result + timedOut.hashCode()
        return result
    }
}

/**
 * Low-level batch PROSE scorer abstraction (implemented in Phase 2 via `ai-runtime` `llama.cpp` JNI).
 */
interface ProseLmScorer {
    val isLoaded: Boolean

    suspend fun scoreCandidates(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        candidates: List<String>,
        style: String = "",
        timeoutMs: Long = CandidateReranker.DEFAULT_TIMEOUT_MS,
    ): ProseScoreResult?
}

/**
 * Loosely-coupled Layer C candidate reranker interface (DESIGN.md Section 5.2).
 *
 * - Lite Edition always uses [NO_OP] (0 KB binary, 0 RAM, 0 CPU).
 * - Full Edition uses [ProseBayesianCandidateReranker] when the user enables the PROSE reranker,
 *   falling back cleanly to `null` (Phase 1 ordering) on timeout or error.
 */
interface CandidateReranker {
    val isReady: Boolean

    /**
     * Synchronizes runtime lifecycle with the user preference flag.
     * - When [enabled] is `false`, releases any loaded GGUF weights immediately (0 RAM).
     * - When [enabled] is `true`, lazily loads the installed GGUF model on demand.
     */
    suspend fun syncEnabled(enabled: Boolean): Boolean = isReady

    /** Releases native model/KV memory immediately. */
    fun unload() {}

    /** Dynamically updates CPU inference thread count (1..4) without reloading GGUF weights. */
    fun setThreads(threads: Int) {}

    /**
     * Fast synchronous cache lookup for an identical `(leftContext, rightContext, rawInput, pool)`
     * query so repeat inputs and backspaces apply reranking immediately at 0ms with zero flicker.
     */
    fun getCachedRerank(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String = "standard",
        candidates: List<RerankCandidateInput>,
    ): List<Candidate>? = null

    suspend fun rerank(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String = "",
        candidates: List<RerankCandidateInput>,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): List<Candidate>?

    /**
     * Phase 1b (+0 MB): Optional left-to-right chunk-lattice beam decode using the already-loaded
     * Nazuna LM. Lite Edition (`NO_OP`) and short inputs always return `emptyList()`.
     */
    suspend fun decodeChunkLattice(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String = "",
        chunkLattice: ChunkLattice?,
        timeoutMs: Long = BunsetsuNazunaBeamDecoder.DEFAULT_TIMEOUT_MS,
    ): List<Candidate> = emptyList()

    companion object {
        /**
         * Async/inline rerank safety ceiling (ms). Typical latency with K<=8 & prefix-tree sharing
         * on Pixel 6 is ~25-55ms, spiking to ~110-140ms when Tensor G1 clocks down to LITTLE cores.
         * 300ms eliminates sporadic timeout fallbacks on identical readings, while any newer
         * keystroke still supersedes/discards in-flight work immediately.
         */
        const val DEFAULT_TIMEOUT_MS: Long = 300L
        /** Single-paint inline rerank ceiling (ms) so typing never stalls on thermal spikes. */
        const val INLINE_TIMEOUT_MS: Long = 150L
        const val MAX_LEFT_CONTEXT_CHARS: Int = 64
        const val MAX_RIGHT_CONTEXT_CHARS: Int = 24

        val NO_OP: CandidateReranker = object : CandidateReranker {
            override val isReady: Boolean = false

            override suspend fun rerank(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                style: String,
                candidates: List<RerankCandidateInput>,
                timeoutMs: Long,
            ): List<Candidate>? = null
        }

        fun clipLeftContext(text: String, maxChars: Int = MAX_LEFT_CONTEXT_CHARS): String {
            val sanitized = RerankerContextSanitizer.sanitizeFragment(text)
            if (sanitized.length <= maxChars) return sanitized
            return sanitized.substring(sanitized.length - maxChars)
        }

        fun clipRightContext(text: String, maxChars: Int = MAX_RIGHT_CONTEXT_CHARS): String {
            val sanitized = RerankerContextSanitizer.sanitizeFragment(text)
            if (sanitized.length <= maxChars) return sanitized
            return sanitized.substring(0, maxChars)
        }
    }
}

/**
 * Adapter combining any [ProseLmScorer] backend with context clipping, timeout fallback,
 * and [JointCandidateFusion] Bayesian scoring + UserDict / standalone unigram protection.
 */
class ProseBayesianCandidateReranker(
    private val scorer: ProseLmScorer,
    private val fusionConfig: JointCandidateFusion.Config = JointCandidateFusion.Config(),
) : CandidateReranker {

    override val isReady: Boolean
        get() = scorer.isLoaded

    override suspend fun rerank(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
        timeoutMs: Long,
    ): List<Candidate>? {
        if (!scorer.isLoaded || candidates.size <= 1) return null
        val clippedLeft = CandidateReranker.clipLeftContext(leftContext)
        val clippedRight = CandidateReranker.clipRightContext(rightContext)
        val surfaces = candidates.map { it.surface }
        val result = scorer.scoreCandidates(
            leftContext = clippedLeft,
            rightContext = clippedRight,
            rawInput = rawInput,
            candidates = surfaces,
            style = style,
            timeoutMs = timeoutMs,
        ) ?: return null
        if (result.timedOut || result.scores.size != candidates.size) return null
        val hasExtCtx = JointCandidateFusion.hasEffectiveExternalContext(clippedLeft, clippedRight)
        val fused = JointCandidateFusion.fuseAndRank(
            candidates = candidates,
            lmScores = result.scores,
            config = fusionConfig,
            hasExternalContext = hasExtCtx,
            rawInputLength = rawInput.length,
            hasRightContext = clippedRight.isNotBlank(),
            style = style,
        ) ?: return null
        if (com.kazumaproject.markdownhelperkeyboard.BuildConfig.DEBUG && fused.size >= 2) {
            if (fused[0].input.surface != candidates.firstOrNull()?.surface) {
                timber.log.Timber.d(
                    "JointRerankerFlip: '%s' ctx=%b top1=%s(lm=%.2f,vit=%d,fin=%.2f,ch=%s) vs top2=%s(lm=%.2f,vit=%d,fin=%.2f,ch=%s)",
                    rawInput,
                    hasExtCtx,
                    fused[0].input.surface,
                    fused[0].lmScore,
                    fused[0].input.viterbiCost,
                    fused[0].finalScore,
                    fused[0].channel,
                    fused[1].input.surface,
                    fused[1].lmScore,
                    fused[1].input.viterbiCost,
                    fused[1].finalScore,
                    fused[1].channel,
                )
            } else if (fused[1].finalScore > fused[0].finalScore) {
                timber.log.Timber.d(
                    "JointRerankerHold: '%s' ctx=%b kept=%s(lm=%.2f,vit=%d,fin=%.2f) over=%s(lm=%.2f,vit=%d,fin=%.2f)",
                    rawInput,
                    hasExtCtx,
                    fused[0].input.surface,
                    fused[0].lmScore,
                    fused[0].input.viterbiCost,
                    fused[0].finalScore,
                    fused[1].input.surface,
                    fused[1].lmScore,
                    fused[1].input.viterbiCost,
                    fused[1].finalScore,
                )
            }
        }
        return fused.map { it.input.candidate }
    }

    override suspend fun decodeChunkLattice(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        chunkLattice: ChunkLattice?,
        timeoutMs: Long,
    ): List<Candidate> {
        if (!scorer.isLoaded || chunkLattice == null) return emptyList()
        return BunsetsuNazunaBeamDecoder.decode(
            scorer = scorer,
            lattice = chunkLattice,
            leftContext = leftContext,
            rightContext = rightContext,
            rawInput = rawInput,
            style = style,
            timeoutMs = timeoutMs,
        ).candidates
    }
}
