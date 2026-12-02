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
    )

    data class TypoSearchState(
        val nodeIndex: Int,
        val penaltyUsed: Int,
        val depth: Int,
        val yomi: String = "",
    )

    data class TypoSearchProgress(
        val results: List<TypoCorrectionResult>,
        val terminalStates: List<TypoSearchState>,
        val acceptedPenalties: Map<String, Int>,
    )

    val LBSTemp: MutableList<Boolean> = arrayListOf()
    var LBS: BitSet = BitSet()
    var labels: CharArray = charArrayOf()
    private var packedLabels: PackedCharArray? = null
    val labelsTemp: MutableList<Char> = arrayListOf()
    var termIds: MutableList<Int> = arrayListOf()
    var termIdsSaved: IntArray = intArrayOf()
    private var packedTermIds: PackedIntArray? = null
    var isLeaf: BitSet = BitSet()
    val isLeafTemp: MutableList<Boolean> = arrayListOf()
    private val typoCandidateCache = ConcurrentHashMap<Char, List<TypoCandidate>>(96)
    private val typoCandidateWithOmissionCache = ConcurrentHashMap<Char, List<TypoCandidate>>(96)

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
        get() = packedTermIds?.size ?: termIdsSaved.size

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

    private fun termIdAt(index: Int): Int = packedTermIds?.get(index) ?: termIdsSaved[index]

    private fun allTermIds(): IntArray = packedTermIds?.toIntArray() ?: termIdsSaved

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
        var childPos = firstChild(pos, succinctBitVector)
        while (childPos >= 0 && LBS[childPos]) {
            val labelIndex = succinctBitVector.rank1(childPos)
            if (labelIndex !in 0 until labelCount) return -1
            if (c == labelAt(labelIndex)) {
                return childPos
            }
            childPos++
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
        collectPredictiveMatches(node, reading, maxReadingLength, lbsIndex, leafIndex, block)
    }

    private fun collectPredictiveMatches(
        node: Int,
        reading: StringBuilder,
        maxReadingLength: Int,
        lbsIndex: SuccinctBitVector,
        leafIndex: SuccinctBitVector,
        block: (String, Int) -> Unit,
    ) {
        if (isLeaf[node]) block(reading.toString(), getTermId(node, leafIndex))
        if (reading.length >= maxReadingLength) return
        var child = firstChild(node, lbsIndex)
        while (child >= 0 && LBS[child]) {
            val index = lbsIndex.rank1(child)
            if (index >= labelCount) break
            reading.append(labelAt(index))
            collectPredictiveMatches(child, reading, maxReadingLength, lbsIndex, leafIndex, block)
            reading.deleteCharAt(reading.length - 1)
            child++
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
        states.forEach { state ->
            forEachCharVariation(char) { variant ->
                val child = traverse(state.nodeIndex, variant, succinctBitVector)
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
    ): TypoSearchProgress {
        if (startIndex !in str.indices) {
            return TypoSearchProgress(emptyList(), emptyList(), emptyMap())
        }

        // Use the exact same character-at-a-time transition as an incremental append.
        var progress = TypoSearchProgress(
            results = emptyList(),
            terminalStates = listOf(TypoSearchState(0, 0, 0, "")),
            acceptedPenalties = emptyMap(),
        )
        val acceptedResults = LinkedHashMap<String, Int>()
        val acceptedNodeIndices = HashMap<String, Int>()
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
                allowSingleCharGrammar = str.length >= 4,
            )
            progress.results.forEach { result ->
                val previousPenalty = acceptedResults[result.yomi]
                if (previousPenalty == null || result.penaltyUsed < previousPenalty) {
                    acceptedResults[result.yomi] = result.penaltyUsed
                    acceptedNodeIndices[result.yomi] = result.nodeIndex
                }
            }
            if (progress.terminalStates.isEmpty()) break
        }

        val results = acceptedResults.entries
            .sortedWith(
                compareBy<Map.Entry<String, Int>> { it.value }
                    .thenByDescending { it.key.length }
                    .thenBy { it.key }
            )
            .map {
                TypoCorrectionResult(
                    yomi = it.key,
                    penaltyUsed = it.value,
                    nodeIndex = checkNotNull(acceptedNodeIndices[it.key]),
                )
            }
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
            return TypoSearchProgress(emptyList(), emptyList(), previous.acceptedPenalties)
        }

        val effectiveCandidates = resolveEffectiveTypoCandidates(
            ch = char,
            allowOmissionCombo = allowOmissionCombo,
            spatialPrior = spatialPrior,
            maxPenalty = maxPenalty,
        )

        val nextByNode = HashMap<Int, TypoSearchState>(previous.terminalStates.size * 2)
        for (state in previous.terminalStates) {
            if (state.depth >= maxLen) continue
            val budget = maxPenalty - state.penaltyUsed
            for (i in effectiveCandidates.indices) {
                val cand = effectiveCandidates[i]
                if (cand.penalty > budget) break // sorted by penalty ascending
                val child = traverse(state.nodeIndex, cand.ch, succinctBitVector)
                if (child < 0) continue
                val nextPenalty = state.penaltyUsed + cand.penalty
                val existing = nextByNode[child]
                if (existing == null || nextPenalty < existing.penaltyUsed) {
                    nextByNode[child] = TypoSearchState(
                        nodeIndex = child,
                        penaltyUsed = nextPenalty,
                        depth = state.depth + 1,
                        yomi = state.yomi + cand.ch,
                    )
                }
            }
        }

        if (nextByNode.isEmpty()) {
            return TypoSearchProgress(emptyList(), emptyList(), previous.acceptedPenalties)
        }

        // Collect leaf hits for THIS depth without starving deeper words.
        val depthLeafStates = ArrayList<TypoSearchState>()
        for (state in nextByNode.values) {
            if (state.penaltyUsed <= 0 || !isLeaf[state.nodeIndex]) continue
            // Length-tiered penalty guard: prevents 1-char noise and 2-error short-word false positives,
            // while allowing 1-char high-frequency particles/endings inside multi-char sentences
            // (e.g. `はしつたいる` -> `はしっている`, `ふってろ` -> `ふってる`).
            val allowed = when (state.depth) {
                1 -> allowSingleCharGrammar &&
                    state.penaltyUsed <= TypoCategory.TapKeyInFlick.penalty &&
                    state.yomi.length == 1 &&
                    state.yomi[0] in SINGLE_CHAR_GRAMMAR_TARGETS
                2 -> state.penaltyUsed <= MAX_LEN2_TYPO_PENALTY
                3 -> state.penaltyUsed <= MAX_LEN3_TYPO_PENALTY
                else -> state.penaltyUsed <= maxPenalty
            }
            if (allowed) {
                depthLeafStates.add(state)
            }
        }

        val bestPenaltyByYomi = HashMap(previous.acceptedPenalties)
        val results = if (depthLeafStates.isEmpty()) {
            emptyList()
        } else {
            depthLeafStates.sortWith(compareBy<TypoSearchState> { it.penaltyUsed }.thenBy { it.yomi })
            val limit = minOf(depthLeafStates.size, maxResults)
            val out = ArrayList<TypoCorrectionResult>(limit)
            for (idx in 0 until limit) {
                val leaf = depthLeafStates[idx]
                val oldPenalty = bestPenaltyByYomi[leaf.yomi]
                if (oldPenalty == null || leaf.penaltyUsed < oldPenalty) {
                    bestPenaltyByYomi[leaf.yomi] = leaf.penaltyUsed
                    out.add(
                        TypoCorrectionResult(
                            yomi = leaf.yomi,
                            penaltyUsed = leaf.penaltyUsed,
                            nodeIndex = leaf.nodeIndex,
                        )
                    )
                }
            }
            out
        }

        // Bound frontier size per depth while always preserving exact (penalty=0) prefixes.
        val terminalStates: List<TypoSearchState> = if (nextByNode.size <= MAX_TYPO_STATES_PER_DEPTH) {
            ArrayList(nextByNode.values)
        } else {
            val allStates = ArrayList(nextByNode.values)
            allStates.sortWith(compareBy<TypoSearchState> { it.penaltyUsed }.thenBy { it.nodeIndex })
            allStates.subList(0, MAX_TYPO_STATES_PER_DEPTH).toList()
        }

        return TypoSearchProgress(results, terminalStates, bestPenaltyByYomi)
    }

    private data class EffectiveTypoCandidate(
        val ch: Char,
        val penalty: Int,
    )

    private fun resolveEffectiveTypoCandidates(
        ch: Char,
        allowOmissionCombo: Boolean,
        spatialPrior: SpatialCharPrior?,
        maxPenalty: Int,
    ): List<EffectiveTypoCandidate> {
        val base = getTypoCandidates(ch, allowOmissionCombo)
        if (spatialPrior == null) {
            val out = ArrayList<EffectiveTypoCandidate>(base.size)
            for (cand in base) {
                if (cand.penalty <= maxPenalty) {
                    out.add(EffectiveTypoCandidate(cand.ch, cand.penalty))
                }
            }
            return out
        }

        val bestPenaltyByChar = LinkedHashMap<Char, Int>(base.size + 4)
        val committedProb = spatialPrior.committedProb.coerceAtLeast(0.05f)

        for (cand in base) {
            val eff = when (cand.category) {
                TypoCategory.Exact -> 0
                TypoCategory.Omission -> {
                    val altProb = spatialPrior.alternatives[cand.ch.toString()]
                    if (altProb != null && altProb >= SPATIAL_MIN_ALT_PROB) {
                        val discount = computeSpatialDiscount(altProb, committedProb)
                        (cand.penalty - discount / 2).coerceAtLeast(30)
                    } else {
                        cand.penalty
                    }
                }
                TypoCategory.TapKeyInFlick -> {
                    val altProb = spatialPrior.alternatives[cand.ch.toString()]
                    if (altProb != null && altProb >= SPATIAL_MIN_ALT_PROB) {
                        val discount = computeSpatialDiscount(altProb, committedProb)
                        (cand.penalty - discount).coerceAtLeast(35)
                    } else if (spatialPrior.isCleanCenter) {
                        cand.penalty + SPATIAL_CLEAN_CENTER_EXTRA_PENALTY
                    } else {
                        cand.penalty
                    }
                }
                TypoCategory.DistanceNear -> {
                    val altProb = spatialPrior.alternatives[cand.ch.toString()]
                    if (altProb != null && altProb >= SPATIAL_MIN_ALT_PROB) {
                        // Physically confirmed adjacent-key boundary hit: treat as strong flick-level slip.
                        val discount = computeSpatialDiscount(altProb, committedProb)
                        (TypoCategory.TapKeyInFlick.penalty - discount).coerceAtLeast(45)
                    } else if (spatialPrior.isCleanCenter) {
                        cand.penalty + SPATIAL_CLEAN_CENTER_EXTRA_PENALTY
                    } else {
                        cand.penalty
                    }
                }
                TypoCategory.TapKeyInFlickWithOmission -> {
                    val directAltProb = spatialPrior.alternatives[cand.ch.toString()]
                    val baseAltProb = spatialPrior.alternatives[KanaFlickLayout.baseOf(cand.ch).toString()]
                    val altProb = maxOf(directAltProb ?: 0f, baseAltProb ?: 0f)
                    if (altProb >= SPATIAL_MIN_ALT_PROB) {
                        val discount = computeSpatialDiscount(altProb, committedProb)
                        (cand.penalty - discount).coerceAtLeast(95)
                    } else if (spatialPrior.isCleanCenter) {
                        cand.penalty + SPATIAL_CLEAN_CENTER_EXTRA_PENALTY
                    } else {
                        cand.penalty
                    }
                }
                TypoCategory.DistanceMiddle, TypoCategory.DistanceFar -> cand.penalty
            }
            if (eff <= maxPenalty) {
                val prev = bestPenaltyByChar[cand.ch]
                if (prev == null || eff < prev) {
                    bestPenaltyByChar[cand.ch] = eff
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
            if (eff <= maxPenalty) {
                val prev = bestPenaltyByChar[altCh]
                if (prev == null || eff < prev) {
                    bestPenaltyByChar[altCh] = eff
                }
            }
            if (allowOmissionCombo) {
                val variantEff = (eff + 22).coerceAtMost(maxPenalty)
                for (variant in spatialVoicedOrSmallVariants(altCh)) {
                    if (variant == ch) continue
                    val prevV = bestPenaltyByChar[variant]
                    if (prevV == null || variantEff < prevV) {
                        bestPenaltyByChar[variant] = variantEff
                    }
                }
            }
        }

        val out = ArrayList<EffectiveTypoCandidate>(bestPenaltyByChar.size)
        for ((c, p) in bestPenaltyByChar) {
            out.add(EffectiveTypoCandidate(c, p))
        }
        out.sortWith(compareBy<EffectiveTypoCandidate> { it.penalty }.thenBy { it.ch })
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

            // 2) TapKeyInFlick: same key group, different flick direction
            for (dir in FlickDir.entries) {
                if (dir == key.dir) continue
                val v = KanaFlickLayout.charOf(key.group, dir) ?: continue
                if (KanaFlickLayout.isNonKanaSymbol(v)) continue
                out.add(TypoCandidate(v, TypoCategory.TapKeyInFlick))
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
        private const val PACKED_ARRAY_THRESHOLD = 500_000
        const val DEFAULT_MAX_TYPO_PENALTY: Int = 165
        const val DEFAULT_MAX_TYPO_RESULTS_PER_DEPTH: Int = 16
        private const val MAX_TYPO_STATES_PER_DEPTH: Int = 48
        private const val MAX_LEN2_TYPO_PENALTY: Int = 125
        private const val MAX_LEN3_TYPO_PENALTY: Int = 165
        private const val SPATIAL_MIN_ALT_PROB: Float = 0.08f
        private const val SPATIAL_EXTRA_CANDIDATE_MIN_PROB: Float = 0.12f
        private const val SPATIAL_CLEAN_CENTER_EXTRA_PENALTY: Int = 25
        private val SINGLE_CHAR_GRAMMAR_TARGETS = setOf(
            'て', 'で', 'に', 'を', 'は', 'が', 'も', 'の', 'と', 'る', 'く', 'い', 'う',
        )

        fun fromPacked(
            LBS: BitSet,
            labels: PackedCharArray,
            isLeaf: BitSet,
            termIds: PackedIntArray,
        ): LOUDSWithTermId = LOUDSWithTermId().apply {
            this.LBS = LBS
            this.labels = charArrayOf()
            this.packedLabels = labels
            this.isLeaf = isLeaf
            this.termIds = arrayListOf()
            this.termIdsSaved = intArrayOf()
            this.packedTermIds = termIds
        }
    }
}
