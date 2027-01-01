package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import java.util.PriorityQueue

/**
 * Compact, immutable, thread-safe chunk-level lattice extracted from Sumire's already-built
 * character lattice (`graph`) after `forwardDp`.
 *
 * Designed for Phase 1b ([com.kazumaproject.markdownhelperkeyboard.joint_ime.BunsetsuNazunaBeamDecoder]):
 * partitions multi-clause inputs (`length >= 8`) into `M in 2..4` coarse spans and runs a fast
 * local sub-lattice K-best search inside each span so both homophones (`大学` vs `体格`, `期限` vs
 * `危険`, `機械` vs `機会`) AND local re-segmentations (`雨が降っています` vs `雨被っています`,
 * `ハサミで` vs `挟みて`, `で作業` vs `手作業`) survive into left-to-right Nazuna beam decoding.
 */
data class ChunkCandidate(
    val surface: String,
    val yomi: String,
    val internalCost: Int,
    val leftId: Short,
    val rightId: Short,
    val correctionMask: Int,
    val sourceMask: Int,
    val categories: Set<DictionaryCategory>,
    val tailIncompleteSignal: Boolean,
    val isTailPred: Boolean,
)

data class ChunkLattice(
    val length: Int,
    val tailPredActive: Boolean,
    val chunks: List<List<ChunkCandidate>>,
    val bosCosts: IntArray,
    val eosCosts: IntArray,
    /**
     * Precomputed boundary connection costs for `t in 0 until chunks.size - 1`:
     * `boundaryCosts[t][prevIdx * chunks[t + 1].size + nextIdx]`.
     */
    val boundaryCosts: Array<IntArray>,
) {
    fun boundaryCost(chunkIndex: Int, prevCandidateIndex: Int, nextCandidateIndex: Int): Int {
        val nextSize = chunks[chunkIndex + 1].size
        return boundaryCosts[chunkIndex][prevCandidateIndex * nextSize + nextCandidateIndex]
    }

    /** True when at least two chunks have ambiguity (multiple distinct surface options). */
    fun hasMultiChunkAmbiguity(): Boolean {
        if (chunks.size < 2) return false
        var ambiguousChunks = 0
        for (cands in chunks) {
            if (cands.size > 1) ambiguousChunks++
        }
        return ambiguousChunks >= 2
    }

    fun toCandidate(
        selectedIndices: IntArray,
        totalViterbiCost: Int,
    ): Candidate {
        val surface = StringBuilder()
        val yomi = StringBuilder()
        var mask = 0
        var sourceMask = 0
        val categories = LinkedHashSet<DictionaryCategory>()
        var firstLeftId: Short = 0
        var lastRightId: Short = 0
        var lastTailIncomplete = false
        for (t in chunks.indices) {
            val cand = chunks[t][selectedIndices[t]]
            if (t == 0) {
                firstLeftId = cand.leftId
            }
            surface.append(cand.surface)
            yomi.append(cand.yomi)
            mask = mask or cand.correctionMask
            sourceMask = sourceMask or cand.sourceMask
            categories.addAll(cand.categories)
            if (t == chunks.lastIndex) {
                lastRightId = cand.rightId
                lastTailIncomplete = cand.tailIncompleteSignal
            }
        }
        val origins = buildSet {
            if ((sourceMask and 1) != 0) add(CandidateDictionaryOrigin.LEARNED_DICTIONARY)
            if ((sourceMask and 2) != 0) add(CandidateDictionaryOrigin.USER_DICTIONARY)
        }
        val type = when {
            (sourceMask and 2) != 0 -> CANDIDATE_TYPE_USER_DICTIONARY
            (sourceMask and 1) != 0 -> CANDIDATE_TYPE_LEARNED_DICTIONARY
            else -> CANDIDATE_TYPE_CONVERSION
        }
        val isTailPred = (mask and ConversionCorrection.TAIL_PREDICTION) != 0
        return Candidate(
            string = surface.toString(),
            type = type,
            dictionaryOrigins = origins,
            dictionaryCategories = categories,
            yomi = yomi.toString(),
            correctionMask = mask,
            tailIncompleteSignal = !isTailPred && lastTailIncomplete,
            length = length.toUByte(),
            score = totalViterbiCost,
            leftId = firstLeftId,
            rightId = lastRightId,
            fullLength = length,
        )
    }
}

internal object ChunkLatticeExtractor {

    const val MIN_INPUT_LENGTH: Int = 8
    private const val MAX_CHUNKS: Int = 3
    private const val MAX_CANDIDATES_PER_CHUNK: Int = 6
    private const val MAX_CANDIDATES_FINAL_TAIL_CHUNK: Int = 8
    private const val MAX_LOCAL_A_STAR_POPS: Int = 72
    private const val HIGH_EOS_COST_THRESHOLD: Int = 1200
    private const val SINGLE_CHAR_TAIL_EOS_THRESHOLD: Int = 350
    private const val HIGH_TAIL_WORD_COST_THRESHOLD: Int = 6500

    private val BOUNDARY_PARTICLES: Set<String> = setOf(
        "は", "が", "を", "に", "で", "の", "と", "て", "へ", "も", "か", "や",
    )

    private val BOUNDARY_MULTI_CHAR_PARTICLES: Set<String> = setOf(
        "まで", "から", "ので", "のに", "には", "では", "へと", "より", "ながら",
    )

    fun extract(
        graph: Map<Int, List<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        topPathNodes: List<Node>,
        tailPredActive: Boolean,
        posClassTable: PosClassTable? = null,
        originalInput: String? = null,
    ): ChunkLattice? {
        if (length < MIN_INPUT_LENGTH || topPathNodes.size < 2) return null

        val boundaries = computeChunkBoundaries(topPathNodes, length)
        if (boundaries.size < 3) return null // need at least 2 chunks: [0, p1, length]

        val chunkCount = boundaries.size - 1
        val chunks = ArrayList<List<ChunkCandidate>>(chunkCount)
        for (t in 0 until chunkCount) {
            val spanStart = boundaries[t]
            val spanEnd = boundaries[t + 1]
            val isFinal = (t == chunkCount - 1)
            val cands = extractSpanCandidates(
                graph = graph,
                spanStart = spanStart,
                spanEnd = spanEnd,
                totalLength = length,
                connectionMatrix = connectionMatrix,
                allowTailPred = isFinal && tailPredActive,
                posClassTable = posClassTable,
                originalInput = originalInput,
            )
            if (cands.isEmpty()) return null
            chunks.add(cands)
        }

        val firstChunk = chunks.first()
        val lastChunk = chunks.last()
        val bosCosts = IntArray(firstChunk.size) { i ->
            connectionMatrix.cost(0, firstChunk[i].leftId.toInt())
        }
        val eosCosts = IntArray(lastChunk.size) { i ->
            connectionMatrix.cost(lastChunk[i].rightId.toInt(), 0)
        }
        val boundaryCosts = Array(chunkCount - 1) { t ->
            val prev = chunks[t]
            val next = chunks[t + 1]
            val table = IntArray(prev.size * next.size)
            for (i in prev.indices) {
                val rid = prev[i].rightId.toInt()
                val rowOffset = i * next.size
                for (j in next.indices) {
                    table[rowOffset + j] = connectionMatrix.cost(rid, next[j].leftId.toInt())
                }
            }
            table
        }

        val lattice = ChunkLattice(
            length = length,
            tailPredActive = tailPredActive,
            chunks = chunks,
            bosCosts = bosCosts,
            eosCosts = eosCosts,
            boundaryCosts = boundaryCosts,
        )
        return if (lattice.hasMultiChunkAmbiguity()) lattice else null
    }

    /**
     * Groups the Viterbi Top-1 path nodes into `2..4` coarse spans preferring particle boundaries
     * (`は`, `が`, `を`, `に`, `で`, `の`, `と`, `て`, `まで`, `ので`, ...) so re-segmentations
     * inside a phrase stay enclosed inside a single chunk span.
     */
    internal fun computeChunkBoundaries(topPathNodes: List<Node>, length: Int): List<Int> {
        val maxChunkLen = maxOf(4, (length + 2) / 3)
        val cuts = ArrayList<Int>(6)
        cuts.add(0)

        var currentStart = 0
        for (i in topPathNodes.indices) {
            val node = topPathNodes[i]
            val endPos = (node.sPos + node.len.toInt()).coerceAtMost(length)
            if (endPos <= currentStart) continue
            val spanLen = endPos - currentStart
            val remaining = length - endPos
            val isParticleBoundary = (node.len.toInt() == 1 && node.tango in BOUNDARY_PARTICLES) ||
                node.tango in BOUNDARY_MULTI_CHAR_PARTICLES
            val shouldSplit = remaining >= 2 && (
                (isParticleBoundary && spanLen >= 3) ||
                    spanLen >= maxChunkLen
                )
            if (shouldSplit) {
                cuts.add(endPos)
                currentStart = endPos
            }
        }
        if (cuts.last() != length) {
            cuts.add(length)
        }

        // If splitting created > MAX_CHUNKS spans, merge the shortest adjacent pair iteratively.
        while (cuts.size - 1 > MAX_CHUNKS) {
            var bestMergeCutIdx = 1
            var bestCombinedLen = Int.MAX_VALUE
            for (i in 1 until cuts.size - 1) {
                val combined = cuts[i + 1] - cuts[i - 1]
                if (combined < bestCombinedLen) {
                    bestCombinedLen = combined
                    bestMergeCutIdx = i
                }
            }
            cuts.removeAt(bestMergeCutIdx)
        }

        // Fallback if no particle/length cut triggered (e.g. long compound): split near midpoint at a node boundary.
        if (cuts.size < 3 && topPathNodes.size >= 2) {
            val targetMid = length / 2
            var bestPos = -1
            var bestDist = Int.MAX_VALUE
            for (node in topPathNodes) {
                val endPos = node.sPos + node.len.toInt()
                if (endPos in 2..(length - 2)) {
                    val dist = kotlin.math.abs(endPos - targetMid)
                    if (dist < bestDist) {
                        bestDist = dist
                        bestPos = endPos
                    }
                }
            }
            if (bestPos > 0) {
                return listOf(0, bestPos, length)
            }
        }
        return cuts
    }

    private data class LocalState(
        val node: Node,
        val f: Int,
        val g: Int,
        val next: LocalState?,
        val seq: Int,
    ) : Comparable<LocalState> {
        override fun compareTo(other: LocalState): Int {
            val cmp = (f + g).compareTo(other.f + other.g)
            return if (cmp != 0) cmp else seq.compareTo(other.seq)
        }
    }

    /**
     * Runs a fast local forward-DP + backward A* strictly inside `[spanStart, spanEnd]` to extract
     * up to `6..7` distinct-surface sub-paths (including multi-node re-segmentations and tail
     * predictions on the final span).
     */
    private fun extractSpanCandidates(
        graph: Map<Int, List<Node>>,
        spanStart: Int,
        spanEnd: Int,
        totalLength: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        allowTailPred: Boolean,
        posClassTable: PosClassTable? = null,
        originalInput: String? = null,
    ): List<ChunkCandidate> {
        val spanLen = spanEnd - spanStart
        if (spanLen <= 0) return emptyList()

        // 1. Collect valid nodes strictly within [spanStart, spanEnd] and compute local forward DP.
        val localNodesByRelEnd = arrayOfNulls<ArrayList<Node>>(spanLen + 1)
        val localF = HashMap<Node, Int>(32)

        for (relEnd in 1..spanLen) {
            val absEnd = spanStart + relEnd
            val bucket = graph[absEnd] ?: continue
            val validList = ArrayList<Node>(bucket.size)
            for (node in bucket) {
                if (node.tango == "BOS" || node.tango == "EOS") continue
                if (node.sPos < spanStart) continue
                val isTail = (node.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
                if (isTail && !allowTailPred) continue

                val relStart = node.sPos - spanStart
                val fCost = if (relStart == 0) {
                    val bosAdd = if (spanStart == 0) connectionMatrix.cost(0, node.l.toInt()) else 0
                    bosAdd + node.adjustedScore
                } else {
                    val prevs = localNodesByRelEnd[relStart] ?: continue
                    var best = Int.MAX_VALUE
                    for (prev in prevs) {
                        val pf = localF[prev] ?: continue
                        val c = pf + connectionMatrix.cost(prev.r.toInt(), node.l.toInt()) + node.adjustedScore
                        if (c < best) best = c
                    }
                    if (best == Int.MAX_VALUE) continue
                    best
                }
                localF[node] = fCost
                validList.add(node)
            }
            if (validList.isNotEmpty()) {
                localNodesByRelEnd[relEnd] = validList
            }
        }

        val endNodes = localNodesByRelEnd[spanLen] ?: return emptyList()
        val isFinalSpan = (spanEnd == totalLength)

        // 2. Local backward A* from `spanEnd` back to `spanStart`.
        val pq = PriorityQueue<LocalState>()
        var seq = 0
        for (endNode in endNodes) {
            val f = localF[endNode] ?: continue
            val eosAdd = if (isFinalSpan) connectionMatrix.cost(endNode.r.toInt(), 0) else 0
            pq.add(LocalState(node = endNode, f = f, g = eosAdd, next = null, seq = seq++))
        }

        val targetLimit = if (allowTailPred) MAX_CANDIDATES_FINAL_TAIL_CHUNK else MAX_CANDIDATES_PER_CHUNK
        val rawNonPred = ArrayList<ChunkCandidate>(targetLimit * 2)
        val rawTailPred = ArrayList<ChunkCandidate>(targetLimit * 2)
        val seenSurfaces = HashSet<String>(targetLimit * 4)
        var pops = 0

        while (pq.isNotEmpty() && pops < MAX_LOCAL_A_STAR_POPS) {
            val cur = pq.poll() ?: break
            pops++
            val node = cur.node
            if (node.sPos == spanStart) {
                val pathNodes = ArrayList<Node>(4)
                var walk: LocalState? = cur
                while (walk != null) {
                    pathNodes.add(walk.node)
                    walk = walk.next
                }
                if (!NBestCandidateFilter.isChunkHardValid(pathNodes, posClassTable, originalInput)) {
                    continue
                }
                val cand = buildChunkCandidate(cur, totalLength, connectionMatrix)
                if (seenSurfaces.add(cand.surface)) {
                    if (cand.isTailPred) {
                        rawTailPred.add(cand)
                    } else {
                        rawNonPred.add(cand)
                    }
                }
                val hasDistinctYomiNonPred = rawNonPred.size >= 2 &&
                    rawNonPred.any { it.yomi != rawNonPred[0].yomi }
                val done = if (allowTailPred) {
                    rawNonPred.size >= 4 && rawTailPred.size >= 6
                } else {
                    rawNonPred.size >= targetLimit && (hasDistinctYomiNonPred || rawNonPred.size >= targetLimit + 6)
                }
                if (done) break
            } else {
                val relStart = node.sPos - spanStart
                val prevs = localNodesByRelEnd[relStart] ?: continue
                for (prev in prevs) {
                    val pf = localF[prev] ?: continue
                    val stepCost = connectionMatrix.cost(prev.r.toInt(), node.l.toInt()) + node.adjustedScore
                    pq.add(LocalState(node = prev, f = pf, g = cur.g + stepCost, next = cur, seq = seq++))
                }
            }
        }

        fun selectDiverse(list: List<ChunkCandidate>, cap: Int): List<ChunkCandidate> {
            if (list.size <= cap) return list
            val out = ArrayList<ChunkCandidate>(cap)
            val seenYomi = HashSet<String>(cap * 2)
            val overflow = ArrayList<ChunkCandidate>(list.size)
            // First admit top-2 exact-best candidates regardless of reading, then prioritize
            // distinct-reading alternatives (omission/flick/re-segmentation) before extra same-reading clones.
            val directKeep = minOf(2, cap)
            for (i in list.indices) {
                val c = list[i]
                if (out.size < directKeep) {
                    out.add(c)
                    seenYomi.add(c.yomi)
                } else if (out.size < cap && seenYomi.add(c.yomi)) {
                    out.add(c)
                } else {
                    overflow.add(c)
                }
            }
            for (c in overflow) {
                if (out.size >= cap) break
                out.add(c)
            }
            return out
        }

        if (!allowTailPred) {
            return selectDiverse(rawNonPred, targetLimit)
        }
        val tailCap = minOf(5, targetLimit - 2)
        val nonPredCap = if (rawTailPred.isNotEmpty()) minOf(3, targetLimit - minOf(tailCap, rawTailPred.size)) else targetLimit
        val merged = ArrayList<ChunkCandidate>(targetLimit)
        merged.addAll(selectDiverse(rawNonPred, nonPredCap))
        merged.addAll(selectDiverse(rawTailPred, targetLimit - merged.size))
        if (merged.size < targetLimit) {
            val existing = merged.mapTo(HashSet()) { it.surface }
            for (c in rawNonPred) {
                if (merged.size >= targetLimit) break
                if (existing.add(c.surface)) merged.add(c)
            }
        }
        return merged
    }

    private fun buildChunkCandidate(
        head: LocalState,
        totalLength: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
    ): ChunkCandidate {
        val surface = StringBuilder()
        val yomi = StringBuilder()
        var mask = 0
        var sourceMask = 0
        val categories = LinkedHashSet<DictionaryCategory>()
        var internalCost = 0
        var prevNode: Node? = null
        var lastNode = head.node
        var cur: LocalState? = head
        while (cur != null) {
            val n = cur.node
            if (prevNode != null) {
                internalCost += connectionMatrix.cost(prevNode.r.toInt(), n.l.toInt())
            }
            internalCost += n.adjustedScore
            surface.append(n.tango)
            yomi.append(n.yomiUsed)
            mask = mask or n.correctionMask
            sourceMask = sourceMask or when (n.candidateSource) {
                CandidateSource.LEARNED_DICTIONARY -> 1
                CandidateSource.USER_DICTIONARY -> 2
                CandidateSource.SYSTEM,
                CandidateSource.UNKNOWN,
                CandidateSource.WEAK_LEARNED_DICTIONARY -> 0
            }
            categories.addAll(n.dictionaryCategories)
            prevNode = n
            lastNode = n
            cur = cur.next
        }
        val isTailPred = (mask and ConversionCorrection.TAIL_PREDICTION) != 0
        val eosCost = connectionMatrix.cost(lastNode.r.toInt(), 0)
        val tailIncomplete = !isTailPred && (
            lastNode.candidateSource == CandidateSource.UNKNOWN ||
                (lastNode.correctionMask and (ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK)) != 0 ||
                eosCost >= HIGH_EOS_COST_THRESHOLD ||
                (lastNode.len.toInt() == 1 && eosCost >= SINGLE_CHAR_TAIL_EOS_THRESHOLD) ||
                (lastNode.len.toInt() <= 2 && lastNode.score >= HIGH_TAIL_WORD_COST_THRESHOLD)
            )
        return ChunkCandidate(
            surface = surface.toString(),
            yomi = yomi.toString(),
            internalCost = internalCost,
            leftId = head.node.l,
            rightId = lastNode.r,
            correctionMask = mask,
            sourceMask = sourceMask,
            categories = categories,
            tailIncompleteSignal = tailIncomplete,
            isTailPred = isTailPred,
        )
    }
}
