package com.kazumaproject.Louds

import com.kazumaproject.bitset.rank0
import com.kazumaproject.bitset.rank0Common
import com.kazumaproject.bitset.rank0CommonShort
import com.kazumaproject.bitset.rank1
import com.kazumaproject.bitset.rank1Common
import com.kazumaproject.bitset.rank1CommonShort
import com.kazumaproject.bitset.select0
import com.kazumaproject.bitset.select1
import com.kazumaproject.bitset.select1Common
import com.kazumaproject.bitset.select1CommonShort
import com.kazumaproject.connection_id.deflate
import com.kazumaproject.connection_id.inflate
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.compact.PackedCharArray
import com.kazumaproject.toBitSet
import com.kazumaproject.toByteArrayFromListChar
import com.kazumaproject.toListChar
import java.io.IOException
import java.io.ObjectInput
import java.io.ObjectOutput
import com.kazumaproject.markdownhelperkeyboard.converter.louds.loudsChildPosition
import java.util.BitSet

class LOUDS {
    val LBSTemp: MutableList<Boolean> = arrayListOf()
    var LBS: BitSet = BitSet()
    var labels: CharArray = charArrayOf()
    private var packedLabels: PackedCharArray? = null
    internal val rawPackedLabels: PackedCharArray? get() = packedLabels
    val labelsTemp: MutableList<Char> = arrayListOf()
    var isLeaf: BitSet = BitSet()
    val isLeafTemp: MutableList<Boolean> = arrayListOf()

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
    ) {
        this.LBS = LBS
        installLabels(labels)
        this.isLeaf = isLeaf
    }

    private val labelCount: Int
        get() = packedLabels?.size ?: labels.size

    private fun labelAt(index: Int): Char = packedLabels?.get(index) ?: labels[index]

    private fun allLabels(): CharArray = packedLabels?.toCharArray() ?: labels

    private fun installLabels(values: CharArray) {
        if (values.size >= PACKED_LABEL_THRESHOLD) {
            packedLabels = PackedCharArray.from(values)
            labels = charArrayOf()
        } else {
            packedLabels = null
            labels = values
        }
    }

    private fun firstChild(pos: Int): Int {
        return loudsChildPosition(LBS, pos, LBS.select0(LBS.rank1(pos)))
    }

    private fun traverse(pos: Int, c: Char): Int {
        var childPos = firstChild(pos)
        if (childPos == -1) return -1
        while (LBS[childPos]) {
            if (c == labelAt(LBS.rank1(childPos))) {
                return childPos
            }
            childPos += 1
        }
        return -1
    }

    fun convertListToBitSet() {
        LBS = LBSTemp.toBitSet()
        LBSTemp.clear()
        isLeaf = isLeafTemp.toBitSet()
        isLeafTemp.clear()
        labels = labelsTemp.toCharArray()
    }

    fun commonPrefixSearch(str: String): MutableList<String> {
        val resultTemp: MutableList<Char> = mutableListOf()
        val result: MutableList<String> = mutableListOf()
        var n = 0
        str.forEachIndexed { _, c ->
            n = traverse(n, c)
            val index = LBS.rank1(n)
            if (n == -1) return@forEachIndexed
            if (index >= labelCount) return result
            resultTemp.add(labelAt(index))
            if (isLeaf[n]) {
                val tempStr = resultTemp.joinToString("")
                if (result.size >= 1) {
                    val resultStr = result[0] + tempStr
                    result.add(resultStr)
                } else {
                    result.add(tempStr)
                    resultTemp.clear()
                }
            }
        }
        return result
    }

    fun getAllLabels(): CharArray {
        return allLabels()
    }

    fun getLetter(
        nodeIndex: Int,
        rank0Array: IntArray,
        rank1Array: IntArray
    ): String {
        val result = StringBuilder()
        var currentNodeIndex = nodeIndex

        while (true) {
            val currentNodeId = LBS.rank1Common(currentNodeIndex, rank1Array)
            val currentChar = labelAt(currentNodeId)

            // Keep real spaces in words; skip LOUDS sentinels (node ids 0 and 1).
            if (currentNodeId > 1) {
                result.append(currentChar)
            }

            if (currentNodeId == 0) break

            currentNodeIndex =
                LBS.select1Common(LBS.rank0Common(currentNodeIndex, rank0Array), rank1Array)
        }
        return result.reverse().toString()
    }

    fun getLetter(
        nodeIndex: Int,
        succinctBitVector: SuccinctBitVector
    ): String {
        val result = StringBuilder()
        var currentNodeIndex = nodeIndex

        while (true) {
            val currentNodeId = succinctBitVector.rank1(currentNodeIndex)
            val currentChar = labelAt(currentNodeId)

            // Keep real spaces in words; skip LOUDS sentinels (node ids 0 and 1).
            if (currentNodeId > 1) {
                result.append(currentChar)
            }

            if (currentNodeId == 0) break
            val rank0 = succinctBitVector.rank0(currentNodeIndex)
            currentNodeIndex = succinctBitVector.select1(rank0)
        }
        return result.reverse().toString()
    }

    fun getLetterShortArray(
        nodeIndex: Int,
        rank0Array: ShortArray,
        rank1Array: ShortArray,
    ): String {
        val list = mutableListOf<Char>()
        val firstNodeId = LBS.rank1CommonShort(nodeIndex, rank1Array)
        if (firstNodeId > 1) {
            val firstChar = labelAt(firstNodeId.toInt())
            list.add(firstChar)
        }
        var parentNodeIndex = LBS.select1CommonShort(
            LBS.rank0CommonShort(nodeIndex.toShort(), rank0Array),
            rank1Array
        ).toInt()
        while (parentNodeIndex != 0) {
            val parentNodeId = LBS.rank1CommonShort(parentNodeIndex, rank1Array)
            if (parentNodeId > 1) {
                val pair = labelAt(parentNodeId.toInt())
                list.add(pair)
            }
            parentNodeIndex = LBS.select1CommonShort(
                LBS.rank0CommonShort(parentNodeIndex.toShort(), rank0Array),
                rank1Array
            ).toInt()
            if (parentNodeId == (0).toShort()) return ""
        }
        return list.toList().asReversed().joinToString("")
    }

    fun getLetterShortArray(
        nodeIndex: Int,
        succinctBitVector: SuccinctBitVector
    ): String {
        val list = mutableListOf<Char>()
        val firstNodeId = succinctBitVector.rank1(nodeIndex)
        if (firstNodeId > 1) {
            val firstChar = labelAt(firstNodeId)
            list.add(firstChar)
        }
        val rank0 = succinctBitVector.rank0(nodeIndex)
        var parentNodeIndex = succinctBitVector.select1(rank0)
        while (parentNodeIndex != 0) {
            val parentNodeId = succinctBitVector.rank1(parentNodeIndex)
            if (parentNodeId > 1) {
                val pair = labelAt(parentNodeId)
                list.add(pair)
            }
            val rank0InLoop = succinctBitVector.rank0(parentNodeIndex)
            parentNodeIndex = succinctBitVector.select1(rank0InLoop)
            if (parentNodeId == (0)) return ""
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

    fun getNodeIndex(s: String): Int {
        return search(2, s.toCharArray(), 0)
    }

    /**
     * Walks down the trie from root matching prefixes of `str[startOffset..]` using binary search
     * over sorted sibling labels (verified for bundled `tangoTrie`).
     * Invokes [onVisit] for each matched depth with `(endExclusive, nodeRank1)`.
     */
    fun commonPrefixSearchBinary(
        str: String,
        startOffset: Int,
        lbsIndex: SuccinctBitVector,
        maxLength: Int = str.length - startOffset,
        onVisit: (endExclusive: Int, nodeRank: Int) -> Unit,
    ) {
        if (startOffset < 0 || startOffset >= str.length || maxLength <= 0) return
        val limit = (startOffset + maxLength).coerceAtMost(str.length)
        val totalLabels = labelCount
        var nodeRank = 1 // root rank1(0) == 1
        for (i in startOffset until limit) {
            val targetChar = str[i]
            val zeroPos = lbsIndex.select0(nodeRank)
            if (zeroPos < 0) return
            val firstChildBit = zeroPos + 1
            if (firstChildBit >= lbsIndex.size() || !LBS[firstChildBit]) return
            val endBit = lbsIndex.nextZero(firstChildBit).let { if (it < 0) lbsIndex.size() else it }
            val childCount = endBit - firstChildBit
            if (childCount <= 0) return

            val firstChildRank = (firstChildBit + 1) - nodeRank
            var low = 0
            var high = childCount - 1
            var matchedRank = -1
            while (low <= high) {
                val mid = (low + high) ushr 1
                val midRank = firstChildRank + mid
                if (midRank >= totalLabels) {
                    high = mid - 1
                    continue
                }
                val midChar = labelAt(midRank)
                when {
                    midChar < targetChar -> low = mid + 1
                    midChar > targetChar -> high = mid - 1
                    else -> {
                        matchedRank = midRank
                        break
                    }
                }
            }
            if (matchedRank < 0) return
            nodeRank = matchedRank
            onVisit(i + 1, nodeRank)
        }
    }

    private fun search(index: Int, chars: CharArray, wordOffset: Int): Int {
        var index2 = index
        var wordOffset2 = wordOffset
        var charIndex = LBS.rank1(index2)
        while (LBS[index2]) {
            if (chars[wordOffset2] == labelAt(charIndex)) {
                if (isLeaf[index2] && wordOffset2 + 1 == chars.size) {
                    return index2
                } else if (wordOffset2 + 1 == chars.size) {
                    return index2
                }
                val child = firstChild(index2)
                if (child < 0) return -1
                return search(child, chars, ++wordOffset2)
            } else {
                index2++
            }
            charIndex++
        }
        return -1
    }


    fun writeExternal(out: ObjectOutput) {
        try {
            out.apply {
                writeInt(labelsTemp.toByteArrayFromListChar().size)
                writeObject(LBS)
                writeObject(labelsTemp.toByteArrayFromListChar().deflate())
                writeObject(isLeaf)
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
                flush()
                close()
            }
        } catch (e: IOException) {
            println(e.stackTraceToString())
        }
    }

    fun readExternal(objectInput: ObjectInput): LOUDS {
        objectInput.use {
            try {
                val labelSize = it.readInt()
                LBS = it.readObject() as BitSet
                labels =
                    (it.readObject() as ByteArray).inflate(labelSize).toListChar().toCharArray()
                isLeaf = it.readObject() as BitSet
            } catch (e: Exception) {
                println(e.stackTraceToString())
            }
        }
        return LOUDS(LBS, labels, isLeaf)
    }

    fun readExternalNotCompress(objectInput: ObjectInput): LOUDS {
        objectInput.apply {
            try {
                LBS = objectInput.readObject() as BitSet
                isLeaf = objectInput.readObject() as BitSet
                labels = (objectInput.readObject() as CharArray)
                close()
            } catch (e: Exception) {
                println(e.stackTraceToString())
            }
        }
        return LOUDS(LBS, labels, isLeaf)
    }

    companion object {
        private const val PACKED_LABEL_THRESHOLD = 500_000

        fun fromPacked(
            LBS: BitSet,
            labels: PackedCharArray,
            isLeaf: BitSet,
        ): LOUDS = LOUDS().apply {
            this.LBS = LBS
            this.labels = charArrayOf()
            this.packedLabels = labels
            this.isLeaf = isLeaf
        }
    }

}
