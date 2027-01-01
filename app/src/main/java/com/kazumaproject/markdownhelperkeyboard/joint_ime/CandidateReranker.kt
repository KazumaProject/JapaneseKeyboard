package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice
import kotlin.time.TimeSource

/** Outcome of Layer C reranking including surfaces explicitly pruned by the LM naturalness gate. */
data class RerankOutcome(
    val candidates: List<Candidate>,
    val prunedSurfaces: Set<String> = emptySet(),
)

/** Provenance bucket inside the unified Layer A + Layer B candidate pool (scalable K up to 32). */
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
    /** The verifier kept this edit for manual selection only. */
    val suggestionOnly: Boolean = false,
)

/**
 * Per-token UTF-16 end offsets and conditional log-probabilities $\log P(t_j \mid L, t_{<j})$
 * aligned to the candidate body string (excluding right context).
 *
 * When a common token prefix was hoisted across the batch, [hoistedUtf16End] records the UTF-16
 * end offset of the hoisted prefix and entries before that offset carry `0f`; callers must only
 * query tails starting at or after [hoistedUtf16End].
 */
data class CandidateTokenLogProbs(
    val utf16Ends: IntArray,
    val logProbs: FloatArray,
    val hoistedUtf16End: Int = 0,
) {
    fun exactTailLogProbFrom(splitUtf16: Int): Float? {
        if (utf16Ends.isEmpty() || utf16Ends.size != logProbs.size) return null
        if (hoistedUtf16End < 0 || splitUtf16 < hoistedUtf16End) return null
        val startIdx = if (splitUtf16 == 0) {
            0
        } else {
            var found = -1
            for (i in utf16Ends.indices) {
                if (utf16Ends[i] == splitUtf16) {
                    found = i + 1
                    break
                }
            }
            found
        }
        if (startIdx < 0 || startIdx >= logProbs.size) return null
        var sum = 0.0
        for (i in startIdx until logProbs.size) {
            val lp = logProbs[i]
            if (lp.isNaN() || lp.isInfinite()) return null
            sum += lp
        }
        return sum.toFloat()
    }

    fun shifted(utf16Delta: Int): CandidateTokenLogProbs = if (utf16Delta == 0) {
        this
    } else {
        CandidateTokenLogProbs(
            utf16Ends = IntArray(utf16Ends.size) { i ->
                if (utf16Ends[i] >= 0) utf16Ends[i] + utf16Delta else -1
            },
            logProbs = logProbs,
            hoistedUtf16End = if (hoistedUtf16End >= 0) hoistedUtf16End + utf16Delta else -1,
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CandidateTokenLogProbs) return false
        return hoistedUtf16End == other.hoistedUtf16End &&
            utf16Ends.contentEquals(other.utf16Ends) &&
            logProbs.contentEquals(other.logProbs)
    }

    override fun hashCode(): Int {
        var result = utf16Ends.contentHashCode()
        result = 31 * result + logProbs.contentHashCode()
        result = 31 * result + hoistedUtf16End
        return result
    }
}

/** Raw batch log-likelihood result returned by a PROSE LM scorer backend. */
data class ProseScoreResult(
    val scores: FloatArray,
    val elapsedMs: Double,
    val timedOut: Boolean,
    val tokenLogProbs: List<CandidateTokenLogProbs?> = emptyList(),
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
    val isProseMode: Boolean get() = false

    suspend fun scoreCandidates(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        candidates: List<String>,
        style: String = "",
        timeoutMs: Long = CandidateReranker.DEFAULT_TIMEOUT_MS,
    ): ProseScoreResult?

    /** Revision-aware overload for lock-free cooperative cancellation in native scorers. */
    suspend fun scoreCandidates(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        candidates: List<String>,
        style: String = "",
        timeoutMs: Long = CandidateReranker.DEFAULT_TIMEOUT_MS,
        expectedRevision: Long,
    ): ProseScoreResult? = scoreCandidates(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        candidates = candidates,
        style = style,
        timeoutMs = timeoutMs,
    )

    /** Non-final beam steps never include the text after the cursor. */
    suspend fun scoreBeamPrefix(
        leftContext: String,
        rawInput: String,
        candidates: List<String>,
        style: String,
        timeoutMs: Long,
        expectedRevision: Long,
    ): ProseScoreResult? = scoreCandidates(
        leftContext, "", rawInput, candidates, style, timeoutMs, expectedRevision,
    )

    /** Lock-free cooperative cancellation signal for any in-flight [scoreCandidates] call. */
    fun setCancelRevision(revision: Long) {}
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

    /**
     * Permanently closes this reranker instance on service teardown, releasing any loaded native
     * weights and preventing concurrent in-flight loads from publishing new native handles.
     */
    fun close() = unload()

    /** Dynamically updates CPU inference thread count (1..4) without reloading GGUF weights. */
    fun setThreads(threads: Int) {}

    /**
     * Lock-free cooperative cancellation signal (~10 ns). Calling this when a newer keystroke
     * arrives aborts any in-flight native Nazuna scoring pass cleanly on the next graph node so
     * `collectLatest` is not head-of-line blocked waiting for stale keystrokes.
     */
    fun setCancelRevision(revision: Long) {}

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

    fun getCachedRerankOutcome(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String = "standard",
        candidates: List<RerankCandidateInput>,
    ): RerankOutcome? = getCachedRerank(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
    )?.let { RerankOutcome(candidates = it) }

    suspend fun rerank(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String = "",
        candidates: List<RerankCandidateInput>,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        expectedRevision: Long = 0L,
    ): List<Candidate>?

    suspend fun rerankOutcome(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String = "",
        candidates: List<RerankCandidateInput>,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        expectedRevision: Long = 0L,
    ): RerankOutcome? = rerank(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
        timeoutMs = timeoutMs,
        expectedRevision = expectedRevision,
    )?.let { RerankOutcome(candidates = it) }

    /**
     * Reranks [candidates] while reusing exact LM log-likelihood scores already computed under the
     * same `(leftContext, rightContext, rawInput, style)` (for example from the final step of
     * [BunsetsuNazunaBeamDecoder]). Any unscored candidates are evaluated in a single batch call.
     */
    suspend fun rerankWithPrecomputedScores(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String = "",
        candidates: List<RerankCandidateInput>,
        precomputedLmScores: Map<String, Float> = emptyMap(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        expectedRevision: Long = 0L,
    ): List<Candidate>? = rerank(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
        timeoutMs = timeoutMs,
        expectedRevision = expectedRevision,
    )

    suspend fun rerankOutcomeWithPrecomputedScores(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String = "",
        candidates: List<RerankCandidateInput>,
        precomputedLmScores: Map<String, Float> = emptyMap(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        expectedRevision: Long = 0L,
        precomputedTokenLogProbs: Map<String, CandidateTokenLogProbs> = emptyMap(),
    ): RerankOutcome? = rerankWithPrecomputedScores(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
        precomputedLmScores = precomputedLmScores,
        timeoutMs = timeoutMs,
        expectedRevision = expectedRevision,
    )?.let { RerankOutcome(candidates = it) }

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
        expectedRevision: Long = 0L,
    ): List<Candidate> = emptyList()

    /**
     * Same as [decodeChunkLattice], also returning the final-step LM scores so an immediately
     * following [rerankWithPrecomputedScores] call does not re-score already-evaluated surfaces.
     */
    suspend fun decodeChunkLatticeWithScores(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String = "",
        chunkLattice: ChunkLattice?,
        timeoutMs: Long = BunsetsuNazunaBeamDecoder.DEFAULT_TIMEOUT_MS,
        expectedRevision: Long = 0L,
    ): BunsetsuNazunaBeamDecoder.BeamDecodeResult = BunsetsuNazunaBeamDecoder.BeamDecodeResult(
        candidates = decodeChunkLattice(
            leftContext = leftContext,
            rightContext = rightContext,
            rawInput = rawInput,
            style = style,
            chunkLattice = chunkLattice,
            timeoutMs = timeoutMs,
            expectedRevision = expectedRevision,
        ),
        elapsedMs = 0.0,
        timedOut = false,
    )

    companion object {
        /** Native zero disables the deadline, while a newer input revision still cancels scoring. */
        const val DEFAULT_TIMEOUT_MS: Long = 0L
        const val INLINE_TIMEOUT_MS: Long = DEFAULT_TIMEOUT_MS
        const val MAX_LEFT_CONTEXT_CHARS: Int = 64
        const val MAX_RIGHT_CONTEXT_CHARS: Int = 24
        /**
         * Ultra-long candidate windowing threshold (chars). Inputs up to this length fit inside
         * Nazuna's `max_seq_len=192` token budget without tail truncation and are left 100% untouched.
         * Above this length, shared leading prose is folded into `leftContext` (last 64 chars) while
         * keeping at least [WINDOW_SHARED_GUARD_CHARS] chars before the first divergence intact so
         * the differing tail is never truncated and scoring runs in O(1) time at +0 MB RAM.
         */
        const val ULTRA_LONG_WINDOW_TRIGGER_CHARS: Int = 180
        const val WINDOW_SHARED_GUARD_CHARS: Int = 8

        /**
         * Adaptive default CPU thread count for Nazuna inference: 4 threads on 6+ core devices
         * (-36% inline latency, -38% p95 with identical accuracy) and 2 threads on <= 4 core CPUs
         * to avoid UI thread contention.
         */
        fun defaultNazunaThreads(
            availableProcessors: Int = Runtime.getRuntime().availableProcessors(),
        ): Int = if (availableProcessors >= 6) 4 else 2

        /** Native `ime::RerankerOptions::max_seq_len` ceiling in `reranker.hpp`. */
        internal const val NATIVE_MAX_SEQ_LEN: Int = 192

        /**
         * Returns `true` only when neither the precomputed batch (`precomputedSurfaces`) nor the
         * current rerank batch (`candidateSurfaces`) can trigger native left-context truncation
         * (`prefix_tokens.size() + max_cand_len > max_seq_len`).
         *
         * Because every SentencePiece token consumes at least 1 UTF-8 byte (even under 100%
         * `<0xXX>` byte fallback), UTF-8 byte length plus per-segment framing overhead is a strict
         * upper bound on native token count. When this bound fits inside [NATIVE_MAX_SEQ_LEN], both
         * batches are guaranteed to condition on identical `prefix_tokens`, so 1-anchor offset
         * calibration restores every pairwise score delta without reversal.
         */
        internal fun canSafelyReusePrecomputedScores(
            clippedLeft: String,
            clippedRight: String,
            rawInput: String,
            style: String,
            precomputedSurfaces: Set<String>,
            candidateSurfaces: List<String>,
            isProseMode: Boolean,
        ): Boolean {
            if (precomputedSurfaces.isEmpty() || candidateSurfaces.isEmpty()) return false
            // Native PROSE two-stage right-context evaluation (`k_total >= 12`) returns exact
            // Stage-2 scores only for the shortlisted subset and approximate fallback scores for
            // pruned leaves, which must never enter 1-anchor offset calibration.
            if (isProseMode && clippedRight.isNotEmpty() && precomputedSurfaces.size >= 12) {
                return false
            }
            var maxCandBytes = 0
            for (s in precomputedSurfaces) {
                val b = s.toByteArray(Charsets.UTF_8).size
                if (b > maxCandBytes) maxCandBytes = b
            }
            for (s in candidateSurfaces) {
                val b = s.toByteArray(Charsets.UTF_8).size
                if (b > maxCandBytes) maxCandBytes = b
            }
            val leftBytes = clippedLeft.toByteArray(Charsets.UTF_8).size
            val rightBytes = clippedRight.toByteArray(Charsets.UTF_8).size
            val styleBytes = maxOf(24, style.toByteArray(Charsets.UTF_8).size + 8)
            val worstTotalTokens = if (isProseMode) {
                1 + styleBytes + leftBytes + maxCandBytes + rightBytes + 8
            } else {
                val readingBytes = rawInput.toByteArray(Charsets.UTF_8).size
                styleBytes + leftBytes + rightBytes + readingBytes + maxCandBytes + 16
            }
            return worstTotalTokens <= NATIVE_MAX_SEQ_LEN
        }

        val NO_OP: CandidateReranker = object : CandidateReranker {
            override val isReady: Boolean = false

            override suspend fun rerank(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                style: String,
                candidates: List<RerankCandidateInput>,
                timeoutMs: Long,
                expectedRevision: Long,
            ): List<Candidate>? = null
        }

        fun clipLeftContext(text: String, maxChars: Int = MAX_LEFT_CONTEXT_CHARS): String {
            val sanitized = RerankerContextSanitizer.sanitizeFragment(text)
            if (sanitized.length <= maxChars) return sanitized
            var start = sanitized.length - maxChars
            if (start > 0 &&
                start < sanitized.length &&
                Character.isLowSurrogate(sanitized[start]) &&
                Character.isHighSurrogate(sanitized[start - 1])
            ) {
                start++
            }
            return sanitized.substring(start)
        }

        fun clipRightContext(text: String, maxChars: Int = MAX_RIGHT_CONTEXT_CHARS): String {
            val sanitized = RerankerContextSanitizer.sanitizeFragment(text)
            if (sanitized.length <= maxChars) return sanitized
            var end = maxChars
            if (end > 0 &&
                end < sanitized.length &&
                Character.isHighSurrogate(sanitized[end - 1]) &&
                Character.isLowSurrogate(sanitized[end])
            ) {
                end--
            }
            return sanitized.substring(0, end)
        }

        internal data class WindowedScoringInput(
            val leftContext: String,
            val candidates: List<String>,
            val didWindow: Boolean,
            val cutOffset: Int = 0,
        )

        /**
         * For ultra-long sentences (`maxSurfaceLen > ULTRA_LONG_WINDOW_TRIGGER_CHARS`) that would
         * otherwise overflow Nazuna's `max_seq_len=192` token budget and have their differing tail
         * truncated, folds the long shared prefix across all candidates into `leftContext` (keeping
         * the rightmost [MAX_LEFT_CONTEXT_CHARS] chars) while leaving [WINDOW_SHARED_GUARD_CHARS]
         * shared characters attached to every candidate suffix so tokenization at the divergence
         * boundary is preserved. Inputs `<= ULTRA_LONG_WINDOW_TRIGGER_CHARS` are returned unchanged.
         */
        internal fun windowUltraLongCandidates(
            clippedLeft: String,
            surfaces: List<String>,
        ): WindowedScoringInput {
            if (surfaces.size < 2) {
                return WindowedScoringInput(clippedLeft, surfaces, didWindow = false)
            }
            var maxLen = 0
            var minLen = Int.MAX_VALUE
            for (s in surfaces) {
                if (s.length > maxLen) maxLen = s.length
                if (s.length < minLen) minLen = s.length
            }
            if (maxLen <= ULTRA_LONG_WINDOW_TRIGGER_CHARS || minLen <= MAX_LEFT_CONTEXT_CHARS + WINDOW_SHARED_GUARD_CHARS) {
                return WindowedScoringInput(clippedLeft, surfaces, didWindow = false)
            }
            val first = surfaces[0]
            var commonLen = minLen
            for (k in 1 until surfaces.size) {
                val other = surfaces[k]
                var i = 0
                while (i < commonLen && first[i] == other[i]) i++
                commonLen = i
                if (commonLen <= MAX_LEFT_CONTEXT_CHARS + WINDOW_SHARED_GUARD_CHARS) {
                    return WindowedScoringInput(clippedLeft, surfaces, didWindow = false)
                }
            }
            if (commonLen > 0 &&
                commonLen < first.length &&
                Character.isHighSurrogate(first[commonLen - 1]) &&
                Character.isLowSurrogate(first[commonLen])
            ) {
                commonLen--
            }
            var cutIdx = commonLen - WINDOW_SHARED_GUARD_CHARS
            if (cutIdx > 0 &&
                cutIdx < first.length &&
                Character.isLowSurrogate(first[cutIdx]) &&
                Character.isHighSurrogate(first[cutIdx - 1])
            ) {
                cutIdx--
            }
            if (cutIdx <= MAX_LEFT_CONTEXT_CHARS || cutIdx >= minLen) {
                return WindowedScoringInput(clippedLeft, surfaces, didWindow = false)
            }
            val sharedHead = first.substring(0, cutIdx)
            val windowedLeft = clipLeftContext(
                if (clippedLeft.isEmpty()) sharedHead else clippedLeft + sharedHead,
                MAX_LEFT_CONTEXT_CHARS,
            )
            val windowedSurfaces = surfaces.map { it.substring(cutIdx) }
            return WindowedScoringInput(windowedLeft, windowedSurfaces, didWindow = true, cutOffset = cutIdx)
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
    private val posClassTableProvider: () -> PosClassTable? = { null },
) : CandidateReranker {

    override val isReady: Boolean
        get() = scorer.isLoaded

    override fun setCancelRevision(revision: Long) {
        scorer.setCancelRevision(revision)
    }

    override suspend fun rerank(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
        timeoutMs: Long,
        expectedRevision: Long,
    ): List<Candidate>? = rerankWithPrecomputedScores(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
        precomputedLmScores = emptyMap(),
        timeoutMs = timeoutMs,
        expectedRevision = expectedRevision,
    )

    override suspend fun rerankWithPrecomputedScores(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
        precomputedLmScores: Map<String, Float>,
        timeoutMs: Long,
        expectedRevision: Long,
    ): List<Candidate>? = rerankOutcomeWithPrecomputedScores(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
        precomputedLmScores = precomputedLmScores,
        timeoutMs = timeoutMs,
        expectedRevision = expectedRevision,
    )?.candidates

    override suspend fun rerankOutcome(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
        timeoutMs: Long,
        expectedRevision: Long,
    ): RerankOutcome? = rerankOutcomeWithPrecomputedScores(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
        precomputedLmScores = emptyMap(),
        timeoutMs = timeoutMs,
        expectedRevision = expectedRevision,
    )

    override suspend fun rerankOutcomeWithPrecomputedScores(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
        precomputedLmScores: Map<String, Float>,
        timeoutMs: Long,
        expectedRevision: Long,
        precomputedTokenLogProbs: Map<String, CandidateTokenLogProbs>,
    ): RerankOutcome? {
        if (!scorer.isLoaded || candidates.size <= 1) return null
        val clippedLeft = CandidateReranker.clipLeftContext(leftContext)
        val clippedRight = CandidateReranker.clipRightContext(rightContext)
        val compareStart = if (JointCandidateFusion.isShortFormalReading(style, rawInput) &&
            JointCandidateFusion.hasEffectiveExternalContext(clippedLeft, clippedRight)
        ) TimeSource.Monotonic.markNow() else null
        val surfaces = candidates.map { it.surface }
        val windowed = CandidateReranker.windowUltraLongCandidates(clippedLeft, surfaces)
        val canReusePrecomputed = !windowed.didWindow &&
            precomputedLmScores.isNotEmpty() &&
            CandidateReranker.canSafelyReusePrecomputedScores(
                clippedLeft = clippedLeft,
                clippedRight = clippedRight,
                rawInput = rawInput,
                style = style,
                precomputedSurfaces = precomputedLmScores.keys,
                candidateSurfaces = surfaces,
                isProseMode = scorer.isProseMode,
            )
        var resolvedTokenLogProbs: List<CandidateTokenLogProbs?> = emptyList()
        val scores: FloatArray = if (canReusePrecomputed) {
            val reusedIndices = ArrayList<Int>(candidates.size)
            val missingIndices = ArrayList<Int>(candidates.size)
            val missingSurfaces = ArrayList<String>(candidates.size)
            for (i in candidates.indices) {
                val cached = precomputedLmScores[surfaces[i]]
                if (cached != null && !cached.isNaN() && !cached.isInfinite()) {
                    reusedIndices.add(i)
                } else {
                    missingIndices.add(i)
                    missingSurfaces.add(surfaces[i])
                }
            }
            if (missingSurfaces.isEmpty()) {
                // Every candidate in the pool came from the same precomputed batch and shares the
                // exact same common-prefix offset, so no additional scorer call is needed.
                if (precomputedTokenLogProbs.isNotEmpty()) {
                    resolvedTokenLogProbs = candidates.map { precomputedTokenLogProbs[it.surface] }
                }
                FloatArray(candidates.size) { i -> precomputedLmScores.getValue(surfaces[i]) }
            } else if (reusedIndices.size >= 2) {
                // `reranker.cpp` hoists each batch's shared token prefix `C` into `prefix_tokens`,
                // shifting all scores in that batch by `-log P(C | prefix)`. Include the highest-LM
                // reused anchor surface at index 0 of the missing-surfaces batch (guaranteed to be
                // exact even if two-stage right-context shortlisting triggers) to measure the exact
                // offset delta `shift = anchorNew - anchorOld`.
                val anchorIdx = reusedIndices.maxBy { idx -> precomputedLmScores.getValue(surfaces[idx]) }
                val anchorSurface = surfaces[anchorIdx]
                val anchorOld = precomputedLmScores.getValue(anchorSurface)
                val querySurfaces = ArrayList<String>(missingSurfaces.size + 1).apply {
                    add(anchorSurface)
                    addAll(missingSurfaces)
                }
                val result = scorer.scoreCandidates(
                    leftContext = windowed.leftContext,
                    rightContext = clippedRight,
                    rawInput = rawInput,
                    candidates = querySurfaces,
                    style = style,
                    timeoutMs = timeoutMs,
                    expectedRevision = expectedRevision,
                ) ?: return null
                if (result.timedOut || result.scores.size != querySurfaces.size) return null
                val anchorNew = result.scores[0]
                if (anchorNew.isNaN() || anchorNew.isInfinite()) return null
                val shift = anchorNew - anchorOld
                val merged = FloatArray(candidates.size)
                val mergedSpans = MutableList<CandidateTokenLogProbs?>(candidates.size) { null }
                for (idx in reusedIndices) {
                    merged[idx] = precomputedLmScores.getValue(surfaces[idx]) + shift
                    mergedSpans[idx] = precomputedTokenLogProbs[surfaces[idx]]
                }
                for (j in missingIndices.indices) {
                    val dst = missingIndices[j]
                    merged[dst] = result.scores[j + 1]
                    if (result.tokenLogProbs.size == querySurfaces.size) {
                        mergedSpans[dst] = result.tokenLogProbs[j + 1]
                    }
                }
                if (mergedSpans.any { it != null }) {
                    resolvedTokenLogProbs = mergedSpans
                }
                merged
            } else {
                val result = scorer.scoreCandidates(
                    leftContext = windowed.leftContext,
                    rightContext = clippedRight,
                    rawInput = rawInput,
                    candidates = windowed.candidates,
                    style = style,
                    timeoutMs = timeoutMs,
                    expectedRevision = expectedRevision,
                ) ?: return null
                if (result.timedOut || result.scores.size != candidates.size) return null
                if (result.tokenLogProbs.size == candidates.size) {
                    resolvedTokenLogProbs = if (windowed.didWindow && windowed.cutOffset > 0) {
                        result.tokenLogProbs.map { it?.shifted(windowed.cutOffset) }
                    } else {
                        result.tokenLogProbs
                    }
                }
                result.scores
            }
        } else {
            val result = scorer.scoreCandidates(
                leftContext = windowed.leftContext,
                rightContext = clippedRight,
                rawInput = rawInput,
                candidates = windowed.candidates,
                style = style,
                timeoutMs = timeoutMs,
                expectedRevision = expectedRevision,
            ) ?: return null
            if (result.timedOut || result.scores.size != candidates.size) return null
            if (result.tokenLogProbs.size == candidates.size) {
                resolvedTokenLogProbs = if (windowed.didWindow && windowed.cutOffset > 0) {
                    result.tokenLogProbs.map { it?.shifted(windowed.cutOffset) }
                } else {
                    result.tokenLogProbs
                }
            }
            result.scores
        }
        val hasExtCtx = JointCandidateFusion.hasEffectiveExternalContext(clippedLeft, clippedRight)
        val fusionResult = JointCandidateFusion.fuseAndRankWithPruning(
            candidates = candidates,
            lmScores = scores,
            config = fusionConfig,
            hasExternalContext = hasExtCtx,
            rawInputLength = rawInput.length,
            hasRightContext = clippedRight.isNotBlank(),
            style = style,
            posClassTable = posClassTableProvider(),
            tokenLogProbs = resolvedTokenLogProbs,
        ) ?: return null
        var fused = fusionResult.ranked
        if (compareStart != null && fused.size >= 2) {
            val first = fused[0].input
            val second = fused[1].input
            val incumbent = candidates.first().surface
            if ((first.surface == incumbent || second.surface == incumbent) &&
                JointCandidateFusion.isContextualScriptPair(rawInput, first, second, fusionConfig)
            ) {
                // Keep the original prompt's pruning and all lower ranks. Only the first
                // two surviving candidates can exchange places, within the original budget.
                val pair = if (first.surface == incumbent) listOf(first, second) else listOf(second, first)
                val remaining = timeoutMs - compareStart.elapsedNow().inWholeMilliseconds
                if (remaining > 0 && preferKanaInContext(
                        clippedLeft, clippedRight, rawInput, style, pair, second.surface,
                        remaining, expectedRevision,
                    ) && compareStart.elapsedNow().inWholeMilliseconds < timeoutMs
                ) {
                    fused = fused.toMutableList().also { java.util.Collections.swap(it, 0, 1) }
                }
            }
        }
        if (com.kazumaproject.markdownhelperkeyboard.BuildConfig.DEBUG && fused.size >= 2) {
            if (fused[0].input.surface != candidates.firstOrNull()?.surface) {
                timber.log.Timber.d(
                    "JointRerankerFlip: '%s' ctx=%b top1=%s(lm=%.2f,vit=%d,fin=%.2f,ch=%s) vs top2=%s(lm=%.2f,vit=%d,fin=%.2f,ch=%s) pruned=%d",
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
                    fusionResult.prunedSurfaces.size,
                )
            } else if (fused[1].finalScore > fused[0].finalScore) {
                timber.log.Timber.d(
                    "JointRerankerHold: '%s' ctx=%b kept=%s(lm=%.2f,vit=%d,fin=%.2f) over=%s(lm=%.2f,vit=%d,fin=%.2f) pruned=%d",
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
                    fusionResult.prunedSurfaces.size,
                )
            }
        }
        return RerankOutcome(
            candidates = fused.map { it.input.candidate },
            prunedSurfaces = fusionResult.prunedSurfaces,
        )
    }

    private suspend fun preferKanaInContext(
        left: String,
        right: String,
        input: String,
        style: String,
        pair: List<RerankCandidateInput>,
        kana: String,
        remainingMs: Long,
        expectedRevision: Long,
    ): Boolean {
        // Beam scores use the formal prefix. Reusing them here would repeat its bias.
        val neutral = scorer.scoreCandidates(
            left, right, input, pair.map { it.surface }, "standard", remainingMs, expectedRevision,
        ) ?: return false
        if (neutral.timedOut) return false
        val comparison = JointCandidateFusion.fuseAndRankWithPruning(
            candidates = pair,
            lmScores = neutral.scores,
            config = fusionConfig,
            hasExternalContext = true,
            hasRightContext = right.isNotBlank(),
            rawInputLength = input.length,
            style = style,
            posClassTable = posClassTableProvider(),
        )
        return comparison?.ranked?.firstOrNull()?.input?.surface == kana
    }

    override suspend fun decodeChunkLattice(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        chunkLattice: ChunkLattice?,
        timeoutMs: Long,
        expectedRevision: Long,
    ): List<Candidate> = decodeChunkLatticeWithScores(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        chunkLattice = chunkLattice,
        timeoutMs = timeoutMs,
        expectedRevision = expectedRevision,
    ).candidates

    override suspend fun decodeChunkLatticeWithScores(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        chunkLattice: ChunkLattice?,
        timeoutMs: Long,
        expectedRevision: Long,
    ): BunsetsuNazunaBeamDecoder.BeamDecodeResult {
        if (!scorer.isLoaded || chunkLattice == null) {
            return BunsetsuNazunaBeamDecoder.BeamDecodeResult(emptyList(), 0.0, false)
        }
        return BunsetsuNazunaBeamDecoder.decode(
            scorer = scorer,
            lattice = chunkLattice,
            leftContext = leftContext,
            rightContext = rightContext,
            rawInput = rawInput,
            style = style,
            timeoutMs = timeoutMs,
            expectedRevision = expectedRevision,
        )
    }
}
