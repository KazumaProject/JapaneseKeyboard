package com.kazumaproject.markdownhelperkeyboard.converter.reverse

import com.kazumaproject.markdownhelperkeyboard.converter.bitset.MappedBitSet
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactDictionaryTriple
import com.kazumaproject.markdownhelperkeyboard.converter.compact.PackedIntArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.BitSet

/**
 * Zero-copy reverse surface->token index (`KDR1`) paired with [CompactDictionaryTriple] (`SYSTEM`).
 *
 * Maps a 1-based `tangoTrie` node rank (`rank1(tangoNodeIndex)`) to all `tokenIndex` positions
 * inside `SYSTEM.tokenArray` whose surface equals that `tangoTrie` node.
 */
class ReverseDictionaryIndex internal constructor(
    val systemDictHash: Long,
    val tangoNodeCount: Int,
    val uniqueSurfaceCount: Int,
    val postingCount: Int,
    private val hasReverseTokensBitSet: BitSet,
    private val hasReverseTokensIndex: SuccinctBitVector,
    private val postingGroupsIndex: SuccinctBitVector,
    private val postingTokenIndices: PackedIntArray,
) {
    fun hasEntriesForTangoRank(tangoRank: Int): Boolean =
        tangoRank in 1..tangoNodeCount && hasReverseTokensBitSet[tangoRank]

    fun forEachTokenIndex(
        tangoRank: Int,
        block: (tokenIndex: Int) -> Unit,
    ) {
        if (!hasEntriesForTangoRank(tangoRank)) return
        val reverseId = hasReverseTokensIndex.rank1(tangoRank)
        if (reverseId < 1 || reverseId > uniqueSurfaceCount) return
        val startSelect0 = postingGroupsIndex.select0(reverseId)
        if (startSelect0 < 0) return
        val startRank1 = (startSelect0 + 1) - reverseId
        val endSelect0 = postingGroupsIndex.nextZero(startSelect0 + 1)
        val endRank1 = if (endSelect0 < 0) {
            postingCount
        } else {
            minOf(postingCount, startRank1 + (endSelect0 - startSelect0 - 1))
        }
        for (i in startRank1 until endRank1) {
            block(postingTokenIndices[i])
        }
    }

    fun matchesSystem(systemDict: CompactDictionaryTriple): Boolean {
        val tokenArray = systemDict.tokenArray
        val tokenCount = tokenArray.tokenCountTotal()
        val actualTangoNodes = systemDict.tangoLbsIndex.rank1(systemDict.tangoLbsIndex.size() - 1)
        if (actualTangoNodes != tangoNodeCount) return false
        val expectedHash = computeFingerprintFromFields(
            tangoNodeCount = actualTangoNodes,
            termIdCount = systemDict.yomiTrie.termIdCountTotal(),
            tokenCount = tokenCount,
            postingCount = postingCount,
            uniqueSurfaceCount = uniqueSurfaceCount,
            firstNodeId = if (tokenCount > 0) tokenArray.tokenNodeIdAt(0) else 0,
            lastNodeId = if (tokenCount > 0) tokenArray.tokenNodeIdAt(tokenCount - 1) else 0,
        )
        return expectedHash == systemDictHash
    }

    companion object {
        const val ASSET_PATH = "system/system_reverse.kdr1"
        private const val FNV_OFFSET_BASIS = -3750763034362895579L // 0xCBF29CE484222325UL
        private const val FNV_PRIME = 1099511628211L // 0x100000001B3UL

        internal fun computeFingerprintFromFields(
            tangoNodeCount: Int,
            termIdCount: Int,
            tokenCount: Int,
            postingCount: Int,
            uniqueSurfaceCount: Int,
            firstNodeId: Int,
            lastNodeId: Int,
        ): Long {
            var hash = FNV_OFFSET_BASIS
            val fields = longArrayOf(
                tangoNodeCount.toLong(),
                termIdCount.toLong(),
                tokenCount.toLong(),
                postingCount.toLong(),
                uniqueSurfaceCount.toLong(),
                firstNodeId.toLong(),
                lastNodeId.toLong(),
            )
            for (v in fields) {
                hash = (hash xor v) * FNV_PRIME
            }
            return hash
        }
    }
}

object ReverseDictionaryIndexReader {
    private const val MAGIC_0 = 0x4B.toByte() // 'K'
    private const val MAGIC_1 = 0x44.toByte() // 'D'
    private const val MAGIC_2 = 0x52.toByte() // 'R'
    private const val MAGIC_3 = 0x31.toByte() // '1'
    private const val VERSION = 1

    fun read(source: ByteBuffer): ReverseDictionaryIndex {
        val buf = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        require(buf.remaining() >= 32) { "Truncated KDR1 header: ${buf.remaining()}" }
        require(
            buf.get() == MAGIC_0 &&
                buf.get() == MAGIC_1 &&
                buf.get() == MAGIC_2 &&
                buf.get() == MAGIC_3,
        ) { "Invalid KDR1 magic" }
        val version = buf.int
        require(version == VERSION) { "Unsupported KDR1 version: $version" }
        val hashLow = buf.int.toLong() and 0xFFFFFFFFL
        val hashHigh = buf.int.toLong() and 0xFFFFFFFFL
        val systemDictHash = hashLow or (hashHigh shl 32)
        val tangoNodeCount = buf.int
        val uniqueSurfaceCount = buf.int
        val postingCount = buf.int
        buf.int // reserved

        fun align8() {
            val rem = buf.position() and 7
            if (rem != 0) {
                val pad = 8 - rem
                require(buf.remaining() >= pad) { "Truncated KDR1 padding" }
                buf.position(buf.position() + pad)
            }
        }

        fun take(bytes: Int): ByteBuffer {
            require(bytes >= 0 && bytes <= buf.remaining()) { "Truncated KDR1 section: $bytes" }
            val start = buf.position()
            val slice = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            slice.position(start)
            slice.limit(start + bytes)
            buf.position(start + bytes)
            return slice.slice().order(ByteOrder.LITTLE_ENDIAN)
        }

        fun readSuccinctSection(): Pair<BitSet, SuccinctBitVector> {
            val wordCount = buf.int
            val totalOnes = buf.int
            val bigBlockCount = buf.int
            buf.int // pad4
            val wordsBuf = take(wordCount * Long.SIZE_BYTES)
            val bigBlockRanksBuf = take(bigBlockCount * Int.SIZE_BYTES)
            align8()
            val bitSet = MappedBitSet(wordsBuf, wordCount)
            val sbv = SuccinctBitVector.fromMapped(
                wordsBuf = wordsBuf,
                wordCount = wordCount,
                bigBlockRanksBuf = bigBlockRanksBuf,
                bigBlockCount = bigBlockCount,
                totalOnes = totalOnes,
            )
            return bitSet to sbv
        }

        fun readPackedIntSection(): PackedIntArray {
            val size = buf.int
            val minimum = buf.int
            val bitWidth = buf.int
            val wordCount = buf.int
            val wordsBuf = take(wordCount * Long.SIZE_BYTES)
            return PackedIntArray.fromMapped(size, minimum, bitWidth, wordsBuf, wordCount)
        }

        val (hasRevBitSet, hasRevIndex) = readSuccinctSection()
        val (_, postingGroupsIndex) = readSuccinctSection()
        val postingTokenIndices = readPackedIntSection()
        align8()

        return ReverseDictionaryIndex(
            systemDictHash = systemDictHash,
            tangoNodeCount = tangoNodeCount,
            uniqueSurfaceCount = uniqueSurfaceCount,
            postingCount = postingCount,
            hasReverseTokensBitSet = hasRevBitSet,
            hasReverseTokensIndex = hasRevIndex,
            postingGroupsIndex = postingGroupsIndex,
            postingTokenIndices = postingTokenIndices,
        )
    }
}
