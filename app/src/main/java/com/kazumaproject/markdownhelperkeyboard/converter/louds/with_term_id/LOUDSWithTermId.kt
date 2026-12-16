package com.kazumaproject.Louds.with_term_id

import com.kazumaproject.bitset.rank0
import com.kazumaproject.bitset.rank1
import com.kazumaproject.bitset.rank1Common
import com.kazumaproject.bitset.rank1CommonShort
import com.kazumaproject.bitset.select0Common
import com.kazumaproject.bitset.select0CommonShort
import com.kazumaproject.bitset.select1
import com.kazumaproject.connection_id.deflate
import com.kazumaproject.connection_id.inflate
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.compact.PackedCharArray
import com.kazumaproject.markdownhelperkeyboard.converter.compact.PackedIntArray
import com.kazumaproject.markdownhelperkeyboard.converter.graph.FlickDir
import com.kazumaproject.markdownhelperkeyboard.converter.graph.KanaFlickLayout
import com.kazumaproject.markdownhelperkeyboard.converter.graph.OmissionSearchResult
import com.kazumaproject.markdownhelperkeyboard.converter.graph.TypoCandidate
import com.kazumaproject.markdownhelperkeyboard.converter.graph.TypoCategory
import com.kazumaproject.markdownhelperkeyboard.converter.graph.TypoCorrectionResult
import com.kazumaproject.markdownhelperkeyboard.kana_typo.SpatialCharPrior
import com.kazumaproject.toBitSet
import com.kazumaproject.toByteArray
import com.kazumaproject.toByteArrayFromListChar
import com.kazumaproject.toListChar
import com.kazumaproject.toListInt
import java.io.IOException
import java.io.ObjectInput
import java.io.ObjectOutput
import com.kazumaproject.markdownhelperkeyboard.converter.louds.loudsChildPosition
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap


class LOUDSWithTermId {

    data class CommonPrefixSearchResult(
        val yomi: String,
        val nodeIndex: Int,
    )

    data class CommonPrefixSearchProgress(
        val results: List<CommonPrefixSearchResult>,
        val nodeIndex: Int,
    )

    data class OmissionSearchState(
        val nodeIndex: Int,
        val omissionOccurred: Boolean,
        val yomi: String = "",
    )

    data class OmissionSearchProgress(
        val results: List<OmissionSearchResult>,
        val terminalStates: List<OmissionSearchState>,
    ) {
        companion object {
            val EMPTY = OmissionSearchProgress(emptyList(), emptyList())
        }
    }

    data class TypoSearchState(
        val nodeIndex: Int,
        val omissionCount: Int,
        val slipPenalty: Int,
        val depth: Int,
        val yomi: String = "",
        val hasSpatialSupport: Boolean = false,
    ) {
        val rankKey: Int get() = slipPenalty + omissionCount * OMISSION_RANK_WEIGHT
        val penaltyUsed: Int get() = rankKey
    }

    data class TypoSearchProgress(
        val results: List<TypoCorrectionResult>,
        val terminalStates: List<TypoSearchState>,
        val acceptedPenalties: Map<String, Int>,
    ) {
        /**
         * Returns a minimal cache-safe copy for incremental session retention:
         * - Exhausted frontiers (`terminalStates.isEmpty()`) can never match additional characters,
         *   so their `acceptedPenalties` map and `results` list are released immediately.
         * - Active frontiers never read `results` on subsequent `advanceTypoCorrectionSearch` calls,
         *   so `results` is dropped once consumed by `GraphBuilder`.
         */
        fun compactForCache(): TypoSearchProgress = when {
            terminalStates.isEmpty() -> EMPTY
            results.isEmpty() -> this
            else -> copy(results = emptyList())
        }

        companion object {
            val EMPTY = TypoSearchProgress(emptyList(), emptyList(), emptyMap())
        }
    }

    val LBSTemp: MutableList<Boolean> = arrayListOf()
    var LBS: BitSet = BitSet()
    var labels: CharArray = charArrayOf()
    private var packedLabels: PackedCharArray? = null
    internal val rawPackedLabels: PackedCharArray? get() = packedLabels
    val labelsTemp: MutableList<Char> = arrayListOf()
    var termIds: MutableList<Int> = arrayListOf()
    var termIdsSaved: IntArray = intArrayOf()
    private var packedTermIds: PackedIntArray? = null
    internal val rawPackedTermIds: PackedIntArray? get() = packedTermIds
    internal var identityTermIdCount: Int = -1
        private set
    internal var hasSortedSiblings: Boolean = false
        private set
    var isLeaf: BitSet = BitSet()
    val isLeafTemp: MutableList<Boolean> = arrayListOf()
    private val typoCandidateCache = ConcurrentHashMap<Char, List<TypoCandidate>>(96)
    private val typoCandidateWithOmissionCache = ConcurrentHashMap<Char, List<TypoCandidate>>(96)

    @Volatile
    private var cachedRootKanaLut: IntArray? = null

    private fun getOrBuildRootKanaLut(succinctBitVector: SuccinctBitVector): IntArray {
        cachedRootKanaLut?.let { return it }
        val lut = IntArray(ROOT_LUT_SIZE) { -1 }
        val r = succinctBitVector.rank1(0)
        val delim = succinctBitVector.select0(r)
        val childStart = loudsChildPosition(LBS, 0, delim)
        if (childStart >= 0) {
            var childPos = childStart
            var labelIndex = delim - r + 2
            val maxLabel = labelCount
            val endDelim = succinctBitVector.nextZero(childStart + 1)
            val childEnd = if (endDelim >= 0) endDelim else LBS.size()
            while (childPos < childEnd && labelIndex < maxLabel) {
                val code = labelAt(labelIndex).code
                if (code in ROOT_LUT_MIN..ROOT_LUT_MAX) {
                    val slot = code - ROOT_LUT_MIN
                    if (lut[slot] < 0) lut[slot] = childPos
                }
                childPos++
                labelIndex++
            }
        }
        cachedRootKanaLut = lut
        return lut
    }

    init {
        LBSTemp.apply {
            add(true)
            add(false)
        }
        labelsTemp.apply {
            add(0, ' ')
            add(1, ' ')
        }
        isLeafTemp.apply {
            add(0, false)
            add(1, false)
        }
    }

    constructor()

    constructor(
        LBS: BitSet,
        labels: CharArray,
        isLeaf: BitSet,
        termIdsList: IntArray,
    ) {
        this.LBS = LBS
        installLabels(labels)
        this.isLeaf = isLeaf
        installTermIds(termIdsList)
    }

    private val labelCount: Int
        get() = packedLabels?.size ?: labels.size

    private val termIdCount: Int
        get() = if (identityTermIdCount >= 0) identityTermIdCount else packedTermIds?.size ?: termIdsSaved.size

    private fun labelAt(index: Int): Char = packedLabels?.get(index) ?: labels[index]

    private fun allLabels(): CharArray = packedLabels?.toCharArray() ?: labels

    private fun installLabels(values: CharArray) {
        if (values.size >= PACKED_ARRAY_THRESHOLD) {
            packedLabels = PackedCharArray.from(values)
            labels = charArrayOf()
        } else {
            packedLabels = null
            labels = values
        }
    }

    private fun termIdAt(index: Int): Int =
        if (identityTermIdCount >= 0) index + 1 else packedTermIds?.get(index) ?: termIdsSaved[index]

    private fun allTermIds(): IntArray =
        if (identityTermIdCount >= 0) IntArray(identityTermIdCount) { it + 1 }
        else packedTermIds?.toIntArray() ?: termIdsSaved

    fun termIdCountTotal(): Int = termIdCount

    fun getAllLabels(): CharArray = allLabels()

    fun getAllTermIds(): IntArray = allTermIds()

    private fun installTermIds(values: IntArray) {
        if (values.size >= PACKED_ARRAY_THRESHOLD) {
            packedTermIds = PackedIntArray.from(values)
            termIdsSaved = intArrayOf()
        } else {
            packedTermIds = null
            termIdsSaved = values
        }
    }

    fun convertListToBitSet() {
        LBS = LBSTemp.toBitSet()
        LBSTemp.clear()
        isLeaf = isLeafTemp.toBitSet()
        isLeafTemp.clear()
        labels = labelsTemp.toCharArray()
        labelsTemp.clear()
    }

    fun getLetter(nodeIndex: Int): String {
        val list = mutableListOf<Char>()
        val firstNodeId = LBS.rank1(nodeIndex)
        val firstChar = labelAt(firstNodeId)
        list.add(firstChar)
        var parentNodeIndex = LBS.select1(LBS.rank0(nodeIndex))
        while (parentNodeIndex != 0) {
            val parentNodeId = LBS.rank1(parentNodeIndex)
            val pair = labelAt(parentNodeId)
            list.add(pair)
            parentNodeIndex = LBS.select1(LBS.rank0(parentNodeIndex))
            if (parentNodeId == 0) return ""
        }
        return list.toList().asReversed().joinToString("")
    }

    fun getLetterByNodeId(nodeId: Int): String {
        val list = mutableListOf<Char>()
        var parentNodeIndex = LBS.select1(nodeId)
        while (parentNodeIndex != 0) {
            val parentNodeId = LBS.rank1(parentNodeIndex)
            val pair = labelAt(parentNodeId)
            list.add(pair)
            parentNodeIndex = LBS.select1(LBS.rank0(parentNodeIndex))
        }
        return list.toList().asReversed().joinToString("")
    }

    /**
     * Reconstructs the reading string for a 1-based [termId] when termIds are identity-mapped
     * (all bundled KDS2 dictionaries) using zero-copy [SuccinctBitVector] indices.
     */
    fun getLetterByTermId(
        termId: Int,
        lbsIndex: SuccinctBitVector,
        leafIndex: SuccinctBitVector,
    ): String {
        if (termId < 1 || termId > termIdCount) return ""
        var currentNodeIndex = leafIndex.select1(termId)
        if (currentNodeIndex <= 0) return ""
        val sb = StringBuilder(16)
        while (true) {
            val currentNodeId = lbsIndex.rank1(currentNodeIndex)
            if (currentNodeId <= 1) break
            sb.append(labelAt(currentNodeId))
            val rank0 = lbsIndex.rank0(currentNodeIndex)
            currentNodeIndex = lbsIndex.select1(rank0)
            if (currentNodeIndex <= 0) break
        }
        return sb.reverse().toString()
    }

    fun contains(
        str: String, rank1Array: IntArray, rank0Array: IntArray
    ): Boolean {
        var currentNodeIndex = 0

        for (char in str) {
            currentNodeIndex = traverse(
                currentNodeIndex, char, rank0Array = rank0Array, rank1Array = rank1Array
            )
            if (currentNodeIndex == -1) return false
        }
        return isLeaf[currentNodeIndex]
    }


    /** Lazily walks terminal readings without expanding the complete dictionary. */
    fun termIterator(lbs: SuccinctBitVector, leaves: SuccinctBitVector): Iterator<Pair<String, Int>> =
        com.kazumaproject.markdownhelperkeyboard.converter.louds.LoudsTermIterator(
            LBS, lbs, labelCount, { index -> labelAt(index) },
            { node -> if (isLeaf[node]) getTermId(node, leaves) else -1 },
        )

    fun getNodeIndex(
        s: String, rank1Array: IntArray, LBSInBoolArrayPreprocess: IntArray
    ): Int {
        if (s.isEmpty()) return -1
        return search(2, s.toCharArray(), 0, rank1Array, LBSInBoolArrayPreprocess)
    }

    fun getNodeIndex(
        s: String,
        succinctBitVector: SuccinctBitVector,
    ): Int = if (s.isEmpty()) -1 else getNodeIndex(s.toCharArray(), succinctBitVector)

    /** Allows a query to share its reading across several dictionaries. */
    internal fun getNodeIndex(
        reading: CharArray,
        succinctBitVector: SuccinctBitVector,
    ): Int {
        if (reading.isEmpty()) return -1
        return search(
            2,
            reading,
            0,
            succinctBitVector,
        )
    }

    fun getNodeIndex(
        s: String, rank1Array: ShortArray, LBSInBoolArrayPreprocess: IntArray
    ): Int {
        if (s.isEmpty()) return -1
        return searchShortArray(
            2, s.toCharArray(), 0, rank1Array, LBSInBoolArrayPreprocess
        )
    }

    fun getTermId(
        nodeIndex: Int, rank1Array: IntArray
    ): Int {
        if (!isTerminalNodeIndex(nodeIndex)) return -1
        val firstNodeId: Int = isLeaf.rank1Common(nodeIndex, rank1Array) - 1
        if (firstNodeId !in 0 until termIdCount) return -1
        return termIdAt(firstNodeId)
    }

    fun getTermId(
        nodeIndex: Int, succinctBitVector: SuccinctBitVector
    ): Int {
        if (!isTerminalNodeIndex(nodeIndex)) return -1
        val firstNodeId: Int = succinctBitVector.rank1(nodeIndex) - 1
        if (firstNodeId !in 0 until termIdCount) return -1
        return termIdAt(firstNodeId)
    }

    fun getTermIdShortArray(
        nodeIndex: Int, rank1Array: ShortArray
    ): Short {
        if (!isTerminalNodeIndex(nodeIndex)) return -1
        val firstNodeId: Int = isLeaf.rank1CommonShort(nodeIndex, rank1Array) - 1
        if (firstNodeId !in 0 until termIdCount) return -1
        val firstTermId: Int = termIdAt(firstNodeId)
        return firstTermId.toShort()
    }

    fun getTermIdShortArray(
        nodeIndex: Int, succinctBitVector: SuccinctBitVector
    ): Short {
        if (!isTerminalNodeIndex(nodeIndex)) return -1
        val firstNodeId: Int = succinctBitVector.rank1(nodeIndex) - 1
        if (firstNodeId !in 0 until termIdCount) return -1
        val firstTermId: Int = termIdAt(firstNodeId)
        return firstTermId.toShort()
    }

    private fun isTerminalNodeIndex(nodeIndex: Int): Boolean =
        nodeIndex in 0 until LBS.size() && isLeaf[nodeIndex]


    private fun firstChildShortArray(
        pos: Int, rank0Array: ShortArray, rank1Array: ShortArray
    ): Int {
        return loudsChildPosition(LBS, pos,
            LBS.select0CommonShort(LBS.rank1CommonShort(pos, rank1Array), rank0Array).toInt())
    }

    private fun traverseShortArray(
        pos: Int, c: Char, rank0Array: ShortArray, rank1Array: ShortArray
    ): Int {
        var childPos = firstChildShortArray(pos, rank0Array, rank1Array)
        if (childPos < 0) return -1
        while (LBS[childPos]) {
            val labelIndex = LBS.rank1CommonShort(childPos, rank1Array).toInt()
            if (labelIndex !in 0 until labelCount) return -1
            if (c == labelAt(labelIndex)) {
                return childPos
            }
            childPos += 1
        }
        return -1
    }

    private fun firstChild(pos: Int, rank0Array: IntArray, rank1Array: IntArray): Int {
        return loudsChildPosition(LBS, pos,
            LBS.select0Common(LBS.rank1Common(pos, rank1Array), rank0Array))
    }

    private fun firstChild(pos: Int, succinctBitVector: SuccinctBitVector): Int {
        return loudsChildPosition(LBS, pos,
            succinctBitVector.select0(succinctBitVector.rank1(pos)))
    }

    private fun traverse(pos: Int, c: Char, rank0Array: IntArray, rank1Array: IntArray): Int {
        var childPos = firstChild(pos, rank0Array, rank1Array)
        while (childPos >= 0 && LBS[childPos]) {
            val labelIndex = LBS.rank1Common(childPos, rank1Array)
            if (labelIndex !in 0 until labelCount) return -1
            if (c == labelAt(labelIndex)) {
                return childPos
            }
            childPos++
        }
        return -1
    }

    private fun traverse(pos: Int, c: Char, succinctBitVector: SuccinctBitVector): Int {
        if (pos == 0) {
            val code = c.code
            if (code in ROOT_LUT_MIN..ROOT_LUT_MAX) {
                return getOrBuildRootKanaLut(succinctBitVector)[code - ROOT_LUT_MIN]
            }
        }
        if (pos < 0) return -1
        val r = succinctBitVector.rank1(pos)
        val delim = succinctBitVector.select0(r)
        val childStart = loudsChildPosition(LBS, pos, delim)
        if (childStart < 0) return -1
        var labelIndex = delim - r + 2
        val maxLabel = labelCount
        if (labelIndex < 0 || labelIndex >= maxLabel) return -1
        val endDelim = succinctBitVector.nextZero(childStart + 1)
        val childEnd = minOf(if (endDelim >= 0) endDelim else LBS.size(), childStart + (maxLabel - labelIndex))
        val degree = childEnd - childStart
        if (hasSortedSiblings && degree > 12) {
            var lo = 0
            var hi = degree - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val midChar = labelAt(labelIndex + mid)
                when {
                    midChar == c -> return childStart + mid
                    midChar < c -> lo = mid + 1
                    else -> hi = mid - 1
                }
            }
            return -1
        }
        var childPos = childStart
        while (childPos < childEnd) {
            if (c == labelAt(labelIndex)) {
                return childPos
            }
            childPos++
            labelIndex++
        }
        return -1
    }

    fun commonPrefixSearch(str: String, rank0Array: IntArray, rank1Array: IntArray): List<String> {
        val result = mutableListOf<String>()
        val resultTemp = StringBuilder()
        var n = 0
        for (c in str) {
            n = traverse(n, c, rank0Array, rank1Array)
            if (n < 0) break
            val index = LBS.rank1Common(n, rank1Array)
            if (index >= labelCount) break
            resultTemp.append(labelAt(index))
            if (isLeaf[n]) {
                result.add(resultTemp.toString())
            }
        }
        return result
    }

    fun commonPrefixSearch(str: String, succinctBitVector: SuccinctBitVector): List<String> {
        return commonPrefixSearchWithNodeIndex(str, 0, succinctBitVector).map { it.yomi }
    }

    fun commonPrefixSearchWithNodeIndex(
        str: CharSequence,
        start: Int,
        succinctBitVector: SuccinctBitVector,
    ): List<CommonPrefixSearchResult> = commonPrefixSearchWithProgress(
        str = str,
        start = start,
        succinctBitVector = succinctBitVector,
    ).results

    fun commonPrefixSearchWithProgress(
        str: CharSequence,
        start: Int,
        succinctBitVector: SuccinctBitVector,
    ): CommonPrefixSearchProgress {
        val resultWithNodeIndex = mutableListOf<CommonPrefixSearchResult>()
        val resultTemp = StringBuilder()
        var n = 0
        for (indexInString in start until str.length) {
            val c = str[indexInString]
            n = traverse(n, c, succinctBitVector)
            if (n < 0) break
            val index = succinctBitVector.rank1(n)
            if (index >= labelCount) break
            resultTemp.append(labelAt(index))
            if (isLeaf[n]) {
                val yomi = resultTemp.toString()
                resultWithNodeIndex.add(CommonPrefixSearchResult(yomi, n))
            }
        }
        return CommonPrefixSearchProgress(resultWithNodeIndex, n)
    }

    internal inline fun forEachDirectChild(
        pos: Int,
        succinctBitVector: SuccinctBitVector,
        action: (char: Char, childPos: Int, isLeafChild: Boolean) -> Unit,
    ) {
        if (pos < 0) return
        val r = succinctBitVector.rank1(pos)
        val delim = succinctBitVector.select0(r)
        val childStart = loudsChildPosition(LBS, pos, delim)
        if (childStart < 0) return
        var labelIndex = delim - r + 2
        val maxLabel = labelCount
        if (labelIndex < 0 || labelIndex >= maxLabel) return
        val endDelim = succinctBitVector.nextZero(childStart + 1)
        val childEnd = minOf(if (endDelim >= 0) endDelim else LBS.size(), childStart + (maxLabel - labelIndex))
        var childPos = childStart
        while (childPos < childEnd) {
            action(labelAt(labelIndex), childPos, isLeaf[childPos])
            childPos++
            labelIndex++
        }
    }

    internal inline fun commonPrefixSearchFromDepth1(
        depth1NodePos: Int,
        input: CharSequence,
        start: Int,
        succinctBitVector: SuccinctBitVector,
        onMatch: (endIndex: Int, nodeIndex: Int) -> Unit,
    ) {
        var n = depth1NodePos
        for (indexInString in (start + 1) until input.length) {
            n = traverse(n, input[indexInString], succinctBitVector)
            if (n < 0) break
            if (isLeaf[n]) {
                onMatch(indexInString + 1, n)
            }
        }
    }

    internal fun getNodeIndexFromDepth1(
        depth1NodePos: Int,
        reading: CharSequence,
        succinctBitVector: SuccinctBitVector,
    ): Int {
        if (reading.isEmpty()) return -1
        if (reading.length == 1) {
            return if (isLeaf[depth1NodePos]) depth1NodePos else -1
        }
        var n = depth1NodePos
        for (i in 1 until reading.length) {
            n = traverse(n, reading[i], succinctBitVector)
            if (n < 0) return -1
        }
        return if (isLeaf[n]) n else -1
    }

    fun advanceCommonPrefixSearch(
        previousNodeIndex: Int,
        char: Char,
        input: CharSequence,
        start: Int,
        succinctBitVector: SuccinctBitVector,
    ): CommonPrefixSearchProgress {
        if (previousNodeIndex < 0) {
            return CommonPrefixSearchProgress(emptyList(), -1)
        }
        val nextNodeIndex = traverse(previousNodeIndex, char, succinctBitVector)
        if (nextNodeIndex < 0) {
            return CommonPrefixSearchProgress(emptyList(), -1)
        }
        val result = if (isLeaf[nextNodeIndex]) {
            listOf(
                CommonPrefixSearchResult(
                    yomi = input.subSequence(start, input.length).toString(),
                    nodeIndex = nextNodeIndex,
                )
            )
        } else {
            emptyList()
        }
        return CommonPrefixSearchProgress(result, nextNodeIndex)
    }

    private fun collectWords(
        pos: Int,
        prefix: StringBuilder,
        rank0Array: IntArray,
        rank1Array: IntArray,
        result: MutableList<String>
    ) {
        if (isLeaf[pos]) {
            result.add(prefix.toString())
        }
        var childPos = firstChild(pos, rank0Array, rank1Array)
        while (childPos >= 0 && LBS[childPos]) {
            val index = LBS.rank1Common(childPos, rank1Array)
            if (index >= labelCount) break
            prefix.append(labelAt(index))
            collectWords(childPos, prefix, rank0Array, rank1Array, result)
            prefix.deleteCharAt(prefix.length - 1)
            childPos++
        }
    }

    private fun collectWords(
        pos: Int,
        prefix: StringBuilder,
        rank0Array: ShortArray,
        rank1Array: ShortArray,
        result: MutableList<String>
    ) {
        if (isLeaf[pos]) {
            result.add(prefix.toString())
        }
        var childPos = firstChildShortArray(pos, rank0Array, rank1Array)
        while (childPos >= 0 && LBS[childPos]) {
            val index = LBS.rank1CommonShort(childPos, rank1Array)
            if (index >= labelCount) break
            prefix.append(labelAt(index.toInt()))
            collectWords(childPos, prefix, rank0Array, rank1Array, result)
            prefix.deleteCharAt(prefix.length - 1)
            childPos++
        }
    }

    private fun collectWords(
        pos: Int,
        prefix: StringBuilder,
        succinctBitVector: SuccinctBitVector,
        result: MutableList<String>,
        maxReadingLength: Int,
    ) {
        if (isLeaf[pos]) {
            result.add(prefix.toString())
        }
        if (prefix.length >= maxReadingLength) return
        var childPos = firstChild(pos, succinctBitVector)
        while (childPos >= 0 && LBS[childPos]) {
            val index = succinctBitVector.rank1(childPos)
            if (index >= labelCount) break
            prefix.append(labelAt(index))
            collectWords(childPos, prefix, succinctBitVector, result, maxReadingLength)
            prefix.deleteCharAt(prefix.length - 1)
            childPos++
        }
    }

    fun predictiveSearch(prefix: String, rank0Array: IntArray, rank1Array: IntArray): List<String> {
        val result = mutableListOf<String>()
        val resultTemp = StringBuilder()
        var n = 0
        for (c in prefix) {
            n = traverse(n, c, rank0Array, rank1Array)
            if (n < 0) return result // No match found
            val index = LBS.rank1Common(n, rank1Array)
            if (index >= labelCount) return result
            resultTemp.append(labelAt(index))
        }
        // Collect all words starting from the last matched node
        collectWords(n, resultTemp, rank0Array, rank1Array, result)
        return result
    }

    /** Visit terminals in the same DFS order as predictiveSearch, without exploring longer readings. */
    fun forEachPredictiveMatch(
        prefix: String,
        maxReadingLength: Int,
        lbsIndex: SuccinctBitVector,
        leafIndex: SuccinctBitVector,
        block: (reading: String, termId: Int) -> Unit,
    ) {
        forEachPredictiveMatchUntil(
            prefix = prefix,
            maxReadingLength = maxReadingLength,
            lbsIndex = lbsIndex,
            leafIndex = leafIndex,
        ) { reading, termId ->
            block(reading, termId)
            true
        }
    }

    /**
     * Same as [forEachPredictiveMatch], starting from a pre-resolved depth-1 node position
     * matching `prefix[0]`. Produces the exact same DFS traversal order as [forEachPredictiveMatch].
     */
    internal fun forEachPredictiveMatchFromDepth1(
        depth1NodePos: Int,
        prefix: String,
        maxReadingLength: Int,
        lbsIndex: SuccinctBitVector,
        leafIndex: SuccinctBitVector,
        block: (reading: String, termId: Int) -> Unit,
    ) {
        if (prefix.isEmpty() || maxReadingLength < prefix.length) return
        val reading = StringBuilder(maxReadingLength.coerceAtLeast(prefix.length))
        val firstIndex = lbsIndex.rank1(depth1NodePos)
        if (firstIndex >= labelCount) return
        reading.append(labelAt(firstIndex))
        var node = depth1NodePos
        for (i in 1 until prefix.length) {
            node = traverse(node, prefix[i], lbsIndex)
            if (node < 0) return
            val index = lbsIndex.rank1(node)
            if (index >= labelCount) return
            reading.append(labelAt(index))
        }
        collectPredictiveMatchesUntil(node, reading, maxReadingLength, lbsIndex, leafIndex) { r, termId ->
            block(r, termId)
            true
        }
    }

    /**
     * Same as [forEachPredictiveMatch], but stops the trie DFS immediately when [block] returns
     * `false`, avoiding traversing thousands of dead subtree nodes after a leaf budget is reached.
     */
    fun forEachPredictiveMatchUntil(
        prefix: String,
        maxReadingLength: Int,
        lbsIndex: SuccinctBitVector,
        leafIndex: SuccinctBitVector,
        block: (reading: String, termId: Int) -> Boolean,
    ) {
        if (maxReadingLength < prefix.length) return
        val reading = StringBuilder(prefix.length)
        var node = 0
        for (char in prefix) {
            node = traverse(node, char, lbsIndex)
            if (node < 0) return
            val index = lbsIndex.rank1(node)
            if (index >= labelCount) return
            reading.append(labelAt(index))
        }
        collectPredictiveMatchesUntil(node, reading, maxReadingLength, lbsIndex, leafIndex, block)
    }

    private fun collectPredictiveMatchesUntil(
        node: Int,
        reading: StringBuilder,
        maxReadingLength: Int,
        lbsIndex: SuccinctBitVector,
        leafIndex: SuccinctBitVector,
        block: (String, Int) -> Boolean,
    ): Boolean {
        if (isLeaf[node]) {
            if (!block(reading.toString(), getTermId(node, leafIndex))) return false
        }
        if (reading.length >= maxReadingLength) return true
        var child = firstChild(node, lbsIndex)
        while (child >= 0 && LBS[child]) {
            val index = lbsIndex.rank1(child)
            if (index >= labelCount) break
            reading.append(labelAt(index))
            val keepGoing = collectPredictiveMatchesUntil(
                child,
                reading,
                maxReadingLength,
                lbsIndex,
                leafIndex,
                block,
            )
            reading.deleteCharAt(reading.length - 1)
            if (!keepGoing) return false
            child++
        }
        return true
    }

    /**
     * Bounded typo-tolerant predictive prefix search for Tail Lattice Prediction.
     * Matches [prefix] allowing at most [maxOmissions] omissions and [maxSlipPenalty] flick slips
     * (only emitting matches strictly longer than [prefix] where at least one typo/omission occurred).
     */
    fun forEachTypoPredictiveMatch(
        prefix: String,
        maxReadingLength: Int,
        lbsIndex: SuccinctBitVector,
        leafIndex: SuccinctBitVector,
        allowOmissionCombo: Boolean = true,
        allowFlickSlip: Boolean = true,
        maxOmissions: Int = 1,
        maxSlipPenalty: Int = TypoCategory.TapKeyInFlick.penalty,
        spatialPriors: List<SpatialCharPrior?>? = null,
        prefixStartIndex: Int = 0,
        maxPrefixStates: Int = 12,
        maxVisitedNodes: Int = 96,
        block: (reading: String, termId: Int, omissionCount: Int, slipPenalty: Int) -> Unit,
    ) {
        if (prefix.isEmpty() || maxReadingLength <= prefix.length) return
        val effMaxOm = if (allowOmissionCombo) maxOmissions else 0
        val effMaxSlip = if (allowFlickSlip) maxSlipPenalty else 0
        if (effMaxOm == 0 && effMaxSlip == 0) return

        var frontier = listOf(TypoSearchState(nodeIndex = 0, omissionCount = 0, slipPenalty = 0, depth = 0, yomi = ""))
        for (idx in prefix.indices) {
            val ch = prefix[idx]
            val cands = resolveEffectiveTypoCandidates(
                ch = ch,
                allowOmissionCombo = allowOmissionCombo,
                spatialPrior = spatialPriors?.getOrNull(prefixStartIndex + idx),
                maxSlipPenalty = effMaxSlip,
            )
            val nextMap = HashMap<Int, TypoSearchState>(frontier.size * 2)
            for (state in frontier) {
                for (c in cands) {
                    val nOm = state.omissionCount + c.deltaOmission
                    if (nOm > effMaxOm) continue
                    val nSlip = state.slipPenalty + c.deltaSlip
                    if (nSlip > effMaxSlip) continue
                    val child = traverse(state.nodeIndex, c.ch, lbsIndex)
                    if (child < 0) continue
                    val nextState = TypoSearchState(
                        nodeIndex = child,
                        omissionCount = nOm,
                        slipPenalty = nSlip,
                        depth = state.depth + 1,
                        yomi = state.yomi + c.ch,
                        hasSpatialSupport = state.hasSpatialSupport || c.spatiallySupported,
                    )
                    val existing = nextMap[child]
                    if (existing == null || nextState.rankKey < existing.rankKey) {
                        nextMap[child] = nextState
                    }
                }
            }
            if (nextMap.isEmpty()) return
            frontier = if (nextMap.size <= maxPrefixStates) {
                ArrayList(nextMap.values)
            } else {
                ArrayList(nextMap.values).apply {
                    sortWith(compareBy<TypoSearchState> { it.rankKey }.thenBy { it.nodeIndex })
                }.subList(0, maxPrefixStates)
            }
        }

        // Only expand prefix states that actually used at least one typo/omission
        // (exact prefix expansion is handled separately by forEachPredictiveMatch).
        val typoFrontiers = frontier
            .filter { it.omissionCount > 0 || it.slipPenalty > 0 }
            .sortedWith(compareBy<TypoSearchState> { it.rankKey }.thenBy { it.nodeIndex })
        if (typoFrontiers.isEmpty()) return

        var visited = 0
        fun dfsExpand(node: Int, reading: StringBuilder, om: Int, slip: Int) {
            if (visited >= maxVisitedNodes) return
            visited++
            if (reading.length > prefix.length && isLeaf[node]) {
                block(reading.toString(), getTermId(node, leafIndex), om, slip)
            }
            if (reading.length >= maxReadingLength) return
            var child = firstChild(node, lbsIndex)
            while (child >= 0 && LBS[child] && visited < maxVisitedNodes) {
                val index = lbsIndex.rank1(child)
                if (index >= labelCount) break
                reading.append(labelAt(index))
                dfsExpand(child, reading, om, slip)
                reading.deleteCharAt(reading.length - 1)
                child++
            }
        }

        for (st in typoFrontiers) {
            if (visited >= maxVisitedNodes) break
            dfsExpand(st.nodeIndex, StringBuilder(st.yomi), st.omissionCount, st.slipPenalty)
        }
    }

    fun predictiveSearch(prefix: String, succinctBitVector: SuccinctBitVector): List<String> =
        predictiveSearch(prefix, succinctBitVector, Int.MAX_VALUE)

    fun predictiveSearch(
        prefix: String,
        succinctBitVector: SuccinctBitVector,
        maxReadingLength: Int,
    ): List<String> {
        if (prefix.length > maxReadingLength) return emptyList()
        val result = mutableListOf<String>()
        val resultTemp = StringBuilder()
        var n = 0
        for (c in prefix) {
            n = traverse(n, c, succinctBitVector)
            if (n < 0) return result // No match found
            val index = succinctBitVector.rank1(n)
            if (index >= labelCount) return result
            resultTemp.append(labelAt(index))
        }
        // Collect all words starting from the last matched node
        collectWords(n, resultTemp, succinctBitVector, result, maxReadingLength)
        return result
    }

    fun predictiveSearch(
        prefix: String, rank0Array: ShortArray, rank1Array: ShortArray
    ): List<String> {
        val result = mutableListOf<String>()
        val resultTemp = StringBuilder()
        var n = 0
        for (c in prefix) {
            n = traverseShortArray(n, c, rank0Array, rank1Array)
            if (n < 0) return result // No match found
            val index = LBS.rank1CommonShort(n, rank1Array)
            if (index >= labelCount) return result
            resultTemp.append(labelAt(index.toInt()))
        }
        // Collect all words starting from the last matched node
        collectWords(n, resultTemp, rank0Array, rank1Array, result)
        return result
    }

    fun commonPrefixSearchShortArray(
        str: String,
        rank0Array: ShortArray,
        rank1Array: ShortArray,
    ): List<String> {
        val resultTemp = StringBuilder()
        val result: MutableList<String> = mutableListOf()
        var n = 0
        for (c in str) {
            n = traverseShortArray(n, c, rank0Array, rank1Array)
            val index = LBS.rank1CommonShort(n, rank1Array)
            if (n < 0 || index >= labelCount) break

            resultTemp.append(labelAt(index.toInt()))
            if (isLeaf[n]) {
                result.add(resultTemp.toString())
            }
        }
        return result
    }

    private tailrec fun search(
        index: Int,
        chars: CharArray,
        wordOffset: Int,
        rank1Array: IntArray,
        LBSInBoolArrayPreprocess: IntArray
    ): Int {
        var currentIndex = index
        var charIndex = LBS.rank1Common(currentIndex, rank1Array)
        val charCount = chars.size

        while (currentIndex < LBS.size() && LBS[currentIndex]) {
            if (charIndex !in 0 until labelCount) return -1
            val currentChar = chars[wordOffset]
            val currentLabel = labelAt(charIndex)

            if (currentChar == currentLabel) {
                if (wordOffset + 1 == charCount) {
                    return if (isLeaf[currentIndex]) currentIndex else -1
                }
                val nextIndex = loudsChildPosition(LBS, currentIndex,
                    indexOfLabel(charIndex, LBSInBoolArrayPreprocess) - 1)
                if (nextIndex < 0) return -1
                return search(
                    nextIndex, chars, wordOffset + 1, rank1Array, LBSInBoolArrayPreprocess
                )
            }
            currentIndex++
            charIndex++
        }
        return -1
    }

    private tailrec fun search(
        index: Int,
        chars: CharArray,
        wordOffset: Int,
        succinctBitVector: SuccinctBitVector,
    ): Int {
        var currentIndex = index
        var charIndex = succinctBitVector.rank1(currentIndex)
        val charCount = chars.size

        while (currentIndex < LBS.size() && LBS[currentIndex]) {
            if (charIndex !in 0 until labelCount) return -1
            val currentChar = chars[wordOffset]
            val currentLabel = labelAt(charIndex)

            if (currentChar == currentLabel) {
                if (wordOffset + 1 == charCount) {
                    return if (isLeaf[currentIndex]) currentIndex else -1
                }
                val nextIndex = firstChild(currentIndex, succinctBitVector)
                if (nextIndex < 0) return -1
                return search(
                    nextIndex,
                    chars,
                    wordOffset + 1,
                    succinctBitVector,
                )
            }
            currentIndex++
            charIndex++
        }
        return -1
    }

    private fun indexOfLabel(label: Int, prefixSum: IntArray): Int {
        var low = 0
        var high = prefixSum.size - 1

        while (low < high) {
            val mid = (low + high) / 2
            if (prefixSum[mid] < label) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        return low
    }

    private tailrec fun searchShortArray(
        index: Int,
        chars: CharArray,
        wordOffset: Int,
        rank1Array: ShortArray,
        LBSInBoolArrayPreprocess: IntArray
    ): Int {
        var currentIndex = index
        var charIndex = LBS.rank1CommonShort(currentIndex, rank1Array)
        val charCount = chars.size

        while (currentIndex < LBS.size() && LBS[currentIndex]) {
            if (charIndex.toInt() !in 0 until labelCount) return -1
            val currentChar = chars[wordOffset]
            val currentLabel = labelAt(charIndex.toInt())

            if (currentChar == currentLabel) {
                if (wordOffset + 1 == charCount) {
                    return if (isLeaf[currentIndex]) currentIndex else -1
                }
                val nextIndex = loudsChildPosition(LBS, currentIndex,
                    indexOfLabel(charIndex.toInt(), LBSInBoolArrayPreprocess) - 1)
                if (nextIndex < 0) return -1
                return searchShortArray(
                    nextIndex, chars, wordOffset + 1, rank1Array, LBSInBoolArrayPreprocess
                )
            }
            currentIndex++
            charIndex++
        }
        return -1
    }

    fun writeExternal(out: ObjectOutput) {
        try {
            out.apply {
                writeInt(allLabels().toList().toByteArrayFromListChar().size)
                writeInt(termIds.toByteArray().size)

                writeObject(LBS)
                writeObject(allLabels().toList().toByteArrayFromListChar().deflate())
                writeObject(isLeaf)
                writeObject(termIds.toByteArray().deflate())
                flush()
                close()
            }
        } catch (e: IOException) {
            println(e.stackTraceToString())
        }
    }

    fun writeExternalNotCompress(out: ObjectOutput) {
        try {
            out.apply {
                writeObject(LBS)
                writeObject(isLeaf)
                writeObject(allLabels())
                writeObject(if (termIds.isNotEmpty()) termIds.toIntArray() else allTermIds())
                flush()
                close()
            }
        } catch (e: IOException) {
            println(e.stackTraceToString())
        }
    }

    fun readExternal(objectInput: ObjectInput): LOUDSWithTermId {
        objectInput.use {
            try {
                val labelsSize = objectInput.readInt()
                val termIdSize = objectInput.readInt()
                LBS = objectInput.readObject() as BitSet
                isLeaf = objectInput.readObject() as BitSet
                labels = (objectInput.readObject() as ByteArray).inflate(labelsSize).toListChar()
                    .toCharArray()
                termIds = (objectInput.readObject() as ByteArray).inflate(termIdSize).toListInt()
                    .toMutableList()
                it.close()
            } catch (e: Exception) {
                println(e.stackTraceToString())
            }
        }
        return LOUDSWithTermId()
    }

    fun readExternalNotCompress(objectInput: ObjectInput): LOUDSWithTermId {
        objectInput.apply {
            try {
                LBS = objectInput.readObject() as BitSet
                isLeaf = objectInput.readObject() as BitSet
                labels = (objectInput.readObject() as CharArray)
                termIdsSaved = (objectInput.readObject() as IntArray)
                close()
            } catch (e: Exception) {
                println(e.stackTraceToString())
            }
        }
        return LOUDSWithTermId(LBS, labels, isLeaf, termIdsSaved)
    }

    /**
     * 修飾キー省略を考慮した共通接頭辞検索を行います。
     *
     * @return OmissionSearchResultのリスト。省略が発生したかのフラグを含む。
     */
    fun commonPrefixSearchWithOmission(
        str: String, succinctBitVector: SuccinctBitVector
    ): List<OmissionSearchResult> = commonPrefixSearchWithOmissionProgress(
        str = str,
        startIndex = 0,
        succinctBitVector = succinctBitVector,
    ).results

    /**
     * 省略検索の候補と、入力末尾での探索状態を同時に返す。
     * 探索状態は1文字追加時に [advanceOmissionSearch] へ渡せる。
     */
    fun commonPrefixSearchWithOmissionProgress(
        str: CharSequence,
        startIndex: Int,
        succinctBitVector: SuccinctBitVector,
    ): OmissionSearchProgress {
        if (startIndex !in str.indices) {
            return OmissionSearchProgress(emptyList(), emptyList())
        }
        var states = listOf(OmissionSearchState(nodeIndex = 0, omissionOccurred = false))
        val results = linkedSetOf<OmissionSearchResult>()
        for (index in startIndex until str.length) {
            states = advanceOmissionStates(states, str[index], succinctBitVector)
            if (states.isEmpty()) break
            states.forEach { state ->
                if (isLeaf[state.nodeIndex]) {
                    results.add(
                        OmissionSearchResult(
                            yomi = state.yomi,
                            omissionOccurred = state.omissionOccurred,
                        )
                    )
                }
            }
        }
        return OmissionSearchProgress(results.toList(), states)
    }

    /** 保持した省略探索状態を1文字だけ進める。 */
    fun advanceOmissionSearch(
        states: List<OmissionSearchState>,
        char: Char,
        succinctBitVector: SuccinctBitVector,
    ): OmissionSearchProgress {
        val advanced = advanceOmissionStates(states, char, succinctBitVector)
        val results = advanced.mapNotNullTo(ArrayList()) { state ->
            if (!isLeaf[state.nodeIndex]) {
                null
            } else {
                OmissionSearchResult(
                    yomi = state.yomi,
                    omissionOccurred = state.omissionOccurred,
                )
            }
        }
        return OmissionSearchProgress(results, advanced)
    }

    private fun advanceOmissionStates(
        states: List<OmissionSearchState>,
        char: Char,
        succinctBitVector: SuccinctBitVector,
    ): List<OmissionSearchState> {
        if (states.isEmpty()) return emptyList()
        val advanced = ArrayList<OmissionSearchState>(states.size * 2)
        val vars = CharArray(3)
        var vcount = 0
        forEachCharVariation(char) { v -> vars[vcount++] = v }
        val maxLabel = labelCount
        states.forEach { state ->
            if (state.nodeIndex == 0) {
                for (vi in 0 until vcount) {
                    val variant = vars[vi]
                    val child = traverse(0, variant, succinctBitVector)
                    if (child >= 0) {
                        advanced.add(
                            OmissionSearchState(
                                nodeIndex = child,
                                omissionOccurred = state.omissionOccurred || variant != char,
                                yomi = state.yomi + variant,
                            )
                        )
                    }
                }
                return@forEach
            }
            val r = succinctBitVector.rank1(state.nodeIndex)
            val delim = succinctBitVector.select0(r)
            val childStart = loudsChildPosition(LBS, state.nodeIndex, delim)
            if (childStart < 0) return@forEach
            val firstLabel = delim - r + 2
            if (firstLabel < 0 || firstLabel >= maxLabel) return@forEach
            val endDelim = succinctBitVector.nextZero(childStart + 1)
            val childEnd = minOf(if (endDelim >= 0) endDelim else LBS.size(), childStart + (maxLabel - firstLabel))
            val deg = childEnd - childStart
            if (deg <= 0) return@forEach
            if (vcount == 1) {
                val target = vars[0]
                for (k in 0 until deg) {
                    if (labelAt(firstLabel + k) == target) {
                        advanced.add(
                            OmissionSearchState(
                                nodeIndex = childStart + k,
                                omissionOccurred = state.omissionOccurred,
                                yomi = state.yomi + target,
                            )
                        )
                        break
                    }
                }
            } else {
                var m0 = -1
                var m1 = -1
                var m2 = -1
                var found = 0
                for (k in 0 until deg) {
                    val lbl = labelAt(firstLabel + k)
                    if (m0 < 0 && lbl == vars[0]) { m0 = childStart + k; found++ }
                    if (m1 < 0 && lbl == vars[1]) { m1 = childStart + k; found++ }
                    if (vcount == 3 && m2 < 0 && lbl == vars[2]) { m2 = childStart + k; found++ }
                    if (found == vcount) break
                }
                if (m0 >= 0) advanced.add(OmissionSearchState(m0, state.omissionOccurred || vars[0] != char, state.yomi + vars[0]))
                if (m1 >= 0) advanced.add(OmissionSearchState(m1, state.omissionOccurred || vars[1] != char, state.yomi + vars[1]))
                if (vcount == 3 && m2 >= 0) advanced.add(OmissionSearchState(m2, state.omissionOccurred || vars[2] != char, state.yomi + vars[2]))
            }
        }
        return advanced
    }

    /**
     * 文字のバリエーションを返すヘルパー関数。
     * （濁点、半濁音、小文字など）
     *
     * @param char 変換元の文字
     * @return 変換後の文字のリスト
     */
    private inline fun forEachCharVariation(char: Char, block: (Char) -> Unit) {
        block(char)
        when (char) {
            'か' -> block('が')
            'き' -> block('ぎ')
            'く' -> block('ぐ')
            'け' -> block('げ')
            'こ' -> block('ご')
            'さ' -> block('ざ')
            'し' -> block('じ')
            'す' -> block('ず')
            'せ' -> block('ぜ')
            'そ' -> block('ぞ')
            'た' -> block('だ')
            'ち' -> block('ぢ')
            'つ' -> {
                block('づ')
                block('っ')
            }
            'て' -> block('で')
            'と' -> block('ど')
            'は' -> {
                block('ば')
                block('ぱ')
            }
            'ひ' -> {
                block('び')
                block('ぴ')
            }
            'ふ' -> {
                block('ぶ')
                block('ぷ')
            }
            'へ' -> {
                block('べ')
                block('ぺ')
            }
            'ほ' -> {
                block('ぼ')
                block('ぽ')
            }
            'や' -> block('ゃ')
            'ゆ' -> block('ゅ')
            'よ' -> block('ょ')
            'あ' -> block('ぁ')
            'い' -> block('ぃ')
            'う' -> block('ぅ')
            'え' -> block('ぇ')
            'お' -> block('ぉ')
        }
    }

    fun commonPrefixSearchWithTypoCorrectionPrefix(
        str: String,
        succinctBitVector: SuccinctBitVector,
        maxPenalty: Int = DEFAULT_MAX_TYPO_PENALTY,
        maxLen: Int = 12,
        maxResults: Int = DEFAULT_MAX_TYPO_RESULTS_PER_DEPTH,
        allowOmissionCombo: Boolean = false,
        spatialPriors: List<SpatialCharPrior?>? = null,
    ): List<TypoCorrectionResult> = commonPrefixSearchWithTypoCorrectionProgress(
        str = str,
        startIndex = 0,
        succinctBitVector = succinctBitVector,
        maxPenalty = maxPenalty,
        maxLen = maxLen,
        maxResults = maxResults,
        allowOmissionCombo = allowOmissionCombo,
        spatialPriors = spatialPriors,
    ).results

    fun commonPrefixSearchWithTypoCorrectionProgress(
        str: CharSequence,
        startIndex: Int,
        succinctBitVector: SuccinctBitVector,
        maxPenalty: Int = DEFAULT_MAX_TYPO_PENALTY,
        maxLen: Int = 12,
        maxResults: Int = DEFAULT_MAX_TYPO_RESULTS_PER_DEPTH,
        allowOmissionCombo: Boolean = false,
        spatialPriors: List<SpatialCharPrior?>? = null,
        allowSingleCharGrammar: Boolean = str.length >= 4,
    ): TypoSearchProgress {
        if (startIndex !in str.indices) {
            return TypoSearchProgress(emptyList(), emptyList(), emptyMap())
        }

        // Use the exact same character-at-a-time transition as an incremental append.
        var progress = TypoSearchProgress(
            results = emptyList(),
            terminalStates = listOf(TypoSearchState(nodeIndex = 0, omissionCount = 0, slipPenalty = 0, depth = 0, yomi = "")),
            acceptedPenalties = emptyMap(),
        )
        val acceptedResults = LinkedHashMap<String, TypoCorrectionResult>()
        val endExclusive = minOf(str.length, startIndex + maxLen)
        for (index in startIndex until endExclusive) {
            progress = advanceTypoCorrectionSearch(
                previous = progress,
                char = str[index],
                succinctBitVector = succinctBitVector,
                maxPenalty = maxPenalty,
                maxLen = maxLen,
                maxResults = maxResults,
                allowOmissionCombo = allowOmissionCombo,
                spatialPrior = spatialPriors?.getOrNull(index),
                allowSingleCharGrammar = allowSingleCharGrammar,
            )
            progress.results.forEach { result ->
                val prev = acceptedResults[result.yomi]
                if (prev == null || result.penaltyUsed < prev.penaltyUsed) {
                    acceptedResults[result.yomi] = result
                }
            }
            if (progress.terminalStates.isEmpty()) break
        }

        val results = acceptedResults.values
            .sortedWith(
                compareBy<TypoCorrectionResult> { it.penaltyUsed }
                    .thenByDescending { it.yomi.length }
                    .thenBy { it.yomi }
            )
        return progress.copy(results = results)
    }

    fun advanceTypoCorrectionSearch(
        previous: TypoSearchProgress,
        char: Char,
        succinctBitVector: SuccinctBitVector,
        maxPenalty: Int = DEFAULT_MAX_TYPO_PENALTY,
        maxLen: Int = 12,
        maxResults: Int = DEFAULT_MAX_TYPO_RESULTS_PER_DEPTH,
        allowOmissionCombo: Boolean = false,
        spatialPrior: SpatialCharPrior? = null,
        allowSingleCharGrammar: Boolean = false,
    ): TypoSearchProgress {
        if (previous.terminalStates.isEmpty()) {
            return TypoSearchProgress.EMPTY
        }

        val maxSlipBase = maxOf(maxPenalty, DEFAULT_MAX_SLIP_PENALTY)
        val maxSlipSpatial = maxOf(maxSlipBase, DEFAULT_MAX_SLIP_PENALTY_SPATIAL)
        val maxOmissionsCap = if (allowOmissionCombo) MAX_LONG_WORD_OMISSIONS else 0

        val effectiveCandidates = resolveEffectiveTypoCandidates(
            ch = char,
            allowOmissionCombo = allowOmissionCombo,
            spatialPrior = spatialPrior,
            maxSlipPenalty = maxSlipSpatial,
        )

        val nextByNode = HashMap<Int, TypoSearchState>(previous.terminalStates.size * 2)
        val maxLabel = labelCount
        var childCharsBuf = CharArray(32)
        for (state in previous.terminalStates) {
            if (state.depth >= maxLen) continue
            val nextDepth = state.depth + 1
            if (state.nodeIndex == 0) {
                for (i in effectiveCandidates.indices) {
                    val cand = effectiveCandidates[i]
                    val nextOmission = state.omissionCount + cand.deltaOmission
                    if (nextOmission > maxOmissionsCap) continue
                    val nextSlip = state.slipPenalty + cand.deltaSlip
                    val nextSpatial = state.hasSpatialSupport || cand.spatiallySupported
                    val slipCap = if (nextSpatial) maxSlipSpatial else maxSlipBase
                    if (nextSlip > slipCap) continue
                    val child = traverse(0, cand.ch, succinctBitVector)
                    if (child < 0) continue
                    val candidateState = TypoSearchState(
                        nodeIndex = child,
                        omissionCount = nextOmission,
                        slipPenalty = nextSlip,
                        depth = nextDepth,
                        yomi = state.yomi + cand.ch,
                        hasSpatialSupport = nextSpatial,
                    )
                    val existing = nextByNode[child]
                    if (existing == null ||
                        candidateState.rankKey < existing.rankKey ||
                        (candidateState.rankKey == existing.rankKey && candidateState.slipPenalty < existing.slipPenalty)
                    ) {
                        nextByNode[child] = candidateState
                    }
                }
                continue
            }
            val r = succinctBitVector.rank1(state.nodeIndex)
            val delim = succinctBitVector.select0(r)
            val childStart = loudsChildPosition(LBS, state.nodeIndex, delim)
            if (childStart < 0) continue
            val firstLabel = delim - r + 2
            if (firstLabel < 0 || firstLabel >= maxLabel) continue
            val endDelim = succinctBitVector.nextZero(childStart + 1)
            val childEnd = minOf(if (endDelim >= 0) endDelim else LBS.size(), childStart + (maxLabel - firstLabel))
            val deg = childEnd - childStart
            if (deg <= 0) continue
            if (deg > childCharsBuf.size) childCharsBuf = CharArray(deg)
            for (k in 0 until deg) {
                childCharsBuf[k] = labelAt(firstLabel + k)
            }
            for (i in effectiveCandidates.indices) {
                val cand = effectiveCandidates[i]
                val nextOmission = state.omissionCount + cand.deltaOmission
                if (nextOmission > maxOmissionsCap) continue
                val nextSlip = state.slipPenalty + cand.deltaSlip
                val nextSpatial = state.hasSpatialSupport || cand.spatiallySupported
                val slipCap = if (nextSpatial) maxSlipSpatial else maxSlipBase
                if (nextSlip > slipCap) continue
                val targetCh = cand.ch
                var child = -1
                for (k in 0 until deg) {
                    if (childCharsBuf[k] == targetCh) {
                        child = childStart + k
                        break
                    }
                }
                if (child < 0) continue
                val candidateState = TypoSearchState(
                    nodeIndex = child,
                    omissionCount = nextOmission,
                    slipPenalty = nextSlip,
                    depth = nextDepth,
                    yomi = state.yomi + targetCh,
                    hasSpatialSupport = nextSpatial,
                )
                val existing = nextByNode[child]
                if (existing == null ||
                    candidateState.rankKey < existing.rankKey ||
                    (candidateState.rankKey == existing.rankKey && candidateState.slipPenalty < existing.slipPenalty)
                ) {
                    nextByNode[child] = candidateState
                }
            }
        }

        if (nextByNode.isEmpty()) {
            return TypoSearchProgress(emptyList(), emptyList(), previous.acceptedPenalties)
        }

        // Collect leaf hits for THIS depth without starving deeper words,
        // applying strict word-length dual-axis budgets (omissionCount x slipPenalty).
        val depthLeafStates = ArrayList<TypoSearchState>()
        for (state in nextByNode.values) {
            if ((state.omissionCount == 0 && state.slipPenalty == 0) || !isLeaf[state.nodeIndex]) continue
            val allowed = isLeafAllowedByDualBudget(
                state = state,
                allowSingleCharGrammar = allowSingleCharGrammar,
                maxSlipBase = maxSlipBase,
                maxSlipSpatial = maxSlipSpatial,
            )
            if (allowed) {
                depthLeafStates.add(state)
            }
        }

        val bestPenaltyByYomi = HashMap(previous.acceptedPenalties)
        val results = if (depthLeafStates.isEmpty()) {
            emptyList()
        } else {
            depthLeafStates.sortWith(
                compareBy<TypoSearchState> { it.rankKey }
                    .thenBy { it.slipPenalty }
                    .thenBy { it.yomi }
            )
            val limit = minOf(depthLeafStates.size, maxResults)
            val out = ArrayList<TypoCorrectionResult>(limit)
            for (idx in 0 until limit) {
                val leaf = depthLeafStates[idx]
                val rank = leaf.rankKey
                val oldPenalty = bestPenaltyByYomi[leaf.yomi]
                if (oldPenalty == null || rank < oldPenalty) {
                    bestPenaltyByYomi[leaf.yomi] = rank
                    out.add(
                        TypoCorrectionResult(
                            yomi = leaf.yomi,
                            penaltyUsed = rank,
                            nodeIndex = leaf.nodeIndex,
                            omissionCount = leaf.omissionCount,
                            slipPenalty = leaf.slipPenalty,
                        )
                    )
                }
            }
            out
        }

        // Bound frontier size per depth while always preserving exact (0, 0) prefixes at the front.
        val terminalStates: List<TypoSearchState> = if (nextByNode.size <= MAX_TYPO_STATES_PER_DEPTH) {
            ArrayList(nextByNode.values)
        } else {
            val allStates = ArrayList(nextByNode.values)
            allStates.sortWith(
                compareBy<TypoSearchState> { it.rankKey }
                    .thenBy { it.slipPenalty }
                    .thenBy { it.nodeIndex }
            )
            allStates.subList(0, MAX_TYPO_STATES_PER_DEPTH).toList()
        }

        return TypoSearchProgress(results, terminalStates, bestPenaltyByYomi)
    }

    private fun isLeafAllowedByDualBudget(
        state: TypoSearchState,
        allowSingleCharGrammar: Boolean,
        maxSlipBase: Int,
        maxSlipSpatial: Int,
    ): Boolean {
        val om = state.omissionCount
        val slip = state.slipPenalty
        return when (state.depth) {
            1 -> allowSingleCharGrammar &&
                om == 0 &&
                slip in 1..TypoCategory.TapKeyInFlick.penalty &&
                state.yomi.length == 1 &&
                state.yomi[0] in SINGLE_CHAR_GRAMMAR_TARGETS
            2 -> when (om) {
                0 -> slip <= MAX_LEN2_SLIP_PENALTY
                1 -> slip == 0 || (state.hasSpatialSupport && slip <= MAX_LEN2_OMISSION_SPATIAL_SLIP)
                else -> false
            }
            3 -> when (om) {
                0, 1 -> slip <= MAX_LEN3_SLIP_PENALTY
                2 -> slip <= MAX_LEN3_OM2_SLIP_PENALTY
                else -> false
            }
            4 -> om <= MAX_LEN4_OMISSIONS &&
                slip <= if (state.hasSpatialSupport) maxSlipSpatial else maxSlipBase
            else -> om <= MAX_LONG_WORD_OMISSIONS &&
                slip <= if (state.hasSpatialSupport) maxSlipSpatial else maxSlipBase
        }
    }

    private data class EffectiveTypoCandidate(
        val ch: Char,
        val deltaOmission: Int,
        val deltaSlip: Int,
        val spatiallySupported: Boolean = false,
    ) {
        val rankKey: Int get() = deltaSlip + deltaOmission * OMISSION_RANK_WEIGHT
    }

    internal fun packEffectiveTypoCandidatesForNative(
        str: CharSequence,
        allowOmissionCombo: Boolean,
        spatialPriors: List<SpatialCharPrior?>?,
        maxPenalty: Int = DEFAULT_MAX_TYPO_PENALTY,
    ): Triple<IntArray, CharArray, IntArray> {
        val len = str.length
        val maxSlipBase = maxOf(maxPenalty, DEFAULT_MAX_SLIP_PENALTY)
        val maxSlipSpatial = maxOf(maxSlipBase, DEFAULT_MAX_SLIP_PENALTY_SPATIAL)
        val perPos = arrayOfNulls<List<EffectiveTypoCandidate>>(len)
        val offsets = IntArray(len + 1)
        var total = 0
        for (i in 0 until len) {
            offsets[i] = total
            val cands = resolveEffectiveTypoCandidates(
                ch = str[i],
                allowOmissionCombo = allowOmissionCombo,
                spatialPrior = spatialPriors?.getOrNull(i),
                maxSlipPenalty = maxSlipSpatial,
            )
            perPos[i] = cands
            total += cands.size
        }
        offsets[len] = total
        val chars = CharArray(total)
        val packed = IntArray(total)
        var cursor = 0
        for (i in 0 until len) {
            val cands = perPos[i] ?: continue
            for (k in cands.indices) {
                val c = cands[k]
                chars[cursor] = c.ch
                packed[cursor] = (c.deltaOmission shl 16) or (c.deltaSlip shl 1) or (if (c.spatiallySupported) 1 else 0)
                cursor++
            }
        }
        return Triple(offsets, chars, packed)
    }

    private fun resolveEffectiveTypoCandidates(
        ch: Char,
        allowOmissionCombo: Boolean,
        spatialPrior: SpatialCharPrior?,
        maxSlipPenalty: Int,
    ): List<EffectiveTypoCandidate> {
        val base = getTypoCandidates(ch, allowOmissionCombo)
        val isUnvoicedSource = (ch == KanaFlickLayout.baseOf(ch))
        if (spatialPrior == null) {
            val out = ArrayList<EffectiveTypoCandidate>(base.size)
            for (cand in base) {
                val (dOm, dSlip) = when (cand.category) {
                    TypoCategory.Exact -> 0 to 0
                    TypoCategory.Omission -> 1 to 0
                    TypoCategory.TapKeyInFlick -> 0 to TypoCategory.TapKeyInFlick.penalty
                    TypoCategory.DistanceNear -> 0 to TypoCategory.DistanceNear.penalty
                    TypoCategory.TapKeyInFlickWithOmission -> if (isUnvoicedSource) {
                        1 to TypoCategory.TapKeyInFlick.penalty
                    } else {
                        // Stripping deliberate dakuten/handakuten stays on the slip axis to protect clean voiced words.
                        0 to TypoCategory.TapKeyInFlickWithOmission.penalty
                    }
                    TypoCategory.DistanceMiddle, TypoCategory.DistanceFar -> 0 to cand.penalty
                }
                if (dSlip <= maxSlipPenalty) {
                    out.add(EffectiveTypoCandidate(cand.ch, dOm, dSlip, spatiallySupported = false))
                }
            }
            out.sortWith(compareBy<EffectiveTypoCandidate> { it.rankKey }.thenBy { it.ch })
            return out
        }

        val bestByChar = LinkedHashMap<Char, EffectiveTypoCandidate>(base.size + 4)
        val committedProb = spatialPrior.committedProb.coerceAtLeast(0.05f)

        fun offer(cand: EffectiveTypoCandidate) {
            if (cand.deltaSlip > maxSlipPenalty) return
            val prev = bestByChar[cand.ch]
            if (prev == null || cand.rankKey < prev.rankKey) {
                bestByChar[cand.ch] = cand
            }
        }

        for (cand in base) {
            when (cand.category) {
                TypoCategory.Exact -> offer(EffectiveTypoCandidate(cand.ch, 0, 0, false))
                TypoCategory.Omission -> {
                    val altProb = spatialPrior.alternatives[cand.ch.toString()]
                    val supported = altProb != null && altProb >= SPATIAL_MIN_ALT_PROB
                    offer(EffectiveTypoCandidate(cand.ch, 1, 0, supported))
                }
                TypoCategory.TapKeyInFlick -> {
                    val altProb = spatialPrior.alternatives[cand.ch.toString()]
                    if (altProb != null && altProb >= SPATIAL_MIN_ALT_PROB) {
                        val discount = computeSpatialDiscount(altProb, committedProb)
                        val eff = (TypoCategory.TapKeyInFlick.penalty - discount).coerceAtLeast(35)
                        offer(EffectiveTypoCandidate(cand.ch, 0, eff, true))
                    } else if (spatialPrior.isCleanCenter) {
                        offer(EffectiveTypoCandidate(cand.ch, 0, TypoCategory.TapKeyInFlick.penalty + SPATIAL_CLEAN_CENTER_EXTRA_PENALTY, false))
                    } else {
                        offer(EffectiveTypoCandidate(cand.ch, 0, TypoCategory.TapKeyInFlick.penalty, false))
                    }
                }
                TypoCategory.DistanceNear -> {
                    val altProb = spatialPrior.alternatives[cand.ch.toString()]
                    if (altProb != null && altProb >= SPATIAL_MIN_ALT_PROB) {
                        val discount = computeSpatialDiscount(altProb, committedProb)
                        val eff = (TypoCategory.TapKeyInFlick.penalty - discount).coerceAtLeast(45)
                        offer(EffectiveTypoCandidate(cand.ch, 0, eff, true))
                    } else if (spatialPrior.isCleanCenter) {
                        offer(EffectiveTypoCandidate(cand.ch, 0, TypoCategory.DistanceNear.penalty + SPATIAL_CLEAN_CENTER_EXTRA_PENALTY, false))
                    } else {
                        offer(EffectiveTypoCandidate(cand.ch, 0, TypoCategory.DistanceNear.penalty, false))
                    }
                }
                TypoCategory.TapKeyInFlickWithOmission -> {
                    val directAltProb = spatialPrior.alternatives[cand.ch.toString()]
                    val baseAltProb = spatialPrior.alternatives[KanaFlickLayout.baseOf(cand.ch).toString()]
                    val altProb = maxOf(directAltProb ?: 0f, baseAltProb ?: 0f)
                    if (isUnvoicedSource) {
                        if (altProb >= SPATIAL_MIN_ALT_PROB) {
                            val discount = computeSpatialDiscount(altProb, committedProb)
                            val eff = (TypoCategory.TapKeyInFlick.penalty - discount).coerceAtLeast(45)
                            offer(EffectiveTypoCandidate(cand.ch, 1, eff, true))
                        } else if (spatialPrior.isCleanCenter) {
                            offer(EffectiveTypoCandidate(cand.ch, 1, TypoCategory.TapKeyInFlick.penalty + SPATIAL_CLEAN_CENTER_EXTRA_PENALTY, false))
                        } else {
                            offer(EffectiveTypoCandidate(cand.ch, 1, TypoCategory.TapKeyInFlick.penalty, false))
                        }
                    } else {
                        if (altProb >= SPATIAL_MIN_ALT_PROB) {
                            val discount = computeSpatialDiscount(altProb, committedProb)
                            val eff = (TypoCategory.TapKeyInFlickWithOmission.penalty - discount).coerceAtLeast(95)
                            offer(EffectiveTypoCandidate(cand.ch, 0, eff, true))
                        } else if (spatialPrior.isCleanCenter) {
                            offer(EffectiveTypoCandidate(cand.ch, 0, TypoCategory.TapKeyInFlickWithOmission.penalty + SPATIAL_CLEAN_CENTER_EXTRA_PENALTY, false))
                        } else {
                            offer(EffectiveTypoCandidate(cand.ch, 0, TypoCategory.TapKeyInFlickWithOmission.penalty, false))
                        }
                    }
                }
                TypoCategory.DistanceMiddle, TypoCategory.DistanceFar -> {
                    offer(EffectiveTypoCandidate(cand.ch, 0, cand.penalty, false))
                }
            }
        }

        // Also admit high-probability spatial alternatives not already covered (e.g. adjacent/border keys
        // or punctuation-to-kana border grazes like `。` -> `を`), plus their voiced/handakuten/small-kana
        // variants so border-crossed taps like `まねです` (な+right near た+right) recover `までです`.
        for ((altStr, altProb) in spatialPrior.alternatives) {
            if (altStr.length != 1 || altProb < SPATIAL_EXTRA_CANDIDATE_MIN_PROB) continue
            val altCh = altStr[0]
            if (KanaFlickLayout.isNonKanaSymbol(altCh)) continue
            val discount = computeSpatialDiscount(altProb, committedProb)
            val eff = (105 - discount).coerceIn(45, 95)
            offer(EffectiveTypoCandidate(altCh, 0, eff, true))
            if (allowOmissionCombo) {
                for (variant in spatialVoicedOrSmallVariants(altCh)) {
                    if (variant == ch) continue
                    offer(EffectiveTypoCandidate(variant, 1, eff, true))
                }
            }
        }

        val out = ArrayList<EffectiveTypoCandidate>(bestByChar.values)
        out.sortWith(compareBy<EffectiveTypoCandidate> { it.rankKey }.thenBy { it.ch })
        return out
    }

    private fun spatialVoicedOrSmallVariants(base: Char): List<Char> = when (base) {
        'か' -> listOf('が')
        'き' -> listOf('ぎ')
        'く' -> listOf('ぐ')
        'け' -> listOf('げ')
        'こ' -> listOf('ご')
        'さ' -> listOf('ざ')
        'し' -> listOf('じ')
        'す' -> listOf('ず')
        'せ' -> listOf('ぜ')
        'そ' -> listOf('ぞ')
        'た' -> listOf('だ')
        'ち' -> listOf('ぢ')
        'つ' -> listOf('っ', 'づ')
        'て' -> listOf('で')
        'と' -> listOf('ど')
        'は' -> listOf('ば', 'ぱ')
        'ひ' -> listOf('び', 'ぴ')
        'ふ' -> listOf('ぶ', 'ぷ')
        'へ' -> listOf('べ', 'ぺ')
        'ほ' -> listOf('ぼ', 'ぽ')
        'や' -> listOf('ゃ')
        'ゆ' -> listOf('ゅ')
        'よ' -> listOf('ょ')
        'あ' -> listOf('ぁ')
        'い' -> listOf('ぃ')
        'う' -> listOf('ぅ', 'ゔ')
        'え' -> listOf('ぇ')
        'お' -> listOf('ぉ')
        else -> emptyList()
    }

    private fun computeSpatialDiscount(altProb: Float, committedProb: Float): Int {
        val ratio = (altProb / committedProb).coerceIn(0f, 1.5f)
        return (ratio * 55f).toInt().coerceIn(20, 65)
    }

    private fun getTypoCandidates(ch: Char, allowOmissionCombo: Boolean = false): List<TypoCandidate> {
        val cache = if (allowOmissionCombo) typoCandidateWithOmissionCache else typoCandidateCache
        cache[ch]?.let { return it }

        val baseCh = KanaFlickLayout.baseOf(ch)
        val key = KanaFlickLayout.keyOf(baseCh) ?: return listOf(
            TypoCandidate(ch, TypoCategory.Exact)
        ).also { cache[ch] = it }

        val out = ArrayList<TypoCandidate>(20)

        // 1) Exact
        out.add(TypoCandidate(ch, TypoCategory.Exact))

        if (ch == baseCh) {
            // Unvoiced base character
            if (allowOmissionCombo) {
                for (om in KanaFlickLayout.omissionVariantsOf(ch)) {
                    out.add(TypoCandidate(om, TypoCategory.Omission))
                }
            }

            // 2) TapKeyInFlick: same key group, different flick direction.
            // `を` is a deliberate left-flick particle on KeyGroup.WA that almost exclusively
            // appears as the grammatical object particle in multi-morpheme phrases (`字を書く`,
            // `絵を書く`, `詩を書く`). Give non-spatial rewrites (`を->ん/わ/ー`) a DistanceNear
            // penalty so high-frequency single nouns (`人格`, `遠隔`, `進学`, `金額`) cannot
            // hijack clean `XをY` phrases, while keeping genuine `を->ん` typos (`にほをご`,
            // `おをがく`, `もをだい`, `でをわ`) and spatially-supported flick slips active.
            val sameKeyCategory = if (ch == 'を') {
                TypoCategory.DistanceNear
            } else {
                TypoCategory.TapKeyInFlick
            }
            for (dir in FlickDir.entries) {
                if (dir == key.dir) continue
                val v = KanaFlickLayout.charOf(key.group, dir) ?: continue
                if (KanaFlickLayout.isNonKanaSymbol(v)) continue
                out.add(TypoCandidate(v, sameKeyCategory))
                if (allowOmissionCombo) {
                    for (om in KanaFlickLayout.omissionVariantsOf(v)) {
                        out.add(TypoCandidate(om, TypoCategory.TapKeyInFlickWithOmission))
                    }
                }
            }

            // 3) DistanceNear only (manhattan == 1): avoids frontier explosion from distant keys
            for (g in KanaFlickLayout.allGroups()) {
                if (g == key.group) continue
                if (KanaFlickLayout.manhattan(key.group, g) != 1) continue
                val v = KanaFlickLayout.charOf(g, key.dir) ?: continue
                if (KanaFlickLayout.isNonKanaSymbol(v)) continue
                out.add(TypoCandidate(v, TypoCategory.DistanceNear))
            }
        } else if (KanaFlickLayout.isVoiced(ch)) {
            // Voiced character (e.g. び, ど, が): user deliberately pressed dakuten, so stripping
            // dakuten (`ぎ->き`, `ぞ->そ`) or flipping to handakuten (`ぶ->ぷ`) is much rarer than
            // omitting dakuten — give it a higher penalty to prevent clean-word hijacks.
            out.add(TypoCandidate(baseCh, TypoCategory.TapKeyInFlickWithOmission))
            KanaFlickLayout.handakutenOf(baseCh)?.let {
                out.add(TypoCandidate(it, TypoCategory.DistanceNear))
            }
            for (dir in FlickDir.entries) {
                if (dir == key.dir) continue
                val v = KanaFlickLayout.charOf(key.group, dir) ?: continue
                if (KanaFlickLayout.isNonKanaSymbol(v)) continue
                KanaFlickLayout.voicedOf(v)?.let {
                    out.add(TypoCandidate(it, TypoCategory.TapKeyInFlick))
                }
                if (allowOmissionCombo) {
                    out.add(TypoCandidate(v, TypoCategory.TapKeyInFlickWithOmission))
                }
            }
        } else if (KanaFlickLayout.isHandakuten(ch)) {
            // Handakuten (`ぱ..ぽ`) requires an explicit double dakuten tap; penalize stripping heavily.
            out.add(TypoCandidate(baseCh, TypoCategory.TapKeyInFlickWithOmission))
            KanaFlickLayout.voicedOf(baseCh)?.let {
                out.add(TypoCandidate(it, TypoCategory.DistanceNear))
            }
            for (dir in FlickDir.entries) {
                if (dir == key.dir) continue
                val v = KanaFlickLayout.charOf(key.group, dir) ?: continue
                if (KanaFlickLayout.isNonKanaSymbol(v)) continue
                KanaFlickLayout.handakutenOf(v)?.let {
                    out.add(TypoCandidate(it, TypoCategory.TapKeyInFlick))
                }
            }
        } else if (KanaFlickLayout.isSmallKana(ch)) {
            out.add(TypoCandidate(baseCh, TypoCategory.DistanceNear))
            for (dir in FlickDir.entries) {
                if (dir == key.dir) continue
                val v = KanaFlickLayout.charOf(key.group, dir) ?: continue
                if (KanaFlickLayout.isNonKanaSymbol(v)) continue
                KanaFlickLayout.smallKanaOf(v)?.let {
                    out.add(TypoCandidate(it, TypoCategory.TapKeyInFlick))
                }
            }
        }

        // Keep lowest-penalty entry per char, sorted by penalty ascending for early break
        return out
            .sortedWith(compareBy<TypoCandidate> { it.penalty }.thenBy { it.ch })
            .distinctBy { it.ch }
            .also { cache[ch] = it }
    }

    companion object {
        private const val ROOT_LUT_MIN = 0x3040
        private const val ROOT_LUT_MAX = 0x30FF
        private const val ROOT_LUT_SIZE = (ROOT_LUT_MAX - ROOT_LUT_MIN) + 1
        private const val PACKED_ARRAY_THRESHOLD = 500_000
        const val DEFAULT_MAX_TYPO_PENALTY: Int = 180
        const val DEFAULT_MAX_SLIP_PENALTY: Int = 180
        const val DEFAULT_MAX_SLIP_PENALTY_SPATIAL: Int = 200
        const val DEFAULT_MAX_TYPO_RESULTS_PER_DEPTH: Int = 16
        private const val MAX_TYPO_STATES_PER_DEPTH: Int = 64
        private const val OMISSION_RANK_WEIGHT: Int = 45
        private const val MAX_LEN2_SLIP_PENALTY: Int = 100
        private const val MAX_LEN2_OMISSION_SPATIAL_SLIP: Int = 45
        private const val MAX_LEN3_SLIP_PENALTY: Int = 140
        private const val MAX_LEN3_OM2_SLIP_PENALTY: Int = 100
        private const val MAX_LEN4_OMISSIONS: Int = 3
        private const val MAX_LONG_WORD_OMISSIONS: Int = 4
        private const val SPATIAL_MIN_ALT_PROB: Float = 0.08f
        private const val SPATIAL_EXTRA_CANDIDATE_MIN_PROB: Float = 0.12f
        private const val SPATIAL_CLEAN_CENTER_EXTRA_PENALTY: Int = 25
        private val SINGLE_CHAR_GRAMMAR_TARGETS = setOf(
            'て', 'で', 'に', 'を', 'は', 'が', 'も', 'の', 'と', 'る', 'く', 'い', 'う', 'た',
        )

        fun fromPacked(
            LBS: BitSet,
            labels: PackedCharArray,
            isLeaf: BitSet,
            termIds: PackedIntArray?,
            identityTermIdCount: Int = -1,
            sortedSiblings: Boolean = false,
        ): LOUDSWithTermId = LOUDSWithTermId().apply {
            this.LBS = LBS
            this.labels = charArrayOf()
            this.packedLabels = labels
            this.isLeaf = isLeaf
            this.termIds = arrayListOf()
            this.termIdsSaved = intArrayOf()
            this.packedTermIds = termIds
            this.identityTermIdCount = identityTermIdCount
            this.hasSortedSiblings = sortedSiblings
        }
    }
}
