package com.kazumaproject.markdownhelperkeyboard.converter.bitset

import java.nio.ByteBuffer
import java.util.BitSet
import kotlin.math.min

/**
 * Internal read-only zero-copy [BitSet] backed directly by an aligned [ByteBuffer] (either
 * Little-Endian KDS2/KDC1 or Big-Endian English `.compact`). Allocates 0 bytes in `BitSet`'s
 * internal `words` array.
 *
 * All standard read-only [BitSet] operations (`get`, range `get(from, to)`, `length`, `size`,
 * `cardinality`, `nextSetBit`, `nextClearBit`, `previousSetBit`, `previousClearBit`, `intersects`,
 * `toLongArray`, `toByteArray`, `stream`, `clone`, `toString`, `equals`, `hashCode`) are supported.
 * Note: JDK's `java.util.BitSet.equals(Object)` accesses its private `wordsInUse` field directly
 * on the receiver, so `heapBitSet == mappedBitSet` cannot delegate to [MappedBitSet.equals];
 * compare via `mappedBitSet == heapBitSet` or `toLongArray().contentEquals(...)`.
 */
internal class MappedBitSet(
    internal val wordsBuf: ByteBuffer,
    internal val wordCount: Int,
) : BitSet(0) {
    init {
        require(wordCount >= 0 && wordCount.toLong() * Long.SIZE_BYTES <= wordsBuf.capacity()) {
            "MappedBitSet wordCount out of bounds: $wordCount"
        }
    }

    override fun get(bitIndex: Int): Boolean {
        if (bitIndex < 0) throw IndexOutOfBoundsException("bitIndex < 0: $bitIndex")
        val wi = bitIndex ushr 6
        if (wi >= wordCount) return false
        return (wordsBuf.getLong(wi shl 3) and (1L shl (bitIndex and 63))) != 0L
    }

    override fun get(fromIndex: Int, toIndex: Int): BitSet {
        if (fromIndex < 0) throw IndexOutOfBoundsException("fromIndex < 0: $fromIndex")
        if (toIndex < 0) throw IndexOutOfBoundsException("toIndex < 0: $toIndex")
        if (fromIndex > toIndex) {
            throw IndexOutOfBoundsException("fromIndex: $fromIndex > toIndex: $toIndex")
        }
        val len = length()
        if (len <= fromIndex || fromIndex == toIndex) return BitSet(0)
        val clampedTo = min(toIndex, len)
        val targetBitCount = clampedTo - fromIndex
        val targetWords = LongArray((targetBitCount + 63) ushr 6)
        var sourceWordIndex = fromIndex ushr 6
        val bitOffset = fromIndex and 63
        val wordAligned = bitOffset == 0
        for (i in 0 until targetWords.size - 1) {
            targetWords[i] = if (wordAligned) {
                wordAt(sourceWordIndex)
            } else {
                (wordAt(sourceWordIndex) ushr bitOffset) or
                    (wordAt(sourceWordIndex + 1) shl (64 - bitOffset))
            }
            sourceWordIndex++
        }
        val lastWordMask = -1L ushr -clampedTo
        targetWords[targetWords.lastIndex] = if (((clampedTo - 1) and 63) < bitOffset) {
            (wordAt(sourceWordIndex) ushr bitOffset) or
                ((wordAt(sourceWordIndex + 1) and lastWordMask) shl (64 - bitOffset))
        } else {
            (wordAt(sourceWordIndex) and lastWordMask) ushr bitOffset
        }
        return BitSet.valueOf(targetWords)
    }

    private fun wordAt(wordIndex: Int): Long =
        if (wordIndex in 0 until wordCount) wordsBuf.getLong(wordIndex shl 3) else 0L

    override fun size(): Int = wordCount shl 6

    override fun length(): Int {
        for (i in wordCount - 1 downTo 0) {
            val w = wordsBuf.getLong(i shl 3)
            if (w != 0L) {
                return (i shl 6) + (Long.SIZE_BITS - java.lang.Long.numberOfLeadingZeros(w))
            }
        }
        return 0
    }

    override fun isEmpty(): Boolean = length() == 0

    override fun cardinality(): Int {
        var sum = 0
        for (i in 0 until wordCount) {
            sum += java.lang.Long.bitCount(wordsBuf.getLong(i shl 3))
        }
        return sum
    }

    override fun nextSetBit(fromIndex: Int): Int {
        if (fromIndex < 0) throw IndexOutOfBoundsException("fromIndex < 0: $fromIndex")
        var u = fromIndex ushr 6
        if (u >= wordCount) return -1
        var word = wordsBuf.getLong(u shl 3) and (-1L shl (fromIndex and 63))
        while (true) {
            if (word != 0L) return (u shl 6) + java.lang.Long.numberOfTrailingZeros(word)
            if (++u == wordCount) return -1
            word = wordsBuf.getLong(u shl 3)
        }
    }

    override fun nextClearBit(fromIndex: Int): Int {
        if (fromIndex < 0) throw IndexOutOfBoundsException("fromIndex < 0: $fromIndex")
        var u = fromIndex ushr 6
        if (u >= wordCount) return fromIndex
        var word = wordsBuf.getLong(u shl 3).inv() and (-1L shl (fromIndex and 63))
        while (true) {
            if (word != 0L) return (u shl 6) + java.lang.Long.numberOfTrailingZeros(word)
            if (++u == wordCount) return wordCount shl 6
            word = wordsBuf.getLong(u shl 3).inv()
        }
    }

    override fun previousSetBit(fromIndex: Int): Int {
        if (fromIndex < 0) {
            if (fromIndex == -1) return -1
            throw IndexOutOfBoundsException("fromIndex < -1: $fromIndex")
        }
        var u = fromIndex ushr 6
        if (u >= wordCount) return length() - 1
        var word = wordsBuf.getLong(u shl 3) and (-1L ushr -(fromIndex + 1))
        while (true) {
            if (word != 0L) return (u + 1) * Long.SIZE_BITS - 1 - java.lang.Long.numberOfLeadingZeros(word)
            if (u-- == 0) return -1
            word = wordsBuf.getLong(u shl 3)
        }
    }

    override fun previousClearBit(fromIndex: Int): Int {
        if (fromIndex < 0) {
            if (fromIndex == -1) return -1
            throw IndexOutOfBoundsException("fromIndex < -1: $fromIndex")
        }
        var u = fromIndex ushr 6
        if (u >= wordCount) return fromIndex
        var word = wordsBuf.getLong(u shl 3).inv() and (-1L ushr -(fromIndex + 1))
        while (true) {
            if (word != 0L) return (u + 1) * Long.SIZE_BITS - 1 - java.lang.Long.numberOfLeadingZeros(word)
            if (u-- == 0) return -1
            word = wordsBuf.getLong(u shl 3).inv()
        }
    }

    override fun intersects(set: BitSet): Boolean {
        if (set is MappedBitSet) {
            val limit = min(wordCount, set.wordCount)
            for (i in 0 until limit) {
                if ((wordsBuf.getLong(i shl 3) and set.wordsBuf.getLong(i shl 3)) != 0L) return true
            }
            return false
        }
        val other = set.toLongArray()
        val limit = min(wordCount, other.size)
        for (i in 0 until limit) {
            if ((wordsBuf.getLong(i shl 3) and other[i]) != 0L) return true
        }
        return false
    }

    override fun toLongArray(): LongArray {
        var used = wordCount
        while (used > 0 && wordsBuf.getLong((used - 1) shl 3) == 0L) used--
        val out = LongArray(used)
        for (i in 0 until used) out[i] = wordsBuf.getLong(i shl 3)
        return out
    }

    override fun toByteArray(): ByteArray = BitSet.valueOf(toLongArray()).toByteArray()

    override fun stream(): java.util.stream.IntStream = BitSet.valueOf(toLongArray()).stream()

    override fun clone(): Any = BitSet.valueOf(toLongArray())

    override fun toString(): String {
        val sb = StringBuilder()
        sb.append('{')
        var i = nextSetBit(0)
        if (i != -1) {
            sb.append(i)
            while (true) {
                if (++i < 0) break
                i = nextSetBit(i)
                if (i < 0) break
                val endOfRun = nextClearBit(i)
                do {
                    sb.append(", ").append(i)
                } while (++i != endOfRun)
            }
        }
        sb.append('}')
        return sb.toString()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BitSet) return false
        return toLongArray().contentEquals(other.toLongArray())
    }

    override fun hashCode(): Int {
        var h = 1234L
        val words = toLongArray()
        for (i in words.indices.reversed()) {
            h = h xor (words[i] * (i + 1))
        }
        return ((h shr 32) xor h).toInt()
    }
}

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
            totalOnes: Int,
        ): SuccinctBitVector = DenseBitVector(bitSet, Precomputed(bigBlockRanks, totalOnes))

        fun fromPrecomputed(
            bitSet: BitSet,
            bigBlockRanks: IntArray,
            @Suppress("UNUSED_PARAMETER") smallBlockRanks: ByteArray,
            totalOnes: Int,
        ): SuccinctBitVector = DenseBitVector(bitSet, Precomputed(bigBlockRanks, totalOnes))

        internal fun fromMapped(
            wordsBuf: ByteBuffer,
            wordCount: Int,
            bigBlockRanksBuf: ByteBuffer,
            bigBlockCount: Int,
            totalOnes: Int,
        ): SuccinctBitVector = MappedSuccinctBitVector(
            wordsBuf = wordsBuf,
            wordCount = wordCount,
            bigBlockRanksBuf = bigBlockRanksBuf,
            bigBlockCount = bigBlockCount,
            totalOnes = totalOnes,
        )
    }
}

/**
 * Zero-copy [SuccinctBitVector] reading 64-bit bitset words and 256-bit block checkpoints directly
 * from mmap-backed [ByteBuffer] slices with lazy select-sample acceleration.
 */
private class MappedSuccinctBitVector(
    private val wordsBuf: ByteBuffer,
    private val wordCount: Int,
    private val bigBlockRanksBuf: ByteBuffer,
    private val bigBlockCount: Int,
    private val totalOnes: Int,
) : SuccinctBitVector() {
    private val n: Int = wordCount shl 6

    @Volatile
    private var select1Samples: IntArray? = null

    @Volatile
    private var select0Samples: IntArray? = null

    init {
        val expectedBigBlocks = (n + 255) ushr 8
        require(bigBlockCount == expectedBigBlocks) {
            "Mapped succinct big-block rank size mismatch: $bigBlockCount != $expectedBigBlocks"
        }
        require(totalOnes in 0..n) {
            "Mapped succinct totalOnes out of bounds: $totalOnes / $n"
        }
    }

    override fun size(): Int = n

    override fun snapshotForNative(): NativeBitVectorSnapshot {
        val words = LongArray(wordCount) { i -> wordsBuf.getLong(i shl 3) }
        val bigRanks = IntArray(bigBlockCount) { i -> bigBlockRanksBuf.getInt(i shl 2) }
        return NativeBitVectorSnapshot(
            words = words,
            bitLen = n,
            bigBlockRanks = bigRanks,
            smallBlockRanks = EMPTY_BYTES,
            totalOnes = totalOnes,
        )
    }

    override fun nextZero(fromPos: Int): Int {
        val start = if (fromPos < 0) 0 else fromPos
        if (start >= n) return -1
        var w = start ushr 6
        val bit = start and 63
        if (w < wordCount) {
            val inv = wordsBuf.getLong(w shl 3).inv() ushr bit
            if (inv != 0L) {
                val pos = start + java.lang.Long.numberOfTrailingZeros(inv)
                return if (pos < n) pos else -1
            }
            w++
            while (w < wordCount) {
                val inv2 = wordsBuf.getLong(w shl 3).inv()
                if (inv2 != 0L) {
                    val pos = (w shl 6) + java.lang.Long.numberOfTrailingZeros(inv2)
                    return if (pos < n) pos else -1
                }
                w++
            }
        }
        return -1
    }

    override fun rank1(index: Int): Int {
        if (index < 0) return 0
        if (index >= n) return totalOnes

        val bigIndex = index ushr 8
        var rank = bigBlockRanksBuf.getInt(bigIndex shl 2)
        val baseWord = bigIndex shl 2
        val wordIdx = index ushr 6
        var w = baseWord
        while (w < wordIdx) {
            if (w >= wordCount) return rank
            rank += java.lang.Long.bitCount(wordsBuf.getLong(w shl 3))
            w++
        }
        if (wordIdx >= wordCount) return rank
        val mask = -1L ushr (63 - (index and 63))
        return rank + java.lang.Long.bitCount(wordsBuf.getLong(wordIdx shl 3) and mask)
    }

    override fun rank0(index: Int): Int {
        if (index < 0) return 0
        if (index >= n) return n - totalOnes
        return (index + 1) - rank1(index)
    }

    private fun getOrBuildSelect1Samples(): IntArray {
        select1Samples?.let { return it }
        val samples = if (bigBlockCount <= 0 || totalOnes <= 0) {
            IntArray(0)
        } else {
            val count = ((totalOnes - 1) ushr SELECT_SAMPLE_SHIFT) + 2
            val arr = IntArray(count) { bigBlockCount - 1 }
            var nextBucket = 0
            for (big in 0 until bigBlockCount) {
                val onesBefore = bigBlockRanksBuf.getInt(big shl 2)
                while (nextBucket < count - 1 && onesBefore >= (nextBucket shl SELECT_SAMPLE_SHIFT) + 1) {
                    arr[nextBucket] = if (big > 0) big - 1 else 0
                    nextBucket++
                }
            }
            arr
        }
        select1Samples = samples
        return samples
    }

    private fun getOrBuildSelect0Samples(): IntArray {
        select0Samples?.let { return it }
        val totalZeros = n - totalOnes
        val samples = if (bigBlockCount <= 0 || totalZeros <= 0) {
            IntArray(0)
        } else {
            val count = ((totalZeros - 1) ushr SELECT_SAMPLE_SHIFT) + 2
            val arr = IntArray(count) { bigBlockCount - 1 }
            var nextBucket = 0
            for (big in 0 until bigBlockCount) {
                val zerosBefore = (big shl 8) - bigBlockRanksBuf.getInt(big shl 2)
                while (nextBucket < count - 1 && zerosBefore >= (nextBucket shl SELECT_SAMPLE_SHIFT) + 1) {
                    arr[nextBucket] = if (big > 0) big - 1 else 0
                    nextBucket++
                }
            }
            arr
        }
        select0Samples = samples
        return samples
    }

    override fun select1(nodeId: Int): Int {
        if (nodeId < 1 || nodeId > totalOnes) return -1
        var lo = 0
        var hi = bigBlockCount - 1
        val samples = getOrBuildSelect1Samples()
        if (samples.isNotEmpty()) {
            val bucket = (nodeId - 1) ushr SELECT_SAMPLE_SHIFT
            if (bucket + 1 < samples.size) {
                lo = samples[bucket]
                hi = samples[bucket + 1]
            }
        }
        var bigBlock = lo
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (bigBlockRanksBuf.getInt(mid shl 2) < nodeId) {
                bigBlock = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        var remaining = nodeId - bigBlockRanksBuf.getInt(bigBlock shl 2)
        val baseWord = bigBlock shl 2
        for (k in 0 until 4) {
            val wi = baseWord + k
            if (wi >= wordCount) return -1
            val posBase = wi shl 6
            var w = wordsBuf.getLong(wi shl 3)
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

    override fun select0(nodeId: Int): Int {
        val totalZeros = n - totalOnes
        if (nodeId < 1 || nodeId > totalZeros) return -1
        var lo = 0
        var hi = bigBlockCount - 1
        val samples = getOrBuildSelect0Samples()
        if (samples.isNotEmpty()) {
            val bucket = (nodeId - 1) ushr SELECT_SAMPLE_SHIFT
            if (bucket + 1 < samples.size) {
                lo = samples[bucket]
                hi = samples[bucket + 1]
            }
        }
        var bigBlock = lo
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val zerosBefore = (mid shl 8) - bigBlockRanksBuf.getInt(mid shl 2)
            if (zerosBefore < nodeId) {
                bigBlock = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        var remaining = nodeId - ((bigBlock shl 8) - bigBlockRanksBuf.getInt(bigBlock shl 2))
        val baseWord = bigBlock shl 2
        for (k in 0 until 4) {
            val wi = baseWord + k
            if (wi >= wordCount) return -1
            val posBase = wi shl 6
            var zeros = wordsBuf.getLong(wi shl 3).inv()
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
        private val EMPTY_BYTES = ByteArray(0)
        private const val SELECT_SAMPLE_SHIFT = 9
    }
}

private data class Precomputed(
    val bigBlockRanks: IntArray,
    val totalOnes: Int,
)

private class DenseBitVector(
    bitSet: BitSet,
    precomputed: Precomputed?,
) : SuccinctBitVector() {
    // 定数: 大ブロックサイズ = 256ビット (64-bit word x 4)
    private val bigBlockSize = 256

    // 大ブロックごとに、そのブロック開始時点での累積 1 数を記録
    private val bigBlockRanks: IntArray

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
        if (precomputed != null) {
            require(precomputed.bigBlockRanks.size == numBigBlocks) {
                "Succinct big-block rank size mismatch"
            }
            require(precomputed.totalOnes == bitSet.cardinality()) {
                "Succinct total-one count mismatch"
            }
            bigBlockRanks = precomputed.bigBlockRanks
            totalOnes = precomputed.totalOnes
        } else {
            bigBlockRanks = IntArray(numBigBlocks)
            var rank = 0
            for (big in 0 until numBigBlocks) {
                bigBlockRanks[big] = rank
                val baseWord = big shl 2
                val endWord = minOf(baseWord + 4, wordCount)
                for (w in baseWord until endWord) {
                    rank += java.lang.Long.bitCount(words[w])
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
            smallBlockRanks = EMPTY_BYTES,
            totalOnes = totalOnes,
        )

    /**
     * rank1(index): 0〜index（index 含む）までの 1 の数を返す
     *
     * Computes within-block popcount directly from the 4 already-cached 64-bit words of the
     * 256-bit big block, eliminating the 8-bit smallBlockRanks table (~1.5 MiB saved + fewer cache misses).
     */
    override fun rank1(index: Int): Int {
        if (index < 0) return 0
        if (index >= n) return totalOnes

        val bigIndex = index ushr 8
        var rank = bigBlockRanks[bigIndex]
        val baseWord = bigIndex shl 2
        val wordIdx = index ushr 6
        var w = baseWord
        while (w < wordIdx) {
            if (w >= wordCount) return rank
            rank += java.lang.Long.bitCount(words[w])
            w++
        }
        if (wordIdx >= wordCount) return rank
        val mask = -1L ushr (63 - (index and 63))
        return rank + java.lang.Long.bitCount(words[wordIdx] and mask)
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
        private val EMPTY_BYTES = ByteArray(0)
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
