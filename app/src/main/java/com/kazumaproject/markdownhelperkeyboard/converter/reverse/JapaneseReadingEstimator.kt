package com.kazumaproject.markdownhelperkeyboard.converter.reverse

import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactDictionaryTriple
import java.text.Normalizer

data class EstimatedReadingResult(
    val reading: String,
    val containsEstimatedKanji: Boolean,
    val hadUnknownKanji: Boolean,
)

/**
 * Estimates Japanese hiragana readings from kanji-kana mixed text (such as speech recognition output)
 * using:
 * 1. Zero-copy reverse lookup over the bundled `tangoTrie` ([ReverseDictionaryIndex])
 * 2. Forward `yomiTrie` lookup for pure-hiragana (`nodeId == -1`) and pure-katakana (`nodeId == -2`) words
 * 3. Optional user/learned surface->reading overrides
 * 4. Optional single-kanji fallback readings
 * 5. Context-aware Viterbi shortest path scored by [ConnectionMatrix] POS transition costs
 */
class JapaneseReadingEstimator(
    private val systemDict: CompactDictionaryTriple,
    private val reverseIndex: ReverseDictionaryIndex?,
    private val connectionCostTable: ConnectionMatrix.CostTable?,
    private val singleKanjiFallback: ((Char) -> String?)? = null,
) {
    private data class LatticeNode(
        val start: Int,
        val end: Int,
        val reading: String,
        val leftId: Short,
        val rightId: Short,
        val wordCost: Int,
        val unknownKanji: Boolean = false,
        var bestCost: Long = Long.MAX_VALUE / 4,
        var prev: LatticeNode? = null,
    )

    fun estimate(
        text: String,
        userSurfaceToReading: Map<String, List<String>> = emptyMap(),
    ): EstimatedReadingResult {
        if (text.isEmpty()) {
            return EstimatedReadingResult("", containsEstimatedKanji = false, hadUnknownKanji = false)
        }
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        val out = StringBuilder(normalized.length * 2)
        var estimatedAnyKanji = false
        var hadUnknownKanji = false

        var pos = 0
        while (pos < normalized.length) {
            if (!isJapaneseWordChar(normalized[pos])) {
                val start = pos
                while (pos < normalized.length && !isJapaneseWordChar(normalized[pos])) {
                    pos++
                }
                out.append(normalized, start, pos)
                continue
            }
            val spanStart = pos
            while (pos < normalized.length && isJapaneseWordChar(normalized[pos])) {
                pos++
            }
            val span = normalized.substring(spanStart, pos)
            if (span.all { isHiragana(it) || it == 'ー' }) {
                out.append(span)
            } else if (span.all { isKatakana(it) || it == 'ー' }) {
                out.append(katakanaToHiragana(span))
            } else {
                val spanResult = estimateJapaneseSpan(span, userSurfaceToReading)
                out.append(spanResult.reading)
                if (spanResult.containsEstimatedKanji) estimatedAnyKanji = true
                if (spanResult.hadUnknownKanji) hadUnknownKanji = true
            }
        }
        return EstimatedReadingResult(
            reading = out.toString(),
            containsEstimatedKanji = estimatedAnyKanji,
            hadUnknownKanji = hadUnknownKanji,
        )
    }

    private fun estimateJapaneseSpan(
        span: String,
        userSurfaceToReading: Map<String, List<String>>,
    ): EstimatedReadingResult {
        val len = span.length
        val rev = reverseIndex?.takeIf { it.matchesSystem(systemDict) }
        val tokenArray = systemDict.tokenArray
        val tokenIndex = systemDict.tokenIndex
        val yomiTrie = systemDict.yomiTrie
        val yomiLbs = systemDict.yomiLbsIndex
        val yomiLeaf = systemDict.yomiLeafIndex
        val tangoTrie = systemDict.tangoTrie
        val tangoLbs = systemDict.tangoLbsIndex
        val leftIds = tokenArray.leftIds
        val rightIds = tokenArray.rightIds

        // nodesByEnd[end] holds all lattice nodes ending at UTF-16 offset `end` (1..len).
        val nodesByEnd = Array<MutableList<LatticeNode>>(len + 1) { mutableListOf() }
        val bos = LatticeNode(
            start = 0,
            end = 0,
            reading = "",
            leftId = 0,
            rightId = 0,
            wordCost = 0,
            bestCost = 0L,
        )
        nodesByEnd[0].add(bos)

        // Small per-call dedup map key: (end, reading, leftId, rightId) -> best node
        for (i in 0 until len) {
            if (nodesByEnd[i].isEmpty()) continue
            var addedEdgeFromI = false
            val maxLookahead = (len - i).coerceAtMost(MAX_WORD_LENGTH)

            // 1. System dictionary reverse lookup via tangoTrie binary search
            if (rev != null) {
                tangoTrie.commonPrefixSearchBinary(
                    str = span,
                    startOffset = i,
                    lbsIndex = tangoLbs,
                    maxLength = maxLookahead,
                ) { endExclusive, tangoRank ->
                    if (!rev.hasEntriesForTangoRank(tangoRank)) return@commonPrefixSearchBinary
                    var emittedForSurface = 0
                    rev.forEachTokenIndex(tangoRank) { tokenIdx ->
                        if (emittedForSurface >= MAX_TOKENS_PER_SURFACE) return@forEachTokenIndex
                        val bitPos = tokenIndex.select1(tokenIdx + 1)
                        if (bitPos < 0) return@forEachTokenIndex
                        val yomiTermId = bitPos - tokenIdx
                        val reading = yomiTrie.getLetterByTermId(yomiTermId, yomiLbs, yomiLeaf)
                        if (reading.isEmpty()) return@forEachTokenIndex
                        val posIdx = tokenArray.tokenPosTableIndexAt(tokenIdx).toInt()
                        val lId = if (posIdx in leftIds.indices) leftIds[posIdx] else 0
                        val rId = if (posIdx in rightIds.indices) rightIds[posIdx] else 0
                        val cost = tokenArray.tokenWordCostAt(tokenIdx).toInt()
                        addOrReplaceBetter(
                            nodesByEnd[endExclusive],
                            LatticeNode(
                                start = i,
                                end = endExclusive,
                                reading = reading,
                                leftId = lId,
                                rightId = rId,
                                wordCost = cost,
                            ),
                        )
                        addedEdgeFromI = true
                        emittedForSurface++
                    }
                }
            }

            // 2. Pure hiragana or pure katakana prefixes via forward yomiTrie (nodeId == -1 or -2)
            val ch = span[i]
            if (isHiragana(ch) || isKatakana(ch) || ch == 'ー') {
                val isKataStart = isKatakana(ch)
                var kanaEnd = i
                while (kanaEnd < i + maxLookahead) {
                    val c = span[kanaEnd]
                    val matchesKind = if (isKataStart) {
                        isKatakana(c) || c == 'ー'
                    } else {
                        isHiragana(c) || c == 'ー'
                    }
                    if (!matchesKind) break
                    kanaEnd++
                }
                val kanaSub = span.substring(i, kanaEnd)
                val hiraQuery = if (isKataStart) katakanaToHiragana(kanaSub) else kanaSub
                val expectedSentinel = if (isKataStart) -2 else -1
                val prefixMatches = yomiTrie.commonPrefixSearch(
                    str = hiraQuery,
                    succinctBitVector = yomiLbs,
                )
                for (prefix in prefixMatches) {
                    val endExclusive = i + prefix.length
                    val nodeIdx = yomiTrie.getNodeIndex(prefix, yomiLbs)
                    if (nodeIdx < 0) continue
                    val termId = yomiTrie.getTermId(nodeIdx, yomiLeaf)
                    if (termId < 1) continue
                    var emitted = 0
                    tokenArray.forEachDictionaryByYomiTermId(termId, tokenIndex) { posIdx, wordCost, nodeId ->
                        if (nodeId != expectedSentinel || emitted >= MAX_KANA_TOKENS_PER_PREFIX) return@forEachDictionaryByYomiTermId
                        val p = posIdx.toInt()
                        val lId = if (p in leftIds.indices) leftIds[p] else 0
                        val rId = if (p in rightIds.indices) rightIds[p] else 0
                        addOrReplaceBetter(
                            nodesByEnd[endExclusive],
                            LatticeNode(
                                start = i,
                                end = endExclusive,
                                reading = prefix,
                                leftId = lId,
                                rightId = rId,
                                wordCost = wordCost.toInt(),
                            ),
                        )
                        addedEdgeFromI = true
                        emitted++
                    }
                }

                // Always add a safe kana passthrough fallback for the whole katakana run or 1-char hiragana
                val fallbackEnd = if (isKataStart) kanaEnd else i + 1
                val fallbackReading = if (isKataStart) hiraQuery else span.substring(i, i + 1)
                addOrReplaceBetter(
                    nodesByEnd[fallbackEnd],
                    LatticeNode(
                        start = i,
                        end = fallbackEnd,
                        reading = fallbackReading,
                        leftId = 0,
                        rightId = 0,
                        wordCost = KANA_FALLBACK_COST,
                    ),
                )
                addedEdgeFromI = true
            }

            // 3. User / learned dictionary overrides
            if (userSurfaceToReading.isNotEmpty()) {
                for (endExclusive in (i + 1)..(i + maxLookahead)) {
                    val sub = span.substring(i, endExclusive)
                    val readings = userSurfaceToReading[sub] ?: continue
                    for (r in readings) {
                        if (r.isBlank()) continue
                        addOrReplaceBetter(
                            nodesByEnd[endExclusive],
                            LatticeNode(
                                start = i,
                                end = endExclusive,
                                reading = r,
                                leftId = 0,
                                rightId = 0,
                                wordCost = USER_DICT_COST,
                            ),
                        )
                        addedEdgeFromI = true
                    }
                }
            }

            // 4. Unknown kanji / single-kanji fallback so the Viterbi graph never breaks
            if (!addedEdgeFromI) {
                val singleReading = singleKanjiFallback?.invoke(ch)?.takeIf { it.isNotEmpty() }
                val fallbackReading = singleReading ?: ch.toString()
                nodesByEnd[i + 1].add(
                    LatticeNode(
                        start = i,
                        end = i + 1,
                        reading = fallbackReading,
                        leftId = 0,
                        rightId = 0,
                        wordCost = if (singleReading != null) SINGLE_KANJI_FALLBACK_COST else UNKNOWN_CHAR_COST,
                        unknownKanji = singleReading == null && isKanji(ch),
                    ),
                )
            }
        }

        // Forward Viterbi DP
        for (end in 1..len) {
            val currentNodes = nodesByEnd[end]
            for (node in currentNodes) {
                val prevNodes = nodesByEnd[node.start]
                var bestCost = Long.MAX_VALUE / 4
                var bestPrev: LatticeNode? = null
                for (prev in prevNodes) {
                    if (prev.bestCost >= Long.MAX_VALUE / 8) continue
                    val connCost = lookupConnectionCost(prev.rightId, node.leftId)
                    val candidateCost = prev.bestCost + connCost + node.wordCost
                    if (candidateCost < bestCost) {
                        bestCost = candidateCost
                        bestPrev = prev
                    }
                }
                node.bestCost = bestCost
                node.prev = bestPrev
            }
        }

        // Select best EOS path
        var bestEndNode: LatticeNode? = null
        var bestTotal = Long.MAX_VALUE / 4
        for (node in nodesByEnd[len]) {
            if (node.bestCost >= Long.MAX_VALUE / 8) continue
            val eosCost = lookupConnectionCost(node.rightId, 0)
            val total = node.bestCost + eosCost
            if (total < bestTotal) {
                bestTotal = total
                bestEndNode = node
            }
        }

        if (bestEndNode == null) {
            return EstimatedReadingResult(
                reading = katakanaToHiragana(span),
                containsEstimatedKanji = false,
                hadUnknownKanji = span.any(::isKanji),
            )
        }

        val path = ArrayList<LatticeNode>()
        var cur: LatticeNode? = bestEndNode
        while (cur != null && cur !== bos) {
            path.add(cur)
            cur = cur.prev
        }
        path.reverse()

        val sb = StringBuilder(span.length * 2)
        var anyKanjiEstimated = false
        var anyUnknownKanji = false
        for (node in path) {
            sb.append(node.reading)
            if (node.unknownKanji) {
                anyUnknownKanji = true
            } else {
                for (k in node.start until node.end) {
                    if (isKanji(span[k])) {
                        anyKanjiEstimated = true
                        break
                    }
                }
            }
        }
        return EstimatedReadingResult(
            reading = sb.toString(),
            containsEstimatedKanji = anyKanjiEstimated,
            hadUnknownKanji = anyUnknownKanji,
        )
    }

    private fun lookupConnectionCost(rightId: Short, leftId: Short): Int {
        val matrix = connectionCostTable ?: return 0
        return runCatching {
            matrix.cost(rightId.toInt(), leftId.toInt())
        }.getOrDefault(0)
    }

    private fun addOrReplaceBetter(bucket: MutableList<LatticeNode>, candidate: LatticeNode) {
        for (idx in bucket.indices) {
            val existing = bucket[idx]
            if (existing.start == candidate.start &&
                existing.reading == candidate.reading &&
                existing.leftId == candidate.leftId &&
                existing.rightId == candidate.rightId
            ) {
                if (candidate.wordCost < existing.wordCost) {
                    bucket[idx] = candidate
                }
                return
            }
        }
        bucket.add(candidate)
    }

    companion object {
        private const val MAX_WORD_LENGTH = 24
        private const val MAX_TOKENS_PER_SURFACE = 12
        private const val MAX_KANA_TOKENS_PER_PREFIX = 6
        private const val USER_DICT_COST = 1_500
        private const val KANA_FALLBACK_COST = 9_000
        private const val SINGLE_KANJI_FALLBACK_COST = 12_000
        private const val UNKNOWN_CHAR_COST = 18_000

        fun isHiragana(c: Char): Boolean = c in '\u3041'..'\u3096' || c == '\u309D' || c == '\u309E'

        fun isKatakana(c: Char): Boolean = c in '\u30A1'..'\u30F6' || c == '\u30FD' || c == '\u30FE'

        fun isKanji(c: Char): Boolean =
            c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF' || c == '々' || c == '〆' || c == 'ヶ'

        fun containsKanji(s: CharSequence): Boolean {
            for (i in 0 until s.length) {
                if (isKanji(s[i])) return true
            }
            return false
        }

        fun isJapaneseWordChar(c: Char): Boolean =
            isHiragana(c) || isKatakana(c) || isKanji(c) || c == 'ー'

        fun katakanaToHiragana(s: String): String {
            val sb = StringBuilder(s.length)
            for (i in s.indices) {
                val c = s[i]
                sb.append(
                    if (c in '\u30A1'..'\u30F6') (c.code - 0x60).toChar() else c,
                )
            }
            return sb.toString()
        }
    }
}
