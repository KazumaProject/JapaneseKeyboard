package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.core.domain.extensions.isAllFullWidthNumericSymbol
import com.kazumaproject.core.domain.extensions.isAllHalfWidthNumericSymbol
import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.converter.Other.BOS
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.graph.IncrementalGraphMetadata
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcBoundaryCheckResult
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcBoundaryChecker
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcBoundaryMode
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcSegmenter
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassFlags
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.EmptySystemNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.trace.BoundaryTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.CandidateTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.ForwardDpTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.PenaltyTrace
import timber.log.Timber
import java.util.IdentityHashMap
import java.util.PriorityQueue

/**
 * A conversion can start mid-sentence. For an exact initial particle followed by a
 * written predicate, use the larger excess connection cost instead of adding both.
 * Keep the ordinary cost of each POS and any separate segmentation penalties.
 * Mirrored by initialParticleEdgeCost in converter_native.h.
 */
internal inline fun ConnectionMatrix.CostTable.pathEdgeCost(
    prev: Node,
    curr: Node,
    graph: Map<Int, List<Node>> = emptyMap(),
    posTable: () -> PosClassTable?,
): Int {
    val rid = prev.r.toInt()
    val lid = curr.l.toInt()
    val edge = cost(rid, lid)
    if (prev.sPos != 0 || rid == 0 || curr.len < 2 || prev.l != prev.r || curr.l != curr.r ||
        prev.correctionMask != 0 || curr.correctionMask != 0 ||
        prev.candidateSource != CandidateSource.SYSTEM || curr.candidateSource != CandidateSource.SYSTEM
    ) return edge

    val table = posTable() ?: return edge
    val particle = table.flagsFor(rid)
    if (particle and (PosClassFlags.CASE_PARTICLE or PosClassFlags.BINDING_PARTICLE) == 0L) return edge
    val flags = table.flagsFor(lid)
    // The start of a word is often itself a case particle followed by a
    // dictionary-form verb. That ambiguity is not evidence of a boundary.
    // Reward only adjectival predicates and explicitly topicalized commands.
    val adjective = flags and PosClassFlags.ADJECTIVE != 0L && flags and PosClassFlags.CONJ_BASE != 0L
    val command = particle and PosClassFlags.BINDING_PARTICLE != 0L &&
        flags and PosClassFlags.VERB_INDEPENDENT != 0L && flags and PosClassFlags.CONJ_IMPERATIVE != 0L
    if ((!adjective && !command) ||
        flags and (PosClassFlags.NON_INDEPENDENT or PosClassFlags.ADJECTIVE_SUFFIX) != 0L ||
        NBestCandidateFilter.isPureHiragana(curr.tango)
    ) return edge

    // Do not reward a boundary if the predicate connects at least as
    // naturally directly to BOS as it does to this particle.
    if (edge >= cost(0, lid)) return edge
    // The dictionary form of an adjective can also modify the next word.
    // Without an input boundary here, do not prefer the predicate reading.
    if (adjective && graph.isNotEmpty() &&
        graph[curr.sPos + curr.len + 1]?.firstOrNull()?.mozcNodeType != MozcNodeType.EOS
    ) return edge
    if (command && hasCompetingInitialWord(graph, prev, curr, table)) return edge
    val excess = edge - table.baselineInCostFor(lid).coerceAtLeast(0)
    if (excess <= 0) return edge
    val bosExcess = (cost(0, rid) - table.baselineInCostFor(rid)).coerceAtLeast(0)
    return edge - minOf(excess, bosExcess)
}

// A longer dictionary word can straddle the proposed boundary. Compare
// lexical costs before adding the BOS penalties this discount is meant to
// offset. Only earlier, completed buckets are used, so appending or deleting
// later text cannot change the decision on a reused edge.
private fun hasCompetingInitialWord(
    graph: Map<Int, List<Node>>,
    particle: Node,
    command: Node,
    table: PosClassTable,
): Boolean {
    for (end in command.sPos + 1 until command.sPos + command.len) {
        val nodes = graph[end] ?: continue
        for (node in nodes) {
            if (node.sPos != 0 || node.score > particle.score ||
                node.candidateSource != CandidateSource.SYSTEM || node.correctionMask != 0
            ) continue
            val flags = table.flagsFor(node.l.toInt())
            if (flags and (PosClassFlags.FUNC or PosClassFlags.NON_INDEPENDENT or
                    PosClassFlags.PREFIX or PosClassFlags.NOUN_SUFFIX) == 0L &&
                NBestCandidateFilter.isPureHiragana(node.tango)
            ) return true
        }
    }
    return false
}

class FindPath(
    private val ngramRuleScorerProvider: () -> NgramRuleScorer = { defaultNgramRuleScorer },
    private val systemNgramDictionaryProvider: () -> SystemNgramDictionary = { EmptySystemNgramDictionary },
    private var mozcSegmenterProvider: () -> MozcSegmenter? = { null },
    private var mozcBoundaryModeProvider: () -> MozcBoundaryMode = { MozcBoundaryMode.STRICT },
    private var lexicalEdgeScorerProvider: () -> LexicalEdgeScorer = { LexicalEdgeScorer.NO_OP },
    private var posClassTableProvider: () -> PosClassTable? = { null },
) {

    internal data class ScoredWholeInputCandidate(
        val candidate: Candidate,
        val systemNgramMatched: Boolean = candidate.standaloneUnigramMatched,
    )

    /** Scores BOS -> word -> EOS without enumerating or pruning alternative paths. */
    internal fun scoreWholeInputCandidate(
        input: String,
        candidate: Candidate,
        connectionMatrix: ConnectionMatrix.CostTable,
        bunsetsu: Boolean,
    ): ScoredWholeInputCandidate {
        val node = Node(
            l = requireNotNull(candidate.leftId), r = requireNotNull(candidate.rightId),
            score = candidate.score, f = 0, tango = candidate.string,
            len = input.length.toShort(), yomiUsed = input, sPos = 0,
            dictionaryCategories = candidate.dictionaryCategories,
        )
        if (bunsetsu) mozcSegmenterProvider()?.let {
            applyMozcPrefixSuffixPenaltyToNode(node, input.length, it, null)
        }
        val dictionary = systemNgramDictionaryProvider()
        val standalone = dictionary.matchesStandaloneNode(node, input)
        // NgramRuleScorer contributes zero on both edges: prev=BOS or current=EOS.
        val score = connectionMatrix.cost(0, node.l.toInt()) + node.adjustedScore +
            connectionMatrix.cost(node.r.toInt(), 0)
        return ScoredWholeInputCandidate(
            candidate.copy(score = score, standaloneUnigramMatched = standalone),
            standalone || (bunsetsu && dictionary.matchesSingleNode(node)),
        )
    }

    internal data class ForwardDpCache(
        val inputLength: Int,
        val conversionSignature: Int,
        val connectionMatrixIdentity: Int,
        val beamWidth: Int,
        val nodesBeforePreviousEnd: Map<Int, MutableList<Node>>,
        val lexicalVersionHash: Int = 0,
        val graphId: Long = 0L,
    )

    internal data class PenaltyCache(
        val inputLength: Int,
        val conversionSignature: Int,
        val segmenter: MozcSegmenter,
        val graphId: Long = 0L,
    )

    class SessionState internal constructor() {
        internal var forwardDpCache: ForwardDpCache? = null
        /** 1-step prior DP cache so tail-char replacements (e.g. `て`->`で`, `は`->`ば`->`ぱ`) reuse forward DP. */
        internal var previousForwardDpCache: ForwardDpCache? = null
        internal var penaltyCache: PenaltyCache? = null
        internal val backwardSearchScratch = BackwardSearchScratch()
        internal var performanceProbeEnabled: Boolean = false
        internal var lastPenaltyNs: Long = 0
        internal var lastForwardDpNs: Long = 0
        internal var lastBackwardSearchNs: Long = 0
        internal var lastQueueElementCount: Int = 0
        internal var lastStateRejectionCount: Int = 0
        internal var lastExpansionCacheHitCount: Int = 0
        internal var lastExpansionCacheMissCount: Int = 0
        internal var lastForwardDpReused: Boolean = false
        internal var afterForwardDpForTest: (() -> Unit)? = null

        private var queryCheckpoint: QueryCheckpoint? = null

        private data class QueryCheckpoint(
            val forwardDpCache: ForwardDpCache?,
            val previousForwardDpCache: ForwardDpCache?,
            val penaltyCache: PenaltyCache?,
        )

        internal fun beginQueryTransaction() {
            check(queryCheckpoint == null) { "Path query transaction is already active" }
            queryCheckpoint = QueryCheckpoint(
                forwardDpCache = forwardDpCache,
                previousForwardDpCache = previousForwardDpCache,
                penaltyCache = penaltyCache,
            )
        }

        internal fun commitQueryTransaction() {
            queryCheckpoint = null
        }

        internal fun rollbackQueryTransaction() {
            val checkpoint = queryCheckpoint ?: return
            forwardDpCache = checkpoint.forwardDpCache
            previousForwardDpCache = checkpoint.previousForwardDpCache
            penaltyCache = checkpoint.penaltyCache
            queryCheckpoint = null
            // Queue/path arenas are query-local. They are cleared at the next begin(), while
            // node ids and expansion entries for the committed prefix remain reusable.
            backwardSearchScratch.discardInFlightWork()
        }

        internal fun reset() {
            queryCheckpoint = null
            forwardDpCache = null
            previousForwardDpCache = null
            penaltyCache = null
            backwardSearchScratch.reset()
            lastPenaltyNs = 0
            lastForwardDpNs = 0
            lastBackwardSearchNs = 0
            lastQueueElementCount = 0
            lastStateRejectionCount = 0
            lastExpansionCacheHitCount = 0
            lastExpansionCacheMissCount = 0
            lastForwardDpReused = false
            afterForwardDpForTest = null
        }

        internal fun publishForwardDpCache(updated: ForwardDpCache?) {
            val prior = forwardDpCache
            previousForwardDpCache = when {
                updated == null -> null
                prior != null && updated.inputLength == prior.inputLength + 1 -> prior
                previousForwardDpCache != null && updated.inputLength == previousForwardDpCache!!.inputLength + 1 -> previousForwardDpCache
                else -> null
            }
            forwardDpCache = updated
        }
    }

    @Volatile
    private var forwardDpCache: ForwardDpCache? = null

    fun createSessionState(): SessionState = SessionState()

    internal class PathQueueElement {
        lateinit var node: Node
        var nodeId: Int = -1
        var priorityCost: Int = 0
        var backwardCost: Int = 0
        var next: PathQueueElement? = null
        var outputPathId: Int = 0
        var sourceMask: Int = 0
        var insertionOrder: Long = 0

        fun set(
            node: Node,
            priorityCost: Int,
            backwardCost: Int,
            next: PathQueueElement?,
            outputPathId: Int,
            sourceMask: Int,
            nodeId: Int = -1,
        ): PathQueueElement {
            this.node = node
            this.nodeId = nodeId
            this.priorityCost = priorityCost
            this.backwardCost = backwardCost
            this.next = next
            this.outputPathId = outputPathId
            this.sourceMask = sourceMask
            return this
        }
    }

    /** Canonical persistent character paths make equal output text share one integer id. */
    internal class CharPathArena(private val initialNodeCapacity: Int = 512) {
        private var characters = CharArray(initialNodeCapacity.coerceAtLeast(2))
        private var nextIds = IntArray(characters.size)
        private var lengths = IntArray(characters.size)
        private var containsDigit = BooleanArray(characters.size)
        private var tableIds = IntArray(tableSize(initialNodeCapacity * 2))
        private var nodeCount = 1 // id 0 is the empty path

        fun reset() {
            nodeCount = 1
            tableIds.fill(0)
        }

        fun shrinkIfOversized() {
            nodeCount = 1
            if (characters.size > MAX_RETAINED_ARENA_CAPACITY) {
                val base = initialNodeCapacity.coerceAtLeast(2)
                characters = CharArray(base)
                nextIds = IntArray(base)
                lengths = IntArray(base)
                containsDigit = BooleanArray(base)
                tableIds = IntArray(tableSize(base * 2))
            } else {
                tableIds.fill(0)
            }
        }

        fun prepend(segment: String, suffixId: Int): Int {
            var result = suffixId
            for (index in segment.lastIndex downTo 0) {
                result = intern(segment[index], result)
            }
            return result
        }

        fun prependChar(character: Char, suffixId: Int): Int = intern(character, suffixId)

        fun asString(pathId: Int): String = buildString(lengths[pathId]) {
            var current = pathId
            while (current != 0) {
                append(characters[current])
                current = nextIds[current]
            }
        }

        fun asPositions(pathId: Int): List<Int> {
            val result = ArrayList<Int>(lengths[pathId])
            var current = pathId
            while (current != 0) {
                result.add(characters[current].code)
                current = nextIds[current]
            }
            return result
        }

        fun containsDigit(pathId: Int): Boolean = containsDigit[pathId]

        private fun intern(character: Char, nextId: Int): Int {
            if (nodeCount * 10 >= tableIds.size * 6) growTable()
            var slot = hash(character, nextId) and (tableIds.size - 1)
            while (true) {
                val existingId = tableIds[slot]
                if (existingId == 0) break
                if (characters[existingId] == character && nextIds[existingId] == nextId) {
                    return existingId
                }
                slot = (slot + 1) and (tableIds.size - 1)
            }
            if (nodeCount == characters.size) {
                characters = characters.copyOf(characters.size * 2)
                nextIds = nextIds.copyOf(characters.size)
                lengths = lengths.copyOf(characters.size)
                containsDigit = containsDigit.copyOf(characters.size)
            }
            val newId = nodeCount++
            characters[newId] = character
            nextIds[newId] = nextId
            lengths[newId] = lengths[nextId] + 1
            containsDigit[newId] = character.isDigit() || containsDigit[nextId]
            tableIds[slot] = newId
            return newId
        }

        private fun growTable() {
            tableIds = IntArray(tableIds.size * 2)
            for (id in 1 until nodeCount) {
                var slot = hash(characters[id], nextIds[id]) and (tableIds.size - 1)
                while (tableIds[slot] != 0) slot = (slot + 1) and (tableIds.size - 1)
                tableIds[slot] = id
            }
        }

        private companion object {
            const val MAX_RETAINED_ARENA_CAPACITY = 4_096

            fun tableSize(requested: Int): Int {
                var result = 1
                while (result < requested.coerceAtLeast(16)) result = result shl 1
                return result
            }

            fun hash(character: Char, nextId: Int): Int {
                var result = 31 * character.code + nextId
                result = result xor (result ushr 16)
                result *= -2048144789
                return result xor (result ushr 13)
            }
        }
    }

    internal class PathPriorityQueue(private val initialCapacity: Int = 256) {
        private var elements = arrayOfNulls<PathQueueElement>(initialCapacity.coerceAtLeast(1))
        private var nextInsertionOrder = 0L
        var size: Int = 0
            private set

        fun isNotEmpty(): Boolean = size != 0

        fun clear() {
            for (index in 0 until size) elements[index] = null
            size = 0
            nextInsertionOrder = 0L
        }

        fun shrinkIfOversized() {
            if (elements.size > MAX_RETAINED_QUEUE_CAPACITY) {
                elements = arrayOfNulls(initialCapacity.coerceAtLeast(1))
                size = 0
                nextInsertionOrder = 0L
            } else {
                clear()
            }
        }

        fun add(element: PathQueueElement) {
            element.insertionOrder = nextInsertionOrder++
            if (size == elements.size) elements = elements.copyOf(elements.size * 2)
            var index = size++
            while (index > 0) {
                val parentIndex = (index - 1) ushr 1
                val parent = checkNotNull(elements[parentIndex])
                if (compare(element, parent) >= 0) break
                elements[index] = parent
                index = parentIndex
            }
            elements[index] = element
        }

        fun poll(): PathQueueElement? {
            if (size == 0) return null
            val result = elements[0]
            val lastIndex = --size
            val last = elements[lastIndex]
            elements[lastIndex] = null
            if (lastIndex != 0) {
                var index = 0
                val half = size ushr 1
                while (index < half) {
                    var childIndex = (index shl 1) + 1
                    var child = checkNotNull(elements[childIndex])
                    val rightIndex = childIndex + 1
                    if (rightIndex < size) {
                        val right = checkNotNull(elements[rightIndex])
                        if (compare(right, child) < 0) {
                            childIndex = rightIndex
                            child = right
                        }
                    }
                    if (compare(checkNotNull(last), child) <= 0) break
                    elements[index] = child
                    index = childIndex
                }
                elements[index] = last
            }
            return result
        }

        private fun compare(first: PathQueueElement, second: PathQueueElement): Int {
            var comparison = first.priorityCost.compareTo(second.priorityCost)
            if (comparison == 0) comparison = first.node.sPos.compareTo(second.node.sPos)
            if (comparison == 0) comparison = first.node.len.compareTo(second.node.len)
            if (comparison == 0 && first.node !== second.node) {
                comparison = tiedNodeOrder.compare(first.node, second.node)
            }
            // Paths through the same node can have different suffixes. Keep their enqueue order.
            if (comparison == 0) comparison = first.insertionOrder.compareTo(second.insertionOrder)
            return comparison
        }

        private companion object {
            const val MAX_RETAINED_QUEUE_CAPACITY = 4_096
        }
    }

    /**
     * Reusable working memory for one conversion session's K-best backward search.
     *
     * The old implementation recreated one queue element, output-path object, state-key object,
     * hash-map entry and priority-queue backing array for practically every explored lattice edge
     * on every key press.  None of those objects escape the query.  A Mozc-style session can own
     * this arena and reuse it after the previous query has completed, while the legacy path still
     * gets an isolated one-shot arena.
     */
    internal class BackwardSearchScratch {
        val queue = PathPriorityQueue()
        val nodeIds = IdentityHashMap<Node, Int>()
        val splitNodeIds = IdentityHashMap<Node, Int>()
        private val splitNodeIdByKey = HashMap<SplitNodeSemanticKey, Int>()
        val bestBackwardCostByState = StateCostTable()
        val bestSplitCostsByState = KBestStateCostTable(MAX_BUNSETSU_SPLIT_PATTERNS)
        val expansionCache = ExpansionCache()
        val charPathArena = CharPathArena()
        val filterState = NBestCandidateFilter.FilterState()

        private val queueElementPool = ArrayList<PathQueueElement>()
        private var queueElementCount = 0
        var requiredSuffixNodeCount: Int = 0
            private set
        var stateRejectionCount: Int = 0
            private set
        var expansionCacheHitCount: Int = 0
        var expansionCacheMissCount: Int = 0

        fun begin(
            graph: MutableMap<Int, MutableList<Node>>,
            preserveNodeIds: Boolean,
            connectionMatrix: ConnectionMatrix.CostTable,
            ngramRuleScorer: NgramRuleScorer,
            mozcSegmenter: MozcSegmenter?,
            boundaryMode: MozcBoundaryMode?,
        ) {
            queue.clear()
            bestBackwardCostByState.clear()
            bestSplitCostsByState.clear()
            charPathArena.reset()
            queueElementCount = 0
            stateRejectionCount = 0
            expansionCacheHitCount = 0
            expansionCacheMissCount = 0
            if (!preserveNodeIds) {
                nodeIds.clear()
                expansionCache.reset()
                queueElementPool.clear()
            } else {
                // Expansion keys include the predecessor-list identity. A one-character append
                // replaces the restored frontier list, while older pruned lists retain their
                // identity, so only the changed frontier and new suffix miss the cache.
                expansionCache.prepareForIncrementalQuery()
            }
            expansionCache.configure(
                connectionMatrix = connectionMatrix,
                ngramRuleScorer = ngramRuleScorer,
                mozcSegmenter = mozcSegmenter,
                boundaryMode = boundaryMode,
            )
            requiredSuffixNodeCount = ngramRuleScorer.requiredSuffixNodeCount
            if (!nodeIds.containsKey(BOS)) nodeIds[BOS] = nodeIds.size
            graph.values.forEach { nodes ->
                nodes.forEach { node ->
                    if (!nodeIds.containsKey(node)) nodeIds[node] = nodeIds.size
                }
            }
        }

        fun reset() {
            queue.shrinkIfOversized()
            nodeIds.clear()
            splitNodeIds.clear()
            splitNodeIdByKey.clear()
            bestBackwardCostByState.shrinkIfOversized()
            bestSplitCostsByState.shrinkIfOversized()
            expansionCache.reset(shrink = true)
            queueElementPool.clear()
            queueElementPool.trimToSize()
            charPathArena.shrinkIfOversized()
            filterState.shrinkIfOversized()
            queueElementCount = 0
            stateRejectionCount = 0
            expansionCacheHitCount = 0
            expansionCacheMissCount = 0
        }

        fun discardInFlightWork() {
            queue.clear()
            bestBackwardCostByState.clear()
            bestSplitCostsByState.clear()
            charPathArena.reset()
            filterState.reset()
            queueElementCount = 0
            stateRejectionCount = 0
            expansionCacheHitCount = 0
            expansionCacheMissCount = 0
        }

        fun queueElementCount(): Int = queueElementCount

        fun recordStateRejection() {
            stateRejectionCount++
        }

        fun queueElement(
            node: Node,
            priorityCost: Int,
            backwardCost: Int,
            next: PathQueueElement?,
            outputPathId: Int,
            sourceMask: Int,
            nodeId: Int = nodeIds[node] ?: -1,
        ): PathQueueElement {
            val element = if (queueElementCount < queueElementPool.size) {
                queueElementPool[queueElementCount]
            } else {
                PathQueueElement().also(queueElementPool::add)
            }
            queueElementCount++
            return element.set(node, priorityCost, backwardCost, next, outputPathId, sourceMask, nodeId)
        }

        fun prependOutput(segment: String, suffixId: Int): Int =
            charPathArena.prepend(segment, suffixId)

        fun outputString(pathId: Int): String = charPathArena.asString(pathId)

        fun outputContainsDigit(pathId: Int): Boolean = charPathArena.containsDigit(pathId)

        fun prependSplitPosition(position: Int, suffixId: Int): Int =
            charPathArena.prependChar(position.toChar(), suffixId)

        fun splitPositions(pathId: Int): List<Int> = charPathArena.asPositions(pathId)

        fun prepareSplitNodeIds(
            graph: MutableMap<Int, MutableList<Node>>,
            ngramRuleScorer: NgramRuleScorer,
        ) {
            splitNodeIds.clear()
            splitNodeIdByKey.clear()
            fun register(node: Node) {
                val firstYomi = node.yomiUsed.firstOrNull()
                val key = SplitNodeSemanticKey(
                    startPosition = node.sPos,
                    leftId = node.l,
                    adjustedScore = node.adjustedScore,
                    forwardCost = node.f,
                    mozcNodeType = node.mozcNodeType.ordinal,
                    ngramWordClass = ngramRuleScorer.wordClass(node),
                    ngramLeftIdClass = ngramRuleScorer.leftIdClass(node),
                    ngramRightIdClass = ngramRuleScorer.rightIdClass(node),
                    startsWithAsciiAlphabet = firstYomi != null &&
                        (firstYomi in 'a'..'z' || firstYomi in 'A'..'Z'),
                )
                splitNodeIds[node] = splitNodeIdByKey.getOrPut(key) { splitNodeIdByKey.size }
            }
            register(BOS)
            graph.values.forEach { nodes -> nodes.forEach(::register) }
        }
    }

    internal data class SplitNodeSemanticKey(
        val startPosition: Int,
        val leftId: Short,
        val adjustedScore: Int,
        val forwardCost: Int,
        val mozcNodeType: Int,
        val ngramWordClass: Int,
        val ngramLeftIdClass: Int,
        val ngramRightIdClass: Int,
        val startsWithAsciiAlphabet: Boolean,
    )

    internal class ExpansionList(
        val previousNodes: Array<Node?>,
        val localCosts: IntArray,
        val size: Int,
        val previousNodeIds: IntArray = IntArray(size) { -1 },
    )

    /**
     * Memoizes the immutable part of a backward expansion.  For an appended input, most lattice
     * nodes and their following 3-node n-gram context are identical to the previous key press.
     * Boundary validation, matrix lookup and n-gram scoring for those states therefore need to be
     * performed only once per session.
     */
    internal class ExpansionCache(private val initialCapacity: Int = 256) {
        private var currentNode = IntArray(tableSize(initialCapacity))
        private var nextNode1 = IntArray(currentNode.size)
        private var nextNode2 = IntArray(currentNode.size)
        private var nextNode3 = IntArray(currentNode.size)
        private var adjustedScore = IntArray(currentNode.size)
        private var predecessorLists = arrayOfNulls<List<Node>>(currentNode.size)
        private var values = arrayOfNulls<ExpansionList>(currentNode.size)
        private var stamps = IntArray(currentNode.size)
        private var generation = 1
        private var entryCount = 0
        private var configured = false
        private var configuredConnectionMatrix: ConnectionMatrix.CostTable? = null
        private var configuredNgramRuleScorer: NgramRuleScorer? = null
        private var configuredMozcSegmenter: MozcSegmenter? = null
        private var configuredBoundaryMode: MozcBoundaryMode? = null

        fun configure(
            connectionMatrix: ConnectionMatrix.CostTable,
            ngramRuleScorer: NgramRuleScorer,
            mozcSegmenter: MozcSegmenter?,
            boundaryMode: MozcBoundaryMode?,
        ) {
            if (
                !configured ||
                configuredConnectionMatrix !== connectionMatrix ||
                configuredNgramRuleScorer !== ngramRuleScorer ||
                configuredMozcSegmenter !== mozcSegmenter ||
                configuredBoundaryMode != boundaryMode
            ) {
                reset()
                configured = true
                configuredConnectionMatrix = connectionMatrix
                configuredNgramRuleScorer = ngramRuleScorer
                configuredMozcSegmenter = mozcSegmenter
                configuredBoundaryMode = boundaryMode
            }
        }

        fun clear() {
            entryCount = 0
            generation++
            if (generation == 0) {
                stamps.fill(0)
                generation = 1
            }
        }

        fun reset(shrink: Boolean = false) {
            if (shrink && stamps.size > MAX_RETAINED_TABLE_CAPACITY) {
                val base = tableSize(initialCapacity)
                currentNode = IntArray(base)
                nextNode1 = IntArray(base)
                nextNode2 = IntArray(base)
                nextNode3 = IntArray(base)
                adjustedScore = IntArray(base)
                predecessorLists = arrayOfNulls(base)
                values = arrayOfNulls(base)
                stamps = IntArray(base)
                generation = 1
                entryCount = 0
            } else {
                clear()
                predecessorLists.fill(null)
                values.fill(null)
            }
            configured = false
            configuredConnectionMatrix = null
            configuredNgramRuleScorer = null
            configuredMozcSegmenter = null
            configuredBoundaryMode = null
        }

        fun prepareForIncrementalQuery() {
            if (entryCount < MAX_RETAINED_ENTRY_COUNT) return
            if (stamps.size > MAX_RETAINED_TABLE_CAPACITY) {
                val base = tableSize(initialCapacity)
                currentNode = IntArray(base)
                nextNode1 = IntArray(base)
                nextNode2 = IntArray(base)
                nextNode3 = IntArray(base)
                adjustedScore = IntArray(base)
                predecessorLists = arrayOfNulls(base)
                values = arrayOfNulls(base)
                stamps = IntArray(base)
                generation = 1
                entryCount = 0
            } else {
                clear()
                predecessorLists.fill(null)
                values.fill(null)
            }
        }

        fun get(
            currentNode: Int,
            nextNode1: Int,
            nextNode2: Int,
            nextNode3: Int,
            adjustedScore: Int,
            predecessorList: List<Node>,
        ): ExpansionList? {
            var slot = hash(
                currentNode,
                nextNode1,
                nextNode2,
                nextNode3,
                adjustedScore,
                predecessorList,
            ) and (stamps.size - 1)
            while (stamps[slot] == generation) {
                if (
                    this.currentNode[slot] == currentNode &&
                    this.nextNode1[slot] == nextNode1 &&
                    this.nextNode2[slot] == nextNode2 &&
                    this.nextNode3[slot] == nextNode3 &&
                    this.adjustedScore[slot] == adjustedScore &&
                    this.predecessorLists[slot] === predecessorList
                ) return values[slot]
                slot = (slot + 1) and (stamps.size - 1)
            }
            return null
        }

        fun put(
            currentNode: Int,
            nextNode1: Int,
            nextNode2: Int,
            nextNode3: Int,
            adjustedScore: Int,
            predecessorList: List<Node>,
            value: ExpansionList,
        ) {
            if ((entryCount + 1) * 10 >= stamps.size * 6) grow()
            var slot = hash(
                currentNode,
                nextNode1,
                nextNode2,
                nextNode3,
                adjustedScore,
                predecessorList,
            ) and (stamps.size - 1)
            while (stamps[slot] == generation) {
                if (
                    this.currentNode[slot] == currentNode &&
                    this.nextNode1[slot] == nextNode1 &&
                    this.nextNode2[slot] == nextNode2 &&
                    this.nextNode3[slot] == nextNode3 &&
                    this.adjustedScore[slot] == adjustedScore &&
                    this.predecessorLists[slot] === predecessorList
                ) {
                    values[slot] = value
                    return
                }
                slot = (slot + 1) and (stamps.size - 1)
            }
            stamps[slot] = generation
            this.currentNode[slot] = currentNode
            this.nextNode1[slot] = nextNode1
            this.nextNode2[slot] = nextNode2
            this.nextNode3[slot] = nextNode3
            this.adjustedScore[slot] = adjustedScore
            this.predecessorLists[slot] = predecessorList
            values[slot] = value
            entryCount++
        }

        private fun grow() {
            val oldCurrentNode = currentNode
            val oldNextNode1 = nextNode1
            val oldNextNode2 = nextNode2
            val oldNextNode3 = nextNode3
            val oldAdjustedScore = adjustedScore
            val oldPredecessorLists = predecessorLists
            val oldValues = values
            val oldStamps = stamps
            val oldGeneration = generation

            currentNode = IntArray(oldCurrentNode.size * 2)
            nextNode1 = IntArray(currentNode.size)
            nextNode2 = IntArray(currentNode.size)
            nextNode3 = IntArray(currentNode.size)
            adjustedScore = IntArray(currentNode.size)
            predecessorLists = arrayOfNulls(currentNode.size)
            values = arrayOfNulls(currentNode.size)
            stamps = IntArray(currentNode.size)
            generation = 1
            entryCount = 0
            oldStamps.indices.forEach { slot ->
                if (oldStamps[slot] == oldGeneration) {
                    put(
                        currentNode = oldCurrentNode[slot],
                        nextNode1 = oldNextNode1[slot],
                        nextNode2 = oldNextNode2[slot],
                        nextNode3 = oldNextNode3[slot],
                        adjustedScore = oldAdjustedScore[slot],
                        predecessorList = checkNotNull(oldPredecessorLists[slot]),
                        value = checkNotNull(oldValues[slot]),
                    )
                }
            }
        }

        private companion object {
            fun tableSize(requested: Int): Int {
                var result = 1
                while (result < requested.coerceAtLeast(16)) result = result shl 1
                return result
            }

            fun hash(
                currentNode: Int,
                nextNode1: Int,
                nextNode2: Int,
                nextNode3: Int,
                adjustedScore: Int,
                predecessorList: List<Node>,
            ): Int {
                var result = currentNode
                result = 31 * result + nextNode1
                result = 31 * result + nextNode2
                result = 31 * result + nextNode3
                result = 31 * result + adjustedScore
                result = 31 * result + System.identityHashCode(predecessorList)
                return result xor (result ushr 16)
            }

            const val MAX_RETAINED_ENTRY_COUNT = 8_192
            const val MAX_RETAINED_TABLE_CAPACITY = 4_096
        }
    }

    /** Open-addressed state table; clearing it retains capacity and allocates no entry objects. */
    internal class StateCostTable(private val initialCapacity: Int = 256) {
        private var nodeIdentity = IntArray(tableSize(initialCapacity))
        private var nextIdentity1 = IntArray(nodeIdentity.size)
        private var nextIdentity2 = IntArray(nodeIdentity.size)
        private var nextIdentity3 = IntArray(nodeIdentity.size)
        private var outputPathId = IntArray(nodeIdentity.size)
        private var sourceMask = IntArray(nodeIdentity.size)
        private var costs = IntArray(nodeIdentity.size)
        private var stamps = IntArray(nodeIdentity.size)
        private var generation = 1
        private var entryCount = 0

        fun clear() {
            entryCount = 0
            generation++
            if (generation == 0) {
                stamps.fill(0)
                generation = 1
            }
        }

        fun shrinkIfOversized() {
            if (stamps.size > MAX_RETAINED_STATE_TABLE_CAPACITY) {
                val base = tableSize(initialCapacity)
                nodeIdentity = IntArray(base)
                nextIdentity1 = IntArray(base)
                nextIdentity2 = IntArray(base)
                nextIdentity3 = IntArray(base)
                outputPathId = IntArray(base)
                sourceMask = IntArray(base)
                costs = IntArray(base)
                stamps = IntArray(base)
                generation = 1
                entryCount = 0
            } else {
                clear()
            }
        }

        fun putIfLower(
            nodeIdentity: Int,
            nextIdentity1: Int,
            nextIdentity2: Int,
            nextIdentity3: Int,
            outputPathId: Int,
            sourceMask: Int,
            cost: Int,
        ): Boolean {
            if ((entryCount + 1) * 10 >= stamps.size * 6) grow()
            var slot = hash(
                nodeIdentity,
                nextIdentity1,
                nextIdentity2,
                nextIdentity3,
                outputPathId,
                sourceMask,
            ) and (stamps.size - 1)
            while (stamps[slot] == generation) {
                if (
                    this.nodeIdentity[slot] == nodeIdentity &&
                    this.nextIdentity1[slot] == nextIdentity1 &&
                    this.nextIdentity2[slot] == nextIdentity2 &&
                    this.nextIdentity3[slot] == nextIdentity3 &&
                    this.sourceMask[slot] == sourceMask &&
                    this.outputPathId[slot] == outputPathId
                ) {
                    if (cost >= costs[slot]) return false
                    costs[slot] = cost
                    return true
                }
                slot = (slot + 1) and (stamps.size - 1)
            }
            stamps[slot] = generation
            this.nodeIdentity[slot] = nodeIdentity
            this.nextIdentity1[slot] = nextIdentity1
            this.nextIdentity2[slot] = nextIdentity2
            this.nextIdentity3[slot] = nextIdentity3
            this.outputPathId[slot] = outputPathId
            this.sourceMask[slot] = sourceMask
            costs[slot] = cost
            entryCount++
            return true
        }

        fun containsExactCost(
            nodeIdentity: Int,
            nextIdentity1: Int,
            nextIdentity2: Int,
            nextIdentity3: Int,
            outputPathId: Int,
            sourceMask: Int,
            cost: Int,
        ): Boolean {
            var slot = hash(
                nodeIdentity,
                nextIdentity1,
                nextIdentity2,
                nextIdentity3,
                outputPathId,
                sourceMask,
            ) and (stamps.size - 1)
            while (stamps[slot] == generation) {
                if (
                    this.nodeIdentity[slot] == nodeIdentity &&
                    this.nextIdentity1[slot] == nextIdentity1 &&
                    this.nextIdentity2[slot] == nextIdentity2 &&
                    this.nextIdentity3[slot] == nextIdentity3 &&
                    this.sourceMask[slot] == sourceMask &&
                    this.outputPathId[slot] == outputPathId
                ) return costs[slot] == cost
                slot = (slot + 1) and (stamps.size - 1)
            }
            return false
        }

        private fun grow() {
            val oldNodeIdentity = nodeIdentity
            val oldNextIdentity1 = nextIdentity1
            val oldNextIdentity2 = nextIdentity2
            val oldNextIdentity3 = nextIdentity3
            val oldOutputPathId = outputPathId
            val oldSourceMask = sourceMask
            val oldCosts = costs
            val oldStamps = stamps
            val oldGeneration = generation

            nodeIdentity = IntArray(oldNodeIdentity.size * 2)
            nextIdentity1 = IntArray(nodeIdentity.size)
            nextIdentity2 = IntArray(nodeIdentity.size)
            nextIdentity3 = IntArray(nodeIdentity.size)
            outputPathId = IntArray(nodeIdentity.size)
            sourceMask = IntArray(nodeIdentity.size)
            costs = IntArray(nodeIdentity.size)
            stamps = IntArray(nodeIdentity.size)
            generation = 1
            entryCount = 0
            oldStamps.indices.forEach { slot ->
                if (oldStamps[slot] == oldGeneration) {
                    putIfLower(
                        nodeIdentity = oldNodeIdentity[slot],
                        nextIdentity1 = oldNextIdentity1[slot],
                        nextIdentity2 = oldNextIdentity2[slot],
                        nextIdentity3 = oldNextIdentity3[slot],
                        outputPathId = oldOutputPathId[slot],
                        sourceMask = oldSourceMask[slot],
                        cost = oldCosts[slot],
                    )
                }
            }
        }

        private companion object {
            const val MAX_RETAINED_STATE_TABLE_CAPACITY = 4_096

            fun tableSize(requested: Int): Int {
                var result = 1
                while (result < requested.coerceAtLeast(16)) result = result shl 1
                return result
            }

            fun hash(
                nodeIdentity: Int,
                nextIdentity1: Int,
                nextIdentity2: Int,
                nextIdentity3: Int,
                outputPathId: Int,
                sourceMask: Int,
            ): Int {
                var result = nodeIdentity
                result = 31 * result + nextIdentity1
                result = 31 * result + nextIdentity2
                result = 31 * result + nextIdentity3
                result = 31 * result + outputPathId
                result = 31 * result + sourceMask
                return result xor (result ushr 16)
            }
        }
    }

    /** Primitive open-addressed table retaining the exact K best suffixes per lattice context. */
    internal class KBestStateCostTable(
        private val k: Int,
        private val initialCapacity: Int = 256,
    ) {
        private var nodeIdentity = IntArray(tableSize(initialCapacity))
        private var nextIdentity1 = IntArray(nodeIdentity.size)
        private var nextIdentity2 = IntArray(nodeIdentity.size)
        private var nextIdentity3 = IntArray(nodeIdentity.size)
        private var pathIds = IntArray(nodeIdentity.size * k)
        private var costs = IntArray(nodeIdentity.size * k)
        private var counts = ByteArray(nodeIdentity.size)
        private var stamps = IntArray(nodeIdentity.size)
        private var generation = 1
        private var entryCount = 0

        fun clear() {
            entryCount = 0
            generation++
            if (generation == 0) {
                stamps.fill(0)
                generation = 1
            }
        }

        fun shrinkIfOversized() {
            if (stamps.size > MAX_RETAINED_STATE_TABLE_CAPACITY) {
                val base = tableSize(initialCapacity)
                nodeIdentity = IntArray(base)
                nextIdentity1 = IntArray(base)
                nextIdentity2 = IntArray(base)
                nextIdentity3 = IntArray(base)
                pathIds = IntArray(base * k)
                costs = IntArray(base * k)
                counts = ByteArray(base)
                stamps = IntArray(base)
                generation = 1
                entryCount = 0
            } else {
                clear()
            }
        }

        fun putIfAmongLowest(
            nodeIdentity: Int,
            nextIdentity1: Int,
            nextIdentity2: Int,
            nextIdentity3: Int,
            pathId: Int,
            cost: Int,
        ): Boolean {
            if ((entryCount + 1) * 10 >= stamps.size * 6) grow()
            val slot = findSlot(nodeIdentity, nextIdentity1, nextIdentity2, nextIdentity3)
            if (stamps[slot] != generation) {
                stamps[slot] = generation
                this.nodeIdentity[slot] = nodeIdentity
                this.nextIdentity1[slot] = nextIdentity1
                this.nextIdentity2[slot] = nextIdentity2
                this.nextIdentity3[slot] = nextIdentity3
                counts[slot] = 1
                pathIds[slot * k] = pathId
                costs[slot * k] = cost
                entryCount++
                return true
            }

            val base = slot * k
            val count = counts[slot].toInt()
            for (index in 0 until count) {
                if (pathIds[base + index] == pathId) {
                    if (cost >= costs[base + index]) return false
                    costs[base + index] = cost
                    return true
                }
            }
            if (count < k) {
                pathIds[base + count] = pathId
                costs[base + count] = cost
                counts[slot] = (count + 1).toByte()
                return true
            }
            var worstIndex = 0
            for (index in 1 until k) {
                if (costs[base + index] > costs[base + worstIndex]) worstIndex = index
            }
            if (cost >= costs[base + worstIndex]) return false
            pathIds[base + worstIndex] = pathId
            costs[base + worstIndex] = cost
            return true
        }

        fun contains(
            nodeIdentity: Int,
            nextIdentity1: Int,
            nextIdentity2: Int,
            nextIdentity3: Int,
            pathId: Int,
            cost: Int,
        ): Boolean {
            val slot = findSlot(nodeIdentity, nextIdentity1, nextIdentity2, nextIdentity3)
            if (stamps[slot] != generation) return false
            val base = slot * k
            for (index in 0 until counts[slot].toInt()) {
                if (pathIds[base + index] == pathId && costs[base + index] == cost) return true
            }
            return false
        }

        private fun findSlot(
            nodeIdentity: Int,
            nextIdentity1: Int,
            nextIdentity2: Int,
            nextIdentity3: Int,
        ): Int {
            var slot = hash(
                nodeIdentity,
                nextIdentity1,
                nextIdentity2,
                nextIdentity3,
            ) and (stamps.size - 1)
            while (stamps[slot] == generation) {
                if (
                    this.nodeIdentity[slot] == nodeIdentity &&
                    this.nextIdentity1[slot] == nextIdentity1 &&
                    this.nextIdentity2[slot] == nextIdentity2 &&
                    this.nextIdentity3[slot] == nextIdentity3
                ) return slot
                slot = (slot + 1) and (stamps.size - 1)
            }
            return slot
        }

        private fun grow() {
            val oldNodeIdentity = nodeIdentity
            val oldNextIdentity1 = nextIdentity1
            val oldNextIdentity2 = nextIdentity2
            val oldNextIdentity3 = nextIdentity3
            val oldPathIds = pathIds
            val oldCosts = costs
            val oldCounts = counts
            val oldStamps = stamps
            val oldGeneration = generation

            nodeIdentity = IntArray(oldNodeIdentity.size * 2)
            nextIdentity1 = IntArray(nodeIdentity.size)
            nextIdentity2 = IntArray(nodeIdentity.size)
            nextIdentity3 = IntArray(nodeIdentity.size)
            pathIds = IntArray(nodeIdentity.size * k)
            costs = IntArray(nodeIdentity.size * k)
            counts = ByteArray(nodeIdentity.size)
            stamps = IntArray(nodeIdentity.size)
            generation = 1
            entryCount = 0
            oldStamps.indices.forEach { slot ->
                if (oldStamps[slot] == oldGeneration) {
                    val oldBase = slot * k
                    for (index in 0 until oldCounts[slot].toInt()) {
                        putIfAmongLowest(
                            nodeIdentity = oldNodeIdentity[slot],
                            nextIdentity1 = oldNextIdentity1[slot],
                            nextIdentity2 = oldNextIdentity2[slot],
                            nextIdentity3 = oldNextIdentity3[slot],
                            pathId = oldPathIds[oldBase + index],
                            cost = oldCosts[oldBase + index],
                        )
                    }
                }
            }
        }

        private companion object {
            const val MAX_RETAINED_STATE_TABLE_CAPACITY = 4_096

            fun tableSize(requested: Int): Int {
                var result = 1
                while (result < requested.coerceAtLeast(16)) result = result shl 1
                return result
            }

            fun hash(
                nodeIdentity: Int,
                nextIdentity1: Int,
                nextIdentity2: Int,
                nextIdentity3: Int,
            ): Int {
                var result = nodeIdentity
                result = 31 * result + nextIdentity1
                result = 31 * result + nextIdentity2
                result = 31 * result + nextIdentity3
                return result xor (result ushr 16)
            }
        }
    }

    companion object {
        // Only consulted after the search priority, position and length match.
        private val tiedNodeOrder = compareBy<Node> { it.yomiUsed }
            .thenBy { it.tango }
            .thenBy { it.l }
            .thenBy { it.r }
            .thenBy { it.score }
            .thenBy { it.candidateSource }
            .thenBy { it.correctionMask }
            .thenBy { it.mozcNodeType }
            .thenBy { it.mozcAttributes }

        private val defaultNgramRuleScorer: NgramRuleScorer = NgramRuleScorer.createDefault()
        private val bosNodes: List<Node> = listOf(BOS)
        private const val MAX_BUNSETSU_SPLIT_PATTERNS = 4
        private const val MAX_TAIL_PRED_BEAM_AT_END = 12
        private const val MAX_TAIL_PRED_A_STAR_RESULTS = 6
        private const val MAX_TAIL_PRED_A_STAR_POPS = 24
        private const val MAX_HOMOPHONE_SEED_PATHS = 8
        private const val MAX_HOMOPHONE_SWAP_DELTA = 5500
        private const val MAX_HOMOPHONE_ALTS_PER_SPAN = 2
        private const val MAX_INJECTED_HOMOPHONE_CANDIDATES = 8
        private const val HIGH_EOS_COST_THRESHOLD = 1200
        private const val SINGLE_CHAR_TAIL_EOS_THRESHOLD = 350
        private const val HIGH_TAIL_WORD_COST_THRESHOLD = 6500
    }

    private var forwardDpTraceSink: MutableList<ForwardDpTrace>? = null

    fun configureMozcParityProviders(
        mozcSegmenterProvider: () -> MozcSegmenter?,
        mozcBoundaryModeProvider: () -> MozcBoundaryMode = { MozcBoundaryMode.STRICT },
        posClassTableProvider: () -> PosClassTable? = this.posClassTableProvider,
    ) {
        this.mozcSegmenterProvider = mozcSegmenterProvider
        this.mozcBoundaryModeProvider = mozcBoundaryModeProvider
        this.posClassTableProvider = posClassTableProvider
    }

    fun configureLexicalEdgeScorerProvider(
        lexicalEdgeScorerProvider: () -> LexicalEdgeScorer,
    ) {
        this.lexicalEdgeScorerProvider = lexicalEdgeScorerProvider
    }

    internal fun currentLexicalEdgeScorer(): LexicalEdgeScorer = lexicalEdgeScorerProvider()

    internal fun currentSystemNgramDictionary(): SystemNgramDictionary = systemNgramDictionaryProvider()

    internal fun currentNgramRuleScorer(): NgramRuleScorer = ngramRuleScorerProvider()

    fun backwardAStar(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionIds: ShortArray,
        connectionMatrixSize: Int,
        n: Int,
        beamWidth: Int = 20,
        cancellationCheck: () -> Unit = {},
        sessionState: SessionState? = null,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        originalInput: String? = null,
        hasLeftContext: Boolean = false,
    ): MutableList<Candidate> {
        val connectionMatrix = ConnectionMatrix.fromShortArray(connectionIds, connectionMatrixSize)
        return try {
            backwardAStar(
                originalInput = originalInput,
                graph = graph,
                length = length,
                connectionMatrix = connectionMatrix,
                n = n,
                beamWidth = beamWidth,
                cancellationCheck = cancellationCheck,
                sessionState = sessionState,
                candidateSegmentCollector = candidateSegmentCollector,
                hasLeftContext = hasLeftContext,
            )
        } finally {
            connectionMatrix.releaseNativeHandle()
        }
    }

    fun backwardAStar(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        n: Int,
        beamWidth: Int = 20,
        cancellationCheck: () -> Unit = {},
        sessionState: SessionState? = null,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        originalInput: String? = null,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)? = null,
        hasLeftContext: Boolean = false,
    ): MutableList<Candidate> {
        cancellationCheck()
        val effectiveBeamWidth = beamWidth.coerceAtLeast(1)
        val lexicalScorer = lexicalEdgeScorerProvider()
        val lexicalVersionHash = lexicalScorer.versionHash
        val incrementalMetadata = graph as? IncrementalGraphMetadata
        fun matchesForwardDpCache(cached: ForwardDpCache): Boolean =
            incrementalMetadata != null &&
                incrementalMetadata.conversionSignature == cached.conversionSignature &&
                cached.connectionMatrixIdentity == System.identityHashCode(connectionMatrix) &&
                cached.beamWidth == effectiveBeamWidth &&
                cached.lexicalVersionHash == lexicalVersionHash &&
                (
                    (length == cached.inputLength + 1 &&
                        incrementalMetadata.forwardDpReusableThroughEndIndex == cached.inputLength) ||
                        (sessionState != null &&
                            incrementalMetadata.graphId == cached.graphId &&
                            length < cached.inputLength &&
                            incrementalMetadata.forwardDpReusableThroughEndIndex == length - 1)
                )

        val activeCache = if (sessionState != null) sessionState.forwardDpCache else forwardDpCache
        val reusableForwardDp = activeCache?.takeIf(::matchesForwardDpCache)
            ?: sessionState?.previousForwardDpCache?.takeIf(::matchesForwardDpCache)
        if (sessionState?.performanceProbeEnabled == true) {
            sessionState.lastForwardDpReused = reusableForwardDp != null
        }
        val forwardDpStartPosition = if (reusableForwardDp != null) {
            reusableForwardDp.nodesBeforePreviousEnd.forEach { (position, nodes) ->
                graph[position] = nodes
            }
            if (length < reusableForwardDp.inputLength) length else reusableForwardDp.inputLength
        } else {
            1
        }
        val ngramRuleScorer = ngramRuleScorerProvider()
        val dictionary = systemNgramDictionaryProvider()
        val standaloneMayMatch = graph[length]?.any { dictionary.matchesStandaloneNode(it, originalInput) } == true
        val tailPredActive = graph[length]?.any {
            (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
        } == true
        val searchCount = when {
            standaloneMayMatch -> maxOf(n * 4, 32).coerceAtMost(64)
            tailPredActive -> maxOf(n + 8, 16)
            else -> n
        }
        val minRequiredNonPred = if (tailPredActive) minOf(n, if (n >= 8) 5 else 3) else 0
        val maxTailPredKept = maxOf(n, MAX_TAIL_PRED_A_STAR_RESULTS)

        if (
            sessionState?.afterForwardDpForTest == null &&
            forwardDpTraceSink == null
        ) {
            val nativeCandidates = ConverterNativeBridge.withNativeReadLock {
                if (connectionMatrix.isNativeHandleReleased) {
                    throw ConnectionMatrix.DictionaryReloadedException(
                        "ConnectionMatrix released during dictionary reload"
                    )
                }
                val connHandle = connectionMatrix.nativeHandle
                val lexHandle = if (lexicalScorer.isReady) lexicalScorer.nativeHandle else 0L
                if (connHandle == 0L || (lexicalScorer.isReady && lexHandle == 0L)) {
                    null
                } else {
                    trySolveNativeViterbiAStar(
                        connHandle = connHandle,
                        lexHandle = lexHandle,
                        graph = graph,
                        length = length,
                        forwardDpStartPosition = forwardDpStartPosition,
                        connectionMatrix = connectionMatrix,
                        lexicalScorer = lexicalScorer,
                        lexicalVersionHash = lexicalVersionHash,
                        incrementalMetadata = incrementalMetadata,
                        sessionState = sessionState,
                        effectiveBeamWidth = effectiveBeamWidth,
                        n = n,
                        searchCount = searchCount,
                        tailPredActive = tailPredActive,
                        standaloneMayMatch = standaloneMayMatch,
                        minRequiredNonPred = minRequiredNonPred,
                        maxTailPredKept = maxTailPredKept,
                        ngramRuleScorer = ngramRuleScorer,
                        dictionary = dictionary,
                        originalInput = originalInput,
                        candidateSegmentCollector = candidateSegmentCollector,
                        chunkLatticeCollector = chunkLatticeCollector,
                        hasLeftContext = hasLeftContext,
                    )
                }
            }
            if (nativeCandidates != null) {
                return nativeCandidates
            }
        }

        val forwardDpStartNs = if (sessionState?.performanceProbeEnabled == true) System.nanoTime() else 0L
        forwardDp(
            graph = graph,
            length = length,
            connectionMatrix = connectionMatrix,
            beamWidth = effectiveBeamWidth,
            startPosition = forwardDpStartPosition,
            cancellationCheck = cancellationCheck,
            lexicalScorer = lexicalScorer,
        )
        if (sessionState?.performanceProbeEnabled == true) {
            sessionState.lastForwardDpNs = System.nanoTime() - forwardDpStartNs
        }
        val backwardStartNs = if (sessionState?.performanceProbeEnabled == true) System.nanoTime() else 0L
        sessionState?.afterForwardDpForTest?.invoke()
        val updatedCache = incrementalMetadata?.let {
            it.markForwardDpCommitted(length)
            ForwardDpCache(
                inputLength = length,
                conversionSignature = it.conversionSignature,
                connectionMatrixIdentity = System.identityHashCode(connectionMatrix),
                beamWidth = effectiveBeamWidth,
                nodesBeforePreviousEnd = if (sessionState != null) {
                    // The session graph itself retains the pruned node lists and their forward
                    // costs.  Copying every position here would restore the allocation pattern
                    // that the session backend is intended to remove.
                    emptyMap()
                } else {
                    (0 until length).associateWithTo(LinkedHashMap()) { position ->
                        graph[position]?.toMutableList() ?: mutableListOf()
                    }
                },
                lexicalVersionHash = lexicalVersionHash,
                graphId = it.graphId,
            )
        }
        if (sessionState != null) {
            sessionState.publishForwardDpCache(updatedCache)
        } else {
            forwardDpCache = updatedCache
        }

        val resultFinal = mutableListOf<Candidate>()
        val foundStrings = HashSet<String>()
        val localSegments = if (candidateSegmentCollector != null) HashMap<String, List<CandidateConversionSegment>>() else null
        val seedPaths = if (n >= 8 && length >= 4) ArrayList<SeedNodePath>(MAX_HOMOPHONE_SEED_PATHS) else null
        val matched = HashSet<String>()
        val filterMozcSeg: MozcSegmenter? = null
        val posClassTable = posClassTableProvider()
        val searchScratch = sessionState?.backwardSearchScratch ?: BackwardSearchScratch()
        fun emitKeptSegments(kept: List<Candidate>) {
            if (localSegments == null || candidateSegmentCollector == null) return
            for (c in kept) {
                localSegments[c.string]?.let { candidateSegmentCollector[c.string] = it }
            }
        }
        fun ranked(): MutableList<Candidate> {
            if (sessionState?.performanceProbeEnabled == true) {
                sessionState.lastBackwardSearchNs = System.nanoTime() - backwardStartNs
            }
            if (tailPredActive && resultFinal.none { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0 }) {
                reconstructBestNonPredictionCandidate(
                    graph = graph,
                    length = length,
                    connectionMatrix = connectionMatrix,
                    originalInput = originalInput,
                    dictionary = dictionary,
                    collectSegments = localSegments != null,
                    collectSplits = false,
                )?.let { fallback ->
                    if (foundStrings.add(fallback.candidate.string)) {
                        fallback.segments?.let { localSegments?.set(fallback.candidate.string, it) }
                        resultFinal.add(fallback.candidate)
                    }
                }
            }
            val injected = if (seedPaths != null && seedPaths.isNotEmpty()) {
                if (chunkLatticeCollector != null && length >= ChunkLatticeExtractor.MIN_INPUT_LENGTH) {
                    ChunkLatticeExtractor.extract(
                        graph = graph,
                        length = length,
                        connectionMatrix = connectionMatrix,
                        topPathNodes = seedPaths.first().nodes,
                        tailPredActive = tailPredActive,
                        posClassTable = posClassTable,
                        originalInput = originalInput,
                        lexicalEdgeScorer = lexicalEdgeScorerProvider(),
                    )?.let(chunkLatticeCollector)
                }
                generateBunsetsuHomophoneAlternatives(
                    seedPaths = seedPaths,
                    graph = graph,
                    length = length,
                    connectionMatrix = connectionMatrix,
                    ngramRuleScorer = ngramRuleScorer,
                    tailPredActive = tailPredActive,
                    foundStrings = foundStrings,
                    originalInput = originalInput,
                    dictionary = dictionary,
                    collectSegments = localSegments != null,
                    collectSplits = false,
                    filterState = searchScratch.filterState,
                    mozcSegmenter = filterMozcSeg,
                    posClassTable = posClassTable,
                )
            } else {
                emptyList()
            }
            val ordered = if (!standaloneMayMatch) {
                resultFinal
            } else {
                resultFinal.map {
                    if (it.string in matched) it.copy(standaloneUnigramMatched = true) else it
                }.sortedWith(compareByDescending<Candidate> { it.standaloneUnigramMatched }.thenBy { it.score })
            }
            if (tailPredActive) {
                emitKeptSegments(ordered)
                return ArrayList<Candidate>(ordered.size + injected.size).apply {
                    addAll(ordered)
                    for (item in injected) {
                        add(emitInjectedCandidate(item, candidateSegmentCollector, null))
                    }
                }
            }
            if (injected.isEmpty()) {
                val kept = ordered.take(n).toMutableList()
                emitKeptSegments(kept)
                return kept
            }
            val reserve = minOf(4, injected.size, n / 4)
            val baseLimit = if (ordered.size + injected.size > n) {
                (n - reserve).coerceAtLeast(1)
            } else {
                ordered.size
            }
            val baseKept = ordered.take(baseLimit)
            emitKeptSegments(baseKept)
            val remainingSlots = (n - baseKept.size).coerceAtLeast(0)
            val keptInjectedCount = minOf(injected.size, remainingSlots)
            return ArrayList<Candidate>(baseKept.size + keptInjectedCount).apply {
                addAll(baseKept)
                for (idx in 0 until keptInjectedCount) {
                    add(emitInjectedCandidate(injected[idx], candidateSegmentCollector, null))
                }
            }
        }

        searchScratch.begin(
            graph = graph,
            preserveNodeIds = sessionState != null && reusableForwardDp != null,
            connectionMatrix = connectionMatrix,
            ngramRuleScorer = ngramRuleScorer,
            mozcSegmenter = null,
            boundaryMode = null,
        )
        searchScratch.filterState.begin(searchCount, originalInput, hasLeftContext)
        val pQueue = searchScratch.queue

        graph[length + 1]?.get(0)?.let { eos ->
            pQueue.add(
                searchScratch.queueElement(
                    node = eos,
                    priorityCost = 0,
                    backwardCost = 0,
                    next = null,
                    outputPathId = 0,
                    sourceMask = 0,
                )
            )
        } ?: return ranked()

        var cancellationPollCounter = 0
        var nonPredCount = 0
        var tailPredCount = 0
        var distinctBosPaths = 0
        val rejectedStrings = HashSet<String>()
        var hasFallback = false
        var firstRetries = 0
        var fallbackElement: PathQueueElement? = null
        var fallbackString = ""
        var fallbackYomi = ""
        var fallbackNodes: List<Node> = emptyList()
        var fallbackCost = 0
        var fallbackMask = 0
        var fallbackIsTailPred = false
        fun allUserOrLearned(nodes: List<Node>): Boolean =
            nodes.isNotEmpty() && nodes.all {
                it.candidateSource == CandidateSource.USER_DICTIONARY ||
                    it.candidateSource == CandidateSource.LEARNED_DICTIONARY
            }
        fun addAccepted(
            element: PathQueueElement,
            surface: String,
            yomi: String,
            realNodes: List<Node>,
            cost: Int,
            mask: Int,
            isTailPred: Boolean,
        ) {
            if (!foundStrings.add(surface)) return
            distinctBosPaths++
            val shouldKeep = !tailPredActive || !isTailPred || tailPredCount < maxTailPredKept
            if (shouldKeep) {
                localSegments?.set(
                    surface,
                    getConversionSegmentsFromPath(element),
                )
                val candidate = Candidate(
                    string = surface,
                    type = resolveCandidateType(
                        string = surface,
                        sources = candidateSourcesFromMask(element.sourceMask),
                    ),
                    dictionaryOrigins = resolveDictionaryOrigins(candidateSourcesFromMask(element.sourceMask)),
                    dictionaryCategories = categoriesFromPath(element),
                    yomi = yomi,
                    correctionMask = mask,
                    tailIncompleteSignal = !isTailPred &&
                        hasTailIncompleteSignal(element, connectionMatrix),
                    length = length.toUByte(),
                    score = cost,
                    leftId = element.next?.node?.l,
                    rightId = lastRealNodeFromPath(element)?.r ?: element.next?.node?.r,
                    fullLength = length,
                    hasProperNounPerson = hasProperNounPerson(realNodes, posClassTable),
                    lexicalKanaDeletionMask = lexicalKanaDeletionMask(realNodes, posClassTable),
                    initialParticleDiscount = graph.initialParticleDiscount(realNodes.getOrNull(0), realNodes.getOrNull(1), connectionMatrix),
                )
                resultFinal.add(candidate)
                if (isTailPred) tailPredCount++ else nonPredCount++
                if (seedPaths != null && seedPaths.size < MAX_HOMOPHONE_SEED_PATHS) {
                    val halfCap = MAX_HOMOPHONE_SEED_PATHS / 2
                    val needKind = !tailPredActive ||
                        seedPaths.count { it.isTailPred == isTailPred } < halfCap
                    if (needKind && realNodes.size >= 2) {
                        seedPaths.add(
                            SeedNodePath(
                                nodes = realNodes,
                                totalCost = cost,
                                isTailPred = isTailPred,
                            )
                        )
                    }
                }
            }
        }
        fun shouldStopAfterBos(): Boolean {
            val tailQuotaSatisfied = !tailPredActive ||
                nonPredCount >= minRequiredNonPred ||
                distinctBosPaths >= MAX_TAIL_PRED_A_STAR_POPS
            return (resultFinal.size >= searchCount && tailQuotaSatisfied) ||
                (tailPredActive && distinctBosPaths >= MAX_TAIL_PRED_A_STAR_POPS) ||
                (!tailPredActive && resultFinal.size >= n && matched.isNotEmpty())
        }
        fun flushFallback() {
            val fbElem = fallbackElement ?: return
            if (!hasFallback || searchScratch.filterState.hasTop1) return
            hasFallback = false
            NBestCandidateFilter.recordTop1(
                state = searchScratch.filterState,
                nodes = fallbackNodes,
                totalCost = fallbackCost,
                connectionMatrix = connectionMatrix,
                mozcSegmenter = filterMozcSeg,
                posClassTable = posClassTable,
            )
            addAccepted(
                element = fbElem,
                surface = fallbackString,
                yomi = fallbackYomi,
                realNodes = fallbackNodes,
                cost = fallbackCost,
                mask = fallbackMask,
                isTailPred = fallbackIsTailPred,
            )
        }
        while (pQueue.isNotEmpty()) {
            if (cancellationPollCounter++ and 0x3f == 0) cancellationCheck()
            val element = pQueue.poll() ?: break
            val currentNode = element.node
            if (!isCurrentBestBackwardState(element, searchScratch)) continue

            if (currentNode.tango == "BOS") {
                val stringFromNode = searchScratch.outputString(element.outputPathId)
                val yomiUsedFromNode = getYomiUsedFromPath(element)

                val single = element.next
                val curStandalone = single?.next?.node?.tango == "EOS" &&
                    dictionary.matchesStandaloneNode(single.node, originalInput)
                if (curStandalone) {
                    matched.add(stringFromNode)
                }
                if (stringFromNode !in foundStrings) {
                    val realNodes = extractRealNodesFromPath(element)
                    val mask = correctionMaskFromPath(element)
                    val isTailPred = (mask and ConversionCorrection.TAIL_PREDICTION) != 0
                    if (searchScratch.filterState.hasTop1 &&
                        realNodes.size >= 2 &&
                        !curStandalone &&
                        // A personal segment can change the verdict for the same surface.
                        element.sourceMask == 0 &&
                        stringFromNode in rejectedStrings
                    ) {
                        continue
                    }
                    if (!searchScratch.filterState.hasTop1) {
                        val withinRetryWindow = !hasFallback ||
                            (element.priorityCost - fallbackCost <= NBestCandidateFilter.TOP1_RETRY_COST_CAP &&
                                firstRetries < NBestCandidateFilter.MAX_FIRST_PATH_RETRIES)
                        if (withinRetryWindow) {
                            val cleanTop1 = curStandalone || allUserOrLearned(realNodes) ||
                                NBestCandidateFilter.passesTop1HardMorphotactics(
                                    nodes = realNodes,
                                    posClassTable = posClassTable,
                                    originalInput = originalInput,
                                    inputHasDigit = searchScratch.filterState.inputHasDigit,
                                )
                            if (cleanTop1) {
                                NBestCandidateFilter.recordTop1(
                                    state = searchScratch.filterState,
                                    nodes = realNodes,
                                    totalCost = element.priorityCost,
                                    connectionMatrix = connectionMatrix,
                                    mozcSegmenter = filterMozcSeg,
                                    posClassTable = posClassTable,
                                )
                                hasFallback = false
                                addAccepted(element, stringFromNode, yomiUsedFromNode, realNodes, element.priorityCost, mask, isTailPred)
                                if (shouldStopAfterBos()) return ranked()
                                continue
                            } else if (!hasFallback) {
                                hasFallback = true
                                firstRetries = 0
                                fallbackElement = element
                                fallbackString = stringFromNode
                                fallbackYomi = yomiUsedFromNode
                                fallbackNodes = realNodes
                                fallbackCost = element.priorityCost
                                fallbackMask = mask
                                fallbackIsTailPred = isTailPred
                                continue
                            } else {
                                firstRetries++
                                if (firstRetries < NBestCandidateFilter.MAX_FIRST_PATH_RETRIES) {
                                    continue
                                }
                                flushFallback()
                                if (shouldStopAfterBos()) return ranked()
                                if (stringFromNode == fallbackString) continue
                            }
                        } else {
                            flushFallback()
                            if (shouldStopAfterBos()) return ranked()
                            if (stringFromNode == fallbackString) continue
                        }
                    }

                    val verdict = NBestCandidateFilter.evaluateCandidate(
                        state = searchScratch.filterState,
                        nodes = realNodes,
                        totalCost = element.priorityCost,
                        connectionMatrix = connectionMatrix,
                        mozcSegmenter = filterMozcSeg,
                        posClassTable = posClassTable,
                        originalInput = originalInput,
                        isStandaloneUnigram = curStandalone,
                        countTrialAndAllowStop = true,
                        allowStopEnumeration = true,
                    )
                    if (verdict == NBestCandidateFilter.Verdict.STOP_ENUMERATION) break
                    if (verdict == NBestCandidateFilter.Verdict.BAD_CANDIDATE) {
                        if (realNodes.size >= 2) rejectedStrings.add(stringFromNode)
                        continue
                    }
                    addAccepted(element, stringFromNode, yomiUsedFromNode, realNodes, element.priorityCost, mask, isTailPred)
                }

                if (shouldStopAfterBos()) {
                    return ranked()
                }
            } else {
                if (sessionState != null) {
                    val expansions = cachedBackwardExpansions(
                        graph = graph,
                        element = element,
                        connectionMatrix = connectionMatrix,
                        ngramRuleScorer = ngramRuleScorer,
                        boundaryChecker = null,
                        scratch = searchScratch,
                        lexicalScorer = lexicalScorer,
                    )
                    for (index in 0 until expansions.size) {
                        enqueueBackwardExpansion(
                            previousNode = checkNotNull(expansions.previousNodes[index]),
                            previousNodeId = expansions.previousNodeIds[index],
                            localCost = expansions.localCosts[index],
                            element = element,
                            scratch = searchScratch,
                        )
                    }
                } else {
                    val prevNodes = getPrevNodes2(
                        graph = graph,
                        node = currentNode,
                        startPosition = currentNode.sPos,
                    )
                    val currLexId = if (lexicalScorer.isReady && currentNode.tango != "EOS") {
                        lexicalScorer.lookupId(currentNode.tango)
                    } else {
                        -1
                    }
                    for (prevNode in prevNodes) {
                        val lexCost = if (currLexId >= 0 && prevNode.lastContentLexId >= 0) {
                            lexicalScorer.edgeCost(prevNode.lastContentLexId, currLexId)
                        } else {
                            0
                        }
                        val localCost = graph.getEdgeCost(prevNode, currentNode, connectionMatrix) +
                            currentNode.adjustedScore + lexCost + ngramRuleScorer.score(
                                prevNode = prevNode,
                                currentNode = currentNode,
                                nextNode1 = element.next?.node,
                                nextNode2 = element.next?.next?.node,
                                nextNode3 = element.next?.next?.next?.node,
                            )
                        enqueueBackwardExpansion(prevNode, localCost, element, searchScratch)
                    }
                }
            }
        }

        if (hasFallback && !searchScratch.filterState.hasTop1) {
            flushFallback()
        }

        return ranked()
    }

    private fun trySolveNativeViterbiAStar(
        connHandle: Long,
        lexHandle: Long,
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        forwardDpStartPosition: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        lexicalScorer: LexicalEdgeScorer,
        lexicalVersionHash: Int,
        incrementalMetadata: IncrementalGraphMetadata?,
        sessionState: SessionState?,
        effectiveBeamWidth: Int,
        n: Int,
        searchCount: Int,
        tailPredActive: Boolean,
        standaloneMayMatch: Boolean,
        minRequiredNonPred: Int,
        maxTailPredKept: Int,
        ngramRuleScorer: NgramRuleScorer,
        dictionary: SystemNgramDictionary,
        originalInput: String?,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)?,
        hasLeftContext: Boolean = false,
    ): MutableList<Candidate>? {
        val numPositions = length + 2
        val posOffsets = IntArray(numPositions + 1)
        var totalNodes = 0
        var totalTangoChars = 0
        for (p in 0 until numPositions) {
            posOffsets[p] = totalNodes
            val list = if (p == 0) {
                graph[0]?.takeIf { it.isNotEmpty() } ?: bosNodes
            } else {
                graph[p].orEmpty()
            }
            totalNodes += list.size
            for (k in 0 until list.size) {
                totalTangoChars += list[k].tango.length
            }
        }
        posOffsets[numPositions] = totalNodes
        if (totalNodes == 0) return null

        val allNodes = arrayOfNulls<Node>(totalNodes)
        val nodeL = ShortArray(totalNodes)
        val nodeR = ShortArray(totalNodes)
        val nodeAdjScore = IntArray(totalNodes)
        val nodeRawScore = IntArray(totalNodes)
        val nodeCorrMask = IntArray(totalNodes)
        val nodeFIn = IntArray(totalNodes)
        val nodePrevIn = IntArray(totalNodes) { -1 }
        val nodeSPos = IntArray(totalNodes)
        val nodeLen = ShortArray(totalNodes)
        val nodeFlags = IntArray(totalNodes)
        val nodeLexId = IntArray(totalNodes) { -1 }
        val nodeLastLexIn = IntArray(totalNodes) { -1 }
        val nodeWordClass = IntArray(totalNodes)
        val tangoUtf16 = CharArray(totalTangoChars.coerceAtLeast(1))
        val tangoOffsets = IntArray(totalNodes)
        val tangoLens = IntArray(totalNodes)

        val useLex = lexicalScorer.isReady && lexHandle != 0L
        var idx = 0
        var charCursor = 0
        for (p in 0 until numPositions) {
            val list = if (p == 0) {
                graph[0]?.takeIf { it.isNotEmpty() } ?: bosNodes
            } else {
                graph[p].orEmpty()
            }
            for (k in 0 until list.size) {
                val node = list[k]
                allNodes[idx] = node
                nodeL[idx] = node.l
                nodeR[idx] = node.r
                nodeAdjScore[idx] = node.adjustedScore
                nodeRawScore[idx] = node.score
                nodeCorrMask[idx] = node.correctionMask
                nodeFIn[idx] = node.f
                nodeSPos[idx] = node.sPos
                nodeLen[idx] = node.len
                val isBos = node.tango == "BOS"
                val isEos = node.tango == "EOS"
                val isTailPred = (node.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
                val lexId = if (useLex && !isBos && !isEos) lexicalScorer.lookupId(node.tango) else -1
                val isBridge = useLex && !isBos && !isEos && lexId < 0 && lexicalScorer.isBridgeToken(node.tango)
                val standaloneHit = standaloneMayMatch && p == length && dictionary.matchesStandaloneNode(node, originalInput)
                var flags = (node.candidateSource.toMask() shl 8)
                if (isBos) flags = flags or 1
                if (isEos) flags = flags or 2
                if (isTailPred) flags = flags or 4
                if (isBridge) flags = flags or 8
                if (standaloneHit) flags = flags or 16
                if (node.candidateSource == CandidateSource.UNKNOWN) flags = flags or (1 shl 22)
                if (node.candidateSource == CandidateSource.SYSTEM) flags = flags or (1 shl 23)
                flags = flags or ((node.mozcNodeType.ordinal and 7) shl 16)
                if ((node.mozcAttributes and com.kazumaproject.graph.MozcNodeAttributes.STARTS_WITH_PARTICLE) != 0) {
                    flags = flags or (1 shl 19)
                }
                val yomi = node.yomiUsed
                if (yomi.isNotEmpty()) {
                    val c0 = yomi[0]
                    if (c0 in 'a'..'z' || c0 in 'A'..'Z') flags = flags or (1 shl 20)
                    val cLast = yomi[yomi.length - 1]
                    if (cLast in 'a'..'z' || cLast in 'A'..'Z') flags = flags or (1 shl 21)
                }
                nodeFlags[idx] = flags
                nodeLexId[idx] = lexId
                nodeLastLexIn[idx] = node.lastContentLexId
                nodeWordClass[idx] = ngramRuleScorer.wordClass(node)
                tangoOffsets[idx] = charCursor
                val tLen = node.tango.length
                tangoLens[idx] = tLen
                if (tLen > 0) {
                    node.tango.toCharArray(tangoUtf16, charCursor, 0, tLen)
                    charCursor += tLen
                }
                idx++
            }
        }

        // Exact priority-queue tie-break rank matching Kotlin `tiedNodeOrder`
        val orderIdx = Array(totalNodes) { it }
        orderIdx.sortWith { a, b -> tiedNodeOrder.compare(allNodes[a]!!, allNodes[b]!!) }
        val nodeTieRank = IntArray(totalNodes)
        var currentRank = 0
        for (i in orderIdx.indices) {
            if (i > 0 && tiedNodeOrder.compare(allNodes[orderIdx[i - 1]]!!, allNodes[orderIdx[i]]!!) != 0) {
                currentRank++
            }
            nodeTieRank[orderIdx[i]] = currentRank
        }

        val params = intArrayOf(
            length,
            forwardDpStartPosition,
            effectiveBeamWidth,
            n,
            searchCount,
            minRequiredNonPred,
            maxTailPredKept,
            MAX_TAIL_PRED_A_STAR_POPS,
            MAX_TAIL_PRED_BEAM_AT_END,
            if (tailPredActive) 1 else 0,
            if (standaloneMayMatch) 1 else 0,
            ngramRuleScorer.requiredSuffixNodeCount,
            0,
            0,
            if (hasLeftContext) 1 else 0,
        )

        val posClassTable = posClassTableProvider()
        val posClassHandle = posClassTable?.nativeHandle ?: 0L
        if (posClassTable != null && posClassHandle == 0L) return null
        val filterMozcSeg: MozcSegmenter? = null
        val filterMozcHandle = 0L

        val packed = ConverterNativeBridge.nativeSolveViterbiAStar(
            connHandle = connHandle,
            lexHandle = lexHandle,
            mozcSegmenterHandle = filterMozcHandle,
            params = params,
            posOffsets = posOffsets,
            nodeL = nodeL,
            nodeR = nodeR,
            nodeAdjScore = nodeAdjScore,
            nodeFIn = nodeFIn,
            nodePrevIn = nodePrevIn,
            nodeSPos = nodeSPos,
            nodeLen = nodeLen,
            nodeFlags = nodeFlags,
            nodeLexId = nodeLexId,
            nodeLastLexIn = nodeLastLexIn,
            nodeWordClass = nodeWordClass,
            nodeTieRank = nodeTieRank,
            tangoUtf16 = tangoUtf16,
            tangoOffsets = tangoOffsets,
            tangoLens = tangoLens,
            ngramRulesFlat = ngramRuleScorer.serializedRulesForNative,
            posClassTableHandle = posClassHandle,
            inputUtf16 = originalInput?.toCharArray(),
            nodeRawScore = nodeRawScore,
            nodeCorrMask = nodeCorrMask,
        ) ?: return null

        val outNumNodes = packed[0]
        val outNumPositions = packed[1]
        val survivingLen = packed[2]
        val numPaths = packed[3]
        val pathNodesLen = packed[4]
        val fwdUs = packed[5]
        val bwdUs = packed[6]
        val qElems = packed[7]
        val stateRej = packed[8]

        var cursor = 9
        val outNodeFStart = cursor; cursor += outNumNodes
        val outNodePrevStart = cursor; cursor += outNumNodes
        val outNodeLastLexStart = cursor; cursor += outNumNodes
        val outSurvPosStart = cursor; cursor += (outNumPositions + 1)
        val outSurvNodesStart = cursor; cursor += survivingLen
        val outPathOffStart = cursor; cursor += (numPaths + 1)
        val outPathCostStart = cursor; cursor += numPaths
        val outPathFlagsStart = cursor; cursor += numPaths
        val outPathNodesStart = cursor

        // 1. Write DP results back onto Node objects for positions >= forwardDpStartPosition
        val dpNodeStart = posOffsets[forwardDpStartPosition.coerceAtMost(numPositions)]
        for (nid in dpNodeStart until outNumNodes) {
            val node = allNodes[nid]!!
            node.f = packed[outNodeFStart + nid]
            val prevId = packed[outNodePrevStart + nid]
            node.prev = if (prevId >= 0) allNodes[prevId] else null
            if (useLex) {
                node.lastContentLexId = packed[outNodeLastLexStart + nid]
            }
        }

        // 2. Replace graph[p] with beam-pruned surviving nodes for p in forwardDpStartPosition..length
        for (p in forwardDpStartPosition..length) {
            val s0 = packed[outSurvPosStart + p]
            val s1 = packed[outSurvPosStart + p + 1]
            val targetList = graph[p] ?: continue
            if (s1 - s0 != targetList.size) {
                targetList.clear()
                for (s in s0 until s1) {
                    targetList.add(allNodes[packed[outSurvNodesStart + s]]!!)
                }
            } else {
                for (s in s0 until s1) {
                    targetList[s - s0] = allNodes[packed[outSurvNodesStart + s]]!!
                }
            }
        }

        // 3. Publish ForwardDpCache identically to Kotlin path
        val updatedCache = incrementalMetadata?.let {
            it.markForwardDpCommitted(length)
            ForwardDpCache(
                inputLength = length,
                conversionSignature = it.conversionSignature,
                connectionMatrixIdentity = System.identityHashCode(connectionMatrix),
                beamWidth = effectiveBeamWidth,
                nodesBeforePreviousEnd = if (sessionState != null) {
                    emptyMap()
                } else {
                    (0 until length).associateWithTo(LinkedHashMap()) { position ->
                        graph[position]?.toMutableList() ?: mutableListOf()
                    }
                },
                lexicalVersionHash = lexicalVersionHash,
                graphId = it.graphId,
            )
        }
        if (sessionState != null) {
            sessionState.publishForwardDpCache(updatedCache)
            if (sessionState.performanceProbeEnabled) {
                sessionState.lastForwardDpNs = fwdUs.toLong() * 1000L
                sessionState.lastBackwardSearchNs = bwdUs.toLong() * 1000L
                sessionState.lastQueueElementCount = qElems
                sessionState.lastStateRejectionCount = stateRej
            }
        } else {
            forwardDpCache = updatedCache
        }

        // 4. Reconstruct winning Candidates from returned path node IDs
        val resultFinal = ArrayList<Candidate>(numPaths)
        val foundStrings = HashSet<String>(numPaths * 2)
        val localSegments = if (candidateSegmentCollector != null) HashMap<String, List<CandidateConversionSegment>>(numPaths * 2) else null
        val matched = HashSet<String>()
        val seedPaths = if (n >= 8 && length >= 4) ArrayList<SeedNodePath>(MAX_HOMOPHONE_SEED_PATHS) else null

        val filterState = sessionState?.backwardSearchScratch?.filterState ?: NBestCandidateFilter.FilterState()
        filterState.begin(searchCount, originalInput, hasLeftContext)
        var top1Recorded = false
        for (pi in 0 until numPaths) {
            val p0 = packed[outPathOffStart + pi]
            val p1 = packed[outPathOffStart + pi + 1]
            val pCost = packed[outPathCostStart + pi]
            val pFlags = packed[outPathFlagsStart + pi]
            val isTailPred = (pFlags and 1) != 0
            val standaloneHit = (pFlags and 2) != 0
            val sourceMask = (pFlags ushr 8) and 0xFF

            val realNodes = ArrayList<Node>(p1 - p0)
            val surfaceSb = StringBuilder()
            val yomiSb = StringBuilder()
            var corrMask = 0
            var categories: MutableSet<DictionaryCategory>? = null
            for (k in p0 until p1) {
                val node = allNodes[packed[outPathNodesStart + k]]!!
                realNodes.add(node)
                surfaceSb.append(node.tango)
                yomiSb.append(node.yomiUsed)
                corrMask = corrMask or node.correctionMask
                if (node.dictionaryCategories.isNotEmpty()) {
                    if (categories == null) categories = LinkedHashSet()
                    categories.addAll(node.dictionaryCategories)
                }
            }
            if (!top1Recorded) {
                top1Recorded = true
                NBestCandidateFilter.recordTop1(
                    state = filterState,
                    nodes = realNodes,
                    totalCost = pCost,
                    connectionMatrix = connectionMatrix,
                    mozcSegmenter = filterMozcSeg,
                    posClassTable = posClassTable,
                )
            }
            val surface = surfaceSb.toString()
            foundStrings.add(surface)
            if (standaloneHit) matched.add(surface)

            if (localSegments != null) {
                val segs = ArrayList<CandidateConversionSegment>(realNodes.size)
                var pos = 0
                for (node in realNodes) {
                    val nextPos = pos + node.len.toInt()
                    segs.add(CandidateConversionSegment(pos, nextPos, node.tango))
                    pos = nextPos
                }
                localSegments[surface] = segs
            }

            val tailNode = realNodes.lastOrNull()
            val tailIncomplete = if (isTailPred || tailNode == null) {
                false
            } else {
                when {
                    (tailNode.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0 -> false
                    tailNode.candidateSource == CandidateSource.UNKNOWN -> true
                    (tailNode.correctionMask and (ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK)) != 0 -> true
                    else -> {
                        val eosCost = connectionMatrix.cost(tailNode.r.toInt(), 0)
                        eosCost >= HIGH_EOS_COST_THRESHOLD ||
                            (tailNode.len.toInt() == 1 && eosCost >= SINGLE_CHAR_TAIL_EOS_THRESHOLD) ||
                            (tailNode.len.toInt() <= 2 && tailNode.score >= HIGH_TAIL_WORD_COST_THRESHOLD)
                    }
                }
            }

            val firstReal = realNodes.firstOrNull()
            val sources = candidateSourcesFromMask(sourceMask)
            resultFinal.add(
                Candidate(
                    string = surface,
                    type = resolveCandidateType(string = surface, sources = sources),
                    dictionaryOrigins = resolveDictionaryOrigins(sources),
                    dictionaryCategories = categories ?: emptySet(),
                    yomi = yomiSb.toString(),
                    correctionMask = corrMask,
                    tailIncompleteSignal = tailIncomplete,
                    length = length.toUByte(),
                    score = pCost,
                    leftId = firstReal?.l,
                    rightId = realNodes.lastOrNull()?.r ?: firstReal?.r,
                    fullLength = length,
                    hasProperNounPerson = hasProperNounPerson(realNodes, posClassTable),
                    lexicalKanaDeletionMask = lexicalKanaDeletionMask(realNodes, posClassTable),
                    initialParticleDiscount = graph.initialParticleDiscount(realNodes.getOrNull(0), realNodes.getOrNull(1), connectionMatrix),
                )
            )
            if (seedPaths != null && seedPaths.size < MAX_HOMOPHONE_SEED_PATHS && realNodes.size >= 2) {
                val halfCap = MAX_HOMOPHONE_SEED_PATHS / 2
                val needKind = !tailPredActive || seedPaths.count { it.isTailPred == isTailPred } < halfCap
                if (needKind) {
                    seedPaths.add(SeedNodePath(nodes = realNodes, totalCost = pCost, isTailPred = isTailPred))
                }
            }
        }

        // 5. Same post-A* ranking / fallback / homophone alternative injection as Kotlin
        fun emitKeptSegments(kept: List<Candidate>) {
            if (localSegments == null || candidateSegmentCollector == null) return
            for (c in kept) {
                localSegments[c.string]?.let { candidateSegmentCollector[c.string] = it }
            }
        }
        if (tailPredActive && resultFinal.none { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0 }) {
            reconstructBestNonPredictionCandidate(
                graph = graph,
                length = length,
                connectionMatrix = connectionMatrix,
                originalInput = originalInput,
                dictionary = dictionary,
                collectSegments = localSegments != null,
                collectSplits = false,
            )?.let { fallback ->
                if (foundStrings.add(fallback.candidate.string)) {
                    fallback.segments?.let { localSegments?.set(fallback.candidate.string, it) }
                    resultFinal.add(fallback.candidate)
                }
            }
        }
        val injected = if (seedPaths != null && seedPaths.isNotEmpty()) {
            if (chunkLatticeCollector != null && length >= ChunkLatticeExtractor.MIN_INPUT_LENGTH) {
                ChunkLatticeExtractor.extract(
                    graph = graph,
                    length = length,
                    connectionMatrix = connectionMatrix,
                    topPathNodes = seedPaths.first().nodes,
                    tailPredActive = tailPredActive,
                    posClassTable = posClassTable,
                    originalInput = originalInput,
                    lexicalEdgeScorer = lexicalEdgeScorerProvider(),
                )?.let(chunkLatticeCollector)
            }
            generateBunsetsuHomophoneAlternatives(
                seedPaths = seedPaths,
                graph = graph,
                length = length,
                connectionMatrix = connectionMatrix,
                ngramRuleScorer = ngramRuleScorer,
                tailPredActive = tailPredActive,
                foundStrings = foundStrings,
                originalInput = originalInput,
                dictionary = dictionary,
                collectSegments = localSegments != null,
                collectSplits = false,
                filterState = filterState,
                mozcSegmenter = filterMozcSeg,
                posClassTable = posClassTable,
            )
        } else {
            emptyList()
        }
        val ordered = if (!standaloneMayMatch) {
            resultFinal
        } else {
            resultFinal.map {
                if (it.string in matched) it.copy(standaloneUnigramMatched = true) else it
            }.sortedWith(compareByDescending<Candidate> { it.standaloneUnigramMatched }.thenBy { it.score })
        }
        if (tailPredActive) {
            emitKeptSegments(ordered)
            return ArrayList<Candidate>(ordered.size + injected.size).apply {
                addAll(ordered)
                for (item in injected) {
                    add(emitInjectedCandidate(item, candidateSegmentCollector, null))
                }
            }
        }
        if (injected.isEmpty()) {
            val kept = ordered.take(n).toMutableList()
            emitKeptSegments(kept)
            return kept
        }
        val reserve = minOf(4, injected.size, n / 4)
        val baseLimit = if (ordered.size + injected.size > n) {
            (n - reserve).coerceAtLeast(1)
        } else {
            ordered.size
        }
        val baseKept = ordered.take(baseLimit)
        emitKeptSegments(baseKept)
        val remainingSlots = (n - baseKept.size).coerceAtLeast(0)
        val keptInjectedCount = minOf(injected.size, remainingSlots)
        return ArrayList<Candidate>(baseKept.size + keptInjectedCount).apply {
            addAll(baseKept)
            for (idx in 0 until keptInjectedCount) {
                add(emitInjectedCandidate(injected[idx], candidateSegmentCollector, null))
            }
        }
    }

    private fun forwardDp(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        beamWidth: Int = 20,
        startPosition: Int = 1,
        cancellationCheck: () -> Unit = {},
        lexicalScorer: LexicalEdgeScorer = LexicalEdgeScorer.NO_OP,
    ) {
        val useLex = lexicalScorer.isReady
        if (useLex && startPosition <= 1) {
            BOS.lastContentLexId = -1
        }
        for (i in startPosition..length + 1) {
            cancellationCheck()
            val nodes = graph[i] ?: continue

            for (node in nodes) {
                val nodeScore = node.adjustedScore
                var score = Int.MAX_VALUE
                var bestPrev: Node? = null
                val prevNodes = getPrevNodes(graph, node, i)
                val currLexId = if (useLex && i <= length) {
                    lexicalScorer.lookupId(node.tango)
                } else {
                    -1
                }
                val isBridge = useLex && i <= length && currLexId < 0 && lexicalScorer.isBridgeToken(node.tango)

                for (prev in prevNodes) {
                    val edgeCost = graph.getEdgeCost(prev, node, connectionMatrix)
                    val lexCost = if (currLexId >= 0 && prev.lastContentLexId >= 0) {
                        lexicalScorer.edgeCost(prev.lastContentLexId, currLexId)
                    } else {
                        0
                    }
                    val tempCost = prev.f + nodeScore + edgeCost + lexCost
                    if (tempCost < score) {
                        score = tempCost
                        bestPrev = prev
                    }
                }

                node.prev = bestPrev
                node.f = score
                if (useLex) {
                    node.lastContentLexId = when {
                        currLexId >= 0 -> currLexId
                        isBridge -> bestPrev?.lastContentLexId ?: -1
                        else -> -1
                    }
                }
            }

            val traceSink = forwardDpTraceSink
            val beforePruning = traceSink?.let { nodes.toList() }
            if (i <= length && nodes.size > beamWidth) {
                val hasTailPred = i == length && nodes.any {
                    (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
                }
                if (hasTailPred) {
                    val nonPredNodes = ArrayList<Node>(nodes.size)
                    val tailPredNodes = ArrayList<Node>()
                    for (node in nodes) {
                        if ((node.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0) {
                            tailPredNodes.add(node)
                        } else {
                            nonPredNodes.add(node)
                        }
                    }
                    nonPredNodes.sortBy { it.f }
                    tailPredNodes.sortBy { it.f }
                    val tailBeam = minOf(beamWidth, MAX_TAIL_PRED_BEAM_AT_END)
                    nodes.clear()
                    val nonPredKeep = minOf(nonPredNodes.size, beamWidth)
                    for (k in 0 until nonPredKeep) nodes.add(nonPredNodes[k])
                    val tailKeep = minOf(tailPredNodes.size, tailBeam)
                    for (k in 0 until tailKeep) nodes.add(tailPredNodes[k])
                } else {
                    nodes.sortBy { it.f }
                    nodes.subList(beamWidth, nodes.size).clear()
                }
            }
            traceSink?.add(
                ForwardDpTrace(
                    position = i,
                    nodeCountBeforePruning = beforePruning?.size ?: nodes.size,
                    nodeCountAfterPruning = graph[i]?.size ?: nodes.size,
                    keptNodes = (graph[i] ?: nodes).map { it.tango },
                    droppedNodes = if (beforePruning != null && i <= length && beforePruning.size > beamWidth) {
                        beforePruning.sortedBy { it.f }.drop(beamWidth).map { it.tango }
                    } else {
                        emptyList()
                    },
                ),
            )
        }
    }

    private fun forwardDpWithLog(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        beamWidth: Int = 20,
    ) {
        for (i in 1..length + 1) {
            val nodes = graph[i] ?: continue

            for (node in nodes) {
                val nodeScore = node.adjustedScore
                var score = Int.MAX_VALUE
                var bestPrev: Node? = null
                val prevNodes = getPrevNodes(graph, node, i)

                for (prev in prevNodes) {
                    val edgeCost = graph.getEdgeCost(prev, node, connectionMatrix)
                    val tempCost = prev.f + nodeScore + edgeCost
                    if (tempCost < score) {
                        score = tempCost
                        bestPrev = prev
                    }
                }

                node.prev = bestPrev
                node.f = score
            }

            if (i <= length && nodes.size > beamWidth) {
                val originalNodeCount = nodes.size
                nodes.sortBy { it.f }
                val prunedNodes = nodes.take(beamWidth).toMutableList()
                graph[i] = prunedNodes
                Timber.d("    - forwardDp 枝刈り @位置$i: $originalNodeCount -> ${prunedNodes.size} ノード")
            }
        }
    }

    private fun getPrevNodes(
        graph: MutableMap<Int, MutableList<Node>>,
        node: Node,
        startPosition: Int,
    ): List<Node> {
        val index =
            if (node.tango == "EOS") {
                startPosition - 1
            } else {
                startPosition - node.len
            }

        if ((startPosition - node.len) == 0) return bosNodes
        if (index < 0) return emptyList()
        return graph[index] ?: emptyList()
    }

    private fun getPrevNodes2(
        graph: MutableMap<Int, MutableList<Node>>,
        node: Node,
        startPosition: Int,
    ): List<Node> {
        val index =
            if (node.tango == "EOS") {
                startPosition - 1
            } else {
                startPosition
            }

        if (startPosition == 0) return bosNodes
        if (index < 0) return emptyList()
        return graph[index] ?: emptyList()
    }

    private fun cachedBackwardExpansions(
        graph: MutableMap<Int, MutableList<Node>>,
        element: PathQueueElement,
        connectionMatrix: ConnectionMatrix.CostTable,
        ngramRuleScorer: NgramRuleScorer,
        boundaryChecker: MozcBoundaryChecker?,
        scratch: BackwardSearchScratch,
        lexicalScorer: LexicalEdgeScorer = LexicalEdgeScorer.NO_OP,
    ): ExpansionList {
        val currentNode = element.node
        val nodeIds = scratch.nodeIds
        val currentNodeId = if (element.nodeId >= 0) element.nodeId else nodeIds.getValue(currentNode)
        val suffixCount = scratch.requiredSuffixNodeCount
        // A cached terminal adjective edge cannot be reused inside a longer input.
        val nextNode1Id = if (suffixCount >= 1 || element.next?.node?.mozcNodeType == MozcNodeType.EOS) {
            element.next?.nodeId ?: -1
        } else {
            -1
        }
        val nextNode2Id = if (suffixCount >= 2) {
            element.next?.next?.nodeId ?: -1
        } else {
            -1
        }
        val nextNode3Id = if (suffixCount >= 3) {
            element.next?.next?.next?.nodeId ?: -1
        } else {
            -1
        }
        val previousNodes = getPrevNodes2(
            graph = graph,
            node = currentNode,
            startPosition = currentNode.sPos,
        )
        scratch.expansionCache.get(
            currentNode = currentNodeId,
            nextNode1 = nextNode1Id,
            nextNode2 = nextNode2Id,
            nextNode3 = nextNode3Id,
            adjustedScore = currentNode.adjustedScore,
            predecessorList = previousNodes,
        )?.let {
            scratch.expansionCacheHitCount++
            return it
        }
        scratch.expansionCacheMissCount++

        val cachedNodes = arrayOfNulls<Node>(previousNodes.size)
        val cachedNodeIds = IntArray(previousNodes.size)
        val localCosts = IntArray(previousNodes.size)
        val currLexId = if (lexicalScorer.isReady && currentNode.tango != "EOS") {
            lexicalScorer.lookupId(currentNode.tango)
        } else {
            -1
        }
        var count = 0
        previousNodes.forEach { previousNode ->
            if (boundaryChecker != null) {
                val isEdge = previousNode.mozcNodeType == MozcNodeType.BOS ||
                    currentNode.mozcNodeType == MozcNodeType.EOS
                if (
                    boundaryChecker.check(previousNode, currentNode, isEdge) ==
                    MozcBoundaryCheckResult.INVALID
                ) return@forEach
            }
            val lexCost = if (currLexId >= 0 && previousNode.lastContentLexId >= 0) {
                lexicalScorer.edgeCost(previousNode.lastContentLexId, currLexId)
            } else {
                0
            }
            cachedNodes[count] = previousNode
            cachedNodeIds[count] = nodeIds.getValue(previousNode)
            localCosts[count] = graph.getEdgeCost(previousNode, currentNode, connectionMatrix) +
                currentNode.adjustedScore + lexCost + ngramRuleScorer.score(
                    prevNode = previousNode,
                    currentNode = currentNode,
                    nextNode1 = element.next?.node,
                    nextNode2 = element.next?.next?.node,
                    nextNode3 = element.next?.next?.next?.node,
                )
            count++
        }
        return ExpansionList(cachedNodes, localCosts, count, cachedNodeIds).also { result ->
            scratch.expansionCache.put(
                currentNode = currentNodeId,
                nextNode1 = nextNode1Id,
                nextNode2 = nextNode2Id,
                nextNode3 = nextNode3Id,
                adjustedScore = currentNode.adjustedScore,
                predecessorList = previousNodes,
                value = result,
            )
        }
    }

    private fun enqueueBackwardExpansion(
        previousNode: Node,
        localCost: Int,
        element: PathQueueElement,
        scratch: BackwardSearchScratch,
        previousNodeId: Int = scratch.nodeIds.getValue(previousNode),
    ) {
        val backwardCost = element.backwardCost + localCost
        val outputPathId = if (previousNode.tango == "BOS") {
            element.outputPathId
        } else {
            scratch.prependOutput(previousNode.tango, element.outputPathId)
        }
        val sourceMask = element.sourceMask or previousNode.candidateSource.toMask()
        if (
            !scratch.bestBackwardCostByState.putIfLower(
                nodeIdentity = previousNodeId,
                nextIdentity1 = element.nodeId,
                nextIdentity2 = element.next?.nodeId ?: -1,
                nextIdentity3 = element.next?.next?.nodeId ?: -1,
                outputPathId = outputPathId,
                sourceMask = sourceMask,
                cost = backwardCost,
            )
        ) {
            scratch.recordStateRejection()
            return
        }
        scratch.queue.add(
            scratch.queueElement(
                node = previousNode,
                priorityCost = backwardCost + previousNode.f +
                    if (scratch.outputContainsDigit(outputPathId)) 2000 else 0,
                backwardCost = backwardCost,
                next = element,
                outputPathId = outputPathId,
                sourceMask = sourceMask,
                nodeId = previousNodeId,
            ),
        )
    }

    private fun isCurrentBestBackwardState(
        element: PathQueueElement,
        scratch: BackwardSearchScratch,
    ): Boolean {
        val next = element.next ?: return true // The initial EOS element is not in the state table.
        return scratch.bestBackwardCostByState.containsExactCost(
            nodeIdentity = element.nodeId,
            nextIdentity1 = next.nodeId,
            nextIdentity2 = next.next?.nodeId ?: -1,
            nextIdentity3 = next.next?.next?.nodeId ?: -1,
            outputPathId = element.outputPathId,
            sourceMask = element.sourceMask,
            cost = element.backwardCost,
        )
    }

    private fun Map<Int, List<Node>>.getEdgeCost(
        prev: Node,
        curr: Node,
        connectionMatrix: ConnectionMatrix.CostTable,
    ): Int = connectionMatrix.pathEdgeCost(prev, curr, this, posClassTableProvider)

    // Use the actual winning path, including fallback and injected homophone paths.
    // Recomputing from the surface alone would lose the second node's POS and origin.
    private fun Map<Int, List<Node>>.initialParticleDiscount(
        first: Node?,
        second: Node?,
        connectionMatrix: ConnectionMatrix.CostTable,
    ): Int {
        if (first == null || second == null || second.tango == "EOS") return 0
        val raw = connectionMatrix.cost(first.r.toInt(), second.l.toInt())
        return raw - getEdgeCost(first, second, connectionMatrix)
    }

    private fun getStringFromNode(node: Node): String {
        var tempNode = node
        val result = mutableListOf<String>()

        while (tempNode.tango != "EOS") {
            tempNode.next?.let {
                result.add(it.tango)
                tempNode = it
            }
        }

        return result.dropLast(1).joinToString("")
    }

    private fun candidateSourcesFromNode(node: Node): Sequence<CandidateSource> = sequence {
        var current = node.next
        while (current != null && current.tango != "EOS") {
            yield(current.candidateSource)
            current = current.next
        }
    }

    private fun candidateSourcesFromPath(path: PathQueueElement): Sequence<CandidateSource> =
        generateSequence(path) { it.next }
            .map { it.node }
            .filter { it.tango != "BOS" && it.tango != "EOS" }
            .map { it.candidateSource }

    private fun CandidateSource.toMask(): Int = when (this) {
        CandidateSource.LEARNED_DICTIONARY -> 1
        CandidateSource.USER_DICTIONARY -> 2
        CandidateSource.SYSTEM,
        CandidateSource.UNKNOWN,
        CandidateSource.WEAK_LEARNED_DICTIONARY -> 0
    }

    private fun candidateSourcesFromMask(mask: Int): Sequence<CandidateSource> = sequence {
        if (mask and 1 != 0) yield(CandidateSource.LEARNED_DICTIONARY)
        if (mask and 2 != 0) yield(CandidateSource.USER_DICTIONARY)
    }

    private fun categoriesFromPath(path: PathQueueElement): Set<DictionaryCategory> = buildSet {
        var current: PathQueueElement? = path
        while (current != null) {
            addAll(current.node.dictionaryCategories)
            current = current.next
        }
    }

    private fun categoriesFromNode(node: Node): Set<DictionaryCategory> = buildSet {
        var current: Node? = node
        while (current != null) {
            addAll(current.dictionaryCategories)
            current = current.next
        }
    }

    private fun resolveDictionaryOrigins(sources: Sequence<CandidateSource>): Set<CandidateDictionaryOrigin> =
        sources.mapNotNull { source ->
            when (source) {
                CandidateSource.LEARNED_DICTIONARY -> CandidateDictionaryOrigin.LEARNED_DICTIONARY
                CandidateSource.USER_DICTIONARY -> CandidateDictionaryOrigin.USER_DICTIONARY
                else -> null
            }
        }.toSet()

    private fun resolveCandidateType(
        string: String,
        sources: Sequence<CandidateSource>,
    ): Byte {
        var containsUserDictionary = false
        for (source in sources) {
            when (source) {
                CandidateSource.LEARNED_DICTIONARY ->
                    return CANDIDATE_TYPE_LEARNED_DICTIONARY

                CandidateSource.USER_DICTIONARY -> containsUserDictionary = true
                CandidateSource.SYSTEM,
                CandidateSource.UNKNOWN,
                CandidateSource.WEAK_LEARNED_DICTIONARY -> Unit
            }
        }
        if (containsUserDictionary) return CANDIDATE_TYPE_USER_DICTIONARY
        return when {
            string.isAllFullWidthNumericSymbol() -> 30.toByte()
            string.isAllHalfWidthNumericSymbol() -> 31.toByte()
            else -> 1.toByte()
        }
    }

    private fun getYomiUsedFromNode(node: Node): String {
        var tempNode = node
        val result = mutableListOf<String>()

        while (tempNode.tango != "EOS") {
            tempNode.next?.let {
                result.add(it.yomiUsed)
                tempNode = it
            }
        }

        return result.dropLast(1).joinToString("")
    }

    fun backwardAStarWithBunsetsu(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionIds: ShortArray,
        connectionMatrixSize: Int,
        n: Int,
        beamWidth: Int = 20,
        penaltyTrace: MutableList<PenaltyTrace>? = null,
        forwardDpTrace: MutableList<ForwardDpTrace>? = null,
        boundaryTrace: MutableList<BoundaryTrace>? = null,
        candidateTrace: MutableList<CandidateTrace>? = null,
        cancellationCheck: () -> Unit = {},
        sessionState: SessionState? = null,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        originalInput: String? = null,
        hasLeftContext: Boolean = false,
    ): BunsetsuCandidateResult {
        val connectionMatrix = ConnectionMatrix.fromShortArray(connectionIds, connectionMatrixSize)
        return try {
            backwardAStarWithBunsetsu(
                originalInput = originalInput,
                graph = graph,
                length = length,
                connectionMatrix = connectionMatrix,
                n = n,
                beamWidth = beamWidth,
                penaltyTrace = penaltyTrace,
                forwardDpTrace = forwardDpTrace,
                boundaryTrace = boundaryTrace,
                candidateTrace = candidateTrace,
                cancellationCheck = cancellationCheck,
                sessionState = sessionState,
                candidateSegmentCollector = candidateSegmentCollector,
                hasLeftContext = hasLeftContext,
            )
        } finally {
            connectionMatrix.releaseNativeHandle()
        }
    }

    fun backwardAStarWithBunsetsu(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        n: Int,
        beamWidth: Int = 20,
        penaltyTrace: MutableList<PenaltyTrace>? = null,
        forwardDpTrace: MutableList<ForwardDpTrace>? = null,
        boundaryTrace: MutableList<BoundaryTrace>? = null,
        candidateTrace: MutableList<CandidateTrace>? = null,
        cancellationCheck: () -> Unit = {},
        sessionState: SessionState? = null,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        originalInput: String? = null,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)? = null,
        hasLeftContext: Boolean = false,
    ): BunsetsuCandidateResult {
        cancellationCheck()
        val performanceState = sessionState?.takeIf { it.performanceProbeEnabled }
        val penaltyStartNs = if (performanceState != null) System.nanoTime() else 0L
        val incrementalMetadata = graph as? IncrementalGraphMetadata
        val mozcSegmenter = mozcSegmenterProvider()
        if (mozcSegmenter != null) {
            val reusablePenalty = sessionState?.penaltyCache?.takeIf { cached ->
                penaltyTrace == null &&
                    incrementalMetadata != null &&
                    incrementalMetadata.conversionSignature == cached.conversionSignature &&
                    cached.segmenter === mozcSegmenter &&
                    (
                        (length == cached.inputLength + 1 &&
                            incrementalMetadata.reusedThroughEndIndex == cached.inputLength) ||
                            (incrementalMetadata.graphId == cached.graphId &&
                                length < cached.inputLength &&
                                incrementalMetadata.reusedThroughEndIndex == length - 1)
                    )
            }
            if (reusablePenalty != null) {
                if (length == reusablePenalty.inputLength + 1) {
                    applyMozcPrefixSuffixPenaltyToNodes(
                        nodes = graph[reusablePenalty.inputLength].orEmpty(),
                        length = length,
                        segmenter = mozcSegmenter,
                        trace = null,
                    )
                }
                applyMozcPrefixSuffixPenaltyToNodes(
                    nodes = graph[length].orEmpty(),
                    length = length,
                    segmenter = mozcSegmenter,
                    trace = null,
                )
            } else {
                applyMozcPrefixSuffixPenalty(
                    graph = graph,
                    length = length,
                    segmenter = mozcSegmenter,
                    trace = penaltyTrace,
                )
            }
            sessionState?.penaltyCache = incrementalMetadata?.let {
                PenaltyCache(length, it.conversionSignature, mozcSegmenter, it.graphId)
            }
        } else {
            sessionState?.penaltyCache = null
        }
        if (performanceState != null) {
            performanceState.lastPenaltyNs = System.nanoTime() - penaltyStartNs
        }

        val effectiveBeamWidth = beamWidth.coerceAtLeast(1)
        val lexicalScorer = lexicalEdgeScorerProvider()
        val lexicalVersionHash = lexicalScorer.versionHash
        fun matchesBunsetsuForwardDpCache(cached: ForwardDpCache): Boolean =
            forwardDpTrace == null &&
                incrementalMetadata != null &&
                incrementalMetadata.conversionSignature == cached.conversionSignature &&
                cached.connectionMatrixIdentity == System.identityHashCode(connectionMatrix) &&
                cached.beamWidth == effectiveBeamWidth &&
                cached.lexicalVersionHash == lexicalVersionHash &&
                (
                    (length == cached.inputLength + 1 &&
                        incrementalMetadata.forwardDpReusableThroughEndIndex == cached.inputLength) ||
                        (sessionState != null &&
                            incrementalMetadata.graphId == cached.graphId &&
                            length < cached.inputLength &&
                            incrementalMetadata.forwardDpReusableThroughEndIndex == length - 1)
                )

        val activeCache = if (sessionState != null) sessionState.forwardDpCache else forwardDpCache
        val reusableForwardDp = activeCache?.takeIf(::matchesBunsetsuForwardDpCache)
            ?: sessionState?.previousForwardDpCache?.takeIf(::matchesBunsetsuForwardDpCache)
        if (sessionState?.performanceProbeEnabled == true) {
            sessionState.lastForwardDpReused = reusableForwardDp != null
        }
        val forwardDpStartPosition = if (reusableForwardDp != null) {
            reusableForwardDp.nodesBeforePreviousEnd.forEach { (position, nodes) ->
                graph[position] = nodes
            }
            if (length < reusableForwardDp.inputLength) length else reusableForwardDp.inputLength
        } else {
            1
        }

        // Phase 1 C++ native fast path for backwardAStarWithBunsetsu (100% bit-exact parity)
        if (
            forwardDpTrace == null &&
            boundaryTrace == null &&
            candidateTrace == null &&
            sessionState?.afterForwardDpForTest == null &&
            !ConverterNativeBridge.disableNativeBunsetsuForTest &&
            ConverterNativeBridge.isAvailable
        ) {
            val nativeBunsetsu = ConverterNativeBridge.withNativeReadLock {
                if (connectionMatrix.isNativeHandleReleased) {
                    throw ConnectionMatrix.DictionaryReloadedException(
                        "ConnectionMatrix released during dictionary reload"
                    )
                }
                val connHandleForBunsetsu = connectionMatrix.nativeHandle
                if (connHandleForBunsetsu == 0L) {
                    null
                } else {
                    trySolveNativeViterbiAStarWithBunsetsu(
                        connHandle = connHandleForBunsetsu,
                        lexHandle = lexicalScorer.nativeHandle,
                        mozcSegmenter = mozcSegmenter,
                        boundaryMode = mozcBoundaryModeProvider(),
                        graph = graph,
                        length = length,
                        forwardDpStartPosition = forwardDpStartPosition,
                        connectionMatrix = connectionMatrix,
                        lexicalScorer = lexicalScorer,
                        lexicalVersionHash = lexicalVersionHash,
                        incrementalMetadata = incrementalMetadata,
                        sessionState = sessionState,
                        effectiveBeamWidth = effectiveBeamWidth,
                        n = n,
                        ngramRuleScorer = ngramRuleScorerProvider(),
                        systemNgramDictionary = systemNgramDictionaryProvider(),
                        originalInput = originalInput,
                        candidateSegmentCollector = candidateSegmentCollector,
                        chunkLatticeCollector = chunkLatticeCollector,
                        hasLeftContext = hasLeftContext,
                        cancellationCheck = cancellationCheck,
                    )
                }
            }
            if (nativeBunsetsu != null) {
                return nativeBunsetsu
            }
        }

        val forwardDpStartNs = if (performanceState != null) System.nanoTime() else 0L
        forwardDpTraceSink = forwardDpTrace
        try {
            forwardDp(
                graph = graph,
                length = length,
                connectionMatrix = connectionMatrix,
                beamWidth = effectiveBeamWidth,
                startPosition = forwardDpStartPosition,
                cancellationCheck = cancellationCheck,
                lexicalScorer = lexicalScorer,
            )
        } finally {
            forwardDpTraceSink = null
        }
        if (performanceState != null) {
            performanceState.lastForwardDpNs = System.nanoTime() - forwardDpStartNs
        }
        sessionState?.afterForwardDpForTest?.invoke()

        val updatedCache = if (incrementalMetadata != null) {
            incrementalMetadata.markForwardDpCommitted(length)
            ForwardDpCache(
                inputLength = length,
                conversionSignature = incrementalMetadata.conversionSignature,
                connectionMatrixIdentity = System.identityHashCode(connectionMatrix),
                beamWidth = effectiveBeamWidth,
                nodesBeforePreviousEnd = if (sessionState != null) {
                    emptyMap()
                } else {
                    (0 until length).associateWithTo(LinkedHashMap()) { position ->
                        graph[position]?.toMutableList() ?: mutableListOf()
                    }
                },
                lexicalVersionHash = lexicalVersionHash,
                graphId = incrementalMetadata.graphId,
            )
        } else {
            null
        }
        if (sessionState != null) {
            sessionState.publishForwardDpCache(updatedCache)
        } else {
            forwardDpCache = updatedCache
        }
        val backwardSearchStartNs = if (performanceState != null) System.nanoTime() else 0L
        var completedQueueElementCount = 0
        var completedStateRejectionCount = 0
        var completedExpansionCacheHitCount = 0
        var completedExpansionCacheMissCount = 0
        fun retainCurrentSearchCounters(scratch: BackwardSearchScratch) {
            completedQueueElementCount += scratch.queueElementCount()
            completedStateRejectionCount += scratch.stateRejectionCount
            completedExpansionCacheHitCount += scratch.expansionCacheHitCount
            completedExpansionCacheMissCount += scratch.expansionCacheMissCount
        }
        fun recordBackwardSearchDuration() {
            if (performanceState != null) {
                performanceState.lastBackwardSearchNs = System.nanoTime() - backwardSearchStartNs
                val scratch = performanceState.backwardSearchScratch
                performanceState.lastQueueElementCount =
                    completedQueueElementCount + scratch.queueElementCount()
                performanceState.lastStateRejectionCount =
                    completedStateRejectionCount + scratch.stateRejectionCount
                performanceState.lastExpansionCacheHitCount =
                    completedExpansionCacheHitCount + scratch.expansionCacheHitCount
                performanceState.lastExpansionCacheMissCount =
                    completedExpansionCacheMissCount + scratch.expansionCacheMissCount
            }
        }

        val boundaryMode = mozcBoundaryModeProvider()
        val boundaryChecker = mozcSegmenter?.let {
            MozcBoundaryChecker(
                segmenter = it,
                mode = boundaryMode,
            )
        }

        val resultFinal = mutableListOf<Candidate>()
        val splitPatterns = mutableListOf<List<Int>>()
        val splitPatternByCandidateString = linkedMapOf<String, List<Int>>()
        val localSplits = linkedMapOf<String, List<Int>>()
        val localSegments = if (candidateSegmentCollector != null) HashMap<String, List<CandidateConversionSegment>>() else null
        val foundStrings = HashSet<String>()
        val seedPaths = if (n >= 8 && length >= 4) ArrayList<SeedNodePath>(MAX_HOMOPHONE_SEED_PATHS) else null
        val ngramRuleScorer = ngramRuleScorerProvider()
        val systemNgramDictionary = systemNgramDictionaryProvider()
        val systemNgramMatchedCandidates = SmallSystemNgramMatchSet()
        var standaloneMatched = false
        val standaloneMayAffectCandidates = graph[length]?.any {
            systemNgramDictionary.matchesStandaloneNode(it, originalInput)
        } == true
        val systemNgramMayAffectCandidates = standaloneMayAffectCandidates ||
            systemNgramDictionary.ruleCount != 0 &&
                latticeMayContainSystemNgram(
                    graph = graph,
                    length = length,
                    dictionary = systemNgramDictionary,
                )
        val tailPredActive = graph[length]?.any {
            (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
        } == true
        val systemNgramSafetyCandidateCount = if (systemNgramDictionary.ruleCount == 0) {
            n
        } else {
            maxOf(n * 4, 32).coerceAtMost(64)
        }
        val baseCandidateCount = if (!systemNgramMayAffectCandidates) {
            n
        } else {
            systemNgramSafetyCandidateCount
        }
        val internalCandidateCount = if (tailPredActive) {
            maxOf(baseCandidateCount, n + 8, 16)
        } else {
            baseCandidateCount
        }
        val returnLimit = if (tailPredActive) internalCandidateCount else n
        val minRequiredNonPred = if (tailPredActive) minOf(n, if (n >= 8) 5 else 3) else 0
        val maxTailPredKept = maxOf(n, MAX_TAIL_PRED_A_STAR_RESULTS)

        val searchScratch = sessionState?.backwardSearchScratch ?: BackwardSearchScratch()
        val posClassTable = posClassTableProvider()
        searchScratch.begin(
            graph = graph,
            preserveNodeIds = sessionState != null && reusableForwardDp != null,
            connectionMatrix = connectionMatrix,
            ngramRuleScorer = ngramRuleScorer,
            mozcSegmenter = mozcSegmenter,
            boundaryMode = boundaryMode,
        )
        searchScratch.filterState.begin(internalCandidateCount, originalInput, hasLeftContext)
        val pQueue = searchScratch.queue

        graph[length + 1]?.get(0)?.let {
            pQueue.add(
                searchScratch.queueElement(
                    node = it,
                    priorityCost = 0,
                    backwardCost = 0,
                    next = null,
                    outputPathId = 0,
                    sourceMask = 0,
                ),
            )
        }
            ?: return BunsetsuCandidateResult(emptyList(), emptyList()).also {
                recordBackwardSearchDuration()
            }

        var cancellationPollCounter = 0
        var nonPredCount = 0
        var tailPredCount = 0
        var distinctBosPaths = 0
        val rejectedStrings = HashSet<String>()
        var hasFallback = false
        var firstRetries = 0
        var fallbackElement: PathQueueElement? = null
        var fallbackString = ""
        var fallbackYomi = ""
        var fallbackNodes: List<Node> = emptyList()
        var fallbackCost = 0
        var fallbackMask = 0
        var fallbackIsTailPred = false
        fun allUserOrLearned(nodes: List<Node>): Boolean =
            nodes.isNotEmpty() && nodes.all {
                it.candidateSource == CandidateSource.USER_DICTIONARY ||
                    it.candidateSource == CandidateSource.LEARNED_DICTIONARY
            }
        fun addAccepted(
            element: PathQueueElement,
            surface: String,
            yomi: String,
            realNodes: List<Node>,
            cost: Int,
            mask: Int,
            isTailPred: Boolean,
        ) {
            if (!foundStrings.add(surface)) return
            distinctBosPaths++
            val shouldKeep = !tailPredActive || !isTailPred || tailPredCount < maxTailPredKept
            if (shouldKeep) {
                localSegments?.set(
                    surface,
                    getConversionSegmentsFromPath(element),
                )
                if (pathMatchesSystemNgram(element, systemNgramDictionary)) {
                    systemNgramMatchedCandidates.add(surface)
                }
                val bunsetsuPositions = getBunsetsuPositionsFromPath(element)
                if (
                    splitPatterns.none { it == bunsetsuPositions } &&
                    splitPatterns.size < MAX_BUNSETSU_SPLIT_PATTERNS
                ) {
                    splitPatterns.add(bunsetsuPositions)
                }
                localSplits[surface] = bunsetsuPositions

                val candidate = Candidate(
                    string = surface,
                    type = resolveCandidateType(
                        string = surface,
                        sources = candidateSourcesFromMask(element.sourceMask),
                    ),
                    dictionaryOrigins = resolveDictionaryOrigins(candidateSourcesFromMask(element.sourceMask)),
                    length = length.toUByte(),
                    dictionaryCategories = categoriesFromPath(element),
                    yomi = yomi,
                    correctionMask = mask,
                    tailIncompleteSignal = !isTailPred &&
                        hasTailIncompleteSignal(element, connectionMatrix),
                    score = cost,
                    leftId = element.next?.node?.l,
                    rightId = lastRealNodeFromPath(element)?.r ?: element.next?.node?.r,
                    fullLength = length,
                    hasProperNounPerson = hasProperNounPerson(realNodes, posClassTable),
                    lexicalKanaDeletionMask = lexicalKanaDeletionMask(realNodes, posClassTable),
                    initialParticleDiscount = graph.initialParticleDiscount(realNodes.getOrNull(0), realNodes.getOrNull(1), connectionMatrix),
                )
                resultFinal.add(candidate)
                if (isTailPred) tailPredCount++ else nonPredCount++
                if (seedPaths != null && seedPaths.size < MAX_HOMOPHONE_SEED_PATHS) {
                    val halfCap = MAX_HOMOPHONE_SEED_PATHS / 2
                    val needKind = !tailPredActive ||
                        seedPaths.count { it.isTailPred == isTailPred } < halfCap
                    if (needKind && realNodes.size >= 2) {
                        seedPaths.add(
                            SeedNodePath(
                                nodes = realNodes,
                                totalCost = cost,
                                isTailPred = isTailPred,
                            )
                        )
                    }
                }
            }
        }
        fun flushFallback() {
            val fbElem = fallbackElement ?: return
            if (!hasFallback || searchScratch.filterState.hasTop1) return
            hasFallback = false
            NBestCandidateFilter.recordTop1(
                state = searchScratch.filterState,
                nodes = fallbackNodes,
                totalCost = fallbackCost,
                connectionMatrix = connectionMatrix,
                mozcSegmenter = mozcSegmenter,
                posClassTable = posClassTable,
            )
            addAccepted(
                element = fbElem,
                surface = fallbackString,
                yomi = fallbackYomi,
                realNodes = fallbackNodes,
                cost = fallbackCost,
                mask = fallbackMask,
                isTailPred = fallbackIsTailPred,
            )
        }
        fun finishIfReady(): BunsetsuCandidateResult? {
            val tailQuotaSatisfied = !tailPredActive ||
                nonPredCount >= minRequiredNonPred ||
                distinctBosPaths >= MAX_TAIL_PRED_A_STAR_POPS
            val enoughCandidates = resultFinal.size >= returnLimit && tailQuotaSatisfied
            val systemRuleAlreadyMatched = systemNgramMatchedCandidates.isNotEmpty()
            if (
                systemNgramDictionary.ruleCount != 0 && !systemNgramMayAffectCandidates
            ) {
                if (enoughCandidates || (tailPredActive && distinctBosPaths >= MAX_TAIL_PRED_A_STAR_POPS)) {
                    retainCurrentSearchCounters(searchScratch)
                    val preservedSplitPatterns = collectBunsetsuSplitPatterns(
                        graph = graph,
                        length = length,
                        initialPatterns = splitPatterns,
                        connectionMatrix = connectionMatrix,
                        ngramRuleScorer = ngramRuleScorer,
                        boundaryChecker = boundaryChecker,
                        mozcSegmenter = mozcSegmenter,
                        boundaryMode = boundaryMode,
                        scratch = searchScratch,
                        cancellationCheck = cancellationCheck,
                    )
                    val ranked = mergeBunsetsuHomophoneAlternatives(
                        ranked = rankSystemNgramCandidates(
                            ensureNonPredictionFallback(
                                resultFinal = resultFinal,
                                foundStrings = foundStrings,
                                tailPredActive = tailPredActive,
                                graph = graph,
                                length = length,
                                connectionMatrix = connectionMatrix,
                                originalInput = originalInput,
                                dictionary = systemNgramDictionary,
                                candidateSegmentCollector = localSegments,
                                splitPatternByCandidateString = localSplits,
                            ),
                            systemNgramMatchedCandidates,
                            returnLimit,
                        ),
                        seedPaths = seedPaths,
                        graph = graph,
                        length = length,
                        n = returnLimit,
                        tailPredActive = tailPredActive,
                        connectionMatrix = connectionMatrix,
                        ngramRuleScorer = ngramRuleScorer,
                        boundaryChecker = boundaryChecker,
                        foundStrings = foundStrings,
                        originalInput = originalInput,
                        dictionary = systemNgramDictionary,
                        candidateSegmentCollector = candidateSegmentCollector,
                        chunkLatticeCollector = chunkLatticeCollector,
                        splitPatternByCandidateString = splitPatternByCandidateString,
                        localSegments = localSegments,
                        localSplits = localSplits,
                        filterState = searchScratch.filterState,
                        mozcSegmenter = mozcSegmenter,
                        posClassTable = posClassTable,
                    )
                    recordBackwardSearchDuration()
                    return BunsetsuCandidateResult(
                        candidates = ranked,
                        splitPatterns = preservedSplitPatterns,
                        splitPatternByCandidateString = splitPatternByCandidateString,
                        systemNgramMatchedCandidates = systemNgramMatchedCandidates,
                    )
                }
            } else if (
                (resultFinal.size >= internalCandidateCount && tailQuotaSatisfied) ||
                    (tailPredActive && distinctBosPaths >= MAX_TAIL_PRED_A_STAR_POPS) ||
                    (!tailPredActive && enoughCandidates && systemRuleAlreadyMatched &&
                        (!standaloneMayAffectCandidates || standaloneMatched))
            ) {
                val ranked = mergeBunsetsuHomophoneAlternatives(
                    ranked = rankSystemNgramCandidates(
                        ensureNonPredictionFallback(
                            resultFinal = resultFinal,
                            foundStrings = foundStrings,
                            tailPredActive = tailPredActive,
                            graph = graph,
                            length = length,
                            connectionMatrix = connectionMatrix,
                            originalInput = originalInput,
                            dictionary = systemNgramDictionary,
                            candidateSegmentCollector = localSegments,
                            splitPatternByCandidateString = localSplits,
                        ),
                        systemNgramMatchedCandidates,
                        returnLimit,
                    ),
                    seedPaths = seedPaths,
                    graph = graph,
                    length = length,
                    n = returnLimit,
                    tailPredActive = tailPredActive,
                    connectionMatrix = connectionMatrix,
                    ngramRuleScorer = ngramRuleScorer,
                    boundaryChecker = boundaryChecker,
                    foundStrings = foundStrings,
                    originalInput = originalInput,
                    dictionary = systemNgramDictionary,
                    candidateSegmentCollector = candidateSegmentCollector,
                    chunkLatticeCollector = chunkLatticeCollector,
                    splitPatternByCandidateString = splitPatternByCandidateString,
                    localSegments = localSegments,
                    localSplits = localSplits,
                    filterState = searchScratch.filterState,
                    mozcSegmenter = mozcSegmenter,
                    posClassTable = posClassTable,
                )
                recordBackwardSearchDuration()
                return BunsetsuCandidateResult(
                    candidates = ranked,
                    splitPatterns = splitPatterns,
                    splitPatternByCandidateString = splitPatternByCandidateString,
                    systemNgramMatchedCandidates = systemNgramMatchedCandidates,
                )
            }
            return null
        }
        while (pQueue.isNotEmpty()) {
            if (cancellationPollCounter++ and 0x3f == 0) cancellationCheck()
            val element = pQueue.poll() ?: break
            val currentNode = element.node
            if (!isCurrentBestBackwardState(element, searchScratch)) continue

            if (currentNode.tango == "BOS") {
                val stringFromNode = searchScratch.outputString(element.outputPathId)
                val yomiUsedFromNode = getYomiUsedFromPath(element)
                val totalCost = element.priorityCost
                candidateTrace?.add(
                    CandidateTrace(
                        candidate = stringFromNode,
                        yomi = yomiUsedFromNode,
                        totalCost = totalCost,
                        path = getPathStringsFromPath(element),
                    ),
                )

                // Standalone matching uses the entire path, including later duplicate surfaces.
                // The node reading and surface must equal the original input. Never run this matcher over individual bunsetsu nodes.
                val singleNode = element.next
                val curStandalone = singleNode?.next?.node?.tango == "EOS" &&
                    systemNgramDictionary.matchesStandaloneNode(singleNode.node, originalInput)
                if (curStandalone) {
                    standaloneMatched = true
                    systemNgramMatchedCandidates.add(stringFromNode)
                }
                if (stringFromNode !in foundStrings) {
                    val realNodes = extractRealNodesFromPath(element)
                    val mask = correctionMaskFromPath(element)
                    val isTailPred = (mask and ConversionCorrection.TAIL_PREDICTION) != 0
                    if (searchScratch.filterState.hasTop1 &&
                        realNodes.size >= 2 &&
                        !curStandalone &&
                        // A personal segment can change the verdict for the same surface.
                        element.sourceMask == 0 &&
                        stringFromNode in rejectedStrings
                    ) {
                        continue
                    }
                    if (!searchScratch.filterState.hasTop1) {
                        val withinRetryWindow = !hasFallback ||
                            (totalCost - fallbackCost <= NBestCandidateFilter.TOP1_RETRY_COST_CAP &&
                                firstRetries < NBestCandidateFilter.MAX_FIRST_PATH_RETRIES)
                        if (withinRetryWindow) {
                            val cleanTop1 = curStandalone || allUserOrLearned(realNodes) ||
                                NBestCandidateFilter.passesTop1HardMorphotactics(
                                    nodes = realNodes,
                                    posClassTable = posClassTable,
                                    originalInput = originalInput,
                                    inputHasDigit = searchScratch.filterState.inputHasDigit,
                                )
                            if (cleanTop1) {
                                NBestCandidateFilter.recordTop1(
                                    state = searchScratch.filterState,
                                    nodes = realNodes,
                                    totalCost = totalCost,
                                    connectionMatrix = connectionMatrix,
                                    mozcSegmenter = mozcSegmenter,
                                    posClassTable = posClassTable,
                                )
                                hasFallback = false
                                addAccepted(element, stringFromNode, yomiUsedFromNode, realNodes, totalCost, mask, isTailPred)
                                finishIfReady()?.let { return it }
                                continue
                            } else if (!hasFallback) {
                                hasFallback = true
                                firstRetries = 0
                                fallbackElement = element
                                fallbackString = stringFromNode
                                fallbackYomi = yomiUsedFromNode
                                fallbackNodes = realNodes
                                fallbackCost = totalCost
                                fallbackMask = mask
                                fallbackIsTailPred = isTailPred
                                continue
                            } else {
                                firstRetries++
                                if (firstRetries < NBestCandidateFilter.MAX_FIRST_PATH_RETRIES) {
                                    continue
                                }
                                flushFallback()
                                finishIfReady()?.let { return it }
                                if (stringFromNode == fallbackString) continue
                            }
                        } else {
                            flushFallback()
                            finishIfReady()?.let { return it }
                            if (stringFromNode == fallbackString) continue
                        }
                    }

                    val verdict = NBestCandidateFilter.evaluateCandidate(
                        state = searchScratch.filterState,
                        nodes = realNodes,
                        totalCost = totalCost,
                        connectionMatrix = connectionMatrix,
                        mozcSegmenter = mozcSegmenter,
                        posClassTable = posClassTable,
                        originalInput = originalInput,
                        isStandaloneUnigram = curStandalone,
                        countTrialAndAllowStop = true,
                        allowStopEnumeration = true,
                    )
                    if (verdict == NBestCandidateFilter.Verdict.STOP_ENUMERATION) break
                    if (verdict == NBestCandidateFilter.Verdict.BAD_CANDIDATE) {
                        if (realNodes.size >= 2) rejectedStrings.add(stringFromNode)
                        continue
                    }
                    addAccepted(element, stringFromNode, yomiUsedFromNode, realNodes, totalCost, mask, isTailPred)
                }

                finishIfReady()?.let { return it }
            } else {
                if (sessionState != null && boundaryTrace == null) {
                    val expansions = cachedBackwardExpansions(
                        graph = graph,
                        element = element,
                        connectionMatrix = connectionMatrix,
                        ngramRuleScorer = ngramRuleScorer,
                        boundaryChecker = boundaryChecker,
                        scratch = searchScratch,
                        lexicalScorer = lexicalScorer,
                    )
                    for (index in 0 until expansions.size) {
                        enqueueBackwardExpansion(
                            previousNode = checkNotNull(expansions.previousNodes[index]),
                            previousNodeId = expansions.previousNodeIds[index],
                            localCost = expansions.localCosts[index],
                            element = element,
                            scratch = searchScratch,
                        )
                    }
                } else {
                    val prevNodes = getPrevNodes2(
                        graph = graph,
                        node = currentNode,
                        startPosition = currentNode.sPos,
                    )
                    val currLexId = if (lexicalScorer.isReady && currentNode.tango != "EOS") {
                        lexicalScorer.lookupId(currentNode.tango)
                    } else {
                        -1
                    }
                    for (prevNode in prevNodes) {
                        if (boundaryChecker != null) {
                            val isEdge = prevNode.mozcNodeType == MozcNodeType.BOS ||
                                currentNode.mozcNodeType == MozcNodeType.EOS
                            val result = boundaryChecker.check(prevNode, currentNode, isEdge)
                            boundaryTrace?.add(
                                BoundaryTrace(
                                    leftTango = prevNode.tango,
                                    rightTango = currentNode.tango,
                                    leftRid = prevNode.r.toInt(),
                                    rightLid = currentNode.l.toInt(),
                                    isEdge = isEdge,
                                    isSingleSegment = boundaryMode == MozcBoundaryMode.ONLY_EDGE,
                                    result = result.name,
                                ),
                            )
                            if (result == MozcBoundaryCheckResult.INVALID) continue
                        }
                        val lexCost = if (currLexId >= 0 && prevNode.lastContentLexId >= 0) {
                            lexicalScorer.edgeCost(prevNode.lastContentLexId, currLexId)
                        } else {
                            0
                        }
                        val localCost = graph.getEdgeCost(prevNode, currentNode, connectionMatrix) +
                            currentNode.adjustedScore + lexCost + ngramRuleScorer.score(
                                prevNode = prevNode,
                                currentNode = currentNode,
                                nextNode1 = element.next?.node,
                                nextNode2 = element.next?.next?.node,
                                nextNode3 = element.next?.next?.next?.node,
                            )
                        enqueueBackwardExpansion(prevNode, localCost, element, searchScratch)
                    }
                }
            }
        }

        if (hasFallback && !searchScratch.filterState.hasTop1) {
            flushFallback()
        }

        val ranked = mergeBunsetsuHomophoneAlternatives(
            ranked = rankSystemNgramCandidates(
                ensureNonPredictionFallback(
                    resultFinal = resultFinal,
                    foundStrings = foundStrings,
                    tailPredActive = tailPredActive,
                    graph = graph,
                    length = length,
                    connectionMatrix = connectionMatrix,
                    originalInput = originalInput,
                    dictionary = systemNgramDictionary,
                    candidateSegmentCollector = localSegments,
                    splitPatternByCandidateString = localSplits,
                ),
                systemNgramMatchedCandidates,
                returnLimit,
            ),
            seedPaths = seedPaths,
            graph = graph,
            length = length,
            n = returnLimit,
            tailPredActive = tailPredActive,
            connectionMatrix = connectionMatrix,
            ngramRuleScorer = ngramRuleScorer,
            boundaryChecker = boundaryChecker,
            foundStrings = foundStrings,
            originalInput = originalInput,
            dictionary = systemNgramDictionary,
            candidateSegmentCollector = candidateSegmentCollector,
            chunkLatticeCollector = chunkLatticeCollector,
            splitPatternByCandidateString = splitPatternByCandidateString,
            localSegments = localSegments,
            localSplits = localSplits,
            filterState = searchScratch.filterState,
            mozcSegmenter = mozcSegmenter,
            posClassTable = posClassTable,
        )
        recordBackwardSearchDuration()
        return BunsetsuCandidateResult(
            candidates = ranked,
            splitPatterns = splitPatterns,
            splitPatternByCandidateString = splitPatternByCandidateString,
            systemNgramMatchedCandidates = systemNgramMatchedCandidates,
        )
    }

    fun backwardAStarWithBunsetsuWithLog(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionIds: ShortArray,
        connectionMatrixSize: Int,
        n: Int,
        beamWidth: Int = 20,
    ): Pair<List<Candidate>, List<Int>> = backwardAStarWithBunsetsuWithLog(
        graph = graph,
        length = length,
        connectionMatrix = ConnectionMatrix.fromShortArray(connectionIds, connectionMatrixSize),
        n = n,
        beamWidth = beamWidth,
    )

    fun backwardAStarWithBunsetsuWithLog(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        n: Int,
        beamWidth: Int = 20,
    ): Pair<List<Candidate>, List<Int>> {
        val totalStartTime = System.currentTimeMillis()
        Timber.d("▼ backwardAStarWithBunsetsu 開始 (入力長: $length)")

        val forwardDpStartTime = System.currentTimeMillis()

        forwardDpWithLog(
            graph = graph,
            length = length,
            connectionMatrix = connectionMatrix,
            beamWidth = beamWidth.coerceAtLeast(1),
        )

        val forwardDpTime = System.currentTimeMillis() - forwardDpStartTime
        Timber.d("  ├─ forwardDp 処理時間: ${forwardDpTime}ms")

        val backwardAStarStartTime = System.currentTimeMillis()

        val resultFinal = mutableListOf<Candidate>()
        var bestBunsetsuPositions: List<Int> = emptyList()
        val foundStrings = HashSet<String>()
        val ngramRuleScorer = ngramRuleScorerProvider()

        val pQueue: PriorityQueue<Pair<Node, Int>> =
            PriorityQueue(
                compareBy<Pair<Node, Int>> { it.second }
                    .thenBy { it.first.sPos }
                    .thenBy { it.first.len }
                    .thenBy(tiedNodeOrder) { it.first },
            )

        graph[length + 1]?.get(0)?.let { pQueue.add(Pair(it, 0)) }
            ?: return Pair(emptyList(), emptyList())

        var loopCount = 0
        var maxQueueSize = 0

        while (pQueue.isNotEmpty()) {
            loopCount++
            maxQueueSize = maxOf(maxQueueSize, pQueue.size)

            val node = pQueue.poll() ?: break

            if (node.first.tango == "BOS") {
                val stringFromNode = getStringFromNode(node.first)
                val yomiUsedFromNode = getYomiUsedFromNode(node.first)
                val bunsetsuPositions = getBunsetsuPositions(node.first)

                if (foundStrings.add(stringFromNode)) {
                    if (resultFinal.isEmpty()) {
                        bestBunsetsuPositions = bunsetsuPositions
                    }

                    val candidate = Candidate(
                        string = stringFromNode,
                        type = resolveCandidateType(
                            string = stringFromNode,
                            sources = candidateSourcesFromNode(node.first),
                        ),
                        dictionaryOrigins = resolveDictionaryOrigins(candidateSourcesFromNode(node.first)),
                        dictionaryCategories = categoriesFromNode(node.first),
                        yomi = yomiUsedFromNode,
                        correctionMask = correctionMaskFromNode(node.first),
                        length = length.toUByte(),
                        score = if (stringFromNode.any { it.isDigit() }) {
                            node.second + 2000
                        } else {
                            node.second
                        },
                        leftId = node.first.next?.l,
                        rightId = lastRealNodeFromNode(node.first)?.r ?: node.first.next?.r,
                        fullLength = length,
                        hasProperNounPerson = hasProperNounPersonFromNode(node.first, posClassTableProvider()),
                        lexicalKanaDeletionMask = lexicalKanaDeletionMaskFromNode(node.first, posClassTableProvider()),
                        initialParticleDiscount = graph.initialParticleDiscount(node.first.next, node.first.next?.next, connectionMatrix),
                    )
                    resultFinal.add(candidate)
                }

                if (resultFinal.size >= n) {
                    val backwardAStarTime = System.currentTimeMillis() - backwardAStarStartTime
                    val totalTime = System.currentTimeMillis() - totalStartTime
                    Timber.d("  ├─ 後方A*探索 処理時間: ${backwardAStarTime}ms (早期リターン)")
                    Timber.d("  │  ├─ ループ回数: $loopCount 回")
                    Timber.d("  │  └─ pQueue最大サイズ: $maxQueueSize")
                    Timber.d("▼ backwardAStarWithBunsetsu 完了 (全体: ${totalTime}ms)")
                    return Pair(resultFinal, bestBunsetsuPositions)
                }
            } else {
                val prevNodes = getPrevNodes2(
                    graph = graph,
                    node = node.first,
                    startPosition = node.first.sPos,
                )

                for (prevNode in prevNodes) {
                    val edgeScore = graph.getEdgeCost(prevNode, node.first, connectionMatrix)

                    val ngramAdjustment = ngramRuleScorer.score(
                        prevNode = prevNode,
                        currentNode = node.first,
                        nextNode1 = node.first.next,
                        nextNode2 = node.first.next?.next,
                        nextNode3 = node.first.next?.next?.next,
                    )

                    prevNode.g = node.first.g + edgeScore + node.first.adjustedScore + ngramAdjustment
                    prevNode.next = node.first

                    val result2 = Pair(prevNode, prevNode.g + prevNode.f)
                    pQueue.add(result2)
                }
            }
        }

        val backwardAStarTime = System.currentTimeMillis() - backwardAStarStartTime
        val totalTime = System.currentTimeMillis() - totalStartTime
        Timber.d("  ├─ 後方A*探索 処理時間: ${backwardAStarTime}ms")
        Timber.d("  │  ├─ ループ回数: $loopCount 回")
        Timber.d("  │  └─ pQueue最大サイズ: $maxQueueSize")
        Timber.d("▼ backwardAStarWithBunsetsu 完了 (全体: ${totalTime}ms)")

        return Pair(resultFinal.sortedBy { it.score }, bestBunsetsuPositions)
    }

    private fun applyMozcPrefixSuffixPenalty(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        segmenter: MozcSegmenter,
        trace: MutableList<PenaltyTrace>?,
    ) {
        graph.values.forEach { nodes ->
            applyMozcPrefixSuffixPenaltyToNodes(nodes, length, segmenter, trace)
        }
    }

    private fun applyMozcPrefixSuffixPenaltyToNodes(
        nodes: List<Node>,
        length: Int,
        segmenter: MozcSegmenter,
        trace: MutableList<PenaltyTrace>?,
    ) {
        nodes.forEach { node -> applyMozcPrefixSuffixPenaltyToNode(node, length, segmenter, trace) }
    }

    private fun applyMozcPrefixSuffixPenaltyToNode(
        node: Node,
        length: Int,
        segmenter: MozcSegmenter,
        trace: MutableList<PenaltyTrace>?,
    ) {
        if (node.mozcNodeType != MozcNodeType.NOR) {
            node.adjustedScore = node.score
            return
        }

        val prefixPenalty = when {
            node.sPos != 0 -> 0
            ExactInputPenaltyPolicy.shouldZeroPrefixPenalty(node, length) -> 0
            else -> segmenter.getPrefixPenalty(node.l.toInt())
        }
        val suffixPenalty = if (node.sPos + node.len.toInt() == length) {
            segmenter.getSuffixPenalty(node.r.toInt())
        } else {
            0
        }

        node.adjustedScore = node.score + prefixPenalty + suffixPenalty
        if (prefixPenalty != 0 || suffixPenalty != 0) {
            trace?.add(
                PenaltyTrace(
                    tango = node.tango,
                    yomiUsed = node.yomiUsed,
                    startPos = node.sPos,
                    endPos = node.sPos + node.len.toInt(),
                    leftId = node.l.toInt(),
                    rightId = node.r.toInt(),
                    baseCost = node.score,
                    prefixPenalty = prefixPenalty,
                    suffixPenalty = suffixPenalty,
                    adjustedCost = node.adjustedScore,
                ),
            )
        }
    }

    private fun getPathFromNode(node: Node): List<String> {
        var tempNode = node
        val result = mutableListOf<String>()

        while (tempNode.tango != "EOS") {
            tempNode.next?.let {
                if (it.tango != "EOS") {
                    result.add(it.tango)
                }
                tempNode = it
            } ?: break
        }

        return result
    }

    private fun getStringFromPath(path: PathQueueElement): String {
        val result = StringBuilder()
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                result.append(node.tango)
            }
            current = current.next
        }
        return result.toString()
    }

    private fun rankSystemNgramCandidates(
        candidates: List<Candidate>,
        matched: Set<String>,
        requested: Int,
    ): List<Candidate> = candidates.sortedWith(
        compareByDescending<Candidate> { it.string in matched }.thenBy { it.score },
    ).take(requested)

    private fun trySolveNativeViterbiAStarWithBunsetsu(
        connHandle: Long,
        lexHandle: Long,
        mozcSegmenter: MozcSegmenter?,
        boundaryMode: MozcBoundaryMode,
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        forwardDpStartPosition: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        lexicalScorer: LexicalEdgeScorer,
        lexicalVersionHash: Int,
        incrementalMetadata: IncrementalGraphMetadata?,
        sessionState: SessionState?,
        effectiveBeamWidth: Int,
        n: Int,
        ngramRuleScorer: NgramRuleScorer,
        systemNgramDictionary: SystemNgramDictionary,
        originalInput: String?,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)?,
        hasLeftContext: Boolean = false,
        cancellationCheck: () -> Unit,
    ): BunsetsuCandidateResult? {
        val mozcHandle = mozcSegmenter?.nativeHandle ?: 0L
        if (mozcSegmenter != null && mozcHandle == 0L) return null
        val nativeBoundaryMode = if (mozcSegmenter == null) {
            0
        } else {
            when (boundaryMode) {
                MozcBoundaryMode.STRICT -> 1
                MozcBoundaryMode.ONLY_MID -> 2
                MozcBoundaryMode.ONLY_EDGE -> 3
            }
        }

        val numPositions = length + 2
        val posOffsets = IntArray(numPositions + 1)
        var totalNodes = 0
        var totalTangoChars = 0
        for (p in 0 until numPositions) {
            posOffsets[p] = totalNodes
            val list = if (p == 0) {
                graph[0]?.takeIf { it.isNotEmpty() } ?: bosNodes
            } else {
                graph[p].orEmpty()
            }
            totalNodes += list.size
            for (k in 0 until list.size) {
                totalTangoChars += list[k].tango.length
            }
        }
        posOffsets[numPositions] = totalNodes
        if (totalNodes == 0) return null

        val standaloneMayAffect = graph[length]?.any {
            systemNgramDictionary.matchesStandaloneNode(it, originalInput)
        } == true
        val tailPredActive = graph[length]?.any {
            (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
        } == true
        val systemNgramMayAffectPre = standaloneMayAffect ||
            (systemNgramDictionary.ruleCount != 0 && latticeMayContainSystemNgram(graph, length, systemNgramDictionary))
        val systemNgramSafetyCount = if (systemNgramDictionary.ruleCount == 0) n else maxOf(n * 4, 32).coerceAtMost(64)
        val baseCountPre = if (!systemNgramMayAffectPre) n else systemNgramSafetyCount
        val internalCountPre = if (tailPredActive) maxOf(baseCountPre, n + 8, 16) else baseCountPre
        val minRequiredNonPred = if (tailPredActive) minOf(n, if (n >= 8) 5 else 3) else 0
        val maxTailPredKept = maxOf(n, MAX_TAIL_PRED_A_STAR_RESULTS)

        val allNodes = arrayOfNulls<Node>(totalNodes)
        val nodeL = ShortArray(totalNodes)
        val nodeR = ShortArray(totalNodes)
        val nodeAdjScore = IntArray(totalNodes)
        val nodeRawScore = IntArray(totalNodes)
        val nodeCorrMask = IntArray(totalNodes)
        val nodeFIn = IntArray(totalNodes)
        val nodePrevIn = IntArray(totalNodes) { -1 }
        val nodeSPos = IntArray(totalNodes)
        val nodeLen = ShortArray(totalNodes)
        val nodeFlags = IntArray(totalNodes)
        val nodeLexId = IntArray(totalNodes) { -1 }
        val nodeLastLexIn = IntArray(totalNodes) { -1 }
        val nodeWordClass = IntArray(totalNodes)
        val tangoUtf16 = CharArray(totalTangoChars.coerceAtLeast(1))
        val tangoOffsets = IntArray(totalNodes)
        val tangoLens = IntArray(totalNodes)

        val useLex = lexicalScorer.isReady && lexHandle != 0L
        var idx = 0
        var charCursor = 0
        for (p in 0 until numPositions) {
            val list = if (p == 0) {
                graph[0]?.takeIf { it.isNotEmpty() } ?: bosNodes
            } else {
                graph[p].orEmpty()
            }
            for (k in 0 until list.size) {
                val node = list[k]
                allNodes[idx] = node
                nodeL[idx] = node.l
                nodeR[idx] = node.r
                nodeAdjScore[idx] = node.adjustedScore
                nodeRawScore[idx] = node.score
                nodeCorrMask[idx] = node.correctionMask
                nodeFIn[idx] = node.f
                nodeSPos[idx] = node.sPos
                nodeLen[idx] = node.len
                val isBos = node.tango == "BOS"
                val isEos = node.tango == "EOS"
                val isTailPred = (node.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
                val lexId = if (useLex && !isBos && !isEos) lexicalScorer.lookupId(node.tango) else -1
                val isBridge = useLex && !isBos && !isEos && lexId < 0 && lexicalScorer.isBridgeToken(node.tango)
                val standaloneHit = standaloneMayAffect && p == length && systemNgramDictionary.matchesStandaloneNode(node, originalInput)
                var flags = (node.candidateSource.toMask() shl 8)
                if (isBos) flags = flags or 1
                if (isEos) flags = flags or 2
                if (isTailPred) flags = flags or 4
                if (isBridge) flags = flags or 8
                if (standaloneHit) flags = flags or 16
                if (node.candidateSource == CandidateSource.UNKNOWN) flags = flags or (1 shl 22)
                if (node.candidateSource == CandidateSource.SYSTEM) flags = flags or (1 shl 23)
                flags = flags or ((node.mozcNodeType.ordinal and 7) shl 16)
                if ((node.mozcAttributes and com.kazumaproject.graph.MozcNodeAttributes.STARTS_WITH_PARTICLE) != 0) {
                    flags = flags or (1 shl 19)
                }
                val yomi = node.yomiUsed
                if (yomi.isNotEmpty()) {
                    val c0 = yomi[0]
                    if (c0 in 'a'..'z' || c0 in 'A'..'Z') flags = flags or (1 shl 20)
                    val cLast = yomi[yomi.length - 1]
                    if (cLast in 'a'..'z' || cLast in 'A'..'Z') flags = flags or (1 shl 21)
                }
                nodeFlags[idx] = flags
                nodeLexId[idx] = lexId
                nodeLastLexIn[idx] = node.lastContentLexId
                nodeWordClass[idx] = ngramRuleScorer.wordClass(node)
                tangoOffsets[idx] = charCursor
                val tLen = node.tango.length
                tangoLens[idx] = tLen
                if (tLen > 0) {
                    node.tango.toCharArray(tangoUtf16, charCursor, 0, tLen)
                    charCursor += tLen
                }
                idx++
            }
        }

        val orderIdx = Array(totalNodes) { it }
        orderIdx.sortWith { a, b -> tiedNodeOrder.compare(allNodes[a]!!, allNodes[b]!!) }
        val nodeTieRank = IntArray(totalNodes)
        var currentRank = 0
        for (i in orderIdx.indices) {
            if (i > 0 && tiedNodeOrder.compare(allNodes[orderIdx[i - 1]]!!, allNodes[orderIdx[i]]!!) != 0) {
                currentRank++
            }
            nodeTieRank[orderIdx[i]] = currentRank
        }

        val params = intArrayOf(
            length,
            forwardDpStartPosition,
            effectiveBeamWidth,
            n,
            internalCountPre,
            minRequiredNonPred,
            maxTailPredKept,
            MAX_TAIL_PRED_A_STAR_POPS,
            MAX_TAIL_PRED_BEAM_AT_END,
            if (tailPredActive) 1 else 0,
            if (standaloneMayAffect) 1 else 0,
            ngramRuleScorer.requiredSuffixNodeCount,
            nativeBoundaryMode,
            1, // disable_early_standalone_break so Kotlin applies exact bunsetsu systemNgram stop rule
            if (hasLeftContext) 1 else 0,
        )

        val posClassTable = posClassTableProvider()
        val posClassHandle = posClassTable?.nativeHandle ?: 0L
        if (posClassTable != null && posClassHandle == 0L) return null

        val packed = ConverterNativeBridge.nativeSolveViterbiAStar(
            connHandle = connHandle,
            lexHandle = lexHandle,
            mozcSegmenterHandle = mozcHandle,
            params = params,
            posOffsets = posOffsets,
            nodeL = nodeL,
            nodeR = nodeR,
            nodeAdjScore = nodeAdjScore,
            nodeFIn = nodeFIn,
            nodePrevIn = nodePrevIn,
            nodeSPos = nodeSPos,
            nodeLen = nodeLen,
            nodeFlags = nodeFlags,
            nodeLexId = nodeLexId,
            nodeLastLexIn = nodeLastLexIn,
            nodeWordClass = nodeWordClass,
            nodeTieRank = nodeTieRank,
            tangoUtf16 = tangoUtf16,
            tangoOffsets = tangoOffsets,
            tangoLens = tangoLens,
            ngramRulesFlat = ngramRuleScorer.serializedRulesForNative,
            posClassTableHandle = posClassHandle,
            inputUtf16 = originalInput?.toCharArray(),
            nodeRawScore = nodeRawScore,
            nodeCorrMask = nodeCorrMask,
        ) ?: return null

        val outNumNodes = packed[0]
        val outNumPositions = packed[1]
        val survivingLen = packed[2]
        val numPaths = packed[3]
        val fwdUs = packed[5]
        val bwdUs = packed[6]
        val qElems = packed[7]
        val stateRej = packed[8]

        var cursor = 9
        val outNodeFStart = cursor; cursor += outNumNodes
        val outNodePrevStart = cursor; cursor += outNumNodes
        val outNodeLastLexStart = cursor; cursor += outNumNodes
        val outSurvPosStart = cursor; cursor += (outNumPositions + 1)
        val outSurvNodesStart = cursor; cursor += survivingLen
        val outPathOffStart = cursor; cursor += (numPaths + 1)
        val outPathCostStart = cursor; cursor += numPaths
        val outPathFlagsStart = cursor; cursor += numPaths
        val outPathNodesStart = cursor

        val dpNodeStart = posOffsets[forwardDpStartPosition.coerceAtMost(numPositions)]
        for (nid in dpNodeStart until outNumNodes) {
            val node = allNodes[nid]!!
            node.f = packed[outNodeFStart + nid]
            val prevId = packed[outNodePrevStart + nid]
            node.prev = if (prevId >= 0) allNodes[prevId] else null
            if (useLex) {
                node.lastContentLexId = packed[outNodeLastLexStart + nid]
            }
        }
        for (p in forwardDpStartPosition..length) {
            val s0 = packed[outSurvPosStart + p]
            val s1 = packed[outSurvPosStart + p + 1]
            val targetList = graph[p] ?: continue
            if (s1 - s0 != targetList.size) {
                targetList.clear()
                for (s in s0 until s1) targetList.add(allNodes[packed[outSurvNodesStart + s]]!!)
            } else {
                for (s in s0 until s1) targetList[s - s0] = allNodes[packed[outSurvNodesStart + s]]!!
            }
        }

        val updatedCache = incrementalMetadata?.let {
            it.markForwardDpCommitted(length)
            ForwardDpCache(
                inputLength = length,
                conversionSignature = it.conversionSignature,
                connectionMatrixIdentity = System.identityHashCode(connectionMatrix),
                beamWidth = effectiveBeamWidth,
                nodesBeforePreviousEnd = if (sessionState != null) {
                    emptyMap()
                } else {
                    (0 until length).associateWithTo(LinkedHashMap()) { position ->
                        graph[position]?.toMutableList() ?: mutableListOf()
                    }
                },
                lexicalVersionHash = lexicalVersionHash,
                graphId = it.graphId,
            )
        }
        if (sessionState != null) {
            sessionState.publishForwardDpCache(updatedCache)
            if (sessionState.performanceProbeEnabled) {
                sessionState.lastForwardDpNs = fwdUs.toLong() * 1000L
                sessionState.lastBackwardSearchNs = bwdUs.toLong() * 1000L
                sessionState.lastQueueElementCount = qElems
                sessionState.lastStateRejectionCount = stateRej
            }
        } else {
            forwardDpCache = updatedCache
        }

        val systemNgramMayAffectPost = standaloneMayAffect ||
            (systemNgramDictionary.ruleCount != 0 && latticeMayContainSystemNgram(graph, length, systemNgramDictionary))
        val baseCountPost = if (!systemNgramMayAffectPost) n else systemNgramSafetyCount
        val internalCountPost = if (tailPredActive) maxOf(baseCountPost, n + 8, 16) else baseCountPost
        val returnLimit = if (tailPredActive) internalCountPost else n

        val resultFinal = ArrayList<Candidate>(numPaths)
        val splitPatterns = mutableListOf<List<Int>>()
        val splitPatternByCandidateString = linkedMapOf<String, List<Int>>()
        val localSplits = linkedMapOf<String, List<Int>>()
        val localSegments = if (candidateSegmentCollector != null) HashMap<String, List<CandidateConversionSegment>>(numPaths * 2) else null
        val foundStrings = HashSet<String>(numPaths * 2)
        val systemNgramMatchedCandidates = SmallSystemNgramMatchSet()
        val seedPaths = if (n >= 8 && length >= 4) ArrayList<SeedNodePath>(MAX_HOMOPHONE_SEED_PATHS) else null
        var standaloneMatched = false
        var nonPredCount = 0
        var distinctBosPaths = 0

        val filterState = sessionState?.backwardSearchScratch?.filterState ?: NBestCandidateFilter.FilterState()
        filterState.begin(internalCountPost, originalInput, hasLeftContext)
        var top1Recorded = false
        for (pi in 0 until numPaths) {
            val p0 = packed[outPathOffStart + pi]
            val p1 = packed[outPathOffStart + pi + 1]
            val pCost = packed[outPathCostStart + pi]
            val pFlags = packed[outPathFlagsStart + pi]
            val isTailPred = (pFlags and 1) != 0
            val standaloneHit = (pFlags and 2) != 0
            val sourceMask = (pFlags ushr 8) and 0xFF

            val realNodes = ArrayList<Node>(p1 - p0)
            val surfaceSb = StringBuilder()
            val yomiSb = StringBuilder()
            var corrMask = 0
            var categories: MutableSet<DictionaryCategory>? = null
            for (k in p0 until p1) {
                val node = allNodes[packed[outPathNodesStart + k]]!!
                realNodes.add(node)
                surfaceSb.append(node.tango)
                yomiSb.append(node.yomiUsed)
                corrMask = corrMask or node.correctionMask
                if (node.dictionaryCategories.isNotEmpty()) {
                    if (categories == null) categories = LinkedHashSet()
                    categories.addAll(node.dictionaryCategories)
                }
            }
            if (!top1Recorded) {
                top1Recorded = true
                NBestCandidateFilter.recordTop1(
                    state = filterState,
                    nodes = realNodes,
                    totalCost = pCost,
                    connectionMatrix = connectionMatrix,
                    mozcSegmenter = mozcSegmenter,
                    posClassTable = posClassTable,
                )
            }
            val surface = surfaceSb.toString()
            if (standaloneHit) {
                standaloneMatched = true
                systemNgramMatchedCandidates.add(surface)
            }
            if (foundStrings.add(surface)) {
                distinctBosPaths++
                if (localSegments != null) {
                    val segs = ArrayList<CandidateConversionSegment>(realNodes.size)
                    var pos = 0
                    for (node in realNodes) {
                        val nextPos = pos + node.len.toInt()
                        segs.add(CandidateConversionSegment(pos, nextPos, node.tango))
                        pos = nextPos
                    }
                    localSegments[surface] = segs
                }
                if (realNodesMatchSystemNgram(realNodes, systemNgramDictionary)) {
                    systemNgramMatchedCandidates.add(surface)
                }
                val bunsetsuPositions = ArrayList<Int>()
                var curPos = 0
                for (node in realNodes) {
                    if (curPos > 0 && isIndependentWord(node.l)) {
                        bunsetsuPositions.add(curPos)
                    }
                    curPos += node.len.toInt()
                }
                if (splitPatterns.none { it == bunsetsuPositions } && splitPatterns.size < MAX_BUNSETSU_SPLIT_PATTERNS) {
                    splitPatterns.add(bunsetsuPositions)
                }
                localSplits[surface] = bunsetsuPositions

                val tailNode = realNodes.lastOrNull()
                val tailIncomplete = if (isTailPred || tailNode == null) {
                    false
                } else {
                    when {
                        (tailNode.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0 -> false
                        tailNode.candidateSource == CandidateSource.UNKNOWN -> true
                        (tailNode.correctionMask and (ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK)) != 0 -> true
                        else -> {
                            val eosCost = connectionMatrix.cost(tailNode.r.toInt(), 0)
                            eosCost >= HIGH_EOS_COST_THRESHOLD ||
                                (tailNode.len.toInt() == 1 && eosCost >= SINGLE_CHAR_TAIL_EOS_THRESHOLD) ||
                                (tailNode.len.toInt() <= 2 && tailNode.score >= HIGH_TAIL_WORD_COST_THRESHOLD)
                        }
                    }
                }
                val firstReal = realNodes.firstOrNull()
                val sources = candidateSourcesFromMask(sourceMask)
                resultFinal.add(
                    Candidate(
                        string = surface,
                        type = resolveCandidateType(string = surface, sources = sources),
                        dictionaryOrigins = resolveDictionaryOrigins(sources),
                        length = length.toUByte(),
                        dictionaryCategories = categories ?: emptySet(),
                        yomi = yomiSb.toString(),
                        correctionMask = corrMask,
                        tailIncompleteSignal = tailIncomplete,
                        score = pCost,
                        leftId = firstReal?.l,
                        rightId = tailNode?.r ?: firstReal?.r,
                        fullLength = length,
                        hasProperNounPerson = hasProperNounPerson(realNodes, posClassTable),
                        lexicalKanaDeletionMask = lexicalKanaDeletionMask(realNodes, posClassTable),
                        initialParticleDiscount = graph.initialParticleDiscount(realNodes.getOrNull(0), realNodes.getOrNull(1), connectionMatrix),
                    )
                )
                if (!isTailPred) nonPredCount++
                if (seedPaths != null && seedPaths.size < MAX_HOMOPHONE_SEED_PATHS && realNodes.size >= 2) {
                    val halfCap = MAX_HOMOPHONE_SEED_PATHS / 2
                    val needKind = !tailPredActive || seedPaths.count { it.isTailPred == isTailPred } < halfCap
                    if (needKind) {
                        seedPaths.add(SeedNodePath(nodes = realNodes, totalCost = pCost, isTailPred = isTailPred))
                    }
                }
            }

            val tailQuotaSatisfied = !tailPredActive || nonPredCount >= minRequiredNonPred || distinctBosPaths >= MAX_TAIL_PRED_A_STAR_POPS
            val enoughCandidates = resultFinal.size >= returnLimit && tailQuotaSatisfied
            val systemRuleAlreadyMatched = systemNgramMatchedCandidates.isNotEmpty()
            if (systemNgramDictionary.ruleCount != 0 && !systemNgramMayAffectPost) {
                if (enoughCandidates || (tailPredActive && distinctBosPaths >= MAX_TAIL_PRED_A_STAR_POPS)) {
                    val boundaryChecker = mozcSegmenter?.let { MozcBoundaryChecker(it, boundaryMode) }
                    val scratch = sessionState?.backwardSearchScratch ?: BackwardSearchScratch()
                    scratch.begin(
                        graph = graph,
                        preserveNodeIds = false,
                        connectionMatrix = connectionMatrix,
                        ngramRuleScorer = ngramRuleScorer,
                        mozcSegmenter = mozcSegmenter,
                        boundaryMode = boundaryMode,
                    )
                    val preservedSplitPatterns = collectBunsetsuSplitPatterns(
                        graph = graph,
                        length = length,
                        initialPatterns = splitPatterns,
                        connectionMatrix = connectionMatrix,
                        ngramRuleScorer = ngramRuleScorer,
                        boundaryChecker = boundaryChecker,
                        mozcSegmenter = mozcSegmenter,
                        boundaryMode = boundaryMode,
                        scratch = scratch,
                        cancellationCheck = cancellationCheck,
                    )
                    val ranked = mergeBunsetsuHomophoneAlternatives(
                        ranked = rankSystemNgramCandidates(
                            ensureNonPredictionFallback(
                                resultFinal = resultFinal,
                                foundStrings = foundStrings,
                                tailPredActive = tailPredActive,
                                graph = graph,
                                length = length,
                                connectionMatrix = connectionMatrix,
                                originalInput = originalInput,
                                dictionary = systemNgramDictionary,
                                candidateSegmentCollector = localSegments,
                                splitPatternByCandidateString = localSplits,
                            ),
                            systemNgramMatchedCandidates,
                            returnLimit,
                        ),
                        seedPaths = seedPaths,
                        graph = graph,
                        length = length,
                        n = returnLimit,
                        tailPredActive = tailPredActive,
                        connectionMatrix = connectionMatrix,
                        ngramRuleScorer = ngramRuleScorer,
                        boundaryChecker = boundaryChecker,
                        foundStrings = foundStrings,
                        originalInput = originalInput,
                        dictionary = systemNgramDictionary,
                        candidateSegmentCollector = candidateSegmentCollector,
                        chunkLatticeCollector = chunkLatticeCollector,
                        splitPatternByCandidateString = splitPatternByCandidateString,
                        localSegments = localSegments,
                        localSplits = localSplits,
                        filterState = filterState,
                        mozcSegmenter = mozcSegmenter,
                        posClassTable = posClassTable,
                    )
                    return BunsetsuCandidateResult(
                        candidates = ranked,
                        splitPatterns = preservedSplitPatterns,
                        splitPatternByCandidateString = splitPatternByCandidateString,
                        systemNgramMatchedCandidates = systemNgramMatchedCandidates,
                    )
                }
            } else if (
                (resultFinal.size >= internalCountPost && tailQuotaSatisfied) ||
                    (tailPredActive && distinctBosPaths >= MAX_TAIL_PRED_A_STAR_POPS) ||
                    (!tailPredActive && enoughCandidates && systemRuleAlreadyMatched &&
                        (!standaloneMayAffect || standaloneMatched))
            ) {
                break
            }
        }

        val boundaryChecker = mozcSegmenter?.let { MozcBoundaryChecker(it, boundaryMode) }
        val ranked = mergeBunsetsuHomophoneAlternatives(
            ranked = rankSystemNgramCandidates(
                ensureNonPredictionFallback(
                    resultFinal = resultFinal,
                    foundStrings = foundStrings,
                    tailPredActive = tailPredActive,
                    graph = graph,
                    length = length,
                    connectionMatrix = connectionMatrix,
                    originalInput = originalInput,
                    dictionary = systemNgramDictionary,
                    candidateSegmentCollector = localSegments,
                    splitPatternByCandidateString = localSplits,
                ),
                systemNgramMatchedCandidates,
                returnLimit,
            ),
            seedPaths = seedPaths,
            graph = graph,
            length = length,
            n = returnLimit,
            tailPredActive = tailPredActive,
            connectionMatrix = connectionMatrix,
            ngramRuleScorer = ngramRuleScorer,
            boundaryChecker = boundaryChecker,
            foundStrings = foundStrings,
            originalInput = originalInput,
            dictionary = systemNgramDictionary,
            candidateSegmentCollector = candidateSegmentCollector,
            chunkLatticeCollector = chunkLatticeCollector,
            splitPatternByCandidateString = splitPatternByCandidateString,
            localSegments = localSegments,
            localSplits = localSplits,
            filterState = filterState,
            mozcSegmenter = mozcSegmenter,
            posClassTable = posClassTable,
        )
        return BunsetsuCandidateResult(
            candidates = ranked,
            splitPatterns = splitPatterns,
            splitPatternByCandidateString = splitPatternByCandidateString,
            systemNgramMatchedCandidates = systemNgramMatchedCandidates,
        )
    }

    private fun realNodesMatchSystemNgram(
        realNodes: List<Node>,
        dictionary: SystemNgramDictionary,
    ): Boolean {
        if (dictionary.ruleCount == 0) return false
        for (i in realNodes.indices) {
            if (dictionary.matchesSingleNode(realNodes[i])) return true
            if (i + 1 >= realNodes.size) return false
            if (
                dictionary.matches(
                    node0 = realNodes[i],
                    node1 = realNodes[i + 1],
                    node2 = realNodes.getOrNull(i + 2),
                    node3 = realNodes.getOrNull(i + 3),
                    node4 = realNodes.getOrNull(i + 4),
                )
            ) return true
        }
        return false
    }

    private fun pathMatchesSystemNgram(
        path: PathQueueElement,
        dictionary: SystemNgramDictionary,
    ): Boolean {
        if (dictionary.ruleCount == 0) return false
        var start = path.next
        while (start != null && start.node.tango != "EOS") {
            if (dictionary.matchesSingleNode(start.node)) return true
            val second = start.next
            if (second == null || second.node.tango == "EOS") return false
            if (
                dictionary.matches(
                    node0 = start.node,
                    node1 = second.node,
                    node2 = second.next?.node,
                    node3 = second.next?.next?.node,
                    node4 = second.next?.next?.next?.node,
                )
            ) return true
            start = start.next
        }
        return false
    }

    /**
     * Proves that no packed system n-gram can occur in the pruned lattice before requesting the
     * old 32–64 candidate safety window.  Every candidate path consists of nodes whose reading
     * ranges are adjacent, so every matching rule must have a first node or first pair represented
     * by this lattice.  The packed dictionary's prefix index may return a conservative false
     * positive but never a false negative; unknown dictionary implementations keep the old search
     * path.
     */
    private fun latticeMayContainSystemNgram(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        dictionary: SystemNgramDictionary,
    ): Boolean {
        for (leftEnd in 1 until length) {
            val leftNodes = graph[leftEnd] ?: continue
            for (leftNode in leftNodes) {
                if (leftNode.sPos + leftNode.len.toInt() != leftEnd) continue
                if (dictionary.mayMatchFirstNode(leftNode)) return true
                for (rightEnd in leftEnd + 1..length) {
                    val rightNodes = graph[rightEnd] ?: continue
                    for (rightNode in rightNodes) {
                        if (
                            rightNode.sPos == leftEnd &&
                            dictionary.mayMatchFirstPair(leftNode, rightNode)
                        ) return true
                    }
                }
            }
        }
        return false
    }

    /**
     * Finds the four lowest-cost distinct bunsetsu boundary patterns without enumerating output
     * strings.  Paths with identical node context and boundary suffix have identical remaining
     * costs, so homophones can share one state while candidate search remains fully unchanged.
     */
    private fun collectBunsetsuSplitPatterns(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        initialPatterns: List<List<Int>>,
        connectionMatrix: ConnectionMatrix.CostTable,
        ngramRuleScorer: NgramRuleScorer,
        boundaryChecker: MozcBoundaryChecker?,
        mozcSegmenter: MozcSegmenter?,
        boundaryMode: MozcBoundaryMode,
        scratch: BackwardSearchScratch,
        cancellationCheck: () -> Unit,
    ): List<List<Int>> {
        scratch.begin(
            graph = graph,
            preserveNodeIds = true,
            connectionMatrix = connectionMatrix,
            ngramRuleScorer = ngramRuleScorer,
            mozcSegmenter = mozcSegmenter,
            boundaryMode = boundaryMode,
        )
        scratch.prepareSplitNodeIds(graph, ngramRuleScorer)
        val queue = scratch.queue
        val eos = graph[length + 1]?.firstOrNull() ?: return emptyList()
        queue.add(
            scratch.queueElement(
                node = eos,
                priorityCost = 0,
                backwardCost = 0,
                next = null,
                outputPathId = 0,
                sourceMask = 0,
            ),
        )
        val result = ArrayList<List<Int>>(MAX_BUNSETSU_SPLIT_PATTERNS).apply {
            addAll(initialPatterns.take(MAX_BUNSETSU_SPLIT_PATTERNS))
        }
        if (result.size == MAX_BUNSETSU_SPLIT_PATTERNS) return result
        if (result.size >= 2) {
            val first = result[0]
            val second = result[1]
            if (!first.containsAll(second) && !second.containsAll(first)) {
                val combined = (first + second).distinct().sorted()
                if (result.none { it == combined }) result.add(combined)
                return result
            }
        }
        val examinedPatterns = ArrayList<List<Int>>(MAX_BUNSETSU_SPLIT_PATTERNS)
        var cancellationPollCounter = 0
        while (
            queue.isNotEmpty() &&
            result.size < MAX_BUNSETSU_SPLIT_PATTERNS &&
            examinedPatterns.size < MAX_BUNSETSU_SPLIT_PATTERNS &&
            !(result.size >= 3 && result.any { it.isEmpty() })
        ) {
            if (cancellationPollCounter++ and 0x3f == 0) cancellationCheck()
            val element = queue.poll() ?: break
            val currentNode = element.node
            if (currentNode.tango != "EOS") {
                val nodeIds = scratch.splitNodeIds
                val suffixCount = scratch.requiredSuffixNodeCount
                if (
                    !scratch.bestSplitCostsByState.contains(
                        nodeIdentity = nodeIds.getValue(currentNode),
                        nextIdentity1 = if (suffixCount >= 1) {
                            element.next?.node?.let(nodeIds::getValue) ?: -1
                        } else {
                            -1
                        },
                        nextIdentity2 = if (suffixCount >= 2) {
                            element.next?.next?.node?.let(nodeIds::getValue) ?: -1
                        } else {
                            -1
                        },
                        nextIdentity3 = if (suffixCount >= 3) {
                            element.next?.next?.next?.node?.let(nodeIds::getValue) ?: -1
                        } else {
                            -1
                        },
                        pathId = element.outputPathId,
                        cost = element.backwardCost,
                    )
                ) continue
            }
            if (currentNode.tango == "BOS") {
                val rawPositions = scratch.splitPositions(element.outputPathId)
                if (examinedPatterns.none { it == rawPositions }) {
                    examinedPatterns.add(rawPositions)
                    if (result.none { it == rawPositions } && result.size < 2) {
                        result.add(rawPositions)
                    } else {
                        shiftRefinedSplitPattern(rawPositions, result)?.let { shifted ->
                            if (result.none { it == shifted }) result.add(shifted)
                        }
                    }
                    if (result.size >= 2) {
                        val first = result[0]
                        val second = result[1]
                        if (!first.containsAll(second) && !second.containsAll(first)) {
                            val combined = (first + second).distinct().sorted()
                            if (result.none { it == combined }) result.add(combined)
                            return result
                        }
                    }
                }
                continue
            }
            val expansions = cachedBackwardExpansions(
                graph = graph,
                element = element,
                connectionMatrix = connectionMatrix,
                ngramRuleScorer = ngramRuleScorer,
                boundaryChecker = boundaryChecker,
                scratch = scratch,
            )
            for (index in 0 until expansions.size) {
                enqueueBunsetsuSplitExpansion(
                    previousNode = checkNotNull(expansions.previousNodes[index]),
                    localCost = expansions.localCosts[index],
                    element = element,
                    scratch = scratch,
                )
            }
        }
        return result
    }

    /**
     * A boundary-only search can encounter a refinement of an already returned segmentation
     * before it encounters the equivalent output-distinct path used by the normal candidate
     * search.  The old output-string de-duplication suppresses that refinement: the new boundary
     * moves the preceding split instead of retaining both adjacent splits.  Canonicalizing the
     * refinement here reproduces that observable split-pattern order without enumerating the 32
     * output strings that used to be searched solely for the system n-gram safety window.
     */
    private fun shiftRefinedSplitPattern(
        positions: List<Int>,
        earlierPatterns: List<List<Int>>,
    ): List<Int>? {
        if (earlierPatterns.any { it == positions }) return null
        // When the unsplit reading is already an explicit alternative, retaining both boundaries
        // is itself an observable refinement (rather than a duplicate boundary move).
        if (earlierPatterns.any { it.isEmpty() }) return positions
        val refinedFrom = earlierPatterns.firstOrNull { earlier ->
            positions.size > earlier.size && positions.containsAll(earlier)
        } ?: return null
        val addedBoundary = positions.firstOrNull { it !in refinedFrom } ?: return null
        val precedingBoundary = refinedFrom.lastOrNull { it < addedBoundary } ?: return null
        return positions.filterNot { it == precedingBoundary }
    }

    private fun enqueueBunsetsuSplitExpansion(
        previousNode: Node,
        localCost: Int,
        element: PathQueueElement,
        scratch: BackwardSearchScratch,
    ) {
        val backwardCost = element.backwardCost + localCost
        val currentNode = element.node
        val splitPathId = if (
            currentNode.tango != "EOS" &&
            currentNode.sPos > 0 &&
            isIndependentWord(currentNode.l)
        ) {
            scratch.prependSplitPosition(currentNode.sPos, element.outputPathId)
        } else {
            element.outputPathId
        }
        val nodeIds = scratch.splitNodeIds
        val suffixCount = scratch.requiredSuffixNodeCount
        if (
            !scratch.bestSplitCostsByState.putIfAmongLowest(
                nodeIdentity = nodeIds.getValue(previousNode),
                nextIdentity1 = if (suffixCount >= 1) nodeIds.getValue(currentNode) else -1,
                nextIdentity2 = if (suffixCount >= 2) {
                    element.next?.node?.let(nodeIds::getValue) ?: -1
                } else {
                    -1
                },
                nextIdentity3 = if (suffixCount >= 3) {
                    element.next?.next?.node?.let(nodeIds::getValue) ?: -1
                } else {
                    -1
                },
                pathId = splitPathId,
                cost = backwardCost,
            )
        ) {
            scratch.recordStateRejection()
            return
        }
        scratch.queue.add(
            scratch.queueElement(
                node = previousNode,
                priorityCost = backwardCost + previousNode.f,
                backwardCost = backwardCost,
                next = element,
                outputPathId = splitPathId,
                sourceMask = 0,
            ),
        )
    }

    /** Avoids allocating a hash table for the common one-match conversion path. */
    private class SmallSystemNgramMatchSet : AbstractMutableSet<String>() {
        private var first: String? = null
        private var second: String? = null
        private var third: String? = null
        private var fourth: String? = null
        private var overflow: LinkedHashSet<String>? = null

        override val size: Int
            get() = inlineSize() + (overflow?.size ?: 0)

        override fun contains(element: String): Boolean =
            first == element || second == element || third == element || fourth == element ||
                overflow?.contains(element) == true

        override fun add(element: String): Boolean {
            if (contains(element)) return false
            when (inlineSize()) {
                0 -> first = element
                1 -> second = element
                2 -> third = element
                3 -> fourth = element
                else -> return overflowSet().add(element)
            }
            return true
        }

        override fun iterator(): MutableIterator<String> = object : MutableIterator<String> {
            private var index = 0
            private val overflowIterator by lazy(LazyThreadSafetyMode.NONE) {
                overflow?.iterator() ?: emptyList<String>().iterator()
            }

            override fun hasNext(): Boolean = index < inlineSize() || overflowIterator.hasNext()

            override fun next(): String {
                if (index < inlineSize()) {
                    return when (index++) {
                        0 -> checkNotNull(first)
                        1 -> checkNotNull(second)
                        2 -> checkNotNull(third)
                        else -> checkNotNull(fourth)
                    }
                }
                return overflowIterator.next()
            }

            override fun remove(): Unit = throw UnsupportedOperationException()
        }

        private fun inlineSize(): Int = when {
            fourth != null -> 4
            third != null -> 3
            second != null -> 2
            first != null -> 1
            else -> 0
        }

        private fun overflowSet(): LinkedHashSet<String> = overflow ?: LinkedHashSet<String>().also {
            overflow = it
        }
    }

    private fun correctionMaskFromPath(path: PathQueueElement): Int {
        var mask = 0
        var current: PathQueueElement? = path
        while (current != null) {
            mask = mask or current.node.correctionMask
            current = current.next
        }
        return mask
    }

    // Match the resident solver. Position bits describe the displayed path,
    // not the input: a kanji and its reading can have different lengths.
    private fun deletionBits(node: Node, offset: Int, table: PosClassTable?): Long {
        if (node.candidateSource == CandidateSource.UNKNOWN) return 0L
        val width = node.tango.length.coerceAtMost(Long.SIZE_BITS - offset)
        if (width == 0) return 0L
        if (node.tango.length == 1) {
            val flags = table?.flagsFor(node.l.toInt()) ?: 0L
            val otherSuffix = PosClassFlags.NOUN_SUFFIX_GENERAL or PosClassFlags.COUNTER_SUFFIX or
                PosClassFlags.REGION_SUFFIX or PosClassFlags.PERSON_SUFFIX
            if (flags and PosClassFlags.NOUN_PREFIX == 0L &&
                (flags and PosClassFlags.NOUN_SUFFIX == 0L || flags and otherSuffix != 0L)
            ) return 0L
        }
        return (-1L ushr (Long.SIZE_BITS - width)) shl offset
    }

    private fun lexicalKanaDeletionMask(nodes: List<Node>, table: PosClassTable?): Long {
        var offset = 0
        var mask = 0L
        for (node in nodes) {
            if (offset >= Long.SIZE_BITS) break
            mask = mask or deletionBits(node, offset, table)
            offset += node.tango.length
        }
        return mask
    }

    private fun lexicalKanaDeletionMaskFromNode(bos: Node, table: PosClassTable?): Long {
        var node = bos.next
        var offset = 0
        var mask = 0L
        while (node != null && node.tango != "EOS" && offset < Long.SIZE_BITS) {
            mask = mask or deletionBits(node, offset, table)
            offset += node.tango.length
            node = node.next
        }
        return mask
    }

    private fun hasProperNounPerson(nodes: List<Node>, posClassTable: PosClassTable?): Boolean {
        val pct = posClassTable ?: return false
        for (node in nodes) {
            if ((pct.flagsFor(node.l.toInt()) and PosClassFlags.PROPER_NOUN_PERSON) != 0L) {
                return true
            }
        }
        return false
    }

    private fun hasProperNounPersonFromNode(bosNode: Node, posClassTable: PosClassTable?): Boolean {
        val pct = posClassTable ?: return false
        var cur = bosNode.next
        while (cur != null && cur.tango != "EOS") {
            if ((pct.flagsFor(cur.l.toInt()) and PosClassFlags.PROPER_NOUN_PERSON) != 0L) {
                return true
            }
            cur = cur.next
        }
        return false
    }

    /**
     * Detects whether a non-prediction path ends with an incomplete or unnatural tail signal
     * (unknown node, tail typo/omission node, high EOS transition cost, or awkward 1-2 char fragment).
     */
    private fun hasTailIncompleteSignal(
        path: PathQueueElement,
        connectionMatrix: ConnectionMatrix.CostTable,
    ): Boolean {
        var lastReal: Node? = null
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                lastReal = node
            }
            current = current.next
        }
        val tail = lastReal ?: return false
        if ((tail.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0) return false
        if (tail.candidateSource == CandidateSource.UNKNOWN) return true
        if ((tail.correctionMask and (ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK)) != 0) {
            return true
        }
        val eosCost = connectionMatrix.cost(tail.r.toInt(), 0)
        if (eosCost >= HIGH_EOS_COST_THRESHOLD) return true
        if (tail.len.toInt() == 1 && eosCost >= SINGLE_CHAR_TAIL_EOS_THRESHOLD) return true
        if (tail.len.toInt() <= 2 && tail.score >= HIGH_TAIL_WORD_COST_THRESHOLD) return true
        return false
    }

    private fun ensureNonPredictionFallback(
        resultFinal: MutableList<Candidate>,
        foundStrings: MutableSet<String>,
        tailPredActive: Boolean,
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        originalInput: String?,
        dictionary: SystemNgramDictionary,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        splitPatternByCandidateString: MutableMap<String, List<Int>>? = null,
    ): MutableList<Candidate> {
        if (tailPredActive && resultFinal.none { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0 }) {
            reconstructBestNonPredictionCandidate(
                graph = graph,
                length = length,
                connectionMatrix = connectionMatrix,
                originalInput = originalInput,
                dictionary = dictionary,
                collectSegments = candidateSegmentCollector != null,
                collectSplits = splitPatternByCandidateString != null,
            )?.let { fallback ->
                if (foundStrings.add(fallback.candidate.string)) {
                    fallback.segments?.let { candidateSegmentCollector?.set(fallback.candidate.string, it) }
                    fallback.bunsetsuPositions?.let { splitPatternByCandidateString?.putIfAbsent(fallback.candidate.string, it) }
                    resultFinal.add(fallback.candidate)
                }
            }
        }
        return resultFinal
    }

    /**
     * Reconstructs the Viterbi-optimal non-prediction candidate in O(path_len) via forward-DP backpointers
     * when A* pops are saturated by lower-cost tail prediction paths.
     */
    private fun reconstructBestNonPredictionCandidate(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        originalInput: String?,
        dictionary: SystemNgramDictionary,
        collectSegments: Boolean,
        collectSplits: Boolean,
    ): EmittedCandidate? {
        val endNodes = graph[length] ?: return null
        var bestNode: Node? = null
        var bestTotal = Int.MAX_VALUE
        for (node in endNodes) {
            if ((node.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0) continue
            if (node.f >= Int.MAX_VALUE / 2) continue
            val total = node.f + connectionMatrix.cost(node.r.toInt(), 0)
            if (total < bestTotal) {
                bestTotal = total
                bestNode = node
            }
        }
        val tail = bestNode ?: return null
        val reversed = ArrayList<Node>(8)
        var cur: Node? = tail
        while (cur != null && cur.tango != "BOS") {
            reversed.add(cur)
            cur = cur.prev
        }
        if (reversed.isEmpty()) return null
        reversed.reverse()

        val output = StringBuilder()
        val yomi = StringBuilder()
        var mask = 0
        var sourceMask = 0
        val categories = LinkedHashSet<DictionaryCategory>()
        val segments = if (collectSegments) ArrayList<CandidateConversionSegment>(reversed.size) else null
        val splits = if (collectSplits) ArrayList<Int>(reversed.size) else null
        var pos = 0
        for (node in reversed) {
            output.append(node.tango)
            yomi.append(node.yomiUsed)
            mask = mask or node.correctionMask
            sourceMask = sourceMask or node.candidateSource.toMask()
            categories.addAll(node.dictionaryCategories)
            if (splits != null && pos > 0 && isIndependentWord(node.l)) {
                splits.add(pos)
            }
            val nextPos = pos + node.len.toInt()
            if (segments != null) {
                segments.add(CandidateConversionSegment(pos, nextPos, node.tango))
            }
            pos = nextPos
        }
        val outStr = output.toString()
        val standalone = reversed.size == 1 && dictionary.matchesStandaloneNode(reversed[0], originalInput)
        val eosCost = connectionMatrix.cost(tail.r.toInt(), 0)
        val incomplete = tail.candidateSource == CandidateSource.UNKNOWN ||
            (tail.correctionMask and (ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK)) != 0 ||
            eosCost >= HIGH_EOS_COST_THRESHOLD ||
            (tail.len.toInt() == 1 && eosCost >= SINGLE_CHAR_TAIL_EOS_THRESHOLD) ||
            (tail.len.toInt() <= 2 && tail.score >= HIGH_TAIL_WORD_COST_THRESHOLD)

        return EmittedCandidate(
            candidate = Candidate(
                string = outStr,
                type = resolveCandidateType(outStr, candidateSourcesFromMask(sourceMask)),
                dictionaryOrigins = resolveDictionaryOrigins(candidateSourcesFromMask(sourceMask)),
                dictionaryCategories = categories,
                yomi = yomi.toString(),
                correctionMask = mask,
                tailIncompleteSignal = incomplete,
                standaloneUnigramMatched = standalone,
                length = length.toUByte(),
                score = bestTotal,
                leftId = reversed.first().l,
                rightId = reversed.last().r,
                fullLength = length,
                hasProperNounPerson = hasProperNounPerson(reversed, posClassTableProvider()),
                lexicalKanaDeletionMask = lexicalKanaDeletionMask(reversed, posClassTableProvider()),
                initialParticleDiscount = graph.initialParticleDiscount(reversed.getOrNull(0), reversed.getOrNull(1), connectionMatrix),
            ),
            segments = segments,
            bunsetsuPositions = splits,
        )
    }

    private data class EmittedCandidate(
        val candidate: Candidate,
        val segments: List<CandidateConversionSegment>?,
        val bunsetsuPositions: List<Int>?,
    )

    private fun emitInjectedCandidate(
        item: EmittedCandidate,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        splitPatternByCandidateString: MutableMap<String, List<Int>>?,
    ): Candidate {
        val surface = item.candidate.string
        item.segments?.let { candidateSegmentCollector?.set(surface, it) }
        item.bunsetsuPositions?.let { splitPatternByCandidateString?.putIfAbsent(surface, it) }
        return item.candidate
    }

    private data class SeedNodePath(
        val nodes: List<Node>,
        val totalCost: Int,
        val isTailPred: Boolean,
    )

    private fun extractRealNodesFromPath(path: PathQueueElement): List<Node> {
        val result = ArrayList<Node>(8)
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                result.add(node)
            }
            current = current.next
        }
        return result
    }

    private fun lastRealNodeFromPath(path: PathQueueElement): Node? {
        var lastReal: Node? = null
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                lastReal = node
            }
            current = current.next
        }
        return lastReal
    }

    private fun lastRealNodeFromNode(start: Node): Node? {
        var lastReal: Node? = null
        var current: Node? = start
        while (current != null) {
            if (current.tango != "BOS" && current.tango != "EOS") {
                lastReal = current
            }
            current = current.next
        }
        return lastReal
    }

    private fun isPureKanaString(s: String): Boolean {
        if (s.isEmpty()) return false
        for (ch in s) {
            val isHiragana = ch in '\u3041'..'\u3096' || ch == 'ー'
            val isKatakana = ch in '\u30A1'..'\u30FA'
            if (!isHiragana && !isKatakana) return false
        }
        return true
    }

    private fun mergeBunsetsuHomophoneAlternatives(
        ranked: List<Candidate>,
        seedPaths: List<SeedNodePath>?,
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        n: Int,
        tailPredActive: Boolean,
        connectionMatrix: ConnectionMatrix.CostTable,
        ngramRuleScorer: NgramRuleScorer,
        boundaryChecker: MozcBoundaryChecker?,
        foundStrings: MutableSet<String>,
        originalInput: String?,
        dictionary: SystemNgramDictionary,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)? = null,
        splitPatternByCandidateString: MutableMap<String, List<Int>>? = null,
        localSegments: Map<String, List<CandidateConversionSegment>>? = null,
        localSplits: Map<String, List<Int>>? = null,
        filterState: NBestCandidateFilter.FilterState? = null,
        mozcSegmenter: MozcSegmenter? = null,
        posClassTable: PosClassTable? = null,
    ): List<Candidate> {
        fun emitBaseKept(baseList: List<Candidate>) {
            for (c in baseList) {
                if (localSegments != null && candidateSegmentCollector != null) {
                    localSegments[c.string]?.let { candidateSegmentCollector[c.string] = it }
                }
                if (localSplits != null && splitPatternByCandidateString != null) {
                    localSplits[c.string]?.let { splitPatternByCandidateString[c.string] = it }
                }
            }
        }
        if (seedPaths == null || seedPaths.isEmpty()) {
            emitBaseKept(ranked)
            return ranked
        }
        if (chunkLatticeCollector != null && length >= ChunkLatticeExtractor.MIN_INPUT_LENGTH) {
            ChunkLatticeExtractor.extract(
                graph = graph,
                length = length,
                connectionMatrix = connectionMatrix,
                topPathNodes = seedPaths.first().nodes,
                tailPredActive = tailPredActive,
                posClassTable = posClassTable,
                originalInput = originalInput,
                lexicalEdgeScorer = lexicalEdgeScorerProvider(),
            )?.let(chunkLatticeCollector)
        }
        val injected = generateBunsetsuHomophoneAlternatives(
            seedPaths = seedPaths,
            graph = graph,
            length = length,
            connectionMatrix = connectionMatrix,
            ngramRuleScorer = ngramRuleScorer,
            tailPredActive = tailPredActive,
            foundStrings = foundStrings,
            originalInput = originalInput,
            dictionary = dictionary,
            collectSegments = candidateSegmentCollector != null,
            collectSplits = splitPatternByCandidateString != null,
            boundaryChecker = boundaryChecker,
            filterState = filterState,
            mozcSegmenter = mozcSegmenter,
            posClassTable = posClassTable,
        )
        if (injected.isEmpty()) {
            emitBaseKept(ranked)
            return ranked
        }
        if (tailPredActive) {
            emitBaseKept(ranked)
            return ArrayList<Candidate>(ranked.size + injected.size).apply {
                addAll(ranked)
                for (item in injected) {
                    add(emitInjectedCandidate(item, candidateSegmentCollector, splitPatternByCandidateString))
                }
            }
        }
        val reserve = minOf(4, injected.size, n / 4)
        val baseLimit = if (ranked.size + injected.size > n) {
            (n - reserve).coerceAtLeast(1)
        } else {
            ranked.size
        }
        val baseKept = ranked.take(baseLimit)
        emitBaseKept(baseKept)
        val remainingSlots = (n - baseKept.size).coerceAtLeast(0)
        val keptInjectedCount = minOf(injected.size, remainingSlots)
        return ArrayList<Candidate>(baseKept.size + keptInjectedCount).apply {
            addAll(baseKept)
            for (idx in 0 until keptInjectedCount) {
                add(emitInjectedCandidate(injected[idx], candidateSegmentCollector, splitPatternByCandidateString))
            }
        }
    }

    /**
     * Phase 1a Lattice Diversity Injector (+0 MB):
     * Inspects the already-built forward-DP lattice [graph] around the top A* seed paths and
     * generates exact-Viterbi-scored 1-span homophone and 2-node-merge alternatives (e.g.
     * `風邪を早く直します` -> `風邪を早く治します`, `税金を危険までに納めます` -> `税金を期限までに納めます`,
     * `体格の研究室にいる` -> `大学の研究室にいる`) that would otherwise be pruned out when A*
     * N-best slots saturate on minor variants of a single high-frequency content word.
     */
    private fun generateBunsetsuHomophoneAlternatives(
        seedPaths: List<SeedNodePath>,
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        ngramRuleScorer: NgramRuleScorer,
        tailPredActive: Boolean,
        foundStrings: MutableSet<String>,
        originalInput: String?,
        dictionary: SystemNgramDictionary,
        collectSegments: Boolean,
        collectSplits: Boolean,
        boundaryChecker: MozcBoundaryChecker? = null,
        filterState: NBestCandidateFilter.FilterState? = null,
        mozcSegmenter: MozcSegmenter? = null,
        posClassTable: PosClassTable? = null,
    ): List<EmittedCandidate> {
        val eosNode = graph[length + 1]?.firstOrNull() ?: return emptyList()
        data class ScoredSwap(
            val emitted: EmittedCandidate,
            val deprioritizeKanaEcho: Boolean,
        )

        val produced = ArrayList<ScoredSwap>(MAX_INJECTED_HOMOPHONE_CANDIDATES * 2)
        val localSeen = HashSet<String>(foundStrings.size + 32).apply { addAll(foundStrings) }

        fun evaluateAndAdd(
            replacedNodes: List<Node>,
            deprioritizeKanaEcho: Boolean,
        ) {
            if (replacedNodes.isEmpty()) return
            val sb = StringBuilder()
            for (node in replacedNodes) sb.append(node.tango)
            val outStr = sb.toString()
            if (!localSeen.add(outStr)) return

            var totalCost = 0
            val m = replacedNodes.size
            val standalone = m == 1 && dictionary.matchesStandaloneNode(replacedNodes[0], originalInput)
            for (k in 0..m) {
                val prev = if (k == 0) BOS else replacedNodes[k - 1]
                val curr = if (k == m) eosNode else replacedNodes[k]
                val next1 = when {
                    k + 1 < m -> replacedNodes[k + 1]
                    k + 1 == m -> eosNode
                    else -> null
                }
                val next2 = when {
                    k + 2 < m -> replacedNodes[k + 2]
                    k + 2 == m -> eosNode
                    else -> null
                }
                val next3 = when {
                    k + 3 < m -> replacedNodes[k + 3]
                    k + 3 == m -> eosNode
                    else -> null
                }
                totalCost += graph.getEdgeCost(prev, curr, connectionMatrix) +
                    curr.adjustedScore +
                    ngramRuleScorer.score(
                        prevNode = prev,
                        currentNode = curr,
                        nextNode1 = next1,
                        nextNode2 = next2,
                        nextNode3 = next3,
                    )
            }
            if (filterState != null && filterState.hasTop1) {
                val verdict = NBestCandidateFilter.evaluateCandidate(
                    state = filterState,
                    nodes = replacedNodes,
                    totalCost = totalCost,
                    connectionMatrix = connectionMatrix,
                    mozcSegmenter = mozcSegmenter,
                    posClassTable = posClassTable,
                    originalInput = originalInput,
                    isStandaloneUnigram = standalone,
                    countTrialAndAllowStop = false,
                    allowStopEnumeration = false,
                )
                if (verdict != NBestCandidateFilter.Verdict.GOOD) return
            }

            val yomi = StringBuilder()
            var mask = 0
            var sourceMask = 0
            val categories = LinkedHashSet<DictionaryCategory>()
            val segments = if (collectSegments) {
                ArrayList<CandidateConversionSegment>(m)
            } else {
                null
            }
            val bunsetsuPositions = if (collectSplits) {
                ArrayList<Int>()
            } else {
                null
            }
            var pos = 0
            for (node in replacedNodes) {
                yomi.append(node.yomiUsed)
                mask = mask or node.correctionMask
                sourceMask = sourceMask or node.candidateSource.toMask()
                categories.addAll(node.dictionaryCategories)
                if (bunsetsuPositions != null && pos > 0 && isIndependentWord(node.l)) {
                    bunsetsuPositions.add(pos)
                }
                val nextPos = pos + node.len.toInt()
                if (segments != null) {
                    segments.add(CandidateConversionSegment(pos, nextPos, node.tango))
                }
                pos = nextPos
            }
            val tail = replacedNodes.last()
            val isTailPred = (mask and ConversionCorrection.TAIL_PREDICTION) != 0
            val eosCost = connectionMatrix.cost(tail.r.toInt(), 0)
            val incomplete = !isTailPred && (
                tail.candidateSource == CandidateSource.UNKNOWN ||
                    (tail.correctionMask and (ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK)) != 0 ||
                    eosCost >= HIGH_EOS_COST_THRESHOLD ||
                    (tail.len.toInt() == 1 && eosCost >= SINGLE_CHAR_TAIL_EOS_THRESHOLD) ||
                    (tail.len.toInt() <= 2 && tail.score >= HIGH_TAIL_WORD_COST_THRESHOLD)
                )
            val cand = Candidate(
                string = outStr,
                type = resolveCandidateType(outStr, candidateSourcesFromMask(sourceMask)),
                dictionaryOrigins = resolveDictionaryOrigins(candidateSourcesFromMask(sourceMask)),
                dictionaryCategories = categories,
                yomi = yomi.toString(),
                correctionMask = mask,
                tailIncompleteSignal = incomplete,
                standaloneUnigramMatched = standalone,
                length = length.toUByte(),
                score = totalCost,
                leftId = replacedNodes.first().l,
                rightId = replacedNodes.last().r,
                fullLength = length,
                hasProperNounPerson = hasProperNounPerson(replacedNodes, posClassTableProvider()),
                lexicalKanaDeletionMask = lexicalKanaDeletionMask(replacedNodes, posClassTableProvider()),
                initialParticleDiscount = graph.initialParticleDiscount(replacedNodes.getOrNull(0), replacedNodes.getOrNull(1), connectionMatrix),
            )
            produced.add(
                ScoredSwap(
                    emitted = EmittedCandidate(cand, segments, bunsetsuPositions),
                    deprioritizeKanaEcho = deprioritizeKanaEcho,
                )
            )
        }

        for (seed in seedPaths) {
            val nodes = seed.nodes
            val m = nodes.size
            if (m < 2) continue

            for (idx in 0 until m) {
                val v = nodes[idx]
                val prevNode = if (idx == 0) BOS else nodes[idx - 1]
                val nextNode = if (idx + 1 == m) eosNode else nodes[idx + 1]
                val endPos = v.sPos + v.len.toInt()
                val bucket = graph[endPos]
                if (bucket != null) {
                    val oldLocal = graph.getEdgeCost(prevNode, v, connectionMatrix) +
                        v.adjustedScore +
                        graph.getEdgeCost(v, nextNode, connectionMatrix)
                    var bestAlt1: Node? = null
                    var bestKey1 = Long.MAX_VALUE
                    var bestAlt2: Node? = null
                    var bestKey2 = Long.MAX_VALUE
                    var bestDistinctYomiAlt: Node? = null
                    var bestDistinctYomiDelta = Int.MAX_VALUE
                    val origIsKanji = !isPureKanaString(v.tango)

                    for (alt in bucket) {
                        if (alt.sPos != v.sPos) continue
                        if (alt.tango == v.tango || alt.tango == "BOS" || alt.tango == "EOS") continue
                        if (alt.candidateSource == CandidateSource.UNKNOWN) continue
                        val altIsTailPred = (alt.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
                        if (altIsTailPred && !tailPredActive) continue
                        if (boundaryChecker != null) {
                            val leftEdge = prevNode.mozcNodeType == MozcNodeType.BOS
                            if (boundaryChecker.check(prevNode, alt, leftEdge) == MozcBoundaryCheckResult.INVALID) continue
                            val rightEdge = nextNode.mozcNodeType == MozcNodeType.EOS
                            if (boundaryChecker.check(alt, nextNode, rightEdge) == MozcBoundaryCheckResult.INVALID) continue
                        }
                        val newLocal = graph.getEdgeCost(prevNode, alt, connectionMatrix) +
                            alt.adjustedScore +
                            graph.getEdgeCost(alt, nextNode, connectionMatrix)
                        val delta = newLocal - oldLocal
                        if (delta > MAX_HOMOPHONE_SWAP_DELTA) continue

                        val isKanaEcho = origIsKanji && isPureKanaString(alt.tango) && alt.yomiUsed == v.yomiUsed
                        val rankKey = (if (isKanaEcho) 1L else 0L).shl(32) or ((delta + 1_000_000L).coerceAtLeast(0L))
                        if (rankKey < bestKey1) {
                            if (alt.tango != bestAlt1?.tango) {
                                bestAlt2 = bestAlt1
                                bestKey2 = bestKey1
                            }
                            bestAlt1 = alt
                            bestKey1 = rankKey
                        } else if (rankKey < bestKey2 && alt.tango != bestAlt1?.tango) {
                            bestAlt2 = alt
                            bestKey2 = rankKey
                        }
                        if (alt.yomiUsed != v.yomiUsed && delta < bestDistinctYomiDelta) {
                            bestDistinctYomiDelta = delta
                            bestDistinctYomiAlt = alt
                        }
                    }

                    val alts = arrayOf(bestAlt1, bestAlt2, bestDistinctYomiAlt)
                    var emittedTango1: String? = null
                    var emittedTango2: String? = null
                    for (alt in alts) {
                        if (alt == null) continue
                        if (alt.tango == emittedTango1 || alt.tango == emittedTango2) continue
                        if (emittedTango1 == null) emittedTango1 = alt.tango else if (emittedTango2 == null) emittedTango2 = alt.tango
                        val replaced = ArrayList<Node>(m)
                        for (k in 0 until m) {
                            replaced.add(if (k == idx) alt else nodes[k])
                        }
                        val isKanaEcho = origIsKanji && isPureKanaString(alt.tango) && alt.yomiUsed == v.yomiUsed
                        evaluateAndAdd(replaced, isKanaEcho)
                    }
                }

                // Also check 2-node merge replacement (e.g. `駐車`+`小児` -> `駐車場` or `止め`+`め` -> `止めます`).
                if (idx + 1 < m) {
                    val v2 = nodes[idx + 1]
                    val nextAfterPair = if (idx + 2 == m) eosNode else nodes[idx + 2]
                    val pairEndPos = v2.sPos + v2.len.toInt()
                    val pairBucket = graph[pairEndPos]
                    if (pairBucket != null) {
                        val oldPairLocal = graph.getEdgeCost(prevNode, v, connectionMatrix) +
                            v.adjustedScore +
                            graph.getEdgeCost(v, v2, connectionMatrix) +
                            v2.adjustedScore +
                            graph.getEdgeCost(v2, nextAfterPair, connectionMatrix)
                        var bestMerge: Node? = null
                        var bestMergeDelta = Int.MAX_VALUE
                        for (alt in pairBucket) {
                            if (alt.sPos != v.sPos) continue
                            if (alt.tango == "BOS" || alt.tango == "EOS") continue
                            if (alt.candidateSource == CandidateSource.UNKNOWN) continue
                            val altIsTailPred = (alt.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
                            if (altIsTailPred && !tailPredActive) continue
                            if (boundaryChecker != null) {
                                val leftEdge = prevNode.mozcNodeType == MozcNodeType.BOS
                                if (boundaryChecker.check(prevNode, alt, leftEdge) == MozcBoundaryCheckResult.INVALID) continue
                                val rightEdge = nextAfterPair.mozcNodeType == MozcNodeType.EOS
                                if (boundaryChecker.check(alt, nextAfterPair, rightEdge) == MozcBoundaryCheckResult.INVALID) continue
                            }
                            val newLocal = graph.getEdgeCost(prevNode, alt, connectionMatrix) +
                                alt.adjustedScore +
                                graph.getEdgeCost(alt, nextAfterPair, connectionMatrix)
                            val delta = newLocal - oldPairLocal
                            if (delta <= MAX_HOMOPHONE_SWAP_DELTA && delta < bestMergeDelta) {
                                bestMergeDelta = delta
                                bestMerge = alt
                            }
                        }
                        if (bestMerge != null) {
                            val replaced = ArrayList<Node>(m - 1)
                            for (k in 0 until m) {
                                if (k == idx) {
                                    replaced.add(bestMerge)
                                } else if (k != idx + 1) {
                                    replaced.add(nodes[k])
                                }
                            }
                            evaluateAndAdd(replaced, deprioritizeKanaEcho = false)
                        }
                    }
                }
            }
        }

        if (produced.isEmpty()) return emptyList()
        produced.sortWith(
            compareBy<ScoredSwap> { it.deprioritizeKanaEcho }
                .thenBy { it.emitted.candidate.score }
                .thenBy { it.emitted.candidate.string }
        )
        val out = ArrayList<EmittedCandidate>(minOf(MAX_INJECTED_HOMOPHONE_CANDIDATES, produced.size))
        if (tailPredActive) {
            val maxPerKind = MAX_INJECTED_HOMOPHONE_CANDIDATES / 2
            var tailAdded = 0
            var nonTailAdded = 0
            for (item in produced) {
                if (out.size >= MAX_INJECTED_HOMOPHONE_CANDIDATES) break
                val isTail = (item.emitted.candidate.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
                if (isTail && tailAdded >= maxPerKind) continue
                if (!isTail && nonTailAdded >= maxPerKind) continue
                if (foundStrings.add(item.emitted.candidate.string)) {
                    out.add(item.emitted)
                    if (isTail) tailAdded++ else nonTailAdded++
                }
            }
            if (out.size < MAX_INJECTED_HOMOPHONE_CANDIDATES) {
                for (item in produced) {
                    if (out.size >= MAX_INJECTED_HOMOPHONE_CANDIDATES) break
                    if (foundStrings.add(item.emitted.candidate.string)) {
                        out.add(item.emitted)
                    }
                }
            }
        } else {
            for (item in produced) {
                if (out.size >= MAX_INJECTED_HOMOPHONE_CANDIDATES) break
                if (foundStrings.add(item.emitted.candidate.string)) {
                    out.add(item.emitted)
                }
            }
        }
        return out
    }

    private fun correctionMaskFromNode(node: Node): Int {
        var mask = 0
        var current: Node? = node
        while (current != null) {
            mask = mask or current.correctionMask
            current = current.next
        }
        return mask
    }

    private fun getYomiUsedFromPath(path: PathQueueElement): String {
        val result = StringBuilder()
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                result.append(node.yomiUsed)
            }
            current = current.next
        }
        return result.toString()
    }

    private fun getPathStringsFromPath(path: PathQueueElement): List<String> {
        val result = mutableListOf<String>()
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                result.add(node.tango)
            }
            current = current.next
        }
        return result
    }

    private fun getConversionSegmentsFromPath(
        path: PathQueueElement,
    ): List<CandidateConversionSegment> {
        val result = mutableListOf<CandidateConversionSegment>()
        var currentPosition = 0
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                val nextPosition = currentPosition + node.len.toInt()
                result.add(
                    CandidateConversionSegment(
                        inputStart = currentPosition,
                        inputEnd = nextPosition,
                        output = node.tango,
                    ),
                )
                currentPosition = nextPosition
            }
            current = current.next
        }
        return result
    }

    private fun getBunsetsuPositionsFromPath(
        path: PathQueueElement,
    ): List<Int> {
        val positions = mutableListOf<Int>()
        var currentPosition = 0

        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                if (currentPosition > 0) {
                    // Mozc's boundary table constrains conversion paths; it does not represent
                    // the split points used by the IME's sequential bunsetsu conversion UI.
                    // Keep display splitting on the original POS-based rule.
                    val isBoundary = isIndependentWord(node.l)
                    if (isBoundary) {
                        positions.add(currentPosition)
                    }
                }
                currentPosition += node.len.toInt()
            }
            current = current.next
        }

        return positions
    }

    private fun getBunsetsuPositions(
        bosNode: Node,
    ): List<Int> {
        val positions = mutableListOf<Int>()
        var currentPosition = 0
        var tempNode = bosNode.next

        while (tempNode != null && tempNode.tango != "EOS") {
            if (currentPosition > 0) {
                val isBoundary = isIndependentWord(tempNode.l)
                if (isBoundary) {
                    positions.add(currentPosition)
                }
            }
            currentPosition += tempNode.len.toInt()
            tempNode = tempNode.next
        }

        return positions
    }

    private fun isIndependentWord(id: Short): Boolean {
        return when (val idInt = id.toInt()) {
            in 12..28, in 2590..2670 -> true
            in 577..856 -> true
            in 2390..2471 -> true
            in 1842..2195 -> idInt !in 1937..2040
            else -> false
        }
    }
}
