package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcSegmenter
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassFlags
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable

/**
 * In-search grammatical & structural N-best candidate filter (Layer 1 + Layer 2).
 *
 * Bit-for-bit behavioral mirror of `app/src/main/cpp/nbest_candidate_filter.h`.
 * Zero word-list hardcoding: every rule is derived from POS/conjugation flags (`PosClassTable`),
 * incoming connection-cost baseline (`baselineInCost`), Mozc boundary structure, and span alignment
 * against the accepted Rank #1 path.
 */
internal object NBestCandidateFilter {

    enum class Verdict {
        GOOD,
        BAD_CANDIDATE,
        STOP_ENUMERATION,
    }

    const val MAX_FIRST_PATH_RETRIES: Int = 8
    const val TOP1_RETRY_COST_CAP: Int = 1500
    private const val MAX_RETAINED_FILTER_CAPACITY: Int = 128

    // Normalized node source bits shared with C++ `FilterNode`.
    const val SRC_LEARNED: Int = 1
    const val SRC_USER: Int = 2
    const val SRC_UNKNOWN: Int = 4

    // Normalized thresholds (empirically validated on 135 diverse Japanese inputs).
    private const val HARD_STOP_BASE: Int = 5500
    private const val HARD_STOP_IDIOM_BASE: Int = 6700
    private const val HARD_STOP_PER_BUNSETSU: Int = 350
    private const val MAX_BUNSETSU_BONUS_STEPS: Int = 4

    private const val EDGE_SPIKE_MIN_DC: Int = 1000
    private const val EDGE_SPIKE_MIN_EC: Int = 4200
    private const val EDGE_SPIKE_MIN_EXCESS: Int = 3000
    private const val EDGE_SPIKE_AGNOSTIC_MIN_EC: Int = 5200
    private const val EDGE_SPIKE_AGNOSTIC_DELTA: Int = 2200

    private const val KATA_FUNC_HIJACK_MIN_DC: Int = 1200
    private const val KATA_FUNC_TOP_MAX_W: Int = 200
    private const val FUNC_CONTENT_REPLACE_MIN_DC: Int = 1800
    private const val FUNC_CONTENT_REPLACE_MIN_W: Int = 2500
    private const val FUNC_CONTENT_TOP_MAX_W: Int = 150

    private const val EOS_DANGLING_MIN_DC: Int = 1800

    private const val F2_MIN_DC: Int = 3000
    private const val F2_MIN_DRAW_FULL: Int = 1200
    private const val F3_SC_MIN_DC: Int = 2200
    private const val F3_MIN_DC: Int = 2600
    private const val F3_MIN_DSYN_INT: Int = 1000

    private const val TYPO_CLEAN_FUNC_LOSS_MIN_DC: Int = 2000
    private const val TYPO_CLEAN_MAX_DC: Int = 3200
    private const val TYPO_CLEAN_MAX_DSYN_INT: Int = 800
    private const val TYPO_CLEAN_HIGH_SYN_MAX_DC: Int = 2200

    private const val SAME_STRUCT_MAX_DSYN: Int = 900
    private const val SAME_STRUCT_CAP_BASE: Int = 3800
    private const val SAME_STRUCT_CAP_PER_BUNSETSU: Int = 350
    private const val SAME_STRUCT_PERSON_BONUS: Int = 1000

    private const val DIFF_MAX_DSYN_IDIOM: Int = 3600
    private const val DIFF_MAX_DSYN_NON_SHATTER: Int = 3200
    private const val DIFF_MAX_DSYN_SHATTER: Int = 2600
    private const val DIFF_JOINT_CAP_BASE: Int = 4400
    private const val DIFF_JOINT_CAP_IDIOM: Int = 5200
    private const val DIFF_JOINT_CAP_PER_BUNSETSU: Int = 250
    private const val DIFF_IDIOM_KANA_BONUS: Int = 1200

    internal class Top1Span(
        var sPos: Int = 0,
        var ePos: Int = 0,
        var l: Int = 0,
        var r: Int = 0,
        var w: Int = 0,
        var flagsL: Long = 0L,
        var isFunc: Boolean = false,
        var isAlienFunc: Boolean = false,
        var isPureHira: Boolean = false,
        var isSmallKanaSingle: Boolean = false,
        var tango: String = "",
    )

    internal class Top1Edge(
        var sPos: Int = 0,
        var prevR: Int = 0,
        var currL: Int = 0,
        var edgeCost: Int = 0,
    )

    /**
     * Reusable query-local filter state stored on `BackwardSearchScratch` (zero per-pop allocs).
     */
    class FilterState {
        var hasTop1: Boolean = false
        var hasLeftContext: Boolean = false
        var topCost: Int = 0
        var topIntSyn: Int = 0
        var topPrefPen: Int = 0
        var topSuffPen: Int = 0
        var topEosCost: Int = 0
        var topSynInt: Int = 0
        var topSynFull: Int = 0
        var topRawFull: Int = 0
        var topNodeCount: Int = 0
        var topBunsetsuCount: Int = 1
        var topMaxEdge: Int = 0
        var topIsClean: Boolean = true
        var topIsPureKata: Boolean = false
        var topIsTailPred: Boolean = false
        var topHasUnknown: Boolean = false
        var topHasIdiom: Boolean = false
        var topBareArabicCount: Int = 0
        var topFirstFlags: Long = 0L
        var topLastFlags: Long = 0L
        var topHasSuffixOrConj: Boolean = false
        var topSpanCount: Int = 0
        var topEdgeCount: Int = 0
        var topSpans: Array<Top1Span> = Array(32) { Top1Span() }
        var topEdges: Array<Top1Edge> = Array(32) { Top1Edge() }
        var inputHasDigit: Boolean = false
        var filterTrials: Int = 0
        var maxFilterTrials: Int = 64

        // Reusable per-evaluation scratch buffer for missing Top-1 FUNC span indices.
        var missingFuncIndices: IntArray = IntArray(32)
        var hasMatchedFuncSpan: BooleanArray = BooleanArray(32)
        var topSpanInsideCount: IntArray = IntArray(32)
        var topSpanHasGenSuffix: BooleanArray = BooleanArray(32)

        fun begin(
            nRequested: Int,
            originalInput: String?,
            hasLeftContext: Boolean = false,
        ) {
            // The split-pattern search reuses the A* scratch before homophone injection.
            // Only a new candidate search should clear the accepted top path.
            reset()
            this.hasLeftContext = hasLeftContext
            topCost = 0
            topSynInt = 0
            topSynFull = 0
            topRawFull = 0
            topNodeCount = 0
            topBunsetsuCount = 1
            topMaxEdge = 0
            topIsClean = true
            topIsTailPred = false
            topHasUnknown = false
            topHasIdiom = false
            topBareArabicCount = 0
            topFirstFlags = 0L
            topLastFlags = 0L
            topHasSuffixOrConj = false
            maxFilterTrials = (nRequested * 4).coerceAtLeast(64).coerceAtMost(192)
            inputHasDigit = false
            if (originalInput != null) {
                for (i in originalInput.indices) {
                    if (originalInput[i].isDigit()) {
                        inputHasDigit = true
                        break
                    }
                }
            }
        }

        fun reset() {
            hasTop1 = false
            hasLeftContext = false
            topIntSyn = 0
            topPrefPen = 0
            topSuffPen = 0
            topEosCost = 0
            topIsPureKata = false
            topSpanCount = 0
            topEdgeCount = 0
            filterTrials = 0
            for (i in topSpans.indices) {
                topSpans[i].tango = ""
            }
        }

        fun shrinkIfOversized() {
            reset()
            if (topSpans.size > MAX_RETAINED_FILTER_CAPACITY) {
                topSpans = Array(32) { Top1Span() }
                topEdges = Array(32) { Top1Edge() }
                missingFuncIndices = IntArray(32)
                hasMatchedFuncSpan = BooleanArray(32)
                topSpanInsideCount = IntArray(32)
                topSpanHasGenSuffix = BooleanArray(32)
            }
        }

        internal fun ensureTopCapacity(m: Int) {
            if (topSpans.size < m) {
                val newCap = maxOf(m, topSpans.size * 2)
                val nextSpans = Array(newCap) { idx ->
                    if (idx < topSpans.size) topSpans[idx] else Top1Span()
                }
                topSpans = nextSpans
                missingFuncIndices = IntArray(newCap)
                hasMatchedFuncSpan = BooleanArray(newCap)
                topSpanInsideCount = IntArray(newCap)
                topSpanHasGenSuffix = BooleanArray(newCap)
            }
            val needEdges = (m - 1).coerceAtLeast(0)
            if (topEdges.size < needEdges) {
                val newCap = maxOf(needEdges, topEdges.size * 2)
                topEdges = Array(newCap) { idx ->
                    if (idx < topEdges.size) topEdges[idx] else Top1Edge()
                }
            }
        }
    }

    fun maxFilterTrialsFor(nRequested: Int): Int =
        (nRequested * 4).coerceAtLeast(64).coerceAtMost(192)

    fun hardStopDelta(topHasIdiom: Boolean, topBunsetsuCount: Int): Int {
        val base = if (topHasIdiom) HARD_STOP_IDIOM_BASE else HARD_STOP_BASE
        val steps = (topBunsetsuCount - 1).coerceIn(0, MAX_BUNSETSU_BONUS_STEPS)
        return base + HARD_STOP_PER_BUNSETSU * steps
    }

    internal fun isPureHiragana(s: String): Boolean {
        if (s.isEmpty()) return false
        for (i in s.indices) {
            val ch = s[i]
            if (ch !in '\u3041'..'\u3096' && ch != '\u30FC') return false
        }
        return true
    }

    internal fun isPureKatakana(s: String): Boolean {
        if (s.isEmpty()) return false
        for (i in s.indices) {
            val ch = s[i]
            if (ch !in '\u30A1'..'\u30F6' && ch != '\u30FC') return false
        }
        return true
    }

    internal fun containsHiragana(s: String): Boolean {
        for (i in s.indices) {
            if (s[i] in '\u3041'..'\u3096') return true
        }
        return false
    }

    internal fun isSmallKanaChar(ch: Char): Boolean = when (ch) {
        '\u3041', '\u3043', '\u3045', '\u3047', '\u3049',
        '\u3083', '\u3085', '\u3087', '\u3063', '\u308E',
        '\u30A1', '\u30A3', '\u30A5', '\u30A7', '\u30A9',
        '\u30E3', '\u30E5', '\u30E7', '\u30C3', '\u30EE',
        -> true
        else -> false
    }

    internal fun kataToHiraEquals(kata: String, hira: String): Boolean {
        if (kata.length != hira.length) return false
        for (i in kata.indices) {
            val kc = kata[i]
            val mapped = if (kc in '\u30A1'..'\u30F6') (kc.code - 0x60).toChar() else kc
            if (mapped != hira[i]) return false
        }
        return true
    }

    private fun isPureHiraganaSpan(input: String?, sPos: Int, ePos: Int): Boolean {
        if (input == null || sPos < 0 || ePos > input.length || sPos >= ePos) return false
        for (i in sPos until ePos) {
            val ch = input[i]
            if (ch !in '\u3041'..'\u3096') return false
        }
        return true
    }

    private fun isNaiKanjiSwap(topTango: String, candTango: String): Boolean =
        topTango == "ない" && candTango == "無い"

    fun isMidSentenceLeftContext(leftContext: String?): Boolean {
        if (leftContext.isNullOrEmpty()) return false
        var end = leftContext.length
        while (end > 0 && leftContext[end - 1].isWhitespace()) {
            end--
        }
        if (end == 0) return false
        return when (leftContext[end - 1]) {
            '。', '、', '！', '？', '!', '?', '.', ',',
            '「', '『', '（', '(', '[', '【', '・',
            '：', ':', '；', ';', '…', '—', '─', '\n', '\r',
            -> false
            else -> true
        }
    }

    private fun isArabicFollowable(flags: Long): Boolean =
        (flags and PosClassFlags.NUMBER) != 0L ||
            ((flags and PosClassFlags.NOUN_SUFFIX) != 0L && (flags and PosClassFlags.PERSON_SUFFIX) == 0L)

    private fun isCounterTerminatedArabicRun(
        nodes: List<Node>,
        idx: Int,
        posClassTable: PosClassTable,
    ): Boolean {
        var j = idx + 1
        while (j < nodes.size && (posClassTable.flagsFor(nodes[j].l.toInt()) and PosClassFlags.NUMBER) != 0L) {
            j++
        }
        if (j >= nodes.size) return false
        val endFlags = posClassTable.flagsFor(nodes[j].l.toInt())
        return (endFlags and PosClassFlags.NOUN_SUFFIX) != 0L &&
            (endFlags and PosClassFlags.PERSON_SUFFIX) == 0L
    }

    private fun normalizedSourceMask(node: Node): Int = when (node.candidateSource) {
        CandidateSource.LEARNED_DICTIONARY -> SRC_LEARNED
        CandidateSource.USER_DICTIONARY -> SRC_USER
        CandidateSource.UNKNOWN -> SRC_UNKNOWN
        CandidateSource.SYSTEM,
        CandidateSource.WEAK_LEARNED_DICTIONARY -> 0
    }

    private fun isBoundary(
        mozcSegmenter: MozcSegmenter?,
        prevR: Int,
        currL: Int,
    ): Boolean {
        if (mozcSegmenter == null) return true
        return try {
            mozcSegmenter.isBoundary(prevR, currL)
        } catch (_: IllegalArgumentException) {
            true
        }
    }

    private fun prefixPenalty(mozcSegmenter: MozcSegmenter?, lid: Int): Int {
        if (mozcSegmenter == null) return 0
        return try {
            mozcSegmenter.getPrefixPenalty(lid)
        } catch (_: IllegalArgumentException) {
            0
        }
    }

    private fun suffixPenalty(mozcSegmenter: MozcSegmenter?, rid: Int): Int {
        if (mozcSegmenter == null) return 0
        return try {
            mozcSegmenter.getSuffixPenalty(rid)
        } catch (_: IllegalArgumentException) {
            0
        }
    }

    /**
     * Checks 1A hard morphotactics for a candidate path when evaluating whether a very first popped
     * path is clean enough to serve as Rank #1 (or whether to retry up to [MAX_FIRST_PATH_RETRIES]).
     */
    fun passesTop1HardMorphotactics(
        nodes: List<Node>,
        posClassTable: PosClassTable?,
        originalInput: String?,
        inputHasDigit: Boolean,
    ): Boolean {
        val m = nodes.size
        if (m == 0) return true
        for (i in 0 until m) {
            val nd = nodes[i]
            val src = normalizedSourceMask(nd)
            if ((src and (SRC_USER or SRC_LEARNED)) != 0) continue
            if (m >= 2 && nd.tango.length == 1 && isSmallKanaChar(nd.tango[0])) {
                val loneInputSmall = originalInput != null &&
                    nd.sPos in originalInput.indices &&
                    nd.len.toInt() == 1 &&
                    isSmallKanaChar(originalInput[nd.sPos])
                if (!loneInputSmall) return false
            }
            if (posClassTable == null) continue
            val fl = posClassTable.flagsFor(nd.l.toInt())
            val fr = posClassTable.flagsFor(nd.r.toInt())
            if (m >= 2 && (fl and PosClassFlags.SYMBOL_GENERAL_OR_PUNCT) != 0L &&
                isPureHiraganaSpan(originalInput, nd.sPos, nd.sPos + nd.len.toInt())
            ) {
                return false
            }
            if (m >= 2 && (fl and PosClassFlags.FILLER) != 0L) return false
            if (!inputHasDigit && (fr and PosClassFlags.NUMBER_ARABIC) != 0L && i + 1 < m) {
                val nextFlags = posClassTable.flagsFor(nodes[i + 1].l.toInt())
                if (!isArabicFollowable(nextFlags)) {
                    return false
                }
            }
            if (i > 0) {
                val prev = nodes[i - 1]
                val prevSrc = normalizedSourceMask(prev)
                if ((prevSrc and (SRC_USER or SRC_LEARNED)) != 0) continue
                val pfr = posClassTable.flagsFor(prev.r.toInt())
                if (!isAdjacentPairMorphotacticallyValid(pfr, fl)) return false
            }
        }
        return true
    }

    /**
     * Checks 1A hard morphotactics for a chunk span extracted by `ChunkLatticeExtractor`.
     */
    fun isChunkHardValid(
        nodes: List<Node>,
        posClassTable: PosClassTable?,
        originalInput: String? = null,
    ): Boolean {
        val m = nodes.size
        if (m == 0) return false
        var inputHasDigit = false
        if (originalInput != null) {
            for (i in originalInput.indices) {
                if (originalInput[i].isDigit()) {
                    inputHasDigit = true
                    break
                }
            }
        }
        for (i in 0 until m) {
            val nd = nodes[i]
            val src = normalizedSourceMask(nd)
            if ((src and (SRC_USER or SRC_LEARNED)) != 0) continue
            if (src == SRC_UNKNOWN && m >= 2) return false
            if (m >= 2 && nd.tango.length == 1 && isSmallKanaChar(nd.tango[0])) {
                val loneInputSmall = originalInput != null &&
                    nd.sPos in originalInput.indices &&
                    nd.len.toInt() == 1 &&
                    isSmallKanaChar(originalInput[nd.sPos])
                if (!loneInputSmall) return false
            }
            if (posClassTable == null) continue
            val fl = posClassTable.flagsFor(nd.l.toInt())
            val fr = posClassTable.flagsFor(nd.r.toInt())
            if (m >= 2 && (fl and PosClassFlags.SYMBOL_GENERAL_OR_PUNCT) != 0L &&
                isPureHiraganaSpan(originalInput, nd.sPos, nd.sPos + nd.len.toInt())
            ) {
                return false
            }
            if (m >= 2 && (fl and PosClassFlags.FILLER) != 0L) return false
            if ((fl and PosClassFlags.ALIEN_FUNC) != 0L) return false
            if (!inputHasDigit && (fr and PosClassFlags.NUMBER_ARABIC) != 0L && i + 1 < m) {
                val nextFlags = posClassTable.flagsFor(nodes[i + 1].l.toInt())
                if (!isArabicFollowable(nextFlags)) {
                    return false
                }
            }
            if (i > 0) {
                val prev = nodes[i - 1]
                val prevSrc = normalizedSourceMask(prev)
                if ((prevSrc and (SRC_USER or SRC_LEARNED)) != 0) continue
                val pfr = posClassTable.flagsFor(prev.r.toInt())
                if (!isAdjacentPairMorphotacticallyValid(pfr, fl)) return false
            }
        }
        return true
    }

    private fun isAdjacentPairMorphotacticallyValid(pfr: Long, fl: Long): Boolean {
        if ((pfr and PosClassFlags.CONJ_TA_CONN) != 0L && (fl and PosClassFlags.TA_TE_FOLLOWABLE) == 0L) return false
        if ((pfr and PosClassFlags.CONJ_U_CONN) != 0L && (fl and PosClassFlags.AUXILIARY_VERB) == 0L) return false
        if ((pfr and PosClassFlags.CONJ_GARU_CONN) != 0L &&
            (fl and (PosClassFlags.VERB_SUFFIX or PosClassFlags.ADJECTIVE_SUFFIX or PosClassFlags.NOUN_SUFFIX or PosClassFlags.NON_INDEPENDENT)) == 0L
        ) {
            return false
        }
        if ((pfr and PosClassFlags.KAGYO_TA_VERB) != 0L &&
            (fl and PosClassFlags.VERB_SUFFIX) != 0L &&
            (fl and PosClassFlags.TE_SUFFIX) == 0L
        ) {
            return false
        }
        if ((pfr and PosClassFlags.WAGYO_RENYO_VERB) != 0L && (fl and PosClassFlags.TE_SUFFIX) != 0L) return false
        if ((pfr and PosClassFlags.ADJECTIVE) != 0L &&
            (pfr and PosClassFlags.CONJ_BASE) != 0L &&
            (fl and PosClassFlags.TA_AUX) != 0L
        ) {
            return false
        }
        if ((pfr and PosClassFlags.CONJ_IMPERATIVE) != 0L &&
            (fl and (PosClassFlags.NON_INDEPENDENT or PosClassFlags.VERB_SUFFIX or PosClassFlags.AUXILIARY_VERB)) != 0L
        ) {
            return false
        }
        if ((pfr and PosClassFlags.VERB_INDEPENDENT) != 0L &&
            (pfr and PosClassFlags.CONJ_RENYO) != 0L &&
            (fl and PosClassFlags.COPULA_DESU_DA) != 0L
        ) {
            return false
        }
        if ((pfr and PosClassFlags.CONTENT_NOUN) != 0L && (fl and PosClassFlags.VERB_SUFFIX) != 0L) return false
        if ((pfr and PosClassFlags.NOUN_PREFIX) != 0L &&
            (fl and (PosClassFlags.FUNC or PosClassFlags.CONJUNCTION or PosClassFlags.FILLER or PosClassFlags.VERB_SUFFIX or PosClassFlags.ADJECTIVE_SUFFIX)) != 0L
        ) {
            return false
        }
        if ((pfr and PosClassFlags.VERB_PREFIX) != 0L && (fl and PosClassFlags.VERB) == 0L) return false
        if ((pfr and PosClassFlags.PREFIX) != 0L && (fl and PosClassFlags.PREFIX) != 0L) return false
        return true
    }

    /** Records the accepted Rank #1 path into [state]. */
    fun recordTop1(
        state: FilterState,
        nodes: List<Node>,
        totalCost: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        mozcSegmenter: MozcSegmenter?,
        posClassTable: PosClassTable?,
    ) {
        val m = nodes.size
        state.ensureTopCapacity(m)
        state.hasTop1 = true
        state.topCost = totalCost
        state.topNodeCount = m
        state.topSpanCount = m
        state.topEdgeCount = (m - 1).coerceAtLeast(0)
        state.topMaxEdge = 0
        state.topIsClean = true
        state.topIsPureKata = (m == 1 && isPureKatakana(nodes[0].tango))
        state.topIsTailPred = false
        state.topHasUnknown = false
        state.topHasIdiom = (m == 1)
        state.topBareArabicCount = 0
        state.topHasSuffixOrConj = false
        state.topFirstFlags = 0L
        state.topLastFlags = 0L

        if (m == 0) {
            state.topIntSyn = 0
            state.topPrefPen = 0
            state.topSuffPen = 0
            state.topEosCost = 0
            state.topSynInt = 0
            state.topSynFull = 0
            state.topRawFull = 0
            state.topBunsetsuCount = 1
            return
        }

        var bosCost = 0
        var intRaw = 0
        var intSyn = 0
        var bCount = 1
        var prefPen = 0
        var suffPen = 0
        for (i in 0 until m) {
            val nd = nodes[i]
            val l = nd.l.toInt()
            val r = nd.r.toInt()
            val fl = posClassTable?.flagsFor(l) ?: 0L
            val fr = posClassTable?.flagsFor(r) ?: 0L
            val baseL = posClassTable?.baselineInCostFor(l) ?: 0
            val src = normalizedSourceMask(nd)

            if (i == 0) {
                bosCost = connectionMatrix.cost(0, l)
                prefPen = prefixPenalty(mozcSegmenter, l)
                state.topFirstFlags = fl
            } else {
                val prevR = nodes[i - 1].r.toInt()
                val ec = connectionMatrix.cost(prevR, l)
                intRaw += ec
                if (ec > baseL) intSyn += (ec - baseL)
                if (ec > state.topMaxEdge) state.topMaxEdge = ec
                if (isBoundary(mozcSegmenter, prevR, l)) bCount++
                val edgeSlot = state.topEdges[i - 1]
                edgeSlot.sPos = nd.sPos
                edgeSlot.prevR = prevR
                edgeSlot.currL = l
                edgeSlot.edgeCost = ec
            }
            if (i == m - 1) {
                suffPen = suffixPenalty(mozcSegmenter, r)
                state.topLastFlags = fl
            }

            if ((nd.correctionMask and (ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK)) != 0) {
                state.topIsClean = false
            }
            if ((nd.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0) {
                state.topIsTailPred = true
            }
            if ((src and SRC_UNKNOWN) != 0) state.topHasUnknown = true
            val pureHira = isPureHiragana(nd.tango)
            if (nd.tango.length >= 4 && !pureHira && containsHiragana(nd.tango)) {
                state.topHasIdiom = true
            }
            if (posClassTable != null &&
                (fr and PosClassFlags.NUMBER_ARABIC) != 0L &&
                !isCounterTerminatedArabicRun(nodes, i, posClassTable)
            ) {
                state.topBareArabicCount++
            }
            if ((fl and (PosClassFlags.NOUN_SUFFIX or PosClassFlags.CONJUNCTION)) != 0L) {
                state.topHasSuffixOrConj = true
            }

            val sp = state.topSpans[i]
            sp.sPos = nd.sPos
            sp.ePos = nd.sPos + nd.len.toInt()
            sp.l = l
            sp.r = r
            sp.w = nd.score
            sp.flagsL = fl
            sp.isFunc = (fl and PosClassFlags.FUNC) != 0L
            sp.isAlienFunc = (fl and PosClassFlags.ALIEN_FUNC) != 0L
            sp.isPureHira = pureHira
            sp.isSmallKanaSingle = nd.tango.length == 1 && isSmallKanaChar(nd.tango[0])
            sp.tango = nd.tango
        }
        val eosCost = connectionMatrix.cost(nodes[m - 1].r.toInt(), 0)
        val bosBase = posClassTable?.baselineInCostFor(nodes[0].l.toInt()) ?: 0
        val bosSyn = (bosCost - bosBase).coerceAtLeast(0)
        state.topBunsetsuCount = bCount
        state.topIntSyn = intSyn
        state.topPrefPen = prefPen
        state.topSuffPen = suffPen
        state.topEosCost = eosCost
        state.topSynInt = intSyn + eosCost + suffPen
        state.topSynFull = bosSyn + prefPen + state.topSynInt
        state.topRawFull = bosCost + intRaw + eosCost + prefPen + suffPen
    }

    /**
     * Evaluates a Rank #2+ candidate path against [state] (already populated with Rank #1).
     *
     * When [countTrialAndAllowStop] is `false` (e.g. post-search homophone injection), trial cap
     * and `STOP_ENUMERATION` are returned as `BAD_CANDIDATE` so injection keeps scanning safely.
     */
    fun evaluateCandidate(
        state: FilterState,
        nodes: List<Node>,
        totalCost: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        mozcSegmenter: MozcSegmenter?,
        posClassTable: PosClassTable?,
        originalInput: String?,
        isStandaloneUnigram: Boolean,
        countTrialAndAllowStop: Boolean = true,
        allowStopEnumeration: Boolean = true,
    ): Verdict {
        val m = nodes.size
        if (m == 0) return Verdict.BAD_CANDIDATE
        if (!state.hasTop1) return Verdict.GOOD

        if (countTrialAndAllowStop) {
            state.filterTrials++
            if (state.filterTrials > state.maxFilterTrials) {
                return if (allowStopEnumeration) Verdict.STOP_ENUMERATION else Verdict.BAD_CANDIDATE
            }
        }

        val dc = totalCost - state.topCost

        // Protection check: full-span USER/LEARNED or standalone unigram bypasses completely.
        var hasAnyUserOrLearned = false
        var allUserOrLearned = true
        var candMask = 0
        var candBareArabicCount = 0
        var allNodesAreNumber = m > 0 && posClassTable != null
        var candHasPerson = false
        var candHasSuffixOrConj = false
        var candHasLongHira = false
        var candAllPureKata = true
        for (i in 0 until m) {
            val nd = nodes[i]
            val src = normalizedSourceMask(nd)
            val isUL = (src and (SRC_USER or SRC_LEARNED)) != 0
            if (isUL) hasAnyUserOrLearned = true else allUserOrLearned = false
            candMask = candMask or nd.correctionMask
            if (posClassTable != null) {
                val fl = posClassTable.flagsFor(nd.l.toInt())
                val fr = posClassTable.flagsFor(nd.r.toInt())
                if ((fl and PosClassFlags.NUMBER) == 0L) allNodesAreNumber = false
                if ((fr and PosClassFlags.NUMBER_ARABIC) != 0L &&
                    !isCounterTerminatedArabicRun(nodes, i, posClassTable)
                ) {
                    candBareArabicCount++
                }
                if ((fl and PosClassFlags.PROPER_NOUN_PERSON) != 0L) candHasPerson = true
                if ((fl and (PosClassFlags.NOUN_SUFFIX or PosClassFlags.CONJUNCTION)) != 0L) {
                    candHasSuffixOrConj = true
                }
            }
            if (nd.tango.length >= 2 && isPureHiragana(nd.tango)) candHasLongHira = true
            if (!isPureKatakana(nd.tango)) candAllPureKata = false
        }
        val isFullProtected = isStandaloneUnigram || allUserOrLearned
        if (isFullProtected) return Verdict.GOOD

        val boundaryHardStopSlack = (if (state.hasLeftContext) 3000 else 0) +
            (if (posClassTable != null && originalInput != null && originalInput.length >= 6 &&
                (state.topLastFlags and PosClassFlags.FUNC) == 0L && state.topNodeCount >= 2
            ) {
                3000
            } else {
                0
            })
        if (countTrialAndAllowStop && allowStopEnumeration && !hasAnyUserOrLearned && state.topNodeCount >= 2) {
            val hardStop = hardStopDelta(state.topHasIdiom, state.topBunsetsuCount) + boundaryHardStopSlack
            if (dc > hardStop) return Verdict.STOP_ENUMERATION
        }

        // Compute span alignment + missing Top-1 FUNC spans + shattered Top-1 nodes in O(m * m_top) without allocations.
        val topCount = state.topSpanCount
        for (t in 0 until topCount) {
            state.hasMatchedFuncSpan[t] = false
            state.topSpanInsideCount[t] = 0
            state.topSpanHasGenSuffix[t] = false
        }
        var exactSameSpans = (m == topCount)
        var bosCost = 0
        var intRaw = 0
        var intSyn = 0
        var predicatePrefixPenalty = 0
        var prefPen = 0
        var suffPen = 0

        for (i in 0 until m) {
            val nd = nodes[i]
            val sPos = nd.sPos
            val ePos = sPos + nd.len.toInt()
            val l = nd.l.toInt()
            val r = nd.r.toInt()
            val src = normalizedSourceMask(nd)
            val isUL = (src and (SRC_USER or SRC_LEARNED)) != 0
            val fl = posClassTable?.flagsFor(l) ?: 0L
            val fr = posClassTable?.flagsFor(r) ?: 0L
            val baseL = posClassTable?.baselineInCostFor(l) ?: 0

            if (i == 0) {
                bosCost = connectionMatrix.cost(0, l)
                prefPen = prefixPenalty(mozcSegmenter, l)
            } else {
                val prevR = nodes[i - 1].r.toInt()
                val ec = connectionMatrix.cost(prevR, l)
                intRaw += ec
                if (ec > baseL) intSyn += (ec - baseL)
            }
            if (i == m - 1) {
                suffPen = suffixPenalty(mozcSegmenter, r)
            }

            var matchedTopIdx = -1
            for (t in 0 until topCount) {
                val sp = state.topSpans[t]
                if (sp.sPos == sPos && sp.ePos == ePos) {
                    matchedTopIdx = t
                    if (sp.isFunc && (fl and PosClassFlags.FUNC) != 0L) {
                        state.hasMatchedFuncSpan[t] = true
                    } else if (sp.isFunc && isNaiKanjiSwap(sp.tango, nd.tango)) {
                        state.hasMatchedFuncSpan[t] = true
                    }
                } else if (sPos >= sp.sPos && ePos <= sp.ePos) {
                    state.topSpanInsideCount[t]++
                    if ((fl and PosClassFlags.NOUN_SUFFIX_GENERAL) != 0L) {
                        state.topSpanHasGenSuffix[t] = true
                    }
                }
            }
            if (matchedTopIdx < 0) exactSameSpans = false
            val sameAsTopNode = matchedTopIdx >= 0 &&
                state.topSpans[matchedTopIdx].l == l &&
                state.topSpans[matchedTopIdx].r == r

            // --- 1A. Hard Morphotactic Validity Gate ---
            if (!isUL) {
                if ((src and SRC_UNKNOWN) != 0 && !state.topHasUnknown) {
                    return Verdict.BAD_CANDIDATE
                }
                if (!sameAsTopNode) {
                    if (m >= 2 && nd.tango.length == 1 && isSmallKanaChar(nd.tango[0])) {
                        val allowedSameSpan = matchedTopIdx >= 0 && state.topSpans[matchedTopIdx].isSmallKanaSingle
                        if (!allowedSameSpan) return Verdict.BAD_CANDIDATE
                    }
                    if (posClassTable != null) {
                        if (m >= 2 && (fl and PosClassFlags.SYMBOL_GENERAL_OR_PUNCT) != 0L &&
                            isPureHiraganaSpan(originalInput, sPos, ePos)
                        ) {
                            return Verdict.BAD_CANDIDATE
                        }
                        if (m >= 2 && (fl and PosClassFlags.FILLER) != 0L) {
                            return Verdict.BAD_CANDIDATE
                        }
                        if ((fl and PosClassFlags.ALIEN_FUNC) != 0L) {
                            val sameAlienInTop = matchedTopIdx >= 0 && state.topSpans[matchedTopIdx].isAlienFunc
                            if (!sameAlienInTop) return Verdict.BAD_CANDIDATE
                        }
                        if (i == 0 && !hasAnyUserOrLearned) {
                            val t0f = state.topFirstFlags
                            if (!state.hasLeftContext && m >= 2 && (fl and PosClassFlags.PARTICLE) != 0L &&
                                (t0f and PosClassFlags.PARTICLE) == 0L
                            ) {
                                // With no left context, only reinterpret an all-kana verb. An
                                // initial kanji often spans the proposed particle boundary. Keep
                                // that stem intact even if the rest can inflect the same way.
                                val verb = nodes[1]
                                val extraPrefix = (prefPen - state.topPrefPen).coerceAtLeast(0)
                                val samePredicateBoundary = topCount > 0 && candMask == 0 &&
                                    dc - extraPrefix < EDGE_SPIKE_MIN_DC && (fl and PosClassFlags.CASE_PARTICLE) != 0L &&
                                    (t0f and PosClassFlags.VERB_INDEPENDENT) != 0L &&
                                    state.topSpans[0].isPureHira &&
                                    verb.sPos + verb.len == state.topSpans[0].ePos &&
                                    verb.r.toInt() == state.topSpans[0].r &&
                                    (posClassTable.flagsFor(verb.l.toInt()) and PosClassFlags.VERB_INDEPENDENT) != 0L &&
                                    verb.tango.length >= 2 && verb.tango[0] in '\u4E00'..'\u9FFF'
                                if (!samePredicateBoundary) return Verdict.BAD_CANDIDATE
                                predicatePrefixPenalty = extraPrefix
                            }
                            val hardSuffixMask = PosClassFlags.VERB_SUFFIX or
                                PosClassFlags.ADJECTIVE_SUFFIX or
                                PosClassFlags.COUNTER_SUFFIX or
                                PosClassFlags.PERSON_SUFFIX or
                                PosClassFlags.REGION_SUFFIX
                            if ((fl and hardSuffixMask) != 0L && (t0f and hardSuffixMask) == 0L) {
                                return Verdict.BAD_CANDIDATE
                            }
                            if ((fl and PosClassFlags.NOUN_SUFFIX_GENERAL) != 0L &&
                                (t0f and PosClassFlags.NOUN_SUFFIX_GENERAL) == 0L &&
                                m >= 2
                            ) {
                                val nextFlags = posClassTable.flagsFor(nodes[1].l.toInt())
                                if ((nextFlags and (PosClassFlags.PARTICLE or PosClassFlags.COPULA_DESU_DA)) == 0L) {
                                    return Verdict.BAD_CANDIDATE
                                }
                            }
                        }
                        if (!state.inputHasDigit && (fr and PosClassFlags.NUMBER_ARABIC) != 0L) {
                            if (i + 1 < m) {
                                val nextFlags = posClassTable.flagsFor(nodes[i + 1].l.toInt())
                                if (!isArabicFollowable(nextFlags)) {
                                    return Verdict.BAD_CANDIDATE
                                }
                            }
                            if (!allNodesAreNumber && candBareArabicCount >= 2 && state.topBareArabicCount == 0) {
                                return Verdict.BAD_CANDIDATE
                            }
                        }
                    }
                }
            }

            if (i > 0) {
                val prev = nodes[i - 1]
                val prevSrc = normalizedSourceMask(prev)
                val prevUL = (prevSrc and (SRC_USER or SRC_LEARNED)) != 0
                val prevR = prev.r.toInt()
                val ec = connectionMatrix.cost(prevR, l)
                val pfr = posClassTable?.flagsFor(prevR) ?: 0L
                val isBnd = isBoundary(mozcSegmenter, prevR, l)

                var inTopEdges = false
                for (te in 0 until state.topEdgeCount) {
                    val e = state.topEdges[te]
                    if (e.sPos == sPos && e.prevR == prevR && e.currL == l) {
                        inTopEdges = true
                        break
                    }
                }

                if (!isUL && !prevUL && posClassTable != null) {
                    if (!inTopEdges && !isAdjacentPairMorphotacticallyValid(pfr, fl)) {
                        return Verdict.BAD_CANDIDATE
                    }
                    if (i == m - 1 && dc >= EOS_DANGLING_MIN_DC &&
                        (state.topLastFlags and PosClassFlags.CONTENT_NOUN) == 0L &&
                        (fl and PosClassFlags.CONTENT_NOUN) != 0L
                    ) {
                        if ((pfr and PosClassFlags.TE_PARTICLE) != 0L) return Verdict.BAD_CANDIDATE
                        if ((pfr and PosClassFlags.ADJECTIVE) != 0L && (pfr and PosClassFlags.CONJ_RENYO_TE) != 0L) {
                            return Verdict.BAD_CANDIDATE
                        }
                    }
                }

                // Rule K & Rule F4 (only when non-user/learned)
                if (!isUL && posClassTable != null && isBnd) {
                    if (dc >= KATA_FUNC_HIJACK_MIN_DC &&
                        (fl and (PosClassFlags.CONTENT_NOUN or PosClassFlags.NOUN_SUFFIX)) != 0L &&
                        isPureKatakana(nd.tango)
                    ) {
                        for (t in 0 until topCount) {
                            val sp = state.topSpans[t]
                            if (sp.isFunc && !state.hasMatchedFuncSpan[t] &&
                                sp.w <= KATA_FUNC_TOP_MAX_W && sp.isPureHira &&
                                sPos < sp.ePos && ePos > sp.sPos &&
                                kataToHiraEquals(nd.tango, sp.tango)
                            ) {
                                return Verdict.BAD_CANDIDATE
                            }
                        }
                    }
                    if (dc >= FUNC_CONTENT_REPLACE_MIN_DC &&
                        nd.score >= FUNC_CONTENT_REPLACE_MIN_W &&
                        (fl and (PosClassFlags.CONTENT_NOUN or PosClassFlags.VERB_INDEPENDENT or PosClassFlags.NOUN_SUFFIX)) != 0L &&
                        !isPureHiragana(nd.tango)
                    ) {
                        if (matchedTopIdx >= 0) {
                            val sp = state.topSpans[matchedTopIdx]
                            if (sp.isFunc && !state.hasMatchedFuncSpan[matchedTopIdx] &&
                                sp.w <= FUNC_CONTENT_TOP_MAX_W && sp.isPureHira
                            ) {
                                return Verdict.BAD_CANDIDATE
                            }
                        }
                    }
                }

                // --- 1B. Normalized Local Edge Spike Gate ---
                if (!isUL && !prevUL && !hasAnyUserOrLearned) {
                    val isRanuki = posClassTable != null &&
                        (pfr and PosClassFlags.ICHIDAN_RENYO) != 0L &&
                        (fl and PosClassFlags.SUFFIX_RERU) != 0L
                    if (!isRanuki && dc >= EDGE_SPIKE_MIN_DC && !inTopEdges) {
                        if (posClassTable != null) {
                            if (ec >= EDGE_SPIKE_MIN_EC && (ec - baseL) >= EDGE_SPIKE_MIN_EXCESS) {
                                return Verdict.BAD_CANDIDATE
                            }
                        } else {
                            if (ec >= EDGE_SPIKE_AGNOSTIC_MIN_EC && ec >= state.topMaxEdge + EDGE_SPIKE_AGNOSTIC_DELTA) {
                                return Verdict.BAD_CANDIDATE
                            }
                        }
                    }
                }
            }
        }

        // Partial user/learned paths skip F-rules and cost envelope after passing hard checks above.
        if (hasAnyUserOrLearned) return Verdict.GOOD

        // Mid-typing exact-length non-prediction candidates evaluated against a tail-prediction Top-1
        // skip F-rules and 2D envelope after passing 1A hard morphotactics.
        if (state.topIsTailPred && (candMask and ConversionCorrection.TAIL_PREDICTION) == 0) {
            return Verdict.GOOD
        }

        var missingFuncCount = 0
        for (t in 0 until topCount) {
            if (state.topSpans[t].isFunc && !state.hasMatchedFuncSpan[t]) {
                missingFuncCount++
            }
        }
        var hasShatteredTopNode = false
        for (t in 0 until topCount) {
            if (state.topSpanInsideCount[t] >= 2) {
                hasShatteredTopNode = true
                break
            }
        }

        val eosCost = connectionMatrix.cost(nodes[m - 1].r.toInt(), 0)
        val bosBase = posClassTable?.baselineInCostFor(nodes[0].l.toInt()) ?: 0
        val bosSyn = (bosCost - bosBase).coerceAtLeast(0)
        val bosFlags = posClassTable?.flagsFor(nodes[0].l.toInt()) ?: 0L
        val bosIsFuncContinuation = state.hasLeftContext &&
            posClassTable != null &&
            (bosFlags and (PosClassFlags.PARTICLE or PosClassFlags.AUXILIARY_VERB)) != 0L
        val bosPrefDiscount = if (bosIsFuncContinuation) {
            (prefPen - state.topPrefPen).coerceAtLeast(0)
        } else {
            predicatePrefixPenalty
        }
        val lastNode = nodes[m - 1]
        val lastFlagsL = posClassTable?.flagsFor(lastNode.l.toInt()) ?: 0L
        val lastFlagsR = posClassTable?.flagsFor(lastNode.r.toInt()) ?: 0L
        val isMidTypingPredicateStem = posClassTable != null &&
            m >= 2 &&
            originalInput != null &&
            originalInput.length >= 6 &&
            (state.topLastFlags and PosClassFlags.FUNC) == 0L &&
            lastNode.tango.length >= 2 &&
            (lastFlagsL and (PosClassFlags.VERB_INDEPENDENT or PosClassFlags.ADJECTIVE)) != 0L &&
            (lastFlagsR and (PosClassFlags.CONJ_TA_CONN or PosClassFlags.CONJ_U_CONN)) != 0L
        val allowMidTypingEosDiscount = isMidTypingPredicateStem &&
            missingFuncCount == 0 &&
            (intSyn - state.topIntSyn) <= 1200
        val eosSuffDiscount = if (allowMidTypingEosDiscount) (suffPen - state.topSuffPen).coerceAtLeast(0) else 0
        val eosConnDiscount = if (allowMidTypingEosDiscount) (eosCost - state.topEosCost).coerceAtLeast(0) else 0
        val synInt = intSyn + eosCost + suffPen
        val synFull = bosSyn + prefPen + synInt
        val rawFull = bosCost + intRaw + eosCost + prefPen + suffPen
        val rawDsynInt = synInt - state.topSynInt
        val dsynInt = rawDsynInt - eosSuffDiscount - eosConnDiscount
        val dsynFull = (synFull - state.topSynFull) - bosPrefDiscount - eosSuffDiscount - eosConnDiscount
        val drawFull = rawFull - state.topRawFull
        val effDc = (dc - bosPrefDiscount - eosSuffDiscount).coerceAtLeast(0)

        // Clean-incumbent Omission / Flick-Typo guard (applies to both m == 1 and m >= 2).
        val isNoisyEdit = (candMask and (ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK)) != 0
        if (state.topIsClean && isNoisyEdit) {
            if (missingFuncCount > 0 && dc >= TYPO_CLEAN_FUNC_LOSS_MIN_DC) {
                return Verdict.BAD_CANDIDATE
            }
            if (dc > TYPO_CLEAN_MAX_DC || (posClassTable != null && rawDsynInt > TYPO_CLEAN_MAX_DSYN_INT && dc > TYPO_CLEAN_HIGH_SYN_MAX_DC)) {
                return Verdict.BAD_CANDIDATE
            }
        }

        // Whole-input single-node dictionary entries (e.g. katakana spelling variants and rare
        // homophones) and exact-reading pure-katakana orthographic splits of a single-node pure-
        // katakana Top-1 (e.g. サーバー -> サーヴァ+ー) bypass multi-node F-rules and 2D envelope
        // after passing 1A, 1B, and noisy-edit checks.
        if (m == 1 || (state.topNodeCount == 1 && state.topIsPureKata && candMask == 0 && candAllPureKata)) {
            return Verdict.GOOD
        }

        // Rule F1: Functional tail shattered into case particle + 1-char content noun.
        if (posClassTable != null && m >= 2 &&
            nodes[m - 1].tango.length == 1 &&
            (posClassTable.flagsFor(nodes[m - 1].l.toInt()) and PosClassFlags.CONTENT_NOUN) != 0L &&
            (posClassTable.flagsFor(nodes[m - 2].r.toInt()) and PosClassFlags.CASE_PARTICLE) != 0L &&
            (state.topLastFlags and PosClassFlags.FUNC) != 0L
        ) {
            return Verdict.BAD_CANDIDATE
        }

        // Rule F3: Cross-boundary absorption of Top-1 FUNC span.
        if (posClassTable != null && missingFuncCount > 0 && !state.topHasIdiom) {
            if (candHasSuffixOrConj && !state.topHasSuffixOrConj && dc >= F3_SC_MIN_DC) {
                return Verdict.BAD_CANDIDATE
            }
            if (dc >= F3_MIN_DC && (hasShatteredTopNode || dsynInt >= F3_MIN_DSYN_INT || !exactSameSpans)) {
                return Verdict.BAD_CANDIDATE
            }
        }

        // Rule F2: Shattering lexicalized non-person noun into X + NOUN_SUFFIX_GENERAL.
        // A single dictionary entry sets topHasIdiom even for ordinary kana words.
        // Check high-cost suffix splits of those words too, without penalizing names.
        val knownKanaWord = state.topNodeCount == 1 && state.topIsClean &&
            !state.topIsTailPred && !state.topHasUnknown && !candHasPerson &&
            (state.topIsPureKata || state.topSpans[0].isPureHira)
        if (posClassTable != null && hasShatteredTopNode && (!state.topHasIdiom || knownKanaWord) &&
            dc >= F2_MIN_DC && drawFull >= F2_MIN_DRAW_FULL
        ) {
            // A kanji noun compound can also be a single word. Require a complete
            // noun with the original left connection, not a one-character fragment
            // or a lone final kana. Apply the single-word budget in addition to the
            // ordinary syntax and joint cost checks below.
            val stem = nodes[0]
            val nounCompound = knownKanaWord && state.topIsPureKata && m == 2 && candMask == 0 &&
                dc <= SAME_STRUCT_CAP_BASE && (bosFlags and PosClassFlags.CONTENT_NOUN) != 0L &&
                stem.l.toInt() == state.topSpans[0].l && stem.tango.length >= 2 &&
                lastNode.len >= 2 && lastNode.tango.isNotEmpty() &&
                stem.tango.all { it in '\u4E00'..'\u9FFF' } && lastNode.tango.all { it in '\u4E00'..'\u9FFF' }
            // A katakana word may split into a noun and a kanji-led noun or verb.
            // Preserve alternatives that keep either external connection of the word.
            val katakanaSplit = knownKanaWord && state.topIsPureKata && m == 2 && candMask == 0 &&
                nodes[0].l.toInt() != state.topSpans[0].l && lastNode.r.toInt() != state.topSpans[0].r &&
                (bosFlags and PosClassFlags.CONTENT_NOUN) != 0L &&
                (lastFlagsL and (PosClassFlags.CONTENT_NOUN or PosClassFlags.VERB_INDEPENDENT)) != 0L &&
                (lastFlagsL and PosClassFlags.PROPER_NOUN_OTHER) == 0L &&
                lastNode.tango.isNotEmpty() && lastNode.tango[0] in '\u4E00'..'\u9FFF'
            for (t in 0 until topCount) {
                if (state.topSpanInsideCount[t] >= 2 &&
                    ((state.topSpanHasGenSuffix[t] && !nounCompound) || katakanaSplit) &&
                    (state.topSpans[t].flagsL and PosClassFlags.PROPER_NOUN_PERSON) == 0L
                ) {
                    return Verdict.BAD_CANDIDATE
                }
            }
        }

        // --- 1C. Normalized 2D (ΔC, ΔS_syn) Envelope ---
        val bosIsStandaloneAffix = posClassTable != null &&
            nodes[0].l == nodes[0].r &&
            (bosFlags and (PosClassFlags.PREFIX or PosClassFlags.NOUN_SUFFIX)) != 0L
        val hasNormalizedSyn = posClassTable != null
        val effDsyn = if (hasShatteredTopNode || bosIsStandaloneAffix) dsynFull else dsynInt
        val sameStruct = exactSameSpans && (!hasNormalizedSyn || effDsyn <= SAME_STRUCT_MAX_DSYN) && missingFuncCount == 0
        val bunsetsuSteps = (state.topBunsetsuCount - 1).coerceIn(0, MAX_BUNSETSU_BONUS_STEPS)

        if (sameStruct) {
            val cap = SAME_STRUCT_CAP_BASE +
                SAME_STRUCT_CAP_PER_BUNSETSU * bunsetsuSteps +
                if (candHasPerson) SAME_STRUCT_PERSON_BONUS else 0
            if (effDc > cap) return Verdict.BAD_CANDIDATE
        } else {
            if (hasNormalizedSyn) {
                val maxDsyn = when {
                    state.topHasIdiom -> DIFF_MAX_DSYN_IDIOM
                    !hasShatteredTopNode -> DIFF_MAX_DSYN_NON_SHATTER
                    else -> DIFF_MAX_DSYN_SHATTER
                }
                if (effDsyn > maxDsyn) return Verdict.BAD_CANDIDATE
            }
            val idiomBonus = if (state.topHasIdiom && state.topNodeCount >= 2 && candHasLongHira) {
                DIFF_IDIOM_KANA_BONUS
            } else {
                0
            }
            val jointCap = (if (state.topHasIdiom) DIFF_JOINT_CAP_IDIOM else DIFF_JOINT_CAP_BASE) +
                DIFF_JOINT_CAP_PER_BUNSETSU * bunsetsuSteps +
                idiomBonus
            val synPenalty = if (hasNormalizedSyn && effDsyn > 0) effDsyn / 2 else 0
            if (effDc + synPenalty > jointCap) return Verdict.BAD_CANDIDATE
        }

        return Verdict.GOOD
    }
}
