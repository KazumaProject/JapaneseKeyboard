package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice

/**
 * Phase 1b (+0 MB): Left-to-right bunsetsu/chunk beam decoder powered by the already-loaded
 * Nazuna [ProseLmScorer] (`RerankMode::PROSE`).
 *
 * Because `PROSE` mode scores `log P(prefix | [style] left)` directly with single-pass prefix-tree
 * batched `llama_decode` (deduplicating all shared prefix tokens across up to 16 branches),
 * expanding `W <= 4` beams over `M in 2..4` coarse chunks resolves both multi-clause homophone
 * combinatorics (`大学` + `いる`, `機械` + `購入します`, `期限` + `納めます`, `十年` + `勤めています`)
 * and local re-segmentations (`雨が降っています` vs `雨被っています`, `ハサミで` vs `挟みて`)
 * without adding any extra model weights.
 *
 * Output candidates carry exact full-path Viterbi costs and `correctionMask`s and are merged back
 * into [JointCandidatePoolBuilder] + [JointCandidateFusion], so every D5 clean-input guard,
 * user-dictionary protection, and standalone unigram protection remains 100% enforced.
 */
object BunsetsuNazunaBeamDecoder {

    const val DEFAULT_BEAM_WIDTH: Int = 3
    const val DEFAULT_MAX_BRANCHES_PER_STEP: Int = 12
    const val DEFAULT_TIMEOUT_MS: Long = CandidateReranker.DEFAULT_TIMEOUT_MS

    data class BeamDecodeResult(
        val candidates: List<Candidate>,
        val elapsedMs: Double,
        val timedOut: Boolean,
        val finalStepLmScores: Map<String, Float> = emptyMap(),
        val finalStepTokenLogProbs: Map<String, CandidateTokenLogProbs> = emptyMap(),
    )

    private data class BeamState(
        val selectedIndices: IntArray,
        val surface: String,
        val vitCost: Int,
        val lmScore: Float,
        val combinedScore: Float,
        val isTailPred: Boolean,
    )

    suspend fun decode(
        scorer: ProseLmScorer,
        lattice: ChunkLattice,
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String = "standard",
        beamWidth: Int = DEFAULT_BEAM_WIDTH,
        maxBranchesPerStep: Int = DEFAULT_MAX_BRANCHES_PER_STEP,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        betaVit: Float = 0.75f,
        expectedRevision: Long = 0L,
    ): BeamDecodeResult {
        if (!scorer.isLoaded || rawInput.length < 8 || !lattice.hasMultiChunkAmbiguity()) {
            return BeamDecodeResult(emptyList(), 0.0, false)
        }
        val tStartNs = System.nanoTime()
        val deadlineNs = if (timeoutMs > 0L) {
            tStartNs + timeoutMs.coerceAtLeast(10L) * 1_000_000L
        } else null
        val clippedLeft = CandidateReranker.clipLeftContext(leftContext)
        val clippedRight = CandidateReranker.clipRightContext(rightContext)
        val chunkCount = lattice.chunks.size
        val effectiveBeamWidth = if (chunkCount >= 6) minOf(beamWidth, 2) else beamWidth
        val effectiveMaxBranches = when {
            chunkCount >= 6 -> minOf(maxBranchesPerStep, 6)
            chunkCount == 5 -> minOf(maxBranchesPerStep, 8)
            else -> maxBranchesPerStep
        }

        var beams = listOf(
            BeamState(
                selectedIndices = IntArray(chunkCount),
                surface = "",
                vitCost = 0,
                lmScore = 0f,
                combinedScore = 0f,
                isTailPred = false,
            )
        )
        var finalStepLmScores: Map<String, Float> = emptyMap()
        var finalStepTokenLogProbs: Map<String, CandidateTokenLogProbs> = emptyMap()

        for (t in 0 until chunkCount) {
            val remainingMs = deadlineNs?.let { (it - System.nanoTime()) / 1_000_000L }
            if (remainingMs != null && remainingMs <= 2L) {
                val elapsed = (System.nanoTime() - tStartNs) / 1e6
                return BeamDecodeResult(emptyList(), elapsed, timedOut = true)
            }

            val chunkOpts = lattice.chunks[t]
            val isFinal = (t == chunkCount - 1)

            // 1. Expand all (beam x chunkOption) transitions with exact Viterbi boundary costs.
            val expandedBySurface = LinkedHashMap<String, BeamState>(beams.size * chunkOpts.size * 2)
            for (beam in beams) {
                val prevIdx = if (t == 0) -1 else beam.selectedIndices[t - 1]
                for (optIdx in chunkOpts.indices) {
                    val opt = chunkOpts[optIdx]
                    val edgeCost = if (t == 0) {
                        lattice.bosCosts[optIdx]
                    } else {
                        lattice.boundaryCost(t - 1, prevIdx, optIdx)
                    }
                    val eosAdd = if (isFinal) lattice.eosCosts[optIdx] else 0
                    val nextVit = beam.vitCost + edgeCost + opt.internalCost + eosAdd
                    val nextSurface = beam.surface + opt.surface
                    val existing = expandedBySurface[nextSurface]
                    if (existing == null || nextVit < existing.vitCost) {
                        val nextSel = beam.selectedIndices.copyOf()
                        nextSel[t] = optIdx
                        expandedBySurface[nextSurface] = BeamState(
                            selectedIndices = nextSel,
                            surface = nextSurface,
                            vitCost = nextVit,
                            lmScore = beam.lmScore,
                            combinedScore = beam.combinedScore,
                            isTailPred = beam.isTailPred || opt.isTailPred,
                        )
                    }
                }
            }

            if (expandedBySurface.isEmpty()) {
                val elapsed = (System.nanoTime() - tStartNs) / 1e6
                return BeamDecodeResult(emptyList(), elapsed, timedOut = false)
            }

            var branches: List<BeamState> = ArrayList(expandedBySurface.values)

            // 2. If all expanded branches on a non-final chunk already fit inside `effectiveBeamWidth`,
            //    skip redundant LM pruning — every branch survives into the next chunk at zero loss.
            if (!isFinal && branches.size <= effectiveBeamWidth) {
                beams = branches
                continue
            }

            // 3. Pre-prune expanded branches to fit inside `effectiveMaxBranches` (<= 16 for single-pass
            //    prefix-tree decode), balancing tail-pred and non-pred on the final chunk.
            if (branches.size > effectiveMaxBranches) {
                val minVit = branches.minOf { it.vitCost }
                val preSorted = branches.sortedByDescending { b ->
                    b.lmScore - betaVit * ((b.vitCost - minVit).coerceAtLeast(0) / 1000.0f)
                }
                branches = if (isFinal && lattice.tailPredActive) {
                    val half = effectiveMaxBranches / 2
                    val tailPart = preSorted.filter { it.isTailPred }.take(half)
                    val nonTailPart = preSorted.filterNot { it.isTailPred }.take(effectiveMaxBranches - tailPart.size)
                    val chosen = LinkedHashSet<BeamState>(effectiveMaxBranches)
                    chosen.addAll(tailPart)
                    chosen.addAll(nonTailPart)
                    for (b in preSorted) {
                        if (chosen.size >= effectiveMaxBranches) break
                        chosen.add(b)
                    }
                    ArrayList(chosen)
                } else {
                    preSorted.take(effectiveMaxBranches)
                }
            }

            // 4. Intermediate steps can reuse completed prefixes. Keep the final batch
            // intact for right-context scoring and subsequent reranking.
            val surfaces = branches.map { it.surface }
            val budgetMs = remainingMs?.coerceAtLeast(5L) ?: 0L
            val scoreRes = if (isFinal) {
                scorer.scoreCandidates(
                    clippedLeft, clippedRight, rawInput, surfaces, style, budgetMs, expectedRevision,
                )
            } else {
                scorer.scoreBeamPrefix(
                    clippedLeft, rawInput, surfaces, style, budgetMs, expectedRevision,
                )
            }
            if (scoreRes == null || scoreRes.timedOut || scoreRes.scores.size != branches.size) {
                val elapsed = (System.nanoTime() - tStartNs) / 1e6
                return BeamDecodeResult(emptyList(), elapsed, timedOut = scoreRes?.timedOut == true)
            }

            val minVit = branches.minOf { it.vitCost }
            val scored = ArrayList<BeamState>(branches.size)
            // When right context is present and branches >= 12, native PROSE scoring can engage
            // two-stage shortlisting where non-shortlisted leaves receive approximate penalized
            // scores. Only export `finalStepLmScores` when every branch is guaranteed exact.
            val canExportFinalScores = isFinal && !(clippedRight.isNotEmpty() && branches.size >= 12)
            val reusedFinalScores = if (canExportFinalScores) HashMap<String, Float>(branches.size * 2) else null
            val reusedFinalSpans = if (canExportFinalScores && scoreRes.tokenLogProbs.size == branches.size) {
                HashMap<String, CandidateTokenLogProbs>(branches.size * 2)
            } else {
                null
            }
            for (i in branches.indices) {
                val b = branches[i]
                val lm = scoreRes.scores[i]
                if (lm.isNaN() || lm.isInfinite()) continue
                reusedFinalScores?.put(b.surface, lm)
                if (reusedFinalSpans != null) {
                    scoreRes.tokenLogProbs[i]?.let { reusedFinalSpans[b.surface] = it }
                }
                val vitUnits = ((b.vitCost - minVit).coerceAtLeast(0)) / 1000.0f
                val combined = lm - betaVit * vitUnits
                scored.add(b.copy(lmScore = lm, combinedScore = combined))
            }
            if (reusedFinalScores != null) {
                finalStepLmScores = reusedFinalScores
            }
            if (reusedFinalSpans != null) {
                finalStepTokenLogProbs = reusedFinalSpans
            }
            if (scored.isEmpty()) {
                val elapsed = (System.nanoTime() - tStartNs) / 1e6
                return BeamDecodeResult(emptyList(), elapsed, timedOut = false)
            }
            scored.sortByDescending { it.combinedScore }

            // 5. Prune to top `effectiveBeamWidth` using orthography-skeleton diversity so tense/kana clones
            //    do not monopolize the beam slots.
            val nextBeams = ArrayList<BeamState>(effectiveBeamWidth)
            val seenSkeletons = HashSet<String>(effectiveBeamWidth * 2)
            val deferred = ArrayList<BeamState>(scored.size)
            for (b in scored) {
                if (nextBeams.size >= effectiveBeamWidth) break
                val skel = JointCandidatePoolBuilder.orthographySkeleton(b.surface)
                if (seenSkeletons.add(skel)) {
                    nextBeams.add(b)
                } else {
                    deferred.add(b)
                }
            }
            for (b in deferred) {
                if (nextBeams.size >= effectiveBeamWidth) break
                nextBeams.add(b)
            }
            beams = nextBeams
        }

        val candidates = beams.map { beam ->
            lattice.toCandidate(
                selectedIndices = beam.selectedIndices,
                totalViterbiCost = beam.vitCost,
            )
        }
        val elapsed = (System.nanoTime() - tStartNs) / 1e6
        return BeamDecodeResult(
            candidates = candidates,
            elapsedMs = elapsed,
            timedOut = false,
            finalStepLmScores = finalStepLmScores,
            finalStepTokenLogProbs = finalStepTokenLogProbs,
        )
    }
}
