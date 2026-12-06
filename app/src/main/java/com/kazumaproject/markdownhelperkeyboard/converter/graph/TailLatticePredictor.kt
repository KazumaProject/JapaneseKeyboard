package com.kazumaproject.markdownhelperkeyboard.converter.graph

import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.MozcNodeAttributes
import com.kazumaproject.graph.Node
import com.kazumaproject.hiraToKata
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcNodeAttributeTable
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllHalfWidthAscii
import com.kazumaproject.markdownhelperkeyboard.kana_typo.SpatialCharPrior

/**
 * Adds sentence-level tail prediction nodes to `graph[str.length]` (Layer A / Phase 1-3):
 *
 * 1. System 1: LOUDS prefix predictive matches (exact + bounded 1-typo) on the trailing 2..6 chars.
 * 2. System 2: High-frequency 1/2/3-morpheme Japanese ending & auxiliary chains compiled directly
 *    from the active Mozc dictionary and connection matrix (zero hardcoded POS IDs).
 *
 * Every added node carries [ConversionCorrection.TAIL_PREDICTION] and sets `len = str.length - sPos`
 * so forward DP, backward A*, and commit-length contracts remain exact.
 */
internal object TailLatticePredictor {

    private data class EndingChainSpec(
        val id: String,
        val morphemes: List<String>,
        val surfaceOverride: String? = null,
    )

    private data class CompiledEndingChain(
        val id: String,
        val surface: String,
        val reading: String,
        val leftId: Short,
        val rightId: Short,
        val baseCost: Int,
    )

    private data class TriggerTarget(
        val chainId: String,
        val omissionCount: Int = 0,
        val slipPenalty: Int = 0,
    )

    private data class DictToken(
        val leftId: Short,
        val rightId: Short,
        val wordCost: Int,
        val surface: String,
    )

    private data class CompiledCacheEntry(
        val trieIdentity: Int,
        val matrixIdentity: Int,
        val chainsById: Map<String, List<CompiledEndingChain>>,
    )

    @Volatile
    private var compiledCache: CompiledCacheEntry? = null

    private val ENDING_SPECS: List<EndingChainSpec> = listOf(
        // ます系
        EndingChainSpec("masu", listOf("ます")),
        EndingChainSpec("mashita", listOf("まし", "た")),
        EndingChainSpec("masen", listOf("ませ", "ん")),
        EndingChainSpec("mashou", listOf("ましょ", "う")),
        EndingChainSpec("mashite", listOf("まし", "て")),
        // です系
        EndingChainSpec("desu", listOf("です")),
        EndingChainSpec("deshita", listOf("でし", "た")),
        EndingChainSpec("deshou", listOf("でしょ", "う")),
        EndingChainSpec("desuka", listOf("です", "か")),
        EndingChainSpec("desuga", listOf("です", "が")),
        // ください
        EndingChainSpec("kudasai", listOf("ください")),
        // てい系・でい系
        EndingChainSpec("teimasu", listOf("て", "い", "ます")),
        EndingChainSpec("teimashita", listOf("て", "い", "まし", "た")),
        EndingChainSpec("teiru", listOf("て", "いる")),
        EndingChainSpec("deimasu", listOf("で", "い", "ます")),
        EndingChainSpec("deimashita", listOf("で", "い", "まし", "た")),
        EndingChainSpec("deiru", listOf("で", "いる")),
        // い系（直前が「て」のとき）
        EndingChainSpec("imasu", listOf("い", "ます")),
        EndingChainSpec("imashita", listOf("い", "まし", "た")),
        // し系
        EndingChainSpec("shimasu", listOf("し", "ます")),
        EndingChainSpec("shimashita", listOf("し", "まし", "た")),
        EndingChainSpec("shimasen", listOf("し", "ませ", "ん")),
        EndingChainSpec("shimashou", listOf("し", "ましょ", "う")),
        // き系（行ってきます・行ってきました）
        EndingChainSpec("kimasu", listOf("き", "ます")),
        EndingChainSpec("kimashita", listOf("き", "まし", "た")),
        // でき系
        EndingChainSpec("dekimasu", listOf("でき", "ます")),
        EndingChainSpec("dekimashita", listOf("でき", "まし", "た")),
        // あり系
        EndingChainSpec("arimasu", listOf("あり", "ます")),
        EndingChainSpec("arimashita", listOf("あり", "まし", "た")),
        EndingChainSpec("arimasen", listOf("あり", "ませ", "ん")),
        // ござい系
        EndingChainSpec("gozaimasu", listOf("ござい", "ます")),
        EndingChainSpec("gozaimashita", listOf("ござい", "まし", "た")),
    )

    // Tail substring -> candidate ending chains (length 1..4)
    private val TAIL_TRIGGERS: Map<String, List<TriggerTarget>> = mapOf(
        // 1-char exact
        "ま" to listOf(
            TriggerTarget("masu"),
            TriggerTarget("mashita"),
            TriggerTarget("masen"),
            TriggerTarget("mashou"),
        ),
        "で" to listOf(
            TriggerTarget("desu"),
            TriggerTarget("deshita"),
            TriggerTarget("deshou"),
        ),
        // 1-char flick / omission
        "め" to listOf(
            TriggerTarget("masu", slipPenalty = 100),
            TriggerTarget("mashita", slipPenalty = 100),
            TriggerTarget("masen", slipPenalty = 100),
            TriggerTarget("mashou", slipPenalty = 100),
        ),
        "み" to listOf(
            TriggerTarget("masu", slipPenalty = 100),
            TriggerTarget("mashita", slipPenalty = 100),
        ),
        "て" to listOf(
            TriggerTarget("desu", omissionCount = 1),
            TriggerTarget("deshita", omissionCount = 1),
            TriggerTarget("deshou", omissionCount = 1),
        ),
        // 2-char exact
        "まし" to listOf(
            TriggerTarget("mashita"),
            TriggerTarget("mashite"),
        ),
        "ませ" to listOf(
            TriggerTarget("masen"),
        ),
        "でし" to listOf(
            TriggerTarget("deshita"),
            TriggerTarget("deshou"),
        ),
        "てい" to listOf(
            TriggerTarget("teimasu"),
            TriggerTarget("teimashita"),
            TriggerTarget("teiru"),
        ),
        "くだ" to listOf(
            TriggerTarget("kudasai"),
        ),
        "でき" to listOf(
            TriggerTarget("dekimasu"),
            TriggerTarget("dekimashita"),
        ),
        "あり" to listOf(
            TriggerTarget("arimasu"),
            TriggerTarget("arimashita"),
            TriggerTarget("arimasen"),
        ),
        "いま" to listOf(
            TriggerTarget("imasu"),
            TriggerTarget("imashita"),
        ),
        "しま" to listOf(
            TriggerTarget("shimasu"),
            TriggerTarget("shimashita"),
            TriggerTarget("shimasen"),
            TriggerTarget("shimashou"),
        ),
        "きま" to listOf(
            TriggerTarget("kimasu"),
            TriggerTarget("kimashita"),
        ),
        // 2-char omission / flick
        "くた" to listOf(
            TriggerTarget("kudasai", omissionCount = 1),
        ),
        "てし" to listOf(
            TriggerTarget("deshita", omissionCount = 1),
            TriggerTarget("deshou", omissionCount = 1),
        ),
        "てき" to listOf(
            TriggerTarget("dekimasu", omissionCount = 1),
            TriggerTarget("dekimashita", omissionCount = 1),
        ),
        "いめ" to listOf(
            TriggerTarget("imasu", slipPenalty = 100),
            TriggerTarget("imashita", slipPenalty = 100),
        ),
        "しめ" to listOf(
            TriggerTarget("shimasu", slipPenalty = 100),
            TriggerTarget("shimashita", slipPenalty = 100),
            TriggerTarget("shimasen", slipPenalty = 100),
            TriggerTarget("shimashou", slipPenalty = 100),
        ),
        "しみ" to listOf(
            TriggerTarget("shimasu", slipPenalty = 100),
            TriggerTarget("shimashita", slipPenalty = 100),
        ),
        "きめ" to listOf(
            TriggerTarget("kimasu", slipPenalty = 100),
            TriggerTarget("kimashita", slipPenalty = 100),
        ),
        // 3-char exact/typo
        "ましょ" to listOf(
            TriggerTarget("mashou"),
        ),
        "でしょ" to listOf(
            TriggerTarget("deshou"),
        ),
        "ていま" to listOf(
            TriggerTarget("teimasu"),
            TriggerTarget("teimashita"),
            TriggerTarget("deimasu", omissionCount = 1),
            TriggerTarget("deimashita", omissionCount = 1),
        ),
        "ていめ" to listOf(
            TriggerTarget("teimasu", slipPenalty = 100),
            TriggerTarget("teimashita", slipPenalty = 100),
            TriggerTarget("deimasu", omissionCount = 1, slipPenalty = 100),
            TriggerTarget("deimashita", omissionCount = 1, slipPenalty = 100),
        ),
        "でい" to listOf(
            TriggerTarget("deimasu"),
            TriggerTarget("deimashita"),
            TriggerTarget("deiru"),
        ),
        "でいま" to listOf(
            TriggerTarget("deimasu"),
            TriggerTarget("deimashita"),
        ),
        "でいめ" to listOf(
            TriggerTarget("deimasu", slipPenalty = 100),
            TriggerTarget("deimashita", slipPenalty = 100),
        ),
        // 4-char exact/typo
        "ございま" to listOf(
            TriggerTarget("gozaimasu"),
            TriggerTarget("gozaimashita"),
        ),
        "ごさいめ" to listOf(
            TriggerTarget("gozaimasu", omissionCount = 1, slipPenalty = 100),
            TriggerTarget("gozaimashita", omissionCount = 1, slipPenalty = 100),
        ),
        "こざいめ" to listOf(
            TriggerTarget("gozaimasu", omissionCount = 1, slipPenalty = 100),
            TriggerTarget("gozaimashita", omissionCount = 1, slipPenalty = 100),
        ),
        "こさいめ" to listOf(
            TriggerTarget("gozaimasu", omissionCount = 2, slipPenalty = 100),
            TriggerTarget("gozaimashita", omissionCount = 2, slipPenalty = 100),
        ),
        "こさいま" to listOf(
            TriggerTarget("gozaimasu", omissionCount = 2),
            TriggerTarget("gozaimashita", omissionCount = 2),
        ),
    )

    fun appendTailPredictionNodes(
        str: String,
        graph: MutableMap<Int, MutableList<Node>>,
        yomiTrie: LOUDSWithTermId,
        tangoTrie: LOUDS,
        tokenArray: TokenArray,
        succinctBitVectorLBSYomi: SuccinctBitVector,
        succinctBitVectorIsLeafYomi: SuccinctBitVector,
        succinctBitVectorTokenArray: SuccinctBitVector,
        succinctBitVectorTangoLBS: SuccinctBitVector,
        connectionMatrix: ConnectionMatrix.CostTable?,
        predictionConfig: PredictionConfig,
        isOmissionSearchEnable: Boolean,
        enableTypoCorrectionJapaneseFlick: Boolean,
        typoCorrectionOffsetScore: Int,
        omissionSearchOffsetScore: Int,
        mozcNodeAttributeTable: MozcNodeAttributeTable?,
        spatialPriors: List<SpatialCharPrior?>?,
    ) {
        val nodes = collectTailPredictionNodes(
            str = str,
            yomiTrie = yomiTrie,
            tangoTrie = tangoTrie,
            tokenArray = tokenArray,
            succinctBitVectorLBSYomi = succinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = succinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = succinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = succinctBitVectorTangoLBS,
            connectionMatrix = connectionMatrix,
            predictionConfig = predictionConfig,
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffsetScore = omissionSearchOffsetScore,
            mozcNodeAttributeTable = mozcNodeAttributeTable,
            spatialPriors = spatialPriors,
            hasValidPredecessor = { pos ->
                pos == 0 || (graph[pos]?.any { it.candidateSource != CandidateSource.UNKNOWN } == true)
            },
        )
        if (nodes.isEmpty()) return
        val endNodes = graph.computeIfAbsent(str.length) { mutableListOf() }
        for (node in nodes) {
            val exists = endNodes.any {
                (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0 &&
                    it.sPos == node.sPos && it.tango == node.tango && it.l == node.l && it.r == node.r
            }
            if (!exists) endNodes.add(node)
        }
    }

    fun collectTailPredictionNodes(
        str: String,
        yomiTrie: LOUDSWithTermId,
        tangoTrie: LOUDS,
        tokenArray: TokenArray,
        succinctBitVectorLBSYomi: SuccinctBitVector,
        succinctBitVectorIsLeafYomi: SuccinctBitVector,
        succinctBitVectorTokenArray: SuccinctBitVector,
        succinctBitVectorTangoLBS: SuccinctBitVector,
        connectionMatrix: ConnectionMatrix.CostTable?,
        predictionConfig: PredictionConfig,
        isOmissionSearchEnable: Boolean,
        enableTypoCorrectionJapaneseFlick: Boolean,
        typoCorrectionOffsetScore: Int,
        omissionSearchOffsetScore: Int,
        mozcNodeAttributeTable: MozcNodeAttributeTable?,
        spatialPriors: List<SpatialCharPrior?>?,
        hasValidPredecessor: (Int) -> Boolean,
    ): List<Node> {
        if (!predictionConfig.japanesePredictionEnabled) return emptyList()
        val len = str.length
        if (len < MIN_INPUT_LENGTH || str.isAllHalfWidthAscii() || str.all { it.isDigit() }) return emptyList()

        fun mozcAttrs(leftId: Short): Int =
            mozcNodeAttributeTable?.attributesFor(leftId.toInt()) ?: MozcNodeAttributes.NONE

        val system2Candidates = ArrayList<Node>(MAX_SYSTEM2_NODES + 4)
        val system1Candidates = ArrayList<Node>(MAX_SYSTEM1_NODES + 4)

        // --- System 2: Compiled 1/2/3-morpheme ending & auxiliary chains ---
        if (connectionMatrix != null) {
            val chainsById = getOrCompileEndingChains(
                yomiTrie = yomiTrie,
                tangoTrie = tangoTrie,
                tokenArray = tokenArray,
                lbsYomi = succinctBitVectorLBSYomi,
                isLeafYomi = succinctBitVectorIsLeafYomi,
                tokenBitVector = succinctBitVectorTokenArray,
                tangoLbs = succinctBitVectorTangoLBS,
                connectionMatrix = connectionMatrix,
            )
            val maxTailLen = minOf(4, len - 1)
            for (tailLen in 1..maxTailLen) {
                val tailStart = len - tailLen
                if (tailStart <= 0 || !hasValidPredecessor(tailStart)) continue
                val tail = str.substring(tailStart, len)
                val triggers = TAIL_TRIGGERS[tail] ?: continue
                for (trigger in triggers) {
                    if (trigger.omissionCount > 0 && !isOmissionSearchEnable) continue
                    if (trigger.slipPenalty > 0 && !enableTypoCorrectionJapaneseFlick) continue
                    val compiledList = chainsById[trigger.chainId] ?: continue
                    for (compiled in compiledList) {
                        val extraChars = compiled.reading.length - tailLen
                        if (extraChars <= 0) continue
                        val typoPenalty = computeTailTypoPenalty(
                            omissionCount = trigger.omissionCount,
                            slipPenalty = trigger.slipPenalty,
                            typoOffset = typoCorrectionOffsetScore,
                            omissionOffset = omissionSearchOffsetScore,
                        )
                        val predPenalty = extraChars * SYSTEM2_PER_EXTRA_CHAR_COST
                        val totalCost = compiled.baseCost + typoPenalty + predPenalty
                        val mask = ConversionCorrection.TAIL_PREDICTION or
                            (if (trigger.omissionCount > 0) ConversionCorrection.OMISSION else 0) or
                            (if (trigger.slipPenalty > 0) ConversionCorrection.JAPANESE_FLICK else 0)
                        system2Candidates.add(
                            Node(
                                l = compiled.leftId,
                                r = compiled.rightId,
                                score = totalCost,
                                f = totalCost,
                                g = totalCost,
                                tango = compiled.surface,
                                len = tailLen.toShort(),
                                yomiUsed = compiled.reading,
                                sPos = tailStart,
                                mozcAttributes = mozcAttrs(compiled.leftId),
                                correctionMask = mask,
                            )
                        )
                    }
                }
            }
        }

        // --- System 1: LOUDS tail morpheme prefix prediction (exact + bounded 1-typo) ---
        val maxLookahead = minOf(MAX_SYSTEM1_LOOKAHEAD, maxOf(predictionConfig.normalizedLookaheadCharacterCount, 4))
        val minStart = maxOf(1, len - MAX_SYSTEM1_TAIL_LEN)
        val maxStart = len - MIN_SYSTEM1_TAIL_LEN
        val exactHits = ArrayList<Node>(SYSTEM1_EXACT_LIMIT * 2)
        val typoHits = ArrayList<Node>(SYSTEM1_TYPO_LIMIT * 2)

        for (tailStart in minStart..maxStart) {
            if (!hasValidPredecessor(tailStart)) continue
            val tail = str.substring(tailStart, len)
            val tailLen = tail.length
            val maxReadingLength = tailLen + maxLookahead

            // 1a. Exact prefix matches
            var exactVisited = 0
            yomiTrie.forEachPredictiveMatchUntil(
                prefix = tail,
                maxReadingLength = maxReadingLength,
                lbsIndex = succinctBitVectorLBSYomi,
                leafIndex = succinctBitVectorIsLeafYomi,
            ) { reading, termId ->
                if (exactVisited >= MAX_EXACT_PREDICTIVE_LEAVES) return@forEachPredictiveMatchUntil false
                val extraChars = reading.length - tailLen
                if (extraChars <= 0) return@forEachPredictiveMatchUntil true
                exactVisited++
                val predPenalty = SYSTEM1_BASE_PENALTY + extraChars * SYSTEM1_PER_EXTRA_CHAR_COST
                tokenArray.forEachDictionaryByYomiTermId(
                    termId,
                    succinctBitVectorTokenArray,
                ) { pos, wordCost, tokenNodeId ->
                    val cost = wordCost.toInt() + predPenalty
                    if (exactHits.size >= SYSTEM1_EXACT_LIMIT && cost >= exactHits.last().score) {
                        return@forEachDictionaryByYomiTermId
                    }
                    val surface = when (tokenNodeId) {
                        -2 -> reading
                        -1 -> reading.hiraToKata()
                        else -> tangoTrie.getLetter(tokenNodeId, succinctBitVectorTangoLBS)
                    }
                    val leftId = tokenArray.leftIds[pos.toInt()]
                    val rightId = tokenArray.rightIds[pos.toInt()]
                    insertTopK(
                        exactHits,
                        Node(
                            l = leftId,
                            r = rightId,
                            score = cost,
                            f = cost,
                            g = cost,
                            tango = surface,
                            len = tailLen.toShort(),
                            yomiUsed = reading,
                            sPos = tailStart,
                            mozcAttributes = mozcAttrs(leftId),
                            correctionMask = ConversionCorrection.TAIL_PREDICTION,
                        ),
                        SYSTEM1_EXACT_LIMIT,
                    )
                }
                exactVisited < MAX_EXACT_PREDICTIVE_LEAVES
            }

            // 1b. Bounded typo-tolerant prefix matches
            if (enableTypoCorrectionJapaneseFlick || isOmissionSearchEnable) {
                yomiTrie.forEachTypoPredictiveMatch(
                    prefix = tail,
                    maxReadingLength = maxReadingLength,
                    lbsIndex = succinctBitVectorLBSYomi,
                    leafIndex = succinctBitVectorIsLeafYomi,
                    allowOmissionCombo = isOmissionSearchEnable,
                    allowFlickSlip = enableTypoCorrectionJapaneseFlick,
                    maxOmissions = 1,
                    maxSlipPenalty = TypoCategory.TapKeyInFlick.penalty,
                    spatialPriors = spatialPriors,
                    prefixStartIndex = tailStart,
                ) { reading, termId, omCount, slipPen ->
                    val extraChars = reading.length - tailLen
                    if (extraChars <= 0) return@forEachTypoPredictiveMatch
                    val typoPen = computeTailTypoPenalty(
                        omissionCount = omCount,
                        slipPenalty = slipPen,
                        typoOffset = typoCorrectionOffsetScore,
                        omissionOffset = omissionSearchOffsetScore,
                    )
                    val predPenalty = SYSTEM1_BASE_PENALTY + extraChars * SYSTEM1_PER_EXTRA_CHAR_COST + typoPen
                    tokenArray.forEachDictionaryByYomiTermId(
                        termId,
                        succinctBitVectorTokenArray,
                    ) { pos, wordCost, tokenNodeId ->
                        val cost = wordCost.toInt() + predPenalty
                        if (typoHits.size >= SYSTEM1_TYPO_LIMIT && cost >= typoHits.last().score) {
                            return@forEachDictionaryByYomiTermId
                        }
                        val surface = when (tokenNodeId) {
                            -2 -> reading
                            -1 -> reading.hiraToKata()
                            else -> tangoTrie.getLetter(tokenNodeId, succinctBitVectorTangoLBS)
                        }
                        val leftId = tokenArray.leftIds[pos.toInt()]
                        val rightId = tokenArray.rightIds[pos.toInt()]
                        val mask = ConversionCorrection.TAIL_PREDICTION or
                            (if (omCount > 0) ConversionCorrection.OMISSION else 0) or
                            (if (slipPen > 0) ConversionCorrection.JAPANESE_FLICK else 0)
                        insertTopK(
                            typoHits,
                            Node(
                                l = leftId,
                                r = rightId,
                                score = cost,
                                f = cost,
                                g = cost,
                                tango = surface,
                                len = tailLen.toShort(),
                                yomiUsed = reading,
                                sPos = tailStart,
                                mozcAttributes = mozcAttrs(leftId),
                                correctionMask = mask,
                            ),
                            SYSTEM1_TYPO_LIMIT,
                        )
                    }
                }
            }
        }

        system1Candidates.addAll(exactHits)
        system1Candidates.addAll(typoHits)

        // Merge & deduplicate by (sPos, tango, l, r), respecting the 18-node total budget
        val dedupedSystem2 = deduplicateNodes(system2Candidates).take(MAX_SYSTEM2_NODES)
        val remainingBudget = (MAX_TOTAL_TAIL_NODES - dedupedSystem2.size).coerceAtLeast(0)
        val dedupedSystem1 = deduplicateNodes(system1Candidates).take(minOf(MAX_SYSTEM1_NODES, remainingBudget))

        if (dedupedSystem2.isEmpty() && dedupedSystem1.isEmpty()) return emptyList()

        val result = ArrayList<Node>(dedupedSystem2.size + dedupedSystem1.size)
        for (node in dedupedSystem2) {
            result.add(node)
        }
        for (node in dedupedSystem1) {
            val exists = result.any {
                it.sPos == node.sPos && it.tango == node.tango && it.l == node.l && it.r == node.r
            }
            if (!exists) {
                result.add(node)
            }
        }
        return result
    }

    private fun insertTopK(list: MutableList<Node>, node: Node, limit: Int) {
        var idx = list.size
        while (idx > 0 && node.score < list[idx - 1].score) idx--
        if (list.size == limit) list.removeAt(limit - 1)
        list.add(idx, node)
    }

    private fun deduplicateNodes(nodes: List<Node>): List<Node> {
        if (nodes.isEmpty()) return emptyList()
        val sorted = nodes.sortedBy { it.score }
        val seen = HashSet<String>(sorted.size)
        val out = ArrayList<Node>(sorted.size)
        for (n in sorted) {
            val key = "${n.sPos}|${n.tango}|${n.l}|${n.r}"
            if (seen.add(key)) {
                out.add(n)
            }
        }
        return out
    }

    private fun computeTailTypoPenalty(
        omissionCount: Int,
        slipPenalty: Int,
        typoOffset: Int,
        omissionOffset: Int,
    ): Int {
        val effOmission = if (omissionOffset > 0) omissionOffset else 1900
        val effTypo = if (typoOffset > 0) typoOffset else 3000
        val omCost = when {
            omissionCount <= 0 -> 0
            omissionCount == 1 -> (effOmission * 0.55).toInt()
            else -> (effOmission * 0.90).toInt()
        }
        val slipCost = if (slipPenalty <= 0) {
            0
        } else {
            val raw = (effTypo.toLong() * slipPenalty / TypoCandidate.PENALTY_SCALE).toInt()
            (raw * 0.55).toInt()
        }
        return omCost + slipCost
    }

    private fun getOrCompileEndingChains(
        yomiTrie: LOUDSWithTermId,
        tangoTrie: LOUDS,
        tokenArray: TokenArray,
        lbsYomi: SuccinctBitVector,
        isLeafYomi: SuccinctBitVector,
        tokenBitVector: SuccinctBitVector,
        tangoLbs: SuccinctBitVector,
        connectionMatrix: ConnectionMatrix.CostTable,
    ): Map<String, List<CompiledEndingChain>> {
        val trieId = System.identityHashCode(yomiTrie)
        val matrixId = System.identityHashCode(connectionMatrix)
        compiledCache?.takeIf { it.trieIdentity == trieId && it.matrixIdentity == matrixId }
            ?.let { return it.chainsById }

        val tokenCache = HashMap<String, List<DictToken>>()
        fun lookupKanaTokens(reading: String): List<DictToken> {
            tokenCache[reading]?.let { return it }
            val nodeIdx = yomiTrie.getNodeIndex(reading, lbsYomi)
            if (nodeIdx <= 0 || !yomiTrie.isLeaf[nodeIdx]) {
                tokenCache[reading] = emptyList()
                return emptyList()
            }
            val termId = yomiTrie.getTermId(nodeIdx, isLeafYomi)
            val tokens = ArrayList<DictToken>()
            tokenArray.forEachDictionaryByYomiTermId(termId, tokenBitVector) { pos, wordCost, tokenNodeId ->
                val surface = when (tokenNodeId) {
                    -2 -> reading
                    -1 -> reading.hiraToKata()
                    else -> tangoTrie.getLetter(tokenNodeId, tangoLbs)
                }
                if (surface == reading) {
                    tokens.add(
                        DictToken(
                            leftId = tokenArray.leftIds[pos.toInt()],
                            rightId = tokenArray.rightIds[pos.toInt()],
                            wordCost = wordCost.toInt(),
                            surface = surface,
                        )
                    )
                }
            }
            tokens.sortBy { it.wordCost }
            tokenCache[reading] = tokens
            return tokens
        }

        val compiledMap = HashMap<String, List<CompiledEndingChain>>(ENDING_SPECS.size)
        for (spec in ENDING_SPECS) {
            val compiled = compileChain(spec, ::lookupKanaTokens, connectionMatrix)
            if (compiled.isNotEmpty()) {
                compiledMap[spec.id] = compiled
            }
        }
        compiledCache = CompiledCacheEntry(trieId, matrixId, compiledMap)
        return compiledMap
    }

    private fun compileChain(
        spec: EndingChainSpec,
        lookup: (String) -> List<DictToken>,
        connectionMatrix: ConnectionMatrix.CostTable,
    ): List<CompiledEndingChain> {
        val lists = spec.morphemes.map { lookup(it) }
        if (lists.any { it.isEmpty() }) return emptyList()
        val fullReading = spec.morphemes.joinToString("")
        val fullSurface = spec.surfaceOverride ?: fullReading

        if (lists.size == 1) {
            // Keep up to 2 lowest-cost distinct leftId entries for 1-morpheme endings (e.g. ます, です, ください).
            val bestByLeft = LinkedHashMap<Short, DictToken>()
            for (tok in lists[0]) {
                val prev = bestByLeft[tok.leftId]
                if (prev == null || tok.wordCost < prev.wordCost) {
                    bestByLeft[tok.leftId] = tok
                }
            }
            return bestByLeft.values
                .sortedBy { it.wordCost }
                .take(2)
                .map { tok ->
                    CompiledEndingChain(
                        id = spec.id,
                        surface = fullSurface,
                        reading = fullReading,
                        leftId = tok.leftId,
                        rightId = tok.rightId,
                        baseCost = tok.wordCost,
                    )
                }
        }

        // Dynamic programming over morphemes preserving (firstLeftId, currentRightId) -> min internal cost.
        // Because chains have length 2..3 and each morpheme has only a few kana tokens, this takes microseconds.
        data class StateKey(val firstLeftId: Short, val lastRightId: Short)
        var dp = HashMap<StateKey, Int>()
        for (tok in lists[0].take(8)) {
            val key = StateKey(tok.leftId, tok.rightId)
            val prev = dp[key]
            if (prev == null || tok.wordCost < prev) {
                dp[key] = tok.wordCost
            }
        }
        for (step in 1 until lists.size) {
            val nextDp = HashMap<StateKey, Int>()
            val nextTokens = lists[step].take(8)
            for ((stateKey, costSoFar) in dp) {
                for (tok in nextTokens) {
                    val edge = connectionMatrix.cost(stateKey.lastRightId.toInt(), tok.leftId.toInt())
                    val total = costSoFar + edge + tok.wordCost
                    val nextKey = StateKey(stateKey.firstLeftId, tok.rightId)
                    val prev = nextDp[nextKey]
                    if (prev == null || total < prev) {
                        nextDp[nextKey] = total
                    }
                }
            }
            dp = nextDp
            if (dp.isEmpty()) return emptyList()
        }

        // Keep up to 2 best distinct leftIds (scored by baseCost + EOS connection cost so genuine
        // sentence-final chains beat non-sentence-final POS variants).
        val bestByLeft = HashMap<Short, Pair<StateKey, Int>>()
        for ((key, baseCost) in dp) {
            val rankCost = baseCost + connectionMatrix.cost(key.lastRightId.toInt(), 0)
            val prev = bestByLeft[key.firstLeftId]
            if (prev == null || rankCost < (prev.second + connectionMatrix.cost(prev.first.lastRightId.toInt(), 0))) {
                bestByLeft[key.firstLeftId] = key to baseCost
            }
        }
        return bestByLeft.values
            .sortedBy { (k, c) -> c + connectionMatrix.cost(k.lastRightId.toInt(), 0) }
            .take(2)
            .map { (k, c) ->
                CompiledEndingChain(
                    id = spec.id,
                    surface = fullSurface,
                    reading = fullReading,
                    leftId = k.firstLeftId,
                    rightId = k.lastRightId,
                    baseCost = c,
                )
            }
    }

    private const val MIN_INPUT_LENGTH = 3
    private const val MIN_SYSTEM1_TAIL_LEN = 2
    private const val MAX_SYSTEM1_TAIL_LEN = 6
    private const val MAX_SYSTEM1_LOOKAHEAD = 5
    private const val MAX_EXACT_PREDICTIVE_LEAVES = 32
    private const val SYSTEM1_EXACT_LIMIT = 6
    private const val SYSTEM1_TYPO_LIMIT = 4
    private const val MAX_SYSTEM2_NODES = 14
    private const val MAX_SYSTEM1_NODES = 8
    private const val MAX_TOTAL_TAIL_NODES = 18
    private const val SYSTEM2_PER_EXTRA_CHAR_COST = 250
    private const val SYSTEM1_BASE_PENALTY = 700
    private const val SYSTEM1_PER_EXTRA_CHAR_COST = 650
}
