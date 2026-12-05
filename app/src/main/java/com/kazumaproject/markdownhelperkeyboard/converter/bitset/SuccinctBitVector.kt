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
    open fun nextZero(fromPos: Int): Int {
        val pos = if (fromPos < 0) 0 else fromPos
        if (pos >= size()) return -1
        val zerosBefore = if (pos == 0) 0 else rank0(pos - 1)
        return select0(zerosBefore + 1)
    }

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
    bitSet: BitSet,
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
    private val select1Samples: IntArray
    private val select0Samples: IntArray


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
        select1Samples = buildSelect1Samples(bigBlockRanks, totalOnes)
        select0Samples = buildSelect0Samples(bigBlockRanks, n - totalOnes)
    }

    override fun nextZero(fromPos: Int): Int {
        val start = if (fromPos < 0) 0 else fromPos
        if (start >= n) return -1
        var w = start ushr 6
        val bit = start and 63
        if (w < wordCount) {
            val inv = words[w].inv() ushr bit
            if (inv != 0L) {
                val pos = start + java.lang.Long.numberOfTrailingZeros(inv)
                return if (pos < n) pos else -1
            }
            w++
            while (w < wordCount) {
                val inv2 = words[w].inv()
                if (inv2 != 0L) {
                    val pos = (w shl 6) + java.lang.Long.numberOfTrailingZeros(inv2)
                    return if (pos < n) pos else -1
                }
                w++
            }
        }
        val tailStart = maxOf(start, wordCount shl 6)
        return if (tailStart < n) tailStart else -1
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
        if (select1Samples.isNotEmpty()) {
            val bucket = (nodeId - 1) ushr SELECT_SAMPLE_SHIFT
            if (bucket + 1 < select1Samples.size) {
                lo = select1Samples[bucket]
                hi = select1Samples[bucket + 1]
            }
        }
        var bigBlock = lo
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (bigBlockRanks[mid] < nodeId) {
                bigBlock = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        var remaining = nodeId - bigBlockRanks[bigBlock]
        val baseWord = bigBlock shl 2
        for (k in 0 until 4) {
            val wi = baseWord + k
            if (wi >= wordCount) return -1
            val posBase = wi shl 6
            val validBits = min(64, n - posBase)
            if (validBits <= 0) return -1
            var w = words[wi]
            if (validBits < 64) {
                w = w and ((1L shl validBits) - 1L)
            }
            val cnt = java.lang.Long.bitCount(w)
            if (remaining <= cnt) {
                while (w != 0L) {
                    val tz = java.lang.Long.numberOfTrailingZeros(w)
                    remaining--
                    if (remaining == 0) return posBase + tz
                    w = w and (w - 1L)
                }
                return -1
            }
            remaining -= cnt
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
        if (select0Samples.isNotEmpty()) {
            val bucket = (nodeId - 1) ushr SELECT_SAMPLE_SHIFT
            if (bucket + 1 < select0Samples.size) {
                lo = select0Samples[bucket]
                hi = select0Samples[bucket + 1]
            }
        }
        var bigBlock = lo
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
        var remaining = nodeId - ((bigBlock shl 8) - bigBlockRanks[bigBlock])
        val baseWord = bigBlock shl 2
        for (k in 0 until 4) {
            val wi = baseWord + k
            val posBase = wi shl 6
            val validBits = min(64, n - posBase)
            if (validBits <= 0) return -1
            val ones = if (wi < wordCount) words[wi] else 0L
            val mask = if (validBits < 64) ((1L shl validBits) - 1L) else -1L
            var zeros = ones.inv() and mask
            val cnt = java.lang.Long.bitCount(zeros)
            if (remaining <= cnt) {
                while (zeros != 0L) {
                    val tz = java.lang.Long.numberOfTrailingZeros(zeros)
                    remaining--
                    if (remaining == 0) return posBase + tz
                    zeros = zeros and (zeros - 1L)
                }
                return -1
            }
            remaining -= cnt
        }
        return -1
    }

    private companion object {
        private const val SELECT_SAMPLE_SHIFT = 9
        private const val SELECT_SAMPLE_STRIDE = 1 shl SELECT_SAMPLE_SHIFT

        private fun buildSelect1Samples(bigBlockRanks: IntArray, totalOnes: Int): IntArray {
            val numBig = bigBlockRanks.size
            if (numBig <= 0 || totalOnes <= 0) return IntArray(0)
            val count = ((totalOnes - 1) ushr SELECT_SAMPLE_SHIFT) + 2
            val samples = IntArray(count) { numBig - 1 }
            var nextBucket = 0
            for (big in 0 until numBig) {
                val onesBefore = bigBlockRanks[big]
                while (nextBucket < count - 1 && onesBefore >= (nextBucket shl SELECT_SAMPLE_SHIFT) + 1) {
                    samples[nextBucket] = if (big > 0) big - 1 else 0
                    nextBucket++
                }
            }
            return samples
        }

        private fun buildSelect0Samples(bigBlockRanks: IntArray, totalZeros: Int): IntArray {
            val numBig = bigBlockRanks.size
            if (numBig <= 0 || totalZeros <= 0) return IntArray(0)
            val count = ((totalZeros - 1) ushr SELECT_SAMPLE_SHIFT) + 2
            val samples = IntArray(count) { numBig - 1 }
            var nextBucket = 0
            for (big in 0 until numBig) {
                val zerosBefore = (big shl 8) - bigBlockRanks[big]
                while (nextBucket < count - 1 && zerosBefore >= (nextBucket shl SELECT_SAMPLE_SHIFT) + 1) {
                    samples[nextBucket] = if (big > 0) big - 1 else 0
                    nextBucket++
                }
            }
            return samples
        }
    }
}
