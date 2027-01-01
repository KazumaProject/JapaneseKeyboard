package com.kazumaproject.markdownhelperkeyboard.converter.graph

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.core.domain.extensions.hasNConsecutiveChars
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.MozcNodeAttributes
import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node
import com.kazumaproject.hiraToKata
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.Other.BOS
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.engine.ClassifiedDictionarySearchIndex
import com.kazumaproject.markdownhelperkeyboard.converter.engine.TripleDictionaryData
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcNodeAttributeTable
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.converter.trace.GraphNodeTrace
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllHalfWidthAscii
import com.kazumaproject.markdownhelperkeyboard.kana_typo.SpatialCharPrior
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.PosMapper
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class GraphBuilder {

    internal data class CachedGraph(
        val input: String,
        val signature: Int,
        val graph: MutableMap<Int, MutableList<Node>>,
        val systemOmissionStates: Map<Int, List<LOUDSWithTermId.OmissionSearchState>>,
        val systemUserOmissionStates: Map<Int, List<LOUDSWithTermId.OmissionSearchState>>,
        val systemTypoProgress: Map<Int, LOUDSWithTermId.TypoSearchProgress>,
        val systemUserTypoProgress: Map<Int, LOUDSWithTermId.TypoSearchProgress>,
        val systemPrefixStates: Map<Int, Int>,
        val englishReadingPrefixStates: Map<Int, Int>,
        val systemUserPrefixStates: Map<Int, Int>,
        val unprunedPositions: Map<Int, MutableList<Node>>?,
        val spatialPriors: List<SpatialCharPrior?>? = null,
        val canAppendFrom: Boolean = true,
    )

    /**
     * Incremental graph state owned by one IME conversion session.
     *
     * The legacy API keeps using [cachedGraph].  A session API supplies one of these states so
     * candidate-tab requests and other input sessions cannot evict each other's append frontier.
     */
    class SessionState internal constructor() {
        internal var cachedGraph: CachedGraph? = null
        /** 1-step prior prefix snapshot on the same [IncrementalGraph] for tail-char replacement (e.g. `て`->`で`, `は`->`ば`->`ぱ`). */
        internal var previousCachedGraph: CachedGraph? = null
        internal var performanceProbeEnabled: Boolean = false
        internal var lastConstructGraphNs: Long = 0
        internal var lastAppendReused: Boolean = false

        private var queryTransaction: QueryTransaction? = null

        private data class InPlaceAppendRollback(
            val graph: IncrementalGraph,
            val previousReusedThroughEndIndex: Int,
            val previousForwardDpReusableThroughEndIndex: Int,
            val previousInputLength: Int,
            val previousPositions: Map<Int, MutableList<Node>?>,
            val previousEosIndex: Int,
            val previousEos: MutableList<Node>?,
        ) {
            fun restore() {
                graph.keys.removeAll { it > previousInputLength }
                previousPositions.forEach { (position, nodes) ->
                    nodes?.let { graph[position] = it } ?: graph.remove(position)
                }
                previousEos?.let { graph[previousEosIndex] = it }
                    ?: graph.remove(previousEosIndex)
                graph.reusedThroughEndIndex = previousReusedThroughEndIndex
                graph.forwardDpReusableThroughEndIndex =
                    previousForwardDpReusableThroughEndIndex
                check(graph.keys.none { it > previousEosIndex })
            }
        }

        private data class QueryTransaction(
            var committedCache: CachedGraph?,
            var committedPreviousCache: CachedGraph?,
            var inPlaceAppendRollback: InPlaceAppendRollback? = null,
            var completedGraphRollback: CompletedGraphRollback? = null,
        )

        private data class CompletedGraphRollback(
            val graph: IncrementalGraph,
            val unprunedPositions: Map<Int, MutableList<Node>>,
        ) {
            fun restore() {
                unprunedPositions.forEach { (position, nodes) ->
                    graph[position] = nodes.toMutableList()
                }
                graph.forwardDpCommittedLength = 0
            }
        }

        internal fun beginQueryTransaction() {
            check(queryTransaction == null) { "Graph query transaction is already active" }
            queryTransaction = QueryTransaction(
                committedCache = cachedGraph,
                committedPreviousCache = previousCachedGraph,
            )
        }

        internal fun registerInPlaceAppend(
            graph: IncrementalGraph,
            previousReusedThroughEndIndex: Int,
            previousForwardDpReusableThroughEndIndex: Int,
            previousInputLength: Int,
            positionsToRestore: Set<Int>,
            previousEosIndex: Int,
            previousEos: MutableList<Node>?,
        ) {
            queryTransaction?.inPlaceAppendRollback = InPlaceAppendRollback(
                graph = graph,
                previousReusedThroughEndIndex = previousReusedThroughEndIndex,
                previousForwardDpReusableThroughEndIndex =
                    previousForwardDpReusableThroughEndIndex,
                previousInputLength = previousInputLength,
                previousPositions = positionsToRestore.associateWith { graph[it] },
                previousEosIndex = previousEosIndex,
                previousEos = previousEos,
            )
        }

        internal fun commitQueryTransaction() {
            queryTransaction = null
        }

        /**
         * Publishes a completely constructed lattice before the cancellable DP/K-best phase.
         * If that later phase is cancelled, retain the new input frontier and only restore the
         * node lists that beam search may have pruned in place.
         */
        internal fun commitCompletedGraph(cache: CachedGraph, previousCache: CachedGraph?) {
            val transaction = queryTransaction ?: return
            val graph = cache.graph as? IncrementalGraph ?: return
            transaction.committedCache = cache
            transaction.committedPreviousCache = previousCache
            transaction.inPlaceAppendRollback = null
            transaction.completedGraphRollback = CompletedGraphRollback(
                graph = graph,
                unprunedPositions = cache.unprunedPositions.orEmpty(),
            )
        }

        internal fun committedInput(): String? = cachedGraph?.input

        internal fun rollbackQueryTransaction() {
            val transaction = queryTransaction ?: return
            transaction.completedGraphRollback?.restore()
                ?: transaction.inPlaceAppendRollback?.restore()
            cachedGraph = transaction.committedCache
            previousCachedGraph = transaction.committedPreviousCache
            queryTransaction = null
        }

        internal fun reset() {
            queryTransaction = null
            cachedGraph = null
            previousCachedGraph = null
            lastConstructGraphNs = 0
            lastAppendReused = false
        }
    }

    internal class IncrementalGraph(
        override var reusedThroughEndIndex: Int,
        override val conversionSignature: Int,
        override var forwardDpReusableThroughEndIndex: Int = reusedThroughEndIndex,
        override val graphId: Long = nextGraphId.getAndIncrement(),
    ) : LinkedHashMap<Int, MutableList<Node>>(), IncrementalGraphMetadata {
        internal var forwardDpCommittedLength: Int = 0

        override fun markForwardDpCommitted(length: Int) {
            forwardDpCommittedLength = length
        }
    }

    @Volatile
    private var cachedGraph: CachedGraph? = null

    fun createSessionState(): SessionState = SessionState()

    private var systemUserYomiTrie: LOUDSWithTermId? = null
    private var systemUserTangoTrie: LOUDS? = null
    private var systemUserTokenArray: TokenArray? = null
    private var systemUserSuccinctBitVectorLBSYomi: SuccinctBitVector? = null
    private var systemUserSuccinctBitVectorIsLeafYomi: SuccinctBitVector? = null
    private var systemUserSuccinctBitVectorTokenArray: SuccinctBitVector? = null
    private var systemUserSuccinctBitVectorTangoLBS: SuccinctBitVector? = null

    private var englishReadingYomiTrie: LOUDSWithTermId? = null
    private var englishReadingTangoTrie: LOUDS? = null
    private var englishReadingTokenArray: TokenArray? = null
    private var englishReadingSuccinctBitVectorLBSYomi: SuccinctBitVector? = null
    private var englishReadingSuccinctBitVectorIsLeafYomi: SuccinctBitVector? = null
    private var englishReadingSuccinctBitVectorTokenArray: SuccinctBitVector? = null
    private var englishReadingSuccinctBitVectorTangoLBS: SuccinctBitVector? = null

    fun updateSystemUserDictionary(
        yomiTrie: LOUDSWithTermId?,
        tangoTrie: LOUDS?,
        tokenArray: TokenArray?,
        succinctBitVectorLBSYomi: SuccinctBitVector?,
        succinctBitVectorIsLeafYomi: SuccinctBitVector?,
        succinctBitVectorTokenArray: SuccinctBitVector?,
        succinctBitVectorTangoLBS: SuccinctBitVector?,
    ) {
        cachedGraph = null
        systemUserYomiTrie = yomiTrie
        systemUserTangoTrie = tangoTrie
        systemUserTokenArray = tokenArray
        systemUserSuccinctBitVectorLBSYomi = succinctBitVectorLBSYomi
        systemUserSuccinctBitVectorIsLeafYomi = succinctBitVectorIsLeafYomi
        systemUserSuccinctBitVectorTokenArray = succinctBitVectorTokenArray
        systemUserSuccinctBitVectorTangoLBS = succinctBitVectorTangoLBS
    }

    fun updateEnglishReadingDictionary(
        yomiTrie: LOUDSWithTermId?,
        tangoTrie: LOUDS?,
        tokenArray: TokenArray?,
        succinctBitVectorLBSYomi: SuccinctBitVector?,
        succinctBitVectorIsLeafYomi: SuccinctBitVector?,
        succinctBitVectorTokenArray: SuccinctBitVector?,
        succinctBitVectorTangoLBS: SuccinctBitVector?,
    ) {
        cachedGraph = null
        englishReadingYomiTrie = yomiTrie
        englishReadingTangoTrie = tangoTrie
        englishReadingTokenArray = tokenArray
        englishReadingSuccinctBitVectorLBSYomi = succinctBitVectorLBSYomi
        englishReadingSuccinctBitVectorIsLeafYomi = succinctBitVectorIsLeafYomi
        englishReadingSuccinctBitVectorTokenArray = succinctBitVectorTokenArray
        englishReadingSuccinctBitVectorTangoLBS = succinctBitVectorTangoLBS
    }

    /**
     * グラフにノードを追加または更新する。
     * 同じ終了位置に【同じ単語】かつ【同じ品詞ID(l/r)】のノードが既に存在する場合、
     * 新しいノードのスコアが既存のノードよりも良ければ（低ければ）置き換える。
     * 品詞IDが異なる場合は、別のノードとしてリストに追加する。
     *
     * @param graph グラフ全体
     * @param endIndex ノードの終了インデックス
     * @param newNode 追加する新しいノード
     */
    private fun addOrUpdateNode(
        graph: MutableMap<Int, MutableList<Node>>,
        endIndex: Int,
        newNode: Node,
        mode: GraphNodeDedupMode,
        trace: MutableList<GraphNodeTrace>?,
        input: String,
        source: String,
    ) {
        val reusedThroughEndIndex = (graph as? IncrementalGraph)?.reusedThroughEndIndex ?: -1
        if (endIndex <= reusedThroughEndIndex) return
        val nodes = graph.computeIfAbsent(endIndex) { mutableListOf() }
        // Merge taxonomy only for the exact same token and cost, including Mozc keep-all mode.
        val identical = nodes.firstOrNull {
            (it.dictionaryCategories.isNotEmpty() || newNode.dictionaryCategories.isNotEmpty()) &&
                it.tango == newNode.tango && it.yomiUsed == newNode.yomiUsed &&
                it.l == newNode.l && it.r == newNode.r && it.score == newNode.score &&
                it.sPos == newNode.sPos && it.len == newNode.len &&
                it.candidateSource == newNode.candidateSource
        }
        if (identical != null) {
            identical.dictionaryCategories = identical.dictionaryCategories + newNode.dictionaryCategories
            return
        }


        when (mode) {
            GraphNodeDedupMode.MOZC_KEEP_ALL -> {
                nodes.add(newNode)
                trace?.add(newNode.toTrace(input, endIndex, source, "ADDED"))
            }
            GraphNodeDedupMode.EXISTING_BY_TANGO_L_R -> {
                // tango, l, r の3つがすべて一致するノードを探す
                val existingNodeIndex = nodes.indexOfFirst {
                    it.tango == newNode.tango && it.l == newNode.l && it.r == newNode.r
                }

                if (existingNodeIndex != -1) {
                    // 完全に一致する既存ノードが見つかった場合
                    val existingNode = nodes[existingNodeIndex]
                    if (newNode.score < existingNode.score) {
                        // 新しいノードの方がスコアが良い（低い）ので置き換える
                        nodes[existingNodeIndex] = newNode
                        trace?.add(newNode.toTrace(input, endIndex, source, "REPLACED"))
                    } else {
                        trace?.add(newNode.toTrace(input, endIndex, source, "SKIPPED"))
                    }
                } else {
                    // 新しい単語、または、同じ単語だが品詞が異なる場合は、単純に追加する
                    nodes.add(newNode)
                    trace?.add(newNode.toTrace(input, endIndex, source, "ADDED"))
                }
            }
        }
    }

    private fun attachClassifiedLabelsToPersonalNodes(personalNodes: List<Node>, dictionaryNode: Node) {
        for (personal in personalNodes) {
            if (personal.tango == dictionaryNode.tango && personal.yomiUsed == dictionaryNode.yomiUsed &&
                personal.sPos == dictionaryNode.sPos && personal.len == dictionaryNode.len &&
                !personal.dictionaryCategories.containsAll(dictionaryNode.dictionaryCategories)
            ) {
                personal.dictionaryCategories = personal.dictionaryCategories + dictionaryNode.dictionaryCategories
            }
        }
    }

    private fun Node.toTrace(
        input: String,
        endIndex: Int,
        source: String,
        event: String,
    ): GraphNodeTrace =
        GraphNodeTrace(
            input = input,
            yomiUsed = yomiUsed,
            tango = tango,
            startPos = sPos,
            endPos = endIndex,
            leftId = l.toInt(),
            rightId = r.toInt(),
            wordCost = score,
            source = source,
            event = event,
        )

    suspend fun constructGraph(
        str: String,
        yomiTrie: LOUDSWithTermId,
        tangoTrie: LOUDS,
        tokenArray: TokenArray,
        succinctBitVectorLBSYomi: SuccinctBitVector,
        succinctBitVectorIsLeafYomi: SuccinctBitVector,
        succinctBitVectorTokenArray: SuccinctBitVector,
        succinctBitVectorTangoLBS: SuccinctBitVector,
        userDictionaryRepository: UserDictionaryRepository?,
        learnRepository: LearnRepository?,
        classifiedDictionaries: Map<DictionaryCategory, TripleDictionaryData> = emptyMap(),
        classifiedIndex: ClassifiedDictionarySearchIndex? = null,
        isOmissionSearchEnable: Boolean,
        enableTypoCorrectionJapaneseFlick: Boolean = false,
        typoCorrectionOffsetScore: Int,
        omissionSearchOffSetScore: Int,
        beamWidth: Int = 20,
        graphNodeDedupMode: GraphNodeDedupMode = GraphNodeDedupMode.EXISTING_BY_TANGO_L_R,
        mozcNodeAttributeTable: MozcNodeAttributeTable? = null,
        graphNodeTrace: MutableList<GraphNodeTrace>? = null,
        sessionState: SessionState? = null,
        spatialPriors: List<SpatialCharPrior?>? = null,
        predictionConfig: PredictionConfig? = null,
        connectionMatrix: ConnectionMatrix.CostTable? = null,
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): MutableMap<Int, MutableList<Node>> {
        val performanceStartNs = if (sessionState?.performanceProbeEnabled == true) {
            System.nanoTime()
        } else {
            0L
        }
        if (str.isAllHalfWidthAscii()) {
            if (performanceStartNs != 0L) {
                sessionState?.lastConstructGraphNs = System.nanoTime() - performanceStartNs
            }
            return mutableMapOf()
        }
        fun mozcAttributesFor(leftId: Short): Int =
            mozcNodeAttributeTable?.attributesFor(leftId.toInt()) ?: MozcNodeAttributes.NONE

        val tailPredictionActive = predictionConfig?.japanesePredictionEnabled == true && str.length >= 3
        val classifiedIndex = when {
            classifiedDictionaries.isEmpty() -> null
            classifiedIndex != null -> classifiedIndex
            else -> ClassifiedDictionarySearchIndex.build(classifiedDictionaries)
        }
        val signature = conversionSignature(
            yomiTrie = yomiTrie,
            englishReadingYomiTrie = englishReadingYomiTrie,
            classifiedSignature = classifiedIndex?.signature ?: 0,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffSetScore = omissionSearchOffSetScore,
            beamWidth = beamWidth,
            graphNodeDedupMode = graphNodeDedupMode,
            mozcNodeAttributeTable = mozcNodeAttributeTable,
            tailPredictionEnabled = predictionConfig?.japanesePredictionEnabled == true,
            learningStrength = learningStrength,
        )
        fun matchesAppendPrefix(candidate: CachedGraph): Boolean =
            graphNodeTrace == null &&
                candidate.canAppendFrom &&
                // Typo lookup introduces single-char grammar matches once str.length >= 5 (and
                // starts at len >= 2 for suffixes). Once the cached prefix already has length >= 5,
                // every prefix position has valid TypoSearchProgress and advances identically char-by-char.
                (!enableTypoCorrectionJapaneseFlick || candidate.input.length >= 5) &&
                (!isOmissionSearchEnable || !str.hasNConsecutiveChars(4)) &&
                candidate.signature == signature &&
                spatialPriorsPrefixMatches(candidate.spatialPriors, spatialPriors, candidate.input.length) &&
                (
                    sessionState != null && str.length > candidate.input.length ||
                        sessionState == null && str.length == candidate.input.length + 1
                ) &&
                str.startsWith(candidate.input) &&
                // Appending within an alphabet token changes every maximal-run node that starts
                // in that token.  The current append cache can only preserve a fully stable
                // prefix, so rebuild this transition instead of publishing a stale short token.
                str.substring((candidate.input.length - 1).coerceAtLeast(0))
                    .windowed(2)
                    .none { pair -> pair[0].isAsciiAlphabet() && pair[1].isAsciiAlphabet() } &&
                !JapaneseNumeralNodeInjector.affectsReusablePrefix(candidate.input, str, candidate.input.length)

        fun matchesTruncatePrefix(candidate: CachedGraph): Boolean =
            graphNodeTrace == null &&
                sessionState != null &&
                !candidate.unprunedPositions.isNullOrEmpty() &&
                candidate.signature == signature &&
                str.isNotEmpty() &&
                str.length < candidate.input.length &&
                candidate.input.startsWith(str) &&
                // Preserve exact typo-search regime transitions:
                // - len >= 5 enables `remLen == 1` single-char grammar typos at every position
                // - len == 4 disables `remLen == 1` at the tail (`i == 3`) while enabling `allowTailSingleGrammar`
                // - len 2..3 disables `allowTailSingleGrammar`
                // - len 1 skips typo search entirely
                (
                    !enableTypoCorrectionJapaneseFlick ||
                        (str.length >= 5 && candidate.input.length >= 5) ||
                        (str.length in 2..3 && candidate.input.length in 2..3)
                ) &&
                // `hasNConsecutiveChars(4)` skips omission search for suffixes with 4+ identical chars.
                (!isOmissionSearchEnable || !candidate.input.hasNConsecutiveChars(4)) &&
                spatialPriorsPrefixMatches(candidate.spatialPriors, spatialPriors, str.length) &&
                // Do not split a maximal ASCII alphabet run or numeral lookahead tail across the truncation boundary.
                !(str.last().isAsciiAlphabet() && candidate.input[str.length].isAsciiAlphabet()) &&
                !JapaneseNumeralNodeInjector.affectsReusablePrefix(candidate.input, str, str.length)

        val activeCache = if (sessionState != null) sessionState.cachedGraph else cachedGraph
        // Fast path for backspace/delete: truncate the existing session lattice in-place with zero
        // dictionary/JNI lookups and reuse Forward DP through `str.length - 1`.
        val truncateReusable = activeCache?.takeIf(::matchesTruncatePrefix)
        if (truncateReusable != null && sessionState != null) {
            val sessionGraph = truncateReusable.graph as? IncrementalGraph
            if (sessionGraph != null) {
                val rollbackInputLength = truncateReusable.input.length
                val rollbackPositions = (sessionGraph.keys + truncateReusable.unprunedPositions!!.keys).toSet()
                sessionState.registerInPlaceAppend(
                    graph = sessionGraph,
                    previousReusedThroughEndIndex = sessionGraph.reusedThroughEndIndex,
                    previousForwardDpReusableThroughEndIndex =
                        sessionGraph.forwardDpReusableThroughEndIndex,
                    previousInputLength = rollbackInputLength,
                    positionsToRestore = rollbackPositions,
                    previousEosIndex = rollbackInputLength + 1,
                    previousEos = sessionGraph[rollbackInputLength + 1],
                )
                sessionState.cachedGraph = null
                sessionGraph.keys.removeAll { it > str.length }
                // Positions `1 until str.length` retain their exact beam-pruned Forward DP state;
                // only the new frontier `str.length` needs its complete unpruned node list restored
                // so Mozc suffix penalty + Forward DP recompute it for the new length.
                truncateReusable.unprunedPositions[str.length]?.let { frontierNodes ->
                    sessionGraph[str.length] = frontierNodes.toMutableList()
                }
                sessionGraph.reusedThroughEndIndex = str.length - 1
                sessionGraph.forwardDpReusableThroughEndIndex =
                    if (sessionGraph.forwardDpCommittedLength >= str.length) {
                        str.length - 1
                    } else {
                        0
                    }
                sessionGraph[str.length + 1] = mutableListOf(
                    Node(
                        l = 0,
                        r = 0,
                        score = 0,
                        f = 0,
                        g = 0,
                        tango = "EOS",
                        yomiUsed = "EOS",
                        len = 0,
                        sPos = str.length + 1,
                        mozcNodeType = MozcNodeType.EOS,
                    )
                )
                val truncatedUnpruned = LinkedHashMap<Int, MutableList<Node>>(str.length + 1).apply {
                    truncateReusable.unprunedPositions.forEach { (endIndex, nodes) ->
                        if (endIndex <= str.length) put(endIndex, nodes)
                    }
                }
                val updatedCache = CachedGraph(
                    input = str,
                    signature = signature,
                    graph = sessionGraph,
                    systemOmissionStates = emptyMap(),
                    systemUserOmissionStates = emptyMap(),
                    systemTypoProgress = emptyMap(),
                    systemUserTypoProgress = emptyMap(),
                    systemPrefixStates = emptyMap(),
                    englishReadingPrefixStates = emptyMap(),
                    systemUserPrefixStates = emptyMap(),
                    unprunedPositions = truncatedUnpruned,
                    spatialPriors = spatialPriors?.toList(),
                    canAppendFrom = false,
                )
                sessionState.cachedGraph = updatedCache
                sessionState.previousCachedGraph = null
                sessionState.commitCompletedGraph(updatedCache, null)
                if (sessionState.performanceProbeEnabled) {
                    sessionState.lastAppendReused = true
                    sessionState.lastConstructGraphNs = System.nanoTime() - performanceStartNs
                }
                if (tailPredictionActive) {
                    val activePredictionConfig = predictionConfig!!
                    TailLatticePredictor.appendTailPredictionNodes(
                        str = str,
                        graph = sessionGraph,
                        yomiTrie = yomiTrie,
                        tangoTrie = tangoTrie,
                        tokenArray = tokenArray,
                        succinctBitVectorLBSYomi = succinctBitVectorLBSYomi,
                        succinctBitVectorIsLeafYomi = succinctBitVectorIsLeafYomi,
                        succinctBitVectorTokenArray = succinctBitVectorTokenArray,
                        succinctBitVectorTangoLBS = succinctBitVectorTangoLBS,
                        connectionMatrix = connectionMatrix,
                        predictionConfig = activePredictionConfig,
                        isOmissionSearchEnable = isOmissionSearchEnable,
                        enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
                        typoCorrectionOffsetScore = typoCorrectionOffsetScore,
                        omissionSearchOffsetScore = omissionSearchOffSetScore,
                        mozcNodeAttributeTable = mozcNodeAttributeTable,
                        spatialPriors = spatialPriors,
                    )
                }
                return sessionGraph
            }
        }
        val reusableFromActive = activeCache?.takeIf(::matchesAppendPrefix)
        val reusableFromPrevious = if (reusableFromActive == null && sessionState != null) {
            sessionState.previousCachedGraph?.takeIf { prev ->
                prev.graph === activeCache?.graph && matchesAppendPrefix(prev)
            }
        } else {
            null
        }
        val reusingPreviousCache = reusableFromPrevious != null
        val reusable = reusableFromActive ?: reusableFromPrevious
        if (sessionState?.performanceProbeEnabled == true) {
            sessionState.lastAppendReused = reusable != null
        }
        val reusablePrefixLength = reusable?.input?.length ?: -1
        val systemOmissionStates = LinkedHashMap<Int, List<LOUDSWithTermId.OmissionSearchState>>()
        val systemUserOmissionStates = LinkedHashMap<Int, List<LOUDSWithTermId.OmissionSearchState>>()
        val systemTypoProgress = LinkedHashMap<Int, LOUDSWithTermId.TypoSearchProgress>()
        val systemUserTypoProgress = LinkedHashMap<Int, LOUDSWithTermId.TypoSearchProgress>()
        val systemPrefixStates = LinkedHashMap<Int, Int>()
        val englishReadingPrefixStates = LinkedHashMap<Int, Int>()
        val systemUserPrefixStates = LinkedHashMap<Int, Int>()
        val typoTopTokenScratch = IntArray(8)

        fun prefixSearch(
            trie: LOUDSWithTermId,
            bitVector: SuccinctBitVector,
            start: Int,
            previousStates: Map<Int, Int>?,
            currentStates: MutableMap<Int, Int>,
        ): List<LOUDSWithTermId.CommonPrefixSearchResult> {
            val previousNodeIndex = previousStates?.get(start)
            if (
                sessionState != null &&
                reusable != null &&
                previousNodeIndex != null &&
                previousNodeIndex < 0
            ) {
                currentStates[start] = -1
                return emptyList()
            }
            val progress = if (
                sessionState != null &&
                reusable != null &&
                previousNodeIndex != null
            ) {
                var current = LOUDSWithTermId.CommonPrefixSearchProgress(
                    results = emptyList(),
                    nodeIndex = previousNodeIndex,
                )
                val newResults = ArrayList<LOUDSWithTermId.CommonPrefixSearchResult>()
                for (endIndex in reusable.input.length until str.length) {
                    current = trie.advanceCommonPrefixSearch(
                        previousNodeIndex = current.nodeIndex,
                        char = str[endIndex],
                        input = str.subSequence(0, endIndex + 1),
                        start = start,
                        succinctBitVector = bitVector,
                    )
                    newResults.addAll(current.results)
                    if (current.nodeIndex < 0) break
                }
                current.copy(results = newResults)
            } else {
                trie.commonPrefixSearchWithProgress(
                    str = str,
                    start = start,
                    succinctBitVector = bitVector,
                )
            }
            // Only incremental sessions consume these node frontiers. Legacy append reuse
            // retains the graph but performs prefix searches from the root again.
            if (sessionState != null) currentStates[start] = progress.nodeIndex
            return progress.results
        }

        fun typoSearch(
            trie: LOUDSWithTermId,
            bitVector: SuccinctBitVector,
            start: Int,
            previous: LOUDSWithTermId.TypoSearchProgress?,
        ): LOUDSWithTermId.TypoSearchProgress {
            val allowTailSingleGrammar = (str.length >= 4)
            if (sessionState == null || reusable == null || previous == null) {
                return trie.commonPrefixSearchWithTypoCorrectionProgress(
                    str = str,
                    startIndex = start,
                    succinctBitVector = bitVector,
                    maxResults = LOUDSWithTermId.DEFAULT_MAX_TYPO_RESULTS_PER_DEPTH,
                    maxLen = 12,
                    allowOmissionCombo = isOmissionSearchEnable,
                    spatialPriors = spatialPriors,
                    allowSingleCharGrammar = allowTailSingleGrammar,
                )
            }
            if (previous.terminalStates.isEmpty()) {
                return LOUDSWithTermId.TypoSearchProgress.EMPTY
            }
            var current: LOUDSWithTermId.TypoSearchProgress = previous
            val newResults = ArrayList<TypoCorrectionResult>()
            for (index in reusable.input.length until str.length) {
                current = trie.advanceTypoCorrectionSearch(
                    previous = current,
                    char = str[index],
                    succinctBitVector = bitVector,
                    maxResults = LOUDSWithTermId.DEFAULT_MAX_TYPO_RESULTS_PER_DEPTH,
                    maxLen = 12,
                    allowOmissionCombo = isOmissionSearchEnable,
                    spatialPrior = spatialPriors?.getOrNull(index),
                    allowSingleCharGrammar = allowTailSingleGrammar,
                )
                newResults.addAll(current.results)
                if (current.terminalStates.isEmpty()) break
            }
            return if (newResults.isEmpty() && current.terminalStates.isEmpty()) {
                LOUDSWithTermId.TypoSearchProgress.EMPTY
            } else {
                current.copy(results = newResults)
            }
        }

        fun omissionSearch(
            trie: LOUDSWithTermId,
            bitVector: SuccinctBitVector,
            start: Int,
            previous: List<LOUDSWithTermId.OmissionSearchState>?,
        ): LOUDSWithTermId.OmissionSearchProgress {
            if (sessionState == null || reusable == null) {
                return trie.commonPrefixSearchWithOmissionProgress(
                    str = str,
                    startIndex = start,
                    succinctBitVector = bitVector,
                )
            }
            if (previous == null) {
                // Preserve the former one-character append semantics exactly.  A larger jump is
                // the cancellation catch-up path; build the missing frontier from its true start
                // so no matches in the skipped characters are lost.
                return if (str.length == reusable.input.length + 1) {
                    trie.advanceOmissionSearch(
                        states = listOf(LOUDSWithTermId.OmissionSearchState(0, false)),
                        char = str.last(),
                        succinctBitVector = bitVector,
                    )
                } else {
                    trie.commonPrefixSearchWithOmissionProgress(
                        str = str,
                        startIndex = start,
                        succinctBitVector = bitVector,
                    )
                }
            }
            if (previous.isEmpty()) {
                return LOUDSWithTermId.OmissionSearchProgress.EMPTY
            }
            var states: List<LOUDSWithTermId.OmissionSearchState> = previous
            val newResults = ArrayList<OmissionSearchResult>()
            for (index in reusable.input.length until str.length) {
                val current = trie.advanceOmissionSearch(
                    states = states,
                    char = str[index],
                    succinctBitVector = bitVector,
                )
                states = current.terminalStates
                newResults.addAll(current.results)
                if (states.isEmpty()) break
            }
            return if (newResults.isEmpty() && states.isEmpty()) {
                LOUDSWithTermId.OmissionSearchProgress.EMPTY
            } else {
                LOUDSWithTermId.OmissionSearchProgress(newResults, states)
            }
        }
        val graph: MutableMap<Int, MutableList<Node>> = if (reusable != null) {
            val sessionGraph = reusable.graph as? IncrementalGraph
            if (sessionState != null && sessionGraph != null) {
                // Keep two views of the completed prefix: the graph contains the beam-pruned DP
                // view, while CachedGraph.unprunedPositions retains the complete lattice.  Only
                // the old input frontier can change its suffix/exact-input penalty after a
                // one-character append, so restore that position and keep older DP results.
                // A catch-up append cannot use the one-step path cache and therefore restores the
                // complete lattice before FindPath performs a full DP pass.
                val rollbackInputLength = if (reusingPreviousCache) {
                    activeCache?.input?.length ?: reusablePrefixLength
                } else {
                    reusablePrefixLength
                }
                val rollbackPositions = if (reusingPreviousCache) {
                    (sessionGraph.keys + reusable.unprunedPositions?.keys.orEmpty()).toSet()
                } else {
                    reusable.unprunedPositions?.keys.orEmpty()
                }
                sessionState.registerInPlaceAppend(
                    graph = sessionGraph,
                    previousReusedThroughEndIndex = sessionGraph.reusedThroughEndIndex,
                    previousForwardDpReusableThroughEndIndex =
                        sessionGraph.forwardDpReusableThroughEndIndex,
                    previousInputLength = rollbackInputLength,
                    positionsToRestore = rollbackPositions,
                    previousEosIndex = rollbackInputLength + 1,
                    previousEos = sessionGraph[rollbackInputLength + 1],
                )
                sessionState.cachedGraph = null
                val priorForwardDpThrough = sessionGraph.forwardDpReusableThroughEndIndex
                sessionGraph.reusedThroughEndIndex = reusablePrefixLength
                if (reusingPreviousCache) {
                    sessionGraph.keys.removeAll { it > reusablePrefixLength }
                } else {
                    sessionGraph.remove(reusablePrefixLength + 1) // previous EOS
                }

                val canReuseForwardDpThroughPrefix =
                    str.length == reusablePrefixLength + 1 &&
                        !reusable.unprunedPositions.isNullOrEmpty() &&
                        (!reusingPreviousCache || priorForwardDpThrough == reusablePrefixLength)
                if (canReuseForwardDpThroughPrefix) {
                    sessionGraph.forwardDpReusableThroughEndIndex = reusablePrefixLength
                    reusable.unprunedPositions!![reusablePrefixLength]?.let { frontierNodes ->
                        sessionGraph[reusablePrefixLength] = frontierNodes.toMutableList()
                    }
                } else {
                    sessionGraph.forwardDpReusableThroughEndIndex = -1
                    reusable.unprunedPositions?.forEach { (position, nodes) ->
                        sessionGraph[position] = nodes.toMutableList()
                    }
                }
                sessionGraph
            } else {
                IncrementalGraph(reusablePrefixLength, signature).apply {
                    reusable.graph.forEach { (endIndex, nodes) ->
                        if (endIndex != reusablePrefixLength + 1) {
                            put(endIndex, nodes.mapTo(mutableListOf()) { it.copyForGraphBuild() })
                        }
                    }
                }
            }
        } else {
            IncrementalGraph(-1, signature).apply { put(0, mutableListOf(BOS)) }
        }

        fun invalidateForwardDpReuseAndRestoreCompletePrefix() {
            val incrementalGraph = graph as? IncrementalGraph ?: return
            if (incrementalGraph.forwardDpReusableThroughEndIndex < 0) return
            reusable?.unprunedPositions?.forEach { (position, nodes) ->
                incrementalGraph[position] = nodes.toMutableList()
            }
            incrementalGraph.forwardDpReusableThroughEndIndex = -1
        }

        graph[str.length + 1] = mutableListOf(
            Node(
                l = 0,
                r = 0,
                score = 0,
                f = 0,
                g = 0,
                tango = "EOS",
                yomiUsed = "EOS",
                len = 0,
                sPos = str.length + 1,
                mozcNodeType = MozcNodeType.EOS,
            )
        )

        var nativeMeta: IntArray? = null
        var nativeUtf16: CharArray? = null
        var nativeNodeCount = 0
        var nativeNodeBaseOffset = 0
        var nativeNodeCursor = 0
        if (graphNodeTrace == null && ConverterNativeBridge.isAvailable && str.isNotEmpty()) {
            val inputChars = str.toCharArray()
            val omissionSkipFlags = if (isOmissionSearchEnable) {
                ByteArray(str.length) { pos ->
                    if (str.substring(pos).hasNConsecutiveChars(4)) 1 else 0
                }
            } else {
                null
            }
            val typoPacked = if (enableTypoCorrectionJapaneseFlick && str.length >= 2) {
                yomiTrie.packEffectiveTypoCandidatesForNative(
                    str = str,
                    allowOmissionCombo = isOmissionSearchEnable,
                    spatialPriors = spatialPriors,
                )
            } else {
                null
            }
            val nativeParams = intArrayOf(
                reusablePrefixLength,
                if (enableTypoCorrectionJapaneseFlick) 1 else 0,
                if (isOmissionSearchEnable) 1 else 0,
                if (str.length >= 4) 1 else 0,
                typoCorrectionOffsetScore,
                omissionSearchOffSetScore,
                LOUDSWithTermId.DEFAULT_MAX_TYPO_RESULTS_PER_DEPTH,
                12,
            )
            val nativeResult = ConverterNativeBridge.searchSystemGraphSafe(
                yomiTrie = yomiTrie,
                tangoTrie = tangoTrie,
                tokenArray = tokenArray,
                yomiLbs = succinctBitVectorLBSYomi,
                yomiLeaf = succinctBitVectorIsLeafYomi,
                tokenBv = succinctBitVectorTokenArray,
                tangoLbs = succinctBitVectorTangoLBS,
                params = nativeParams,
                inputUtf16 = inputChars,
                omissionSkipFlags = omissionSkipFlags,
                typoOffsets = typoPacked?.first,
                typoCh = typoPacked?.second,
                typoPacked = typoPacked?.third,
            )
            if (nativeResult != null && nativeResult.size == 2) {
                val m = nativeResult[0] as? IntArray
                val u = nativeResult[1] as? CharArray
                if (m != null && u != null && m.size >= 2 + str.length) {
                    nativeMeta = m
                    nativeUtf16 = u
                    nativeNodeCount = m[1]
                    nativeNodeBaseOffset = 2 + str.length
                }
            }
        }
        val useNativeSystemDict = nativeMeta != null && nativeUtf16 != null

        fun emitNativeSystemNodes(startPos: Int, targetKind: Int, correctionMask: Int, traceSource: String) {
            val m = nativeMeta ?: return
            val u = nativeUtf16 ?: return
            while (nativeNodeCursor < nativeNodeCount) {
                val off = nativeNodeBaseOffset + nativeNodeCursor * 7
                val w0 = m[off]
                val sPos = (w0 ushr 12) and 0xFFF
                if (sPos != startPos) break
                val kind = (w0 ushr 24) and 0xFF
                if (kind != targetKind) break
                val endIndex = w0 and 0xFFF
                val w1 = m[off + 1]
                val leftId = (w1 ushr 16).toShort()
                val rightId = (w1 and 0xFFFF).toShort()
                val cost = m[off + 2]
                val tangoOff = m[off + 3]
                val tangoLen = m[off + 4]
                val yomiOff = m[off + 5]
                val yomiLen = m[off + 6]
                val tango = String(u, tangoOff, tangoLen)
                val yomiStr = if (tangoOff == yomiOff && tangoLen == yomiLen) tango else String(u, yomiOff, yomiLen)
                if (!isTruncatedPos1924NoFragment(leftId, rightId, tango, yomiStr)) {
                    addOrUpdateNode(
                        graph,
                        endIndex,
                        Node(
                            correctionMask = correctionMask,
                            l = leftId,
                            r = rightId,
                            score = cost,
                            f = cost,
                            g = cost,
                            tango = tango,
                            yomiUsed = yomiStr,
                            len = yomiLen.toShort(),
                            sPos = sPos,
                            mozcAttributes = mozcAttributesFor(leftId),
                        ),
                        graphNodeDedupMode,
                        graphNodeTrace,
                        str,
                        traceSource,
                    )
                }
                nativeNodeCursor++
            }
        }

        val learningNowMs = System.currentTimeMillis()
        for (i in str.indices) {
            currentCoroutineContext().ensureActive()
            var subStrCache: String? = null
            fun subStr(): String {
                val cached = subStrCache
                if (cached != null) return cached
                return str.substring(i).also { subStrCache = it }
            }
            var foundInAnyDictionary = false
            var personalNodes: MutableList<Node>? = null

            // 1. ユーザー辞書
            val userWords = userDictionaryRepository?.let { repository ->
                if (reusable != null && str.length == reusable.input.length + 1) {
                    repository.exactMatchesForConversion(subStr())
                } else {
                    repository.commonPrefixSearchInUserDict(subStr())
                }
            } ?: emptyList()
            if (userWords.isNotEmpty()) foundInAnyDictionary = true
            userWords.forEach { userWord ->
                val endIndex = i + userWord.reading.length
                val contextId = PosMapper.getContextIdForPos(userWord.posIndex)
                val node = Node(
                    l = contextId,
                    r = contextId,
                    score = userWord.posScore,
                    f = userWord.posScore,
                    g = userWord.posScore,
                    tango = userWord.word,
                    yomiUsed = userWord.reading,
                    len = userWord.reading.length.toShort(),
                    sPos = i,
                    mozcAttributes = mozcAttributesFor(contextId),
                    candidateSource = CandidateSource.USER_DICTIONARY,
                )
                (personalNodes ?: ArrayList<Node>().also { personalNodes = it }).add(node)
                addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, "USER")
            }

            // 2. 学習辞書
            val learnedWords = if (learningStrength.isEnabled) {
                learnRepository?.let { repository ->
                    if (reusable != null && str.length == reusable.input.length + 1) {
                        repository.findExactMatchesForConversion(subStr())
                    } else {
                        repository.findCommonPrefixes(subStr())
                    }
                } ?: emptyList()
            } else {
                emptyList()
            }
            if (learnedWords.isNotEmpty()) foundInAnyDictionary = true
            val learningEventSeq = learnRepository?.currentEventSeq ?: 0L
            learnedWords.forEach { learnedWord ->
                val endIndex = i + learnedWord.input.length
                if (endIndex <= reusablePrefixLength) return@forEach
                val dynamicScore = LearningScorePolicy.effectiveCost(
                    learnedWord,
                    learningNowMs,
                    learningStrength,
                    learningEventSeq,
                )
                val source = if (LearningScorePolicy.isStrongLearned(learnedWord, learningStrength)) {
                    CandidateSource.LEARNED_DICTIONARY
                } else {
                    CandidateSource.WEAK_LEARNED_DICTIONARY
                }
                val node = Node(
                    l = learnedWord.leftId ?: 1851.toShort(),
                    r = learnedWord.rightId ?: 1851.toShort(),
                    score = dynamicScore,
                    f = dynamicScore,
                    g = dynamicScore,
                    tango = learnedWord.out,
                    yomiUsed = learnedWord.input,
                    len = learnedWord.input.length.toShort(),
                    sPos = i,
                    mozcAttributes = mozcAttributesFor(learnedWord.leftId ?: 1851.toShort()),
                    candidateSource = source,
                )
                (personalNodes ?: ArrayList<Node>().also { personalNodes = it }).add(node)
                addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, "LEARN")
            }

            val localSystemUserYomiTrie = systemUserYomiTrie
            val localSystemUserTangoTrie = systemUserTangoTrie
            val localSystemUserTokenArray = systemUserTokenArray
            val localSystemUserLBSYomi = systemUserSuccinctBitVectorLBSYomi
            val localSystemUserIsLeaf = systemUserSuccinctBitVectorIsLeafYomi
            val localSystemUserTokenBitVector = systemUserSuccinctBitVectorTokenArray
            val localSystemUserTangoLBS = systemUserSuccinctBitVectorTangoLBS

            if (
                localSystemUserYomiTrie != null &&
                localSystemUserTangoTrie != null &&
                localSystemUserTokenArray != null &&
                localSystemUserLBSYomi != null &&
                localSystemUserIsLeaf != null &&
                localSystemUserTokenBitVector != null &&
                localSystemUserTangoLBS != null
            ) {
                val systemUserPrefixSearch = prefixSearch(
                    trie = localSystemUserYomiTrie,
                    bitVector = localSystemUserLBSYomi,
                    start = i,
                    previousStates = reusable?.systemUserPrefixStates,
                    currentStates = systemUserPrefixStates,
                )
                if (systemUserPrefixSearch.isNotEmpty()) foundInAnyDictionary = true
                for (prefixResult in systemUserPrefixSearch) {
                    val yomiStr = prefixResult.yomi
                    val nodeIndex = prefixResult.nodeIndex
                    if (nodeIndex <= 0) continue
                    val termId = localSystemUserYomiTrie.getTermId(nodeIndex, localSystemUserIsLeaf)
                    val endIndex = i + yomiStr.length
                    if (endIndex <= reusablePrefixLength) continue
                    localSystemUserTokenArray.forEachDictionaryByYomiTermId(
                        termId,
                        localSystemUserTokenBitVector,
                    ) { posTableIndex, wordCost, tokenNodeId ->
                        val tango = when (tokenNodeId) {
                            -2 -> yomiStr
                            -1 -> yomiStr.hiraToKata()
                            else -> localSystemUserTangoTrie.getLetter(
                                tokenNodeId,
                                succinctBitVector = localSystemUserTangoLBS,
                            )
                        }
                        val leftId = localSystemUserTokenArray.leftIds[posTableIndex.toInt()]
                        addOrUpdateNode(
                            graph,
                            endIndex,
                            Node(
                                l = leftId,
                                r = localSystemUserTokenArray.rightIds[posTableIndex.toInt()],
                                score = wordCost.toInt(),
                                f = wordCost.toInt(),
                                g = wordCost.toInt(),
                                tango = tango,
                                yomiUsed = yomiStr,
                                len = yomiStr.length.toShort(),
                                sPos = i,
                                mozcAttributes = mozcAttributesFor(
                                    leftId,
                                ),
                            ),
                            graphNodeDedupMode,
                            graphNodeTrace,
                            str,
                            "SYSTEM_USER",
                        )
                    }
                }

                // 1.x システムユーザー辞書 (Typo Correction Prefix)
                val remLen = str.length - i
                if (enableTypoCorrectionJapaneseFlick && (remLen >= 2 || (str.length >= 5 && remLen == 1))) {
                    val typoProgress = typoSearch(
                        trie = localSystemUserYomiTrie,
                        bitVector = localSystemUserLBSYomi,
                        start = i,
                        previous = reusable?.systemUserTypoProgress?.get(i),
                    )
                    if (sessionState != null) {
                        systemUserTypoProgress[i] = typoProgress.compactForCache()
                    }
                    val typoPrefixResults = typoProgress.results
                    if (typoPrefixResults.isNotEmpty()) foundInAnyDictionary = true

                    for (typo in typoPrefixResults) {
                        if (typo.penaltyUsed == 0) continue
                        if (typo.slipPenalty == 0 && isOmissionSearchEnable) continue

                        val yomiStr = typo.yomi
                        val nodeIndex = typo.nodeIndex
                        if (nodeIndex <= 0) continue

                        val termId = localSystemUserYomiTrie.getTermId(
                            nodeIndex,
                            localSystemUserIsLeaf,
                        )
                        val endIndex = i + yomiStr.length
                        if (endIndex <= reusablePrefixLength) continue
                        val penalty = computeScaledTypoPenalty(
                            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
                            omissionSearchOffsetScore = omissionSearchOffSetScore,
                            omissionCount = typo.omissionCount,
                            slipPenalty = typo.slipPenalty,
                            yomiLength = yomiStr.length,
                        )

                        localSystemUserTokenArray.forEachLowestCostDictionaryByYomiTermId(
                            nodeId = termId,
                            succinctBitVector = localSystemUserTokenBitVector,
                            scratchIndices = typoTopTokenScratch,
                        ) { posTableIndex, wordCost, tokenNodeId ->
                            val tango = when (tokenNodeId) {
                                -2 -> yomiStr
                                -1 -> yomiStr.hiraToKata()
                                else -> localSystemUserTangoTrie.getLetter(
                                    tokenNodeId,
                                    succinctBitVector = localSystemUserTangoLBS,
                                )
                            }
                            val cost = wordCost.toInt() + penalty
                            addOrUpdateNode(
                                graph,
                                endIndex,
                                Node(
                                    correctionMask = ConversionCorrection.JAPANESE_FLICK,
                                    l = localSystemUserTokenArray.leftIds[posTableIndex.toInt()],
                                    r = localSystemUserTokenArray.rightIds[posTableIndex.toInt()],
                                    score = cost,
                                    f = cost,
                                    g = cost,
                                    tango = tango,
                                    yomiUsed = yomiStr,
                                    len = yomiStr.length.toShort(),
                                    sPos = i,
                                    mozcAttributes = mozcAttributesFor(
                                        localSystemUserTokenArray.leftIds[posTableIndex.toInt()],
                                    ),
                                ),
                                graphNodeDedupMode,
                                graphNodeTrace,
                                str,
                                "SYSTEM_USER_TYPO",
                            )
                        }
                    }
                }

                // 1.y システムユーザー辞書 (Omission Search)
                if (isOmissionSearchEnable && !subStr().hasNConsecutiveChars(4)) {
                    val omissionProgress = omissionSearch(
                        trie = localSystemUserYomiTrie,
                        bitVector = localSystemUserLBSYomi,
                        start = i,
                        previous = reusable?.systemUserOmissionStates?.get(i),
                    )
                    systemUserOmissionStates[i] = omissionProgress.terminalStates
                    val omissionSearchResults = omissionProgress.results
                    if (omissionSearchResults.isNotEmpty()) foundInAnyDictionary = true

                    for (omissionResult in omissionSearchResults) {
                        val yomiStr = omissionResult.yomi
                        val didOmit = omissionResult.omissionOccurred
                        if (!didOmit) continue
                        val nodeIndex = localSystemUserYomiTrie.getNodeIndex(
                            yomiStr,
                            localSystemUserLBSYomi,
                        )
                        if (nodeIndex <= 0) continue

                        val termId = localSystemUserYomiTrie.getTermId(nodeIndex, localSystemUserIsLeaf)
                        val listToken = localSystemUserTokenArray.getListDictionaryByYomiTermId(
                            termId,
                            localSystemUserTokenBitVector,
                        )
                        val endIndex = i + yomiStr.length
                        if (endIndex <= reusablePrefixLength) continue

                        listToken.sortedBy { it.wordCost }.take(12).forEach { token ->
                            val tango = when (token.nodeId) {
                                -2 -> yomiStr
                                -1 -> yomiStr.hiraToKata()
                                else -> localSystemUserTangoTrie.getLetter(
                                    token.nodeId,
                                    succinctBitVector = localSystemUserTangoLBS,
                                )
                            }
                            val scoreOffset = if (didOmit) omissionSearchOffSetScore else 0
                            addOrUpdateNode(
                                graph,
                                endIndex,
                                Node(
                                    correctionMask = ConversionCorrection.OMISSION,
                                    l = localSystemUserTokenArray.leftIds[token.posTableIndex.toInt()],
                                    r = localSystemUserTokenArray.rightIds[token.posTableIndex.toInt()],
                                    score = token.wordCost.toInt() + scoreOffset,
                                    f = token.wordCost.toInt() + scoreOffset,
                                    g = token.wordCost.toInt() + scoreOffset,
                                    tango = tango,
                                    yomiUsed = yomiStr,
                                    len = yomiStr.length.toShort(),
                                    sPos = i,
                                    mozcAttributes = mozcAttributesFor(
                                        localSystemUserTokenArray.leftIds[token.posTableIndex.toInt()],
                                    ),
                                ),
                                graphNodeDedupMode,
                                graphNodeTrace,
                                str,
                                "SYSTEM_USER_OMISSION",
                            )
                        }
                    }
                }
            }

            // 3. システム辞書 (通常検索)
            if (useNativeSystemDict) {
                if (nativeMeta!![2 + i] != 0) foundInAnyDictionary = true
                emitNativeSystemNodes(i, targetKind = 0, correctionMask = ConversionCorrection.NONE, traceSource = "SYSTEM")
            } else {
            val commonPrefixSearchSystem = prefixSearch(
                trie = yomiTrie,
                bitVector = succinctBitVectorLBSYomi,
                start = i,
                previousStates = reusable?.systemPrefixStates,
                currentStates = systemPrefixStates,
            )
            if (commonPrefixSearchSystem.isNotEmpty()) foundInAnyDictionary = true
            for (prefixResult in commonPrefixSearchSystem) {
                val yomiStr = prefixResult.yomi
                val nodeIndex = prefixResult.nodeIndex
                if (nodeIndex > 0) {
                    val termId = yomiTrie.getTermId(nodeIndex, succinctBitVectorIsLeafYomi)
                    val endIndex = i + yomiStr.length
                    if (endIndex <= reusablePrefixLength) continue
                    tokenArray.forEachDictionaryByYomiTermId(
                        termId,
                        succinctBitVectorTokenArray
                    ) { posTableIndex, wordCost, tokenNodeId ->
                        val leftId = tokenArray.leftIds[posTableIndex.toInt()]
                        val rightId = tokenArray.rightIds[posTableIndex.toInt()]
                        val tango = when (tokenNodeId) {
                            -2 -> yomiStr
                            -1 -> yomiStr.hiraToKata()
                            else -> tangoTrie.getLetter(
                                tokenNodeId,
                                succinctBitVector = succinctBitVectorTangoLBS
                            )
                        }
                        if (isTruncatedPos1924NoFragment(leftId, rightId, tango, yomiStr)) {
                            return@forEachDictionaryByYomiTermId
                        }
                        val node = Node(
                            l = leftId,
                            r = rightId,
                            score = wordCost.toInt(),
                            f = wordCost.toInt(),
                            g = wordCost.toInt(),
                            tango = tango,
                            yomiUsed = yomiStr,
                            len = yomiStr.length.toShort(),
                            sPos = i,
                            mozcAttributes = mozcAttributesFor(leftId),
                        )
                        addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, "SYSTEM")
                    }
                }
            }
            }

            // 3.1 英語読み辞書
            val localEnglishReadingYomiTrie = englishReadingYomiTrie
            val localEnglishReadingTangoTrie = englishReadingTangoTrie
            val localEnglishReadingTokenArray = englishReadingTokenArray
            val localEnglishReadingLBSYomi = englishReadingSuccinctBitVectorLBSYomi
            val localEnglishReadingIsLeafYomi = englishReadingSuccinctBitVectorIsLeafYomi
            val localEnglishReadingTokenBitVector = englishReadingSuccinctBitVectorTokenArray
            val localEnglishReadingTangoLBS = englishReadingSuccinctBitVectorTangoLBS
            if (
                localEnglishReadingYomiTrie != null &&
                localEnglishReadingTangoTrie != null &&
                localEnglishReadingTokenArray != null &&
                localEnglishReadingLBSYomi != null &&
                localEnglishReadingIsLeafYomi != null &&
                localEnglishReadingTokenBitVector != null &&
                localEnglishReadingTangoLBS != null
            ) {
                val commonPrefixSearchEnglishReading = prefixSearch(
                    trie = localEnglishReadingYomiTrie,
                    bitVector = localEnglishReadingLBSYomi,
                    start = i,
                    previousStates = reusable?.englishReadingPrefixStates,
                    currentStates = englishReadingPrefixStates,
                )
                if (commonPrefixSearchEnglishReading.isNotEmpty()) foundInAnyDictionary = true
                for (prefixResult in commonPrefixSearchEnglishReading) {
                    val yomiStr = prefixResult.yomi
                    val nodeIndex = prefixResult.nodeIndex
                    if (nodeIndex <= 0) continue
                    val termId = localEnglishReadingYomiTrie.getTermId(
                        nodeIndex,
                        localEnglishReadingIsLeafYomi,
                    )
                    val endIndex = i + yomiStr.length
                    if (endIndex <= reusablePrefixLength) continue
                    localEnglishReadingTokenArray.forEachDictionaryByYomiTermId(
                        termId,
                        localEnglishReadingTokenBitVector,
                    ) { posTableIndex, wordCost, tokenNodeId ->
                        val tango = when (tokenNodeId) {
                            -2 -> yomiStr
                            -1 -> yomiStr.hiraToKata()
                            else -> localEnglishReadingTangoTrie.getLetter(
                                tokenNodeId,
                                succinctBitVector = localEnglishReadingTangoLBS,
                            )
                        }
                        val leftId = localEnglishReadingTokenArray.leftIds[posTableIndex.toInt()]
                        val cost = wordCost.toInt()
                        addOrUpdateNode(
                            graph,
                            endIndex,
                            Node(
                                l = leftId,
                                r = localEnglishReadingTokenArray.rightIds[posTableIndex.toInt()],
                                score = cost,
                                f = cost,
                                g = cost,
                                tango = tango,
                                yomiUsed = yomiStr,
                                len = yomiStr.length.toShort(),
                                sPos = i,
                                mozcAttributes = mozcAttributesFor(leftId),
                            ),
                            graphNodeDedupMode,
                            graphNodeTrace,
                            str,
                            "ENGLISH_READING",
                        )
                    }
                }
            }

            // 3.x システム辞書 (Typo Correction Prefix)
            val sysRemLen = str.length - i
            if (useNativeSystemDict) {
                emitNativeSystemNodes(i, targetKind = 1, correctionMask = ConversionCorrection.JAPANESE_FLICK, traceSource = "SYSTEM_TYPO")
            } else if (enableTypoCorrectionJapaneseFlick && (sysRemLen >= 2 || (str.length >= 5 && sysRemLen == 1))) {
                val typoProgress = typoSearch(
                    trie = yomiTrie,
                    bitVector = succinctBitVectorLBSYomi,
                    start = i,
                    previous = reusable?.systemTypoProgress?.get(i),
                )
                if (sessionState != null) {
                    systemTypoProgress[i] = typoProgress.compactForCache()
                }
                val typoPrefixResults = typoProgress.results

                // 見つかったら辞書ヒット扱いにして未知語フォールバック抑制
                if (typoPrefixResults.isNotEmpty()) foundInAnyDictionary = true

                for (typo in typoPrefixResults) {
                    // penaltyUsed==0 は通常検索と重複しやすいのでスキップ推奨
                    if (typo.penaltyUsed == 0) continue
                    // Pure omission (slipPenalty==0) is already handled by omissionSearch when enabled.
                    if (typo.slipPenalty == 0 && isOmissionSearchEnable) continue

                    val yomiStr = typo.yomi
                    val nodeIndex = typo.nodeIndex
                    if (nodeIndex <= 0) continue

                    val termId = yomiTrie.getTermId(nodeIndex, succinctBitVectorIsLeafYomi)
                    val endIndex = i + yomiStr.length
                    if (endIndex <= reusablePrefixLength) continue
                    val penalty = computeScaledTypoPenalty(
                        typoCorrectionOffsetScore = typoCorrectionOffsetScore,
                        omissionSearchOffsetScore = omissionSearchOffSetScore,
                        omissionCount = typo.omissionCount,
                        slipPenalty = typo.slipPenalty,
                        yomiLength = yomiStr.length,
                    )

                    tokenArray.forEachLowestCostDictionaryByYomiTermId(
                        nodeId = termId,
                        succinctBitVector = succinctBitVectorTokenArray,
                        scratchIndices = typoTopTokenScratch,
                    ) { posTableIndex, wordCost, tokenNodeId ->
                        val leftId = tokenArray.leftIds[posTableIndex.toInt()]
                        val rightId = tokenArray.rightIds[posTableIndex.toInt()]
                        val tango = when (tokenNodeId) {
                            -2 -> yomiStr
                            -1 -> yomiStr.hiraToKata()
                            else -> tangoTrie.getLetter(tokenNodeId, succinctBitVectorTangoLBS)
                        }
                        if (isTruncatedPos1924NoFragment(leftId, rightId, tango, yomiStr)) {
                            return@forEachLowestCostDictionaryByYomiTermId
                        }

                        val cost = wordCost.toInt() + penalty

                        addOrUpdateNode(
                            graph,
                            endIndex,
                            Node(
                                correctionMask = ConversionCorrection.JAPANESE_FLICK,
                                l = leftId,
                                r = rightId,
                                score = cost,
                                f = cost,
                                g = cost,
                                tango = tango,
                                yomiUsed = yomiStr,
                                len = yomiStr.length.toShort(),
                                sPos = i,
                                mozcAttributes = mozcAttributesFor(
                                    tokenArray.leftIds[posTableIndex.toInt()],
                                ),
                            ),
                            graphNodeDedupMode,
                            graphNodeTrace,
                            str,
                            "SYSTEM_TYPO",
                        )
                    }
                }
            }

            // 4. システム辞書 (Omission Search)
            if (useNativeSystemDict) {
                emitNativeSystemNodes(i, targetKind = 2, correctionMask = ConversionCorrection.OMISSION, traceSource = "SYSTEM_OMISSION")
            } else if (isOmissionSearchEnable) {
                val prevOmission = reusable?.systemOmissionStates?.get(i)
                if (sessionState != null && reusable != null && prevOmission != null && prevOmission.isEmpty()) {
                    systemOmissionStates[i] = emptyList()
                } else if (!subStr().hasNConsecutiveChars(4)) {
                    val omissionProgress = omissionSearch(
                        trie = yomiTrie,
                        bitVector = succinctBitVectorLBSYomi,
                        start = i,
                        previous = prevOmission,
                    )
                    if (sessionState != null) {
                        systemOmissionStates[i] = omissionProgress.terminalStates
                    }
                    val omissionSearchResults: List<OmissionSearchResult> = omissionProgress.results
                    if (omissionSearchResults.isNotEmpty()) foundInAnyDictionary = true
                    for (omissionResult in omissionSearchResults) {
                        val yomiStr = omissionResult.yomi
                        val didOmit = omissionResult.omissionOccurred
                        if (!didOmit) continue
                        val nodeIndex = yomiTrie.getNodeIndex(yomiStr, succinctBitVectorLBSYomi)
                        if (nodeIndex > 0) {
                            val termId = yomiTrie.getTermId(nodeIndex, succinctBitVectorIsLeafYomi)
                            val listToken = tokenArray.getListDictionaryByYomiTermId(
                                termId,
                                succinctBitVectorTokenArray
                            )
                            val endIndex = i + yomiStr.length
                            if (endIndex <= reusablePrefixLength) continue
                            listToken.sortedBy { it.wordCost }.take(12).forEach { token ->
                                val leftId = tokenArray.leftIds[token.posTableIndex.toInt()]
                                val rightId = tokenArray.rightIds[token.posTableIndex.toInt()]
                                val tango = when (token.nodeId) {
                                    -2 -> yomiStr
                                    -1 -> yomiStr.hiraToKata()
                                    else -> tangoTrie.getLetter(
                                        token.nodeId,
                                        succinctBitVector = succinctBitVectorTangoLBS
                                    )
                                }
                                if (isTruncatedPos1924NoFragment(leftId, rightId, tango, yomiStr)) {
                                    return@forEach
                                }
                                val scoreOffset = if (didOmit) omissionSearchOffSetScore else 0
                                val node = Node(
                                    correctionMask = ConversionCorrection.OMISSION,
                                    l = leftId,
                                    r = rightId,
                                    score = token.wordCost.toInt() + scoreOffset,
                                    f = token.wordCost.toInt() + scoreOffset,
                                    g = token.wordCost.toInt() + scoreOffset,
                                    tango = tango,
                                    yomiUsed = yomiStr,
                                    len = yomiStr.length.toShort(),
                                    sPos = i,
                                    mozcAttributes = mozcAttributesFor(leftId),
                                )
                                addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, "SYSTEM_OMISSION")
                            }
                        }
                    }
                }
            }

            // 5. Wiki辞書 (indexed by first char + 2-char Bloom filter)
            val personalNodesForLabels = personalNodes
            val classifiedBucket = classifiedIndex?.bucketFor(str[i])
            if (classifiedBucket != null) {
                val entries = classifiedIndex.entries
                val hasNextChar = i + 1 < str.length
                val w1: Int
                val m1: Long
                val w2: Int
                val m2: Long
                if (hasNextChar) {
                    val h1 = ClassifiedDictionarySearchIndex.bloomHash1(str[i], str[i + 1])
                    val h2 = ClassifiedDictionarySearchIndex.bloomHash2(str[i], str[i + 1])
                    w1 = h1 ushr 6
                    m1 = 1L shl (h1 and 63)
                    w2 = h2 ushr 6
                    m2 = 1L shl (h2 and 63)
                } else {
                    w1 = 0; m1 = 0L; w2 = 0; m2 = 0L
                }
                fun emitClassifiedMatch(
                    entry: ClassifiedDictionarySearchIndex.Entry,
                    endIndex: Int,
                    nodeIndex: Int,
                ) {
                    foundInAnyDictionary = true
                    if (nodeIndex <= 0 || endIndex <= reusablePrefixLength) return
                    val data = entry.data
                    val yomiStr = str.substring(i, endIndex)
                    val termId = data.yomiTrie.getTermId(nodeIndex, data.succinctBitVectorIsLeafYomi)
                    data.tokenArray.forEachDictionaryByYomiTermId(termId, data.succinctBitVectorTokenArray) { pos, cost, tokenNodeId ->
                        val leftId = data.tokenArray.leftIds[pos.toInt()]
                        val node = Node(
                            l = leftId, r = data.tokenArray.rightIds[pos.toInt()],
                            score = cost.toInt(), f = cost.toInt(), g = cost.toInt(),
                            tango = data.surfaceFor(tokenNodeId, yomiStr),
                            yomiUsed = yomiStr, len = yomiStr.length.toShort(), sPos = i,
                            mozcAttributes = mozcAttributesFor(leftId), dictionaryCategories = entry.categoryLabels,
                        )
                        // Path search keeps only the cheapest path for each output. Preserve
                        // the enabled dictionary's label when an identical personal word wins,
                        // without replacing either node or changing its cost/source/POS.
                        personalNodesForLabels?.let { attachClassifiedLabelsToPersonalNodes(it, node) }
                        addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, entry.category.name)
                    }
                }
                var k = 0
                while (k < classifiedBucket.size) {
                    val entry = entries[classifiedBucket[k]]
                    val d1Node = classifiedBucket[k + 1]
                    val d1Leaf = classifiedBucket[k + 2] != 0
                    k += ClassifiedDictionarySearchIndex.BUCKET_STRIDE
                    if (d1Leaf) {
                        emitClassifiedMatch(entry, i + 1, d1Node)
                    }
                    if (hasNextChar && entry.mayHavePrefix2(w1, m1, w2, m2)) {
                        entry.data.yomiTrie.commonPrefixSearchFromDepth1(
                            depth1NodePos = d1Node,
                            input = str,
                            start = i,
                            succinctBitVector = entry.data.succinctBitVectorLBSYomi,
                        ) { endIndex, nodeIndex ->
                            emitClassifiedMatch(entry, endIndex, nodeIndex)
                        }
                    }
                }
            }

            // An append can complete a dictionary word that did not exist in the previous
            // prefix. Remove the now-invalid unknown fallback retained by the incremental graph.
            if (foundInAnyDictionary && reusablePrefixLength >= 0) {
                val fallbackEndIndex = i + 1
                val removesStablePrefixNode =
                    fallbackEndIndex < reusablePrefixLength &&
                        graph[fallbackEndIndex].orEmpty().any {
                            it.candidateSource == CandidateSource.UNKNOWN && it.sPos == i
                        }
                if (removesStablePrefixNode) {
                    // A dictionary match completed by the appended character can invalidate an
                    // older unknown fallback. Restore the complete prefix and deliberately fall
                    // back to full DP for this uncommon transition.
                    invalidateForwardDpReuseAndRestoreCompletePrefix()
                }
                graph[fallbackEndIndex]?.removeAll {
                    it.candidateSource == CandidateSource.UNKNOWN && it.sPos == i
                }
                if (graph[fallbackEndIndex]?.isEmpty() == true) {
                    graph.remove(fallbackEndIndex)
                }
            }

            // 9. Mozc-style alphabet group node / unknown fallback
            if (i < str.length) {
                val isAsciiAlphabet = str[i].isAsciiAlphabet()
                // Mozc's ImmutableConverter::AddCharacterTypeBasedNodes runs after every
                // dictionary lookup and adds a maximal same-script/form alphabet node in
                // parallel with dictionary nodes.  Our old fallback ran only when no dictionary
                // entry existed, so one-letter entries suppressed the `abc` group and the strict
                // boundary checker severed the path between letters.
                if (!isAsciiAlphabet && foundInAnyDictionary) continue
                val endExclusive = if (isAsciiAlphabet) {
                    var end = i + 1
                    while (end < str.length && str[end].isAsciiAlphabet()) end++
                    end
                } else {
                    i + 1
                }
                val yomiStr = str.substring(i, endExclusive)
                val endIndex = i + yomiStr.length
                if (endIndex <= reusablePrefixLength) continue
                val wordCost = if (isAsciiAlphabet) {
                    if (yomiStr.length > 1) MOZC_MAX_WORD_COST / 2 else MOZC_MAX_WORD_COST
                } else {
                    10000
                }
                val posId = if (isAsciiAlphabet) MOZC_UNKNOWN_POS_ID else 0
                val unknownNode = Node(
                    l = posId,
                    r = posId,
                    score = wordCost,
                    f = wordCost,
                    g = wordCost,
                    tango = yomiStr, // 読みをそのまま単語とする
                    yomiUsed = yomiStr,
                    len = yomiStr.length.toShort(),
                    sPos = i,
                    mozcAttributes = mozcAttributesFor(posId),
                    candidateSource = CandidateSource.UNKNOWN,
                )
                // 未知語は重複を考慮せずそのまま追加する
                graph.computeIfAbsent(endIndex) { mutableListOf() }.add(unknownNode)
                graphNodeTrace?.add(unknownNode.toTrace(str, endIndex, "UNKNOWN", "ADDED"))
            }
        }
        JapaneseTimeNodeInjector.inject(
            str = str,
            reusablePrefixLength = reusablePrefixLength,
            graph = graph,
            mozcAttributesFor = ::mozcAttributesFor,
        )
        JapaneseNumeralNodeInjector.inject(
            str = str,
            reusablePrefixLength = reusablePrefixLength,
            graph = graph,
            mozcAttributesFor = ::mozcAttributesFor,
        )
        val updatedCache = CachedGraph(
            input = str,
            signature = signature,
            graph = if (sessionState != null) graph else graph.deepCopyForGraphBuild(),
            systemOmissionStates = systemOmissionStates,
            systemUserOmissionStates = systemUserOmissionStates,
            systemTypoProgress = systemTypoProgress,
            systemUserTypoProgress = systemUserTypoProgress,
            systemPrefixStates = systemPrefixStates,
            englishReadingPrefixStates = englishReadingPrefixStates,
            systemUserPrefixStates = systemUserPrefixStates,
            unprunedPositions = if (sessionState != null) {
                val incrementalGraph = graph as? IncrementalGraph
                if (
                    reusable != null &&
                    incrementalGraph?.forwardDpReusableThroughEndIndex == reusablePrefixLength
                ) {
                    // Older positions intentionally remain pruned in the active DP view. Carry
                    // their complete lattice lists forward without publishing them back into the
                    // graph; the previous frontier and new suffix are currently unpruned.
                    LinkedHashMap<Int, MutableList<Node>>().apply {
                        reusable.unprunedPositions?.forEach { (endIndex, nodes) ->
                            if (endIndex < reusablePrefixLength) put(endIndex, nodes)
                        }
                        graph.entries.forEach { (endIndex, nodes) ->
                            if (endIndex in reusablePrefixLength..str.length) {
                                put(endIndex, nodes.toMutableList())
                            }
                        }
                    }
                } else {
                    graph.entries
                        .asSequence()
                        .filter { (endIndex, _) -> endIndex <= str.length }
                        .associateTo(LinkedHashMap()) { (endIndex, nodes) ->
                            endIndex to nodes.toMutableList()
                        }
                }
            } else {
                null
            },
            spatialPriors = spatialPriors?.toList(),
        )
        if (sessionState != null) {
            val nextPreviousCache = if (reusable != null && reusable.graph === graph) {
                reusable
            } else {
                null
            }
            sessionState.cachedGraph = updatedCache
            sessionState.previousCachedGraph = nextPreviousCache
            sessionState.commitCompletedGraph(updatedCache, nextPreviousCache)
            if (performanceStartNs != 0L) {
                sessionState.lastConstructGraphNs = System.nanoTime() - performanceStartNs
            }
        } else {
            cachedGraph = updatedCache
        }
        // Append sentence-level tail prediction nodes AFTER snapshotting CachedGraph / unprunedPositions
        // so incremental prefix reuse never retains stale tail predictions at interior positions.
        if (tailPredictionActive) {
            val activePredictionConfig = predictionConfig!!
            TailLatticePredictor.appendTailPredictionNodes(
                str = str,
                graph = graph,
                yomiTrie = yomiTrie,
                tangoTrie = tangoTrie,
                tokenArray = tokenArray,
                succinctBitVectorLBSYomi = succinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = succinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = succinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = succinctBitVectorTangoLBS,
                connectionMatrix = connectionMatrix,
                predictionConfig = activePredictionConfig,
                isOmissionSearchEnable = isOmissionSearchEnable,
                enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
                typoCorrectionOffsetScore = typoCorrectionOffsetScore,
                omissionSearchOffsetScore = omissionSearchOffSetScore,
                mozcNodeAttributeTable = mozcNodeAttributeTable,
                spatialPriors = spatialPriors,
            )
        }
        return graph
    }

    private fun Node.copyForGraphBuild(): Node = copy(
        f = score,
        g = score,
        prev = null,
        next = null,
        adjustedScore = score,
    )

    private fun MutableMap<Int, MutableList<Node>>.deepCopyForGraphBuild(): MutableMap<Int, MutableList<Node>> =
        LinkedHashMap<Int, MutableList<Node>>(size).also { copy ->
            forEach { (endIndex, nodes) ->
                copy[endIndex] = nodes.mapTo(mutableListOf()) { it.copyForGraphBuild() }
            }
        }

    private fun Char.isAsciiAlphabet(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

    private fun conversionSignature(
        yomiTrie: LOUDSWithTermId,
        englishReadingYomiTrie: LOUDSWithTermId?,
        classifiedSignature: Int,
        userDictionaryRepository: UserDictionaryRepository?,
        learnRepository: LearnRepository?,
        isOmissionSearchEnable: Boolean,
        enableTypoCorrectionJapaneseFlick: Boolean,
        typoCorrectionOffsetScore: Int,
        omissionSearchOffSetScore: Int,
        beamWidth: Int,
        graphNodeDedupMode: GraphNodeDedupMode,
        mozcNodeAttributeTable: MozcNodeAttributeTable?,
        tailPredictionEnabled: Boolean = false,
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): Int {
        var result = System.identityHashCode(yomiTrie)
        result = 31 * result + System.identityHashCode(englishReadingYomiTrie)
        result = 31 * result + classifiedSignature
        result = 31 * result + System.identityHashCode(systemUserYomiTrie)
        result = 31 * result + System.identityHashCode(userDictionaryRepository)
        result = 31 * result + (userDictionaryRepository?.conversionRevision?.hashCode() ?: 0)
        result = 31 * result + System.identityHashCode(learnRepository)
        result = 31 * result + (learnRepository?.conversionRevision?.hashCode() ?: 0)
        result = 31 * result + learningStrength.ordinal
        result = 31 * result + isOmissionSearchEnable.hashCode()
        result = 31 * result + enableTypoCorrectionJapaneseFlick.hashCode()
        result = 31 * result + typoCorrectionOffsetScore
        result = 31 * result + omissionSearchOffSetScore
        result = 31 * result + beamWidth
        result = 31 * result + graphNodeDedupMode.hashCode()
        result = 31 * result + System.identityHashCode(mozcNodeAttributeTable)
        result = 31 * result + tailPredictionEnabled.hashCode()
        return result
    }

    private fun spatialPriorsPrefixMatches(
        cached: List<SpatialCharPrior?>?,
        current: List<SpatialCharPrior?>?,
        prefixLen: Int,
    ): Boolean {
        if (cached == null && current == null) return true
        if (cached == null || current == null) {
            // Treat an all-null list as equivalent to null over the cached prefix.
            val nonNull = cached ?: current ?: return true
            val limit = minOf(prefixLen, nonNull.size)
            for (k in 0 until limit) {
                if (nonNull[k] != null) return false
            }
            return true
        }
        if (cached.size < prefixLen || current.size < prefixLen) return false
        for (k in 0 until prefixLen) {
            if (cached[k] != current[k]) return false
        }
        return true
    }

    internal fun computeScaledTypoPenalty(
        typoCorrectionOffsetScore: Int,
        omissionSearchOffsetScore: Int,
        omissionCount: Int,
        slipPenalty: Int,
        yomiLength: Int,
    ): Int {
        // Pure flick-slip path (omissionCount == 0): keep exact v4.5 clean-word calibration.
        if (omissionCount <= 0) {
            val scaled =
                (typoCorrectionOffsetScore.toLong() * slipPenalty / TypoCandidate.PENALTY_SCALE).toInt()
            val shortWordExtra = when {
                yomiLength == 1 && slipPenalty >= TypoCategory.TapKeyInFlick.penalty ->
                    SINGLE_CHAR_GRAMMAR_EXTRA_PENALTY
                yomiLength == 2 && slipPenalty >= TypoCategory.TapKeyInFlick.penalty ->
                    SHORT_WORD_NON_SPATIAL_EXTRA_PENALTY
                yomiLength == 3 && slipPenalty >= TypoCategory.TapKeyInFlick.penalty ->
                    LEN3_NON_SPATIAL_EXTRA_PENALTY
                yomiLength == 4 && slipPenalty >= TypoCategory.TapKeyInFlick.penalty ->
                    LEN4_NON_SPATIAL_EXTRA_PENALTY
                else -> 0
            }
            return scaled + shortWordExtra
        }

        // Sublinear diminishing omission cost (prevents linear explosion on multi-omission words).
        val effectiveOmissionOffset = if (omissionSearchOffsetScore > 0) omissionSearchOffsetScore else 1900
        val omissionCost = when (omissionCount) {
            1 -> (effectiveOmissionOffset * 0.75).toInt()
            2 -> (effectiveOmissionOffset * 1.15).toInt()
            else -> (effectiveOmissionOffset * 1.45).toInt()
        }
        if (slipPenalty <= 0) {
            return effectiveOmissionOffset
        }

        // Word-length normalized slip cost so 4+ char compound typos (`かつこえ -> がっこう`)
        // land in the +4,400..+4,800 band (or ~+3,200 with spatial support) while short words stay guarded.
        val rawSlipCost =
            (typoCorrectionOffsetScore.toLong() * slipPenalty / TypoCandidate.PENALTY_SCALE).toInt()
        val slipCost = when {
            yomiLength >= 5 -> (rawSlipCost * 0.75).toInt()
            yomiLength == 4 -> (rawSlipCost * 0.80).toInt()
            yomiLength == 3 -> rawSlipCost + COMPOUND_LEN3_EXTRA_PENALTY
            yomiLength == 2 -> rawSlipCost + SHORT_WORD_NON_SPATIAL_EXTRA_PENALTY
            else -> rawSlipCost + SINGLE_CHAR_GRAMMAR_EXTRA_PENALTY
        }
        return omissionCost + slipCost
    }

    internal companion object {
        val nextGraphId = java.util.concurrent.atomic.AtomicLong(1L)
        // app/src/main/assets/id.def: 名詞,サ変接続,*,*,*,*,*
        const val MOZC_UNKNOWN_POS_ID: Short = 1841
        // app/src/main/assets/id.def: 名詞,固有名詞,地域,一般,*,*,*
        const val MOZC_PLACE_GENERAL_POS_ID: Short = 1924
        const val MOZC_MAX_WORD_COST = 32767
        const val SHORT_WORD_NON_SPATIAL_EXTRA_PENALTY = 1600
        const val LEN3_NON_SPATIAL_EXTRA_PENALTY = 1200
        const val COMPOUND_LEN3_EXTRA_PENALTY = 600
        const val LEN4_NON_SPATIAL_EXTRA_PENALTY = 750
        const val SINGLE_CHAR_GRAMMAR_EXTRA_PENALTY = 2200

        /**
         * Filters truncated POS 1924 (`名詞,固有名詞,地域,一般`) two-character `Xの` fragments
         * from upstream system dictionaries (e.g., `仲の`, `上の`, `桜の`) at graph-build time
         * so re-importing upstream dictionary releases preserves `中野`/`上野`/`桜野` conversions
         * without mutating distributed dictionary archives.
         */
        internal fun isTruncatedPos1924NoFragment(
            leftId: Short,
            rightId: Short,
            surface: String,
            yomi: String,
        ): Boolean =
            leftId == MOZC_PLACE_GENERAL_POS_ID &&
                rightId == MOZC_PLACE_GENERAL_POS_ID &&
                surface.length == 2 &&
                surface[1] == 'の' &&
                yomi.endsWith('の')
    }
}
