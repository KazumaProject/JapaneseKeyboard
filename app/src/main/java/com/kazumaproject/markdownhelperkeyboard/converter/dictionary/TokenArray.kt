package com.kazumaproject.dictionary

import com.kazumaproject.bitset.rank1Common
import com.kazumaproject.bitset.rank1CommonShort
import com.kazumaproject.bitset.select0Common
import com.kazumaproject.bitset.select0CommonShort
import com.kazumaproject.dictionary.models.Dictionary
import com.kazumaproject.dictionary.models.TokenEntry
import com.kazumaproject.toBitSet
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.compact.PackedIntArray
import java.io.ObjectOutput
import java.io.ObjectInput
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.nio.ByteBuffer
import java.text.Normalizer
import java.util.BitSet
import com.kazumaproject.Louds.LOUDS

class TokenArray {
    private var posTableIndexList: ShortArray = shortArrayOf()
    private var wordCostList: ShortArray = shortArrayOf()
    private var mappedPosTableIndices: ByteBuffer? = null
    private var mappedWordCosts: ByteBuffer? = null
    private var mappedTokenCount: Int = 0
    private var nodeIdList: IntArray = intArrayOf()
    private var packedNodeIds: PackedIntArray? = null
    internal val rawPosTableIndices: ShortArray
        get() = mappedPosTableIndices?.let { buf -> ShortArray(mappedTokenCount) { buf.getShort(it shl 1) } }
            ?: posTableIndexList
    internal val rawWordCosts: ShortArray
        get() = mappedWordCosts?.let { buf -> ShortArray(mappedTokenCount) { buf.getShort(it shl 1) } }
            ?: wordCostList
    internal val rawPackedNodeIds: PackedIntArray? get() = packedNodeIds
    internal val rawNodeIds: IntArray get() = nodeIdList
    private val tokenCount: Int
        get() = if (mappedPosTableIndices != null) mappedTokenCount else posTableIndexList.size

    fun tokenCountTotal(): Int = tokenCount

    fun tokenPosTableIndexAt(index: Int): Short = posTableIndexAt(index)

    fun tokenWordCostAt(index: Int): Short = wordCostAt(index)

    fun tokenNodeIdAt(index: Int): Int = nodeIdAt(index)

    private fun posTableIndexAt(index: Int): Short =
        mappedPosTableIndices?.getShort(index shl 1) ?: posTableIndexList[index]

    private fun wordCostAt(index: Int): Short =
        mappedWordCosts?.getShort(index shl 1) ?: wordCostList[index]
    private val posTableIndexListTemp: MutableList<Short> = arrayListOf()
    private val wordCostListTemp: MutableList<Short> = arrayListOf()
    private val nodeIdListTemp: MutableList<Int> = arrayListOf()
    private var bitListTemp: MutableList<Boolean> = arrayListOf()
    var bitvector: BitSet = BitSet()
    var leftIds: ShortArray = shortArrayOf()
        private set
    var rightIds: ShortArray = shortArrayOf()
        private set

    fun getNodeIds(): IntArray {
        return packedNodeIds?.toIntArray() ?: nodeIdList
    }

    fun getPosTableIndices(): ShortArray =
        mappedPosTableIndices?.let { buf -> ShortArray(mappedTokenCount) { buf.getShort(it shl 1) } }
            ?: posTableIndexList.copyOf()

    fun getWordCosts(): ShortArray =
        mappedWordCosts?.let { buf -> ShortArray(mappedTokenCount) { buf.getShort(it shl 1) } }
            ?: wordCostList.copyOf()

    private fun nodeIdAt(index: Int): Int = packedNodeIds?.get(index) ?: nodeIdList[index]

    fun maxPosTableIndex(): Int {
        val count = tokenCount
        if (count == 0) return -1
        var maxVal = posTableIndexAt(0).toInt()
        for (i in 1 until count) {
            val v = posTableIndexAt(i).toInt()
            if (v > maxVal) maxVal = v
        }
        return maxVal
    }

    fun minPosTableIndex(): Int {
        val count = tokenCount
        if (count == 0) return 0
        var minVal = posTableIndexAt(0).toInt()
        for (i in 1 until count) {
            val v = posTableIndexAt(i).toInt()
            if (v < minVal) minVal = v
        }
        return minVal
    }

    fun getListDictionaryByYomiTermId(
        nodeId: Int,
        rank0ArrayTokenArrayBitvector: IntArray,
        rank1ArrayTokenArrayBitvector: IntArray
    ): List<TokenEntry> {
        val startSelect0 = bitvector.select0Common(nodeId, rank0ArrayTokenArrayBitvector)
        if (startSelect0 < 0) return emptyList()
        val endSelect0 = bitvector.select0Common(nodeId + 1, rank0ArrayTokenArrayBitvector)
        val startRank = bitvector.rank1Common(startSelect0, rank1ArrayTokenArrayBitvector)
        // A serialized BitSet can end exactly on a word boundary without a
        // padding zero. In that case the final token group ends at the array end.
        val endRank = if (endSelect0 < 0) tokenCount else
            bitvector.rank1Common(endSelect0, rank1ArrayTokenArrayBitvector)

        val tempList2 = mutableListOf<TokenEntry>().apply {
            for (i in startRank until endRank) {
                add(
                    TokenEntry(
                        posTableIndex = posTableIndexAt(i),
                        wordCost = wordCostAt(i),
                        nodeId = nodeIdAt(i)
                    )
                )
            }
        }
        return tempList2
    }

    private inline fun withTokenRange(
        nodeId: Int,
        succinctBitVector: SuccinctBitVector,
        block: (startRank: Int, endRank: Int) -> Unit,
    ) {
        if (nodeId < 1) return
        val startSelect0 = succinctBitVector.select0(nodeId)
        if (startSelect0 < 0) return
        val startRank1 = (startSelect0 + 1) - nodeId
        val endSelect0 = succinctBitVector.nextZero(startSelect0 + 1)
        val count = tokenCount
        val endRank1 = if (endSelect0 < 0) {
            count
        } else {
            minOf(count, startRank1 + (endSelect0 - startSelect0 - 1))
        }
        if (startRank1 < endRank1) {
            block(startRank1, endRank1)
        }
    }

    fun getListDictionaryByYomiTermId(
        nodeId: Int,
        succinctBitVector: SuccinctBitVector
    ): List<TokenEntry> {
        var result: List<TokenEntry> = emptyList()
        withTokenRange(nodeId, succinctBitVector) { startRank1, endRank1 ->
            val tempList2 = ArrayList<TokenEntry>(endRank1 - startRank1)
            for (i in startRank1 until endRank1) {
                tempList2.add(
                    TokenEntry(
                        posTableIndex = posTableIndexAt(i),
                        wordCost = wordCostAt(i),
                        nodeId = nodeIdAt(i)
                    )
                )
            }
            result = tempList2
        }
        return result
    }

    fun forEachDictionaryByYomiTermId(
        nodeId: Int,
        succinctBitVector: SuccinctBitVector,
        block: (posTableIndex: Short, wordCost: Short, nodeId: Int) -> Unit,
    ) {
        withTokenRange(nodeId, succinctBitVector) { startRank1, endRank1 ->
            for (i in startRank1 until endRank1) {
                block(posTableIndexAt(i), wordCostAt(i), nodeIdAt(i))
            }
        }
    }

    /**
     * Visits at most [scratchIndices].size tokens in stable ascending word-cost order without
     * materialising and sorting every token for the reading. [scratchIndices] belongs to the
     * caller so repeated typo-frontier hits do not allocate a temporary list per result.
     */
    fun forEachLowestCostDictionaryByYomiTermId(
        nodeId: Int,
        succinctBitVector: SuccinctBitVector,
        scratchIndices: IntArray,
        block: (posTableIndex: Short, wordCost: Short, nodeId: Int) -> Unit,
    ) {
        if (scratchIndices.isEmpty()) return
        withTokenRange(nodeId, succinctBitVector) { startRank1, endRank1 ->
            var selectedCount = 0
            for (tokenIndex in startRank1 until endRank1) {
                val candidateCost = wordCostAt(tokenIndex)
                var insertionIndex = selectedCount
                while (
                    insertionIndex > 0 &&
                    candidateCost < wordCostAt(scratchIndices[insertionIndex - 1])
                ) {
                    insertionIndex--
                }
                if (insertionIndex >= scratchIndices.size) continue
                val newCount = (selectedCount + 1).coerceAtMost(scratchIndices.size)
                var shiftIndex = newCount - 1
                while (shiftIndex > insertionIndex) {
                    scratchIndices[shiftIndex] = scratchIndices[shiftIndex - 1]
                    shiftIndex--
                }
                scratchIndices[insertionIndex] = tokenIndex
                selectedCount = newCount
            }
            for (index in 0 until selectedCount) {
                val tokenIndex = scratchIndices[index]
                block(
                    posTableIndexAt(tokenIndex),
                    wordCostAt(tokenIndex),
                    nodeIdAt(tokenIndex),
                )
            }
        }
    }

    fun getListDictionaryByYomiTermIdShortArray(
        nodeId: Short,
        rank0ArrayTokenArrayBitvector: ShortArray,
        rank1ArrayTokenArrayBitvector: ShortArray,
    ): List<TokenEntry> {
        val startSelect0 = bitvector.select0CommonShort(nodeId, rank0ArrayTokenArrayBitvector).toInt()
        if (startSelect0 < 0) return emptyList()
        val endSelect0 = bitvector.select0CommonShort((nodeId + 1).toShort(), rank0ArrayTokenArrayBitvector).toInt()
        val b = bitvector.rank1CommonShort(startSelect0, rank1ArrayTokenArrayBitvector).toInt()
        val c = if (endSelect0 < 0) tokenCount else
            bitvector.rank1CommonShort(endSelect0, rank1ArrayTokenArrayBitvector).toInt()
        val tempList2 = mutableListOf<TokenEntry>()
        for (i in b until c) {
            tempList2.add(
                TokenEntry(
                    posTableIndex = posTableIndexAt(i),
                    wordCost = wordCostAt(i),
                    nodeId = nodeIdAt(i),
                )
            )
        }
        return tempList2
    }

    fun getListDictionaryByYomiTermIdShortArray(
        nodeId: Short,
        succinctBitVector: SuccinctBitVector
    ): List<TokenEntry> = getListDictionaryByYomiTermId(nodeId.toInt(), succinctBitVector)

    fun forEachDictionaryByYomiTermIdShortArray(
        nodeId: Short,
        succinctBitVector: SuccinctBitVector,
        block: (posTableIndex: Short, wordCost: Short, nodeId: Int) -> Unit,
    ) {
        forEachDictionaryByYomiTermId(nodeId.toInt(), succinctBitVector, block)
    }

    fun readExternal(
        objectInput: ObjectInput,
    ): TokenArray {
        objectInput.apply {
            try {
                posTableIndexList = readObject() as ShortArray
                wordCostList = readObject() as ShortArray
                val loadedNodeIds = readObject() as IntArray
                if (loadedNodeIds.size >= PACKED_NODE_ID_THRESHOLD) {
                    packedNodeIds = PackedIntArray.from(loadedNodeIds)
                    nodeIdList = intArrayOf()
                } else {
                    packedNodeIds = null
                    nodeIdList = loadedNodeIds
                }
                bitvector = readObject() as BitSet
                close()
            } catch (e: Exception) {
                println(e.stackTraceToString())
            }
        }
        return TokenArray()
    }

    fun buildTokenArray(
        dictionaries: Map<String, List<Dictionary>>,
        tangoTrie: LOUDS,
        out: ObjectOutput,
        posIndexMap: Map<Pair<Short, Short>, Int>,
    ) {
        val posTableIndices = mutableListOf<Short>()
        val wordCosts = mutableListOf<Short>()
        val nodeIds = mutableListOf<Int>()
        val bits = mutableListOf<Boolean>()

        dictionaries.forEach { (yomi, dictionaryList) ->
            bits.add(false)
            dictionaryList.forEach { dictionary ->
                bits.add(true)
                val posIndex = posIndexMap.getValue(dictionary.leftId to dictionary.rightId)
                posTableIndices.add(posIndex.toShort())
                wordCosts.add(dictionary.cost)
                nodeIds.add(getNodeIdForDictionary(dictionary, tangoTrie, yomi))
            }
        }

        posTableIndexList = posTableIndices.toShortArray()
        wordCostList = wordCosts.toShortArray()
        nodeIdList = nodeIds.toIntArray()
        packedNodeIds = null
        bitvector = bits.toBitSet()
        writeExternalNotCompress(out)
    }

    private fun getNodeIdForDictionary(
        dictionary: Dictionary,
        tangoTrie: LOUDS,
        yomi: String,
    ): Int {
        val tango = dictionary.tango
        return when {
            yomi == tango -> -2
            tango.isHiraganaOnly() -> -2
            tango.isKatakanaOnly() -> -1
            else -> tangoTrie.getNodeIndex(Normalizer.normalize(tango, Normalizer.Form.NFC))
        }
    }

    fun writeExternalNotCompress(out: ObjectOutput) {
        out.apply {
            writeObject(posTableIndexList)
            writeObject(wordCostList)
            writeObject(packedNodeIds?.toIntArray() ?: nodeIdList)
            writeObject(bitvector)
            flush()
            close()
        }
    }

    /**
     *
     * @param fileList dictionary00 ~ dictionary09
     *
     **/
    fun buildPOSTable(
        fileList: List<String>,
        objectOutputStream: ObjectOutputStream
    ) {
        val tempMap: MutableMap<Pair<Short, Short>, Int> = mutableMapOf()
        fileList.forEach {
            val line = this::class.java.getResourceAsStream(it)
                ?.bufferedReader()
                ?.readLines()
            line?.forEach { str ->
                str.apply {
                    val leftId = split("\\t".toRegex())[1]
                    val rightId = split("\\t".toRegex())[2]
                    if (tempMap[Pair(leftId.toShort(), rightId.toShort())] == null) {
                        tempMap[Pair(leftId.toShort(), rightId.toShort())] = 0
                    } else {
                        tempMap[Pair(leftId.toShort(), rightId.toShort())] =
                            (tempMap[Pair(leftId.toShort(), rightId.toShort())]!!) + 1
                    }
                }
            }
        }

        val result = tempMap.toList().sortedByDescending { (_, value) -> value }.toMap()
        val objectToWrite = result.keys.toList()
        try {
            objectOutputStream.apply {
                writeObject(objectToWrite)
                flush()
                close()
            }
        } catch (e: Exception) {
            println(e.stackTraceToString())
        }
    }

    /**
     *
     * @param fileList dictionary00 ~ dictionary09
     *
     **/
    fun buildPOSTableWithIndex(
        fileList: List<String>,
        objectOutputStream: ObjectOutputStream
    ) {
        val tempMap: MutableMap<Pair<Short, Short>, Int> = mutableMapOf()
        fileList.forEach {
            val line = this::class.java.getResourceAsStream(it)
                ?.bufferedReader()
                ?.readLines()
            line?.forEach { str ->
                str.apply {
                    val leftId = split("\\t".toRegex())[1]
                    val rightId = split("\\t".toRegex())[2]
                    if (tempMap[Pair(leftId.toShort(), rightId.toShort())] == null) {
                        tempMap[Pair(leftId.toShort(), rightId.toShort())] = 0
                    } else {
                        tempMap[Pair(leftId.toShort(), rightId.toShort())] =
                            (tempMap[Pair(leftId.toShort(), rightId.toShort())]!!) + 1
                    }
                }
            }
        }

        val result = tempMap.toList().sortedByDescending { (_, value) -> value }.toMap()
        val mapToSave = result.keys.toList().mapIndexed { index, pair -> pair to index }.toMap()
        try {
            objectOutputStream.apply {
                writeObject(mapToSave)
                flush()
                close()
            }
        } catch (e: Exception) {
            println(e.stackTraceToString())
        }
    }

    fun readPOSTable(
        objectInputStream: ObjectInputStream
    ) {
        objectInputStream.apply {
            setPOSTable(
                leftIds = readObject() as ShortArray,
                rightIds = readObject() as ShortArray,
            )
        }
    }

    fun setPOSTable(leftIds: ShortArray, rightIds: ShortArray) {
        this.leftIds = leftIds
        this.rightIds = rightIds
    }

    fun readPOSTableWithIndex(
        objectInputStream: ObjectInputStream
    ): Map<Pair<Short, Short>, Int> {
        var a: Map<Pair<Short, Short>, Int>
        objectInputStream.apply {
            a = (readObject() as Map<Pair<Short, Short>, Int>)
        }
        return a
    }

    private fun String.isHiraganaOnly(): Boolean {
        return isNotEmpty() && all { it in 'ぁ'..'ゖ' || it == 'ー' }
    }

    private fun String.isKatakanaOnly(): Boolean {
        return isNotEmpty() && all { it in 'ァ'..'ヶ' || it == 'ー' }
    }

    companion object {
        private const val PACKED_NODE_ID_THRESHOLD = 500_000

        fun fromPacked(
            posTableIndices: ShortArray,
            wordCosts: ShortArray,
            nodeIds: PackedIntArray,
            bitvector: BitSet,
            leftIds: ShortArray,
            rightIds: ShortArray,
        ): TokenArray {
            require(posTableIndices.size == wordCosts.size) {
                "Token POS/cost size mismatch: ${posTableIndices.size} != ${wordCosts.size}"
            }
            require(posTableIndices.size == nodeIds.size) {
                "Token/node size mismatch: ${posTableIndices.size} != ${nodeIds.size}"
            }
            return TokenArray().apply {
                posTableIndexList = posTableIndices
                wordCostList = wordCosts
                nodeIdList = intArrayOf()
                packedNodeIds = nodeIds
                this.bitvector = bitvector
                this.leftIds = leftIds
                this.rightIds = rightIds
            }
        }

        internal fun fromMapped(
            posTableIndicesBuf: ByteBuffer,
            wordCostsBuf: ByteBuffer,
            tokenCount: Int,
            nodeIds: PackedIntArray,
            bitvector: BitSet,
            leftIds: ShortArray,
            rightIds: ShortArray,
        ): TokenArray {
            require(tokenCount == nodeIds.size) {
                "Token/node size mismatch: $tokenCount != ${nodeIds.size}"
            }
            return TokenArray().apply {
                posTableIndexList = shortArrayOf()
                wordCostList = shortArrayOf()
                mappedPosTableIndices = posTableIndicesBuf
                mappedWordCosts = wordCostsBuf
                mappedTokenCount = tokenCount
                nodeIdList = intArrayOf()
                packedNodeIds = nodeIds
                this.bitvector = bitvector
                this.leftIds = leftIds
                this.rightIds = rightIds
            }
        }
    }

}
