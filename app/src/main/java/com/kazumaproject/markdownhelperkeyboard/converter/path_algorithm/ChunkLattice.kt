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
    private const val MAX_CHUNKS_BASE: Int = 3
    private const val MAX_CANDIDATES_PER_CHUNK: Int = 6
    private const val MAX_CANDIDATES_FINAL_TAIL_CHUNK: Int = 8
    private const val MAX_LOCAL_A_STAR_POPS: Int = 72
    private const val HIGH_EOS_COST_THRESHOLD: Int = 1200
    private const val SINGLE_CHAR_TAIL_EOS_THRESHOLD: Int = 350
    private const val HIGH_TAIL_WORD_COST_THRESHOLD: Int = 6500

    internal fun maxChunksForLength(length: Int): Int = when {
        length <= 18 -> MAX_CHUNKS_BASE
        length <= 28 -> 4
        length <= 44 -> 5
        else -> 6
    }

    private val BOUNDARY_PUNCTUATION: Set<String> = setOf("、", "。", "・", ",", ".")

    private val BOUNDARY_PARTICLES: Set<String> = setOf(
        "は", "が", "を", "に", "で", "の", "と", "て", "へ", "も", "か", "や",
    ) + BOUNDARY_PUNCTUATION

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
        lexicalEdgeScorer: LexicalEdgeScorer = LexicalEdgeScorer.NO_OP,
    ): ChunkLattice? {
        if (length < MIN_INPUT_LENGTH || topPathNodes.size < 2) return null

        val boundaries = computeChunkBoundaries(topPathNodes, length)
        if (boundaries.size < 3) return null // need at least 2 chunks: [0, p1, length]

        val useLex = lexicalEdgeScorer.isReady
        val topEndIdxByPos = IntArray(length + 1) { -1 }
        val topStartIdxByPos = IntArray(length + 1) { -1 }
        val topLastLexAfter = if (useLex) IntArray(topPathNodes.size) { -1 } else null
        val topFirstLexFrom = if (useLex) IntArray(topPathNodes.size) { -1 } else null
        val topLexIds = if (useLex) IntArray(topPathNodes.size) { -1 } else null
        val topIsBridge = if (useLex) BooleanArray(topPathNodes.size) else null
        for (i in topPathNodes.indices) {
            val n = topPathNodes[i]
            val sPos = n.sPos
            val ePos = (sPos + n.len.toInt()).coerceAtMost(length)
            if (sPos in 0..length && topStartIdxByPos[sPos] < 0) {
                topStartIdxByPos[sPos] = i
            }
            if (ePos in 0..length) {
                topEndIdxByPos[ePos] = i
            }
            if (useLex) {
                val lexId = lexicalEdgeScorer.lookupId(n.tango)
                topLexIds!![i] = lexId
                topIsBridge!![i] = lexId < 0 && lexicalEdgeScorer.isBridgeToken(n.tango)
            }
        }
        if (useLex) {
            var runLex = -1
            for (i in topPathNodes.indices) {
                val lexId = topLexIds!![i]
                runLex = if (lexId >= 0) lexId else if (topIsBridge!![i]) runLex else -1
                topLastLexAfter!![i] = runLex
            }
            var nextLex = -1
            for (i in topPathNodes.indices.reversed()) {
                val lexId = topLexIds!![i]
                nextLex = if (lexId >= 0) lexId else if (topIsBridge!![i]) nextLex else -1
                topFirstLexFrom!![i] = nextLex
            }
        }
        val chunkCount = boundaries.size - 1
        val chunks = ArrayList<List<ChunkCandidate>>(chunkCount)
        val chunkFirstLexIds = ArrayList<IntArray>(chunkCount)
        val chunkLastLexIds = ArrayList<IntArray>(chunkCount)
        for (t in 0 until chunkCount) {
            val spanStart = boundaries[t]
            val spanEnd = boundaries[t + 1]
            val isFinal = (t == chunkCount - 1)
            val leftAnchorIdx = if (spanStart > 0) topEndIdxByPos[spanStart] else -1
            val leftAnchorRightId = when {
                spanStart == 0 -> 0
                leftAnchorIdx >= 0 -> topPathNodes[leftAnchorIdx].r.toInt()
                else -> -1
            }
            val leftAnchorLastLex = if (useLex && spanStart > 0 && leftAnchorIdx >= 0) {
                topLastLexAfter!![leftAnchorIdx]
            } else {
                -1
            }
            val rightAnchorIdx = if (spanEnd < length) topStartIdxByPos[spanEnd] else -1
            val rightAnchorLeftId = when {
                spanEnd == length -> 0
                rightAnchorIdx >= 0 -> topPathNodes[rightAnchorIdx].l.toInt()
                else -> -1
            }
            val rightAnchorFirstLex = if (useLex && spanEnd < length && rightAnchorIdx >= 0) {
                topFirstLexFrom!![rightAnchorIdx]
            } else {
                -1
            }
            val spanRes = extractSpanCandidates(
                graph = graph,
                spanStart = spanStart,
                spanEnd = spanEnd,
                totalLength = length,
                connectionMatrix = connectionMatrix,
                allowTailPred = isFinal && tailPredActive,
                posClassTable = posClassTable,
                originalInput = originalInput,
                lexicalEdgeScorer = lexicalEdgeScorer,
                useLex = useLex,
                leftAnchorRightId = leftAnchorRightId,
                leftAnchorLastLex = leftAnchorLastLex,
                rightAnchorLeftId = rightAnchorLeftId,
                rightAnchorFirstLex = rightAnchorFirstLex,
            )
            if (spanRes.candidates.isEmpty()) return null
            chunks.add(spanRes.candidates)
            chunkFirstLexIds.add(spanRes.firstLexIds)
            chunkLastLexIds.add(spanRes.lastLexIds)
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
            val prevLastLex = chunkLastLexIds[t]
            val nextFirstLex = chunkFirstLexIds[t + 1]
            val table = IntArray(prev.size * next.size)
            for (i in prev.indices) {
                val rid = prev[i].rightId.toInt()
                val pLex = prevLastLex[i]
                val rowOffset = i * next.size
                for (j in next.indices) {
                    val connC = connectionMatrix.cost(rid, next[j].leftId.toInt())
                    val lexC = if (useLex && pLex >= 0 && nextFirstLex[j] >= 0) {
                        lexicalEdgeScorer.edgeCost(pLex, nextFirstLex[j])
                    } else {
                        0
                    }
                    table[rowOffset + j] = connC + lexC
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
     * Groups the Viterbi Top-1 path nodes into `2..6` coarse spans (length-adaptive via
     * [maxChunksForLength]) preferring particle and punctuation boundaries (`は`, `が`, `を`,
     * `に`, `で`, `の`, `と`, `て`, `まで`, `ので`, `、`, `。`, `・`, ...) so re-segmentations inside
     * a phrase stay enclosed inside a single chunk span while long sentences decompose cleanly.
     */
    internal fun computeChunkBoundaries(topPathNodes: List<Node>, length: Int): List<Int> {
        val maxChunks = maxChunksForLength(length)
        val maxChunkLen = maxOf(4, minOf(10, (length + maxChunks - 1) / maxChunks))
        val cuts = ArrayList<Int>(maxChunks + 4)
        cuts.add(0)

        var currentStart = 0
        for (i in topPathNodes.indices) {
            val node = topPathNodes[i]
            val endPos = (node.sPos + node.len.toInt()).coerceAtMost(length)
            if (endPos <= currentStart) continue
            val spanLen = endPos - currentStart
            val remaining = length - endPos
            val isPunct = node.len.toInt() == 1 && node.tango in BOUNDARY_PUNCTUATION
            if (isPunct && cuts.size > 1 && spanLen == 1 && remaining >= 2) {
                // Attach trailing punctuation to the preceding clause instead of starting a new chunk with `。`/`、`.
                cuts[cuts.lastIndex] = endPos
                currentStart = endPos
                continue
            }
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

        // If splitting created > maxChunks spans, merge the shortest adjacent pair iteratively.
        while (cuts.size - 1 > maxChunks) {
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

    private class ChunkCandidateWithLex(
        val candidate: ChunkCandidate,
        val firstLexId: Int,
        val lastLexId: Int,
    )

    private class SpanExtractionResult(
        val candidates: List<ChunkCandidate>,
        val firstLexIds: IntArray,
        val lastLexIds: IntArray,
    )

    /**
     * Runs a fast local forward-DP + backward A* strictly inside `[spanStart, spanEnd]` to extract
     * up to `6..8` distinct-surface sub-paths (including multi-node re-segmentations, lexical
     * co-occurrence edge costs, and tail predictions on the final span).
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
        lexicalEdgeScorer: LexicalEdgeScorer = LexicalEdgeScorer.NO_OP,
        useLex: Boolean = false,
        leftAnchorRightId: Int = 0,
        leftAnchorLastLex: Int = -1,
        rightAnchorLeftId: Int = 0,
        rightAnchorFirstLex: Int = -1,
    ): SpanExtractionResult {
        val spanLen = spanEnd - spanStart
        if (spanLen <= 0) return SpanExtractionResult(emptyList(), IntArray(0), IntArray(0))

        // 1. Collect valid nodes strictly within [spanStart, spanEnd] and compute local forward DP.
        val localNodesByRelEnd = arrayOfNulls<ArrayList<Node>>(spanLen + 1)
        val localF = HashMap<Node, Int>(32)
        val localLexId = if (useLex) HashMap<Node, Int>(32) else null
        val localLastLex = if (useLex) HashMap<Node, Int>(32) else null
        val localIsBridge = if (useLex) HashMap<Node, Boolean>(32) else null

        for (relEnd in 1..spanLen) {
            val absEnd = spanStart + relEnd
            val bucket = graph[absEnd] ?: continue
            val validList = ArrayList<Node>(bucket.size)
            for (node in bucket) {
                if (node.tango == "BOS" || node.tango == "EOS") continue
                if (node.sPos < spanStart) continue
                val isTail = (node.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
                if (isTail && !allowTailPred) continue

                val currLex = if (useLex) lexicalEdgeScorer.lookupId(node.tango) else -1
                val isBridge = useLex && currLex < 0 && lexicalEdgeScorer.isBridgeToken(node.tango)
                val relStart = node.sPos - spanStart
                var bestPrevLastLex = -1
                val fCost = if (relStart == 0) {
                    val leftAdd = if (leftAnchorRightId >= 0) {
                        connectionMatrix.cost(leftAnchorRightId, node.l.toInt()) +
                            if (useLex && leftAnchorLastLex >= 0 && currLex >= 0) {
                                lexicalEdgeScorer.edgeCost(leftAnchorLastLex, currLex)
                            } else {
                                0
                            }
                    } else {
                        0
                    }
                    bestPrevLastLex = if (useLex && spanStart > 0) leftAnchorLastLex else -1
                    leftAdd + node.adjustedScore
                } else {
                    val prevs = localNodesByRelEnd[relStart] ?: continue
                    var best = Int.MAX_VALUE
                    for (prev in prevs) {
                        val pf = localF[prev] ?: continue
                        val prevLastLex = if (useLex) (localLastLex!![prev] ?: -1) else -1
                        val lexC = if (useLex && prevLastLex >= 0 && currLex >= 0) {
                            lexicalEdgeScorer.edgeCost(prevLastLex, currLex)
                        } else {
                            0
                        }
                        val c = pf + connectionMatrix.pathEdgeCost(prev, node, graph) { posClassTable } + lexC + node.adjustedScore
                        if (c < best) {
                            best = c
                            bestPrevLastLex = prevLastLex
                        }
                    }
                    if (best == Int.MAX_VALUE) continue
                    best
                }
                localF[node] = fCost
                if (useLex) {
                    localLexId!![node] = currLex
                    localIsBridge!![node] = isBridge
                    localLastLex!![node] = if (currLex >= 0) currLex else if (isBridge) bestPrevLastLex else -1
                }
                validList.add(node)
            }
            if (validList.isNotEmpty()) {
                localNodesByRelEnd[relEnd] = validList
            }
        }

        val endNodes = localNodesByRelEnd[spanLen]
            ?: return SpanExtractionResult(emptyList(), IntArray(0), IntArray(0))
        val isFinalSpan = (spanEnd == totalLength)

        // 2. Local backward A* from `spanEnd` back to `spanStart`.
        val pq = PriorityQueue<LocalState>()
        var seq = 0
        for (endNode in endNodes) {
            val f = localF[endNode] ?: continue
            val endLastLex = if (useLex) (localLastLex!![endNode] ?: -1) else -1
            val rightAdd = if (rightAnchorLeftId >= 0) {
                connectionMatrix.cost(endNode.r.toInt(), rightAnchorLeftId) +
                    if (useLex && endLastLex >= 0 && rightAnchorFirstLex >= 0) {
                        lexicalEdgeScorer.edgeCost(endLastLex, rightAnchorFirstLex)
                    } else {
                        0
                    }
            } else {
                0
            }
            pq.add(LocalState(node = endNode, f = f, g = rightAdd, next = null, seq = seq++))
        }

        val targetLimit = if (allowTailPred) MAX_CANDIDATES_FINAL_TAIL_CHUNK else MAX_CANDIDATES_PER_CHUNK
        val rawNonPred = ArrayList<ChunkCandidateWithLex>(targetLimit * 2)
        val rawTailPred = ArrayList<ChunkCandidateWithLex>(targetLimit * 2)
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
                val candWithLex = buildChunkCandidate(
                    graph = graph,
                    posClassTable = posClassTable,
                    head = cur,
                    connectionMatrix = connectionMatrix,
                    lexicalEdgeScorer = lexicalEdgeScorer,
                    useLex = useLex,
                    localLexId = localLexId,
                    localIsBridge = localIsBridge,
                )
                if (seenSurfaces.add(candWithLex.candidate.surface)) {
                    if (candWithLex.candidate.isTailPred) {
                        rawTailPred.add(candWithLex)
                    } else {
                        rawNonPred.add(candWithLex)
                    }
                }
                val hasDistinctYomiNonPred = rawNonPred.size >= 2 &&
                    rawNonPred.any { it.candidate.yomi != rawNonPred[0].candidate.yomi }
                val done = if (allowTailPred) {
                    rawNonPred.size >= 4 && rawTailPred.size >= 6
                } else {
                    rawNonPred.size >= targetLimit && (hasDistinctYomiNonPred || rawNonPred.size >= targetLimit + 6)
                }
                if (done) break
            } else {
                val relStart = node.sPos - spanStart
                val prevs = localNodesByRelEnd[relStart] ?: continue
                val currLex = if (useLex) (localLexId!![node] ?: -1) else -1
                for (prev in prevs) {
                    val pf = localF[prev] ?: continue
                    val prevLastLex = if (useLex) (localLastLex!![prev] ?: -1) else -1
                    val lexC = if (useLex && prevLastLex >= 0 && currLex >= 0) {
                        lexicalEdgeScorer.edgeCost(prevLastLex, currLex)
                    } else {
                        0
                    }
                    val stepCost = connectionMatrix.pathEdgeCost(prev, node, graph) { posClassTable } + lexC + node.adjustedScore
                    pq.add(LocalState(node = prev, f = pf, g = cur.g + stepCost, next = cur, seq = seq++))
                }
            }
        }

        fun selectDiverse(list: List<ChunkCandidateWithLex>, cap: Int): List<ChunkCandidateWithLex> {
            if (list.size <= cap) return list
            val out = ArrayList<ChunkCandidateWithLex>(cap)
            val seenYomi = HashSet<String>(cap * 2)
            val overflow = ArrayList<ChunkCandidateWithLex>(list.size)
            val directKeep = minOf(2, cap)
            for (i in list.indices) {
                val c = list[i]
                if (out.size < directKeep) {
                    out.add(c)
                    seenYomi.add(c.candidate.yomi)
                } else if (out.size < cap && seenYomi.add(c.candidate.yomi)) {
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

        val selected = if (!allowTailPred) {
            selectDiverse(rawNonPred, targetLimit)
        } else {
            val tailCap = minOf(5, targetLimit - 2)
            val nonPredCap = if (rawTailPred.isNotEmpty()) minOf(3, targetLimit - minOf(tailCap, rawTailPred.size)) else targetLimit
            val merged = ArrayList<ChunkCandidateWithLex>(targetLimit)
            merged.addAll(selectDiverse(rawNonPred, nonPredCap))
            merged.addAll(selectDiverse(rawTailPred, targetLimit - merged.size))
            if (merged.size < targetLimit) {
                val existing = merged.mapTo(HashSet()) { it.candidate.surface }
                for (c in rawNonPred) {
                    if (merged.size >= targetLimit) break
                    if (existing.add(c.candidate.surface)) merged.add(c)
                }
            }
            merged
        }
        return SpanExtractionResult(
            candidates = selected.map { it.candidate },
            firstLexIds = IntArray(selected.size) { selected[it].firstLexId },
            lastLexIds = IntArray(selected.size) { selected[it].lastLexId },
        )
    }

    private fun buildChunkCandidate(
        graph: Map<Int, List<Node>>,
        posClassTable: PosClassTable?,
        head: LocalState,
        connectionMatrix: ConnectionMatrix.CostTable,
        lexicalEdgeScorer: LexicalEdgeScorer,
        useLex: Boolean,
        localLexId: HashMap<Node, Int>?,
        localIsBridge: HashMap<Node, Boolean>?,
    ): ChunkCandidateWithLex {
        val surface = StringBuilder()
        val yomi = StringBuilder()
        var mask = 0
        var sourceMask = 0
        val categories = LinkedHashSet<DictionaryCategory>()
        var internalCost = 0
        var prevNode: Node? = null
        var lastNode = head.node
        var runningLex = -1
        var firstLex = -1
        var seenNonBridge = false
        var cur: LocalState? = head
        while (cur != null) {
            val n = cur.node
            val wLex = if (useLex) (localLexId!![n] ?: -1) else -1
            val wBridge = if (useLex) (localIsBridge!![n] == true) else false
            if (useLex && !seenNonBridge) {
                if (wLex >= 0) {
                    firstLex = wLex
                    seenNonBridge = true
                } else if (!wBridge) {
                    seenNonBridge = true
                }
            }
            if (prevNode != null) {
                internalCost += connectionMatrix.pathEdgeCost(prevNode, n, graph) { posClassTable }
                if (useLex && runningLex >= 0 && wLex >= 0) {
                    internalCost += lexicalEdgeScorer.edgeCost(runningLex, wLex)
                }
            }
            if (useLex) {
                runningLex = if (wLex >= 0) wLex else if (wBridge) runningLex else -1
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
        return ChunkCandidateWithLex(
            candidate = ChunkCandidate(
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
            ),
            firstLexId = firstLex,
            lastLexId = runningLex,
        )
    }
}
