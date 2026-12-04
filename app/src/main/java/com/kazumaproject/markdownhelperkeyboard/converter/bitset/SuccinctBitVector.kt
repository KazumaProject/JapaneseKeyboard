package com.kazumaproject.markdownhelperkeyboard.converter.bitset

import java.util.BitSet
import kotlin.math.min

abstract class SuccinctBitVector {
    internal class NativeBitVectorSnapshot(
        val words: LongArray,
        val bitLen: Int,
        val bigBlockRanks: IntArray,
        val smallBlockRanks: ByteArray,
        val totalOnes: Int,
    )

    internal open fun snapshotForNative(): NativeBitVectorSnapshot? = null

    abstract fun size(): Int
    abstract fun rank1(index: Int): Int
    abstract fun rank0(index: Int): Int
    abstract fun select1(nodeId: Int): Int
    abstract fun select0(nodeId: Int): Int

    companion object {
        operator fun invoke(bitSet: BitSet): SuccinctBitVector = DenseBitVector(bitSet, null)

        fun fromPrecomputed(
            bitSet: BitSet,
            bigBlockRanks: IntArray,
            smallBlockRanks: ByteArray,
            totalOnes: Int,
        ): SuccinctBitVector = DenseBitVector(bitSet, Precomputed(bigBlockRanks, smallBlockRanks, totalOnes))
    }
}

private data class Precomputed(
    val bigBlockRanks: IntArray,
    val smallBlockRanks: ByteArray,
    val totalOnes: Int,
)

private class DenseBitVector(
    private val bitSet: BitSet,
    precomputed: Precomputed?,
) : SuccinctBitVector() {
    // 定数: 大ブロックサイズ = 256ビット、 小ブロックサイズ = 8ビット
    private val bigBlockSize = 256
    private val smallBlockSize = 8
    private val numSmallBlocksPerBig = bigBlockSize / smallBlockSize

    // 大ブロックごとに、そのブロック開始時点での累積 1 数を記録
    private val bigBlockRanks: IntArray

    // 各大ブロック内を小ブロックに分割したときの、ブロック開始からの 1 数の差分
    // A 256-bit big block contains at most 248 preceding one-bits at an
    // 8-bit small-block boundary, so an unsigned byte is exact here.
    private val smallBlockRanks: ByteArray

    // BitSet 全体の 1 の総数
    private val totalOnes: Int

    private val n: Int = bitSet.size()
    // Word-aligned bit buffer for O(1) Long.bitCount / Long.numberOfTrailingZeros rank & select
    private val words: LongArray = bitSet.toLongArray()
    private val wordCount: Int = words.size


    init {
        val n = bitSet.size()
        val numBigBlocks = (n + bigBlockSize - 1) / bigBlockSize
        val numSmallBlocks = (n + smallBlockSize - 1) / smallBlockSize
        if (precomputed != null) {
            require(precomputed.bigBlockRanks.size == numBigBlocks) {
                "Succinct big-block rank size mismatch"
            }
            require(precomputed.smallBlockRanks.size == numSmallBlocks) {
                "Succinct small-block rank size mismatch"
            }
            require(precomputed.totalOnes == bitSet.cardinality()) {
                "Succinct total-one count mismatch"
            }
            bigBlockRanks = precomputed.bigBlockRanks
            smallBlockRanks = precomputed.smallBlockRanks
            totalOnes = precomputed.totalOnes
        } else {
            bigBlockRanks = IntArray(numBigBlocks)
            smallBlockRanks = ByteArray(numSmallBlocks)

            var rank = 0
            // 大ブロックごとに累積値を計算
            for (big in 0 until numBigBlocks) {
                val bigStart = big * bigBlockSize
                // この大ブロック開始時点での累積 1 数
                bigBlockRanks[big] = rank

                // 大ブロック内を小ブロック（8 ビット単位）に分割して計算
                for (small in 0 until numSmallBlocksPerBig) {
                    val globalSmallIndex = big * numSmallBlocksPerBig + small
                    // 範囲外にならないようにチェック
                    if (globalSmallIndex >= numSmallBlocks) break
                    // 小ブロック開始時の「大ブロック内での累積 1 数」
                    smallBlockRanks[globalSmallIndex] = (rank - bigBlockRanks[big]).toByte()
                    val smallStart = bigStart + small * smallBlockSize
                    // 小ブロック内の各ビットを走査して 1 をカウント
                    for (j in 0 until smallBlockSize) {
                        val pos = smallStart + j
                        if (pos >= n) break
                        if (bitSet.get(pos)) {
                            rank++
                        }
                    }
                }
            }
            totalOnes = rank
        }
    }

    override fun size(): Int = n

    override fun snapshotForNative(): NativeBitVectorSnapshot =
        NativeBitVectorSnapshot(
            words = words,
            bitLen = n,
            bigBlockRanks = bigBlockRanks,
            smallBlockRanks = smallBlockRanks,
            totalOnes = totalOnes,
        )

    /**
     * rank1(index): 0〜index（index 含む）までの 1 の数を返す
     */
    override fun rank1(index: Int): Int {
        if (index < 0) return 0
        if (index >= n) return totalOnes

        val bigIndex = index ushr 8
        val offsetInBig = index and 0xFF
        val smallIndex = offsetInBig ushr 3
        val offsetInSmall = offsetInBig and 7

        val rankBase =
            bigBlockRanks[bigIndex] +
                (smallBlockRanks[(bigIndex shl 5) + smallIndex].toInt() and 0xFF)
        val wordIdx = index ushr 6
        if (wordIdx >= wordCount) return rankBase
        val byteShift = (index and 0x38) // bit offset of the 8-bit small block within the 64-bit word
        val byteVal = (words[wordIdx] ushr byteShift).toInt() and ((1 shl (offsetInSmall + 1)) - 1)
        return rankBase + Integer.bitCount(byteVal)
    }

    /**
     * rank0(index): 0〜index（index 含む）までの 0 の数を返す
     * (index + 1) - rank1(index) で求められる
     */
    override fun rank0(index: Int): Int {
        if (index < 0) return 0
        if (index >= n) return n - totalOnes
        return (index + 1) - rank1(index)
    }

    /**
     * select1(nodeId): nodeId 番目の 1 のビットが現れる位置を返す（nodeId は 1 から始まる）
     */
    override fun select1(nodeId: Int): Int {
        if (nodeId < 1 || nodeId > totalOnes) return -1

        var lo = 0
        var hi = bigBlockRanks.size - 1
        var bigBlock = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (bigBlockRanks[mid] < nodeId) {
                bigBlock = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        val localTarget = nodeId - bigBlockRanks[bigBlock]

        // Binary search over up to 32 small blocks inside this 256-bit big block
        val baseSmallIndex = bigBlock shl 5
        val smallLimit = min(numSmallBlocksPerBig, smallBlockRanks.size - baseSmallIndex) - 1
        var sLo = 0
        var sHi = smallLimit
        var smallBlock = 0
        while (sLo <= sHi) {
            val sMid = (sLo + sHi) ushr 1
            if ((smallBlockRanks[baseSmallIndex + sMid].toInt() and 0xFF) < localTarget) {
                smallBlock = sMid
                sLo = sMid + 1
            } else {
                sHi = sMid - 1
            }
        }

        val globalSmallIndex = baseSmallIndex + smallBlock
        var remaining = localTarget - (smallBlockRanks[globalSmallIndex].toInt() and 0xFF)
        val smallBlockStart = (bigBlock shl 8) + (smallBlock shl 3)
        val wordIdx = smallBlockStart ushr 6
        if (wordIdx >= wordCount) return -1
        var byteBits = ((words[wordIdx] ushr (smallBlockStart and 0x38)).toInt()) and 0xFF
        while (byteBits != 0) {
            val lsb = Integer.numberOfTrailingZeros(byteBits)
            remaining--
            if (remaining == 0) {
                val pos = smallBlockStart + lsb
                return if (pos < n) pos else -1
            }
            byteBits = byteBits and (byteBits - 1)
        }
        return -1
    }

    /**
     * select0(nodeId): nodeId 番目の 0 のビットが現れる位置を返す（nodeId は 1 から始まる）
     */
    override fun select0(nodeId: Int): Int {
        val totalZeros = n - totalOnes
        if (nodeId < 1 || nodeId > totalZeros) return -1

        var lo = 0
        var hi = bigBlockRanks.size - 1
        var bigBlock = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val zerosBefore = (mid shl 8) - bigBlockRanks[mid]
            if (zerosBefore < nodeId) {
                bigBlock = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        val localTarget = nodeId - ((bigBlock shl 8) - bigBlockRanks[bigBlock])

        // Binary search over up to 32 small blocks inside this 256-bit big block
        val baseSmallIndex = bigBlock shl 5
        val smallLimit = min(numSmallBlocksPerBig, smallBlockRanks.size - baseSmallIndex) - 1
        var sLo = 0
        var sHi = smallLimit
        var smallBlock = 0
        while (sLo <= sHi) {
            val sMid = (sLo + sHi) ushr 1
            val zerosBeforeSmall = (sMid shl 3) - (smallBlockRanks[baseSmallIndex + sMid].toInt() and 0xFF)
            if (zerosBeforeSmall < localTarget) {
                smallBlock = sMid
                sLo = sMid + 1
            } else {
                sHi = sMid - 1
            }
        }
        val globalSmallIndex = baseSmallIndex + smallBlock
        val zerosBeforeSmall = (smallBlock shl 3) - (smallBlockRanks[globalSmallIndex].toInt() and 0xFF)
        var remaining = localTarget - zerosBeforeSmall

        val smallBlockStart = (bigBlock shl 8) + (smallBlock shl 3)
        val wordIdx = smallBlockStart ushr 6
        val word = if (wordIdx < wordCount) words[wordIdx] else 0L
        var zeroBits = (((word ushr (smallBlockStart and 0x38)).toInt()).inv()) and 0xFF
        while (zeroBits != 0) {
            val lsb = Integer.numberOfTrailingZeros(zeroBits)
            remaining--
            if (remaining == 0) {
                val pos = smallBlockStart + lsb
                return if (pos < n) pos else -1
            }
            zeroBits = zeroBits and (zeroBits - 1)
        }
        return -1
    }
}
