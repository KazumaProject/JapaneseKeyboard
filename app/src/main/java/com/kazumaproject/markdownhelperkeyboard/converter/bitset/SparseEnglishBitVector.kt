package com.kazumaproject.markdownhelperkeyboard.converter.bitset

import java.nio.LongBuffer

/** KEI2 stores a rank checkpoint every four 64-bit words. The words live in the mapped trie. */
internal class SparseEnglishBitVector(
    private val words: LongBuffer,
    private val checkpoints: IntArray,
    private val ones: Int,
) : SuccinctBitVector() {
    private val length = words.limit() * Long.SIZE_BITS

    init {
        require(checkpoints.size == (words.limit() + 3) / 4)
        require(ones in 0..length)
    }

    override fun size() = length

    override fun rank1(index: Int): Int {
        if (index < 0) return 0
        if (index >= length) return ones
        val word = index ushr 6
        var rank = checkpoints[word ushr 2]
        for (i in (word and -4) until word) rank += words[i].countOneBits()
        val mask = -1L ushr (63 - (index and 63))
        return rank + (words[word] and mask).countOneBits()
    }

    override fun rank0(index: Int): Int = when {
        index < 0 -> 0
        index >= length -> length - ones
        else -> index + 1 - rank1(index)
    }

    override fun select1(nodeId: Int) = select(nodeId, true)
    override fun select0(nodeId: Int) = select(nodeId, false)

    private fun select(ordinal: Int, set: Boolean): Int {
        if (ordinal < 1 || ordinal > (if (set) ones else length - ones)) return -1
        fun countBefore(block: Int) = if (set) checkpoints[block] else block * 256 - checkpoints[block]
        var low = 0
        var high = checkpoints.lastIndex
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (countBefore(middle) < ordinal) low = middle else high = middle - 1
        }
        var remaining = ordinal - countBefore(low)
        val first = low * 4
        for (word in first until minOf(first + 4, words.limit())) {
            var bits = words[word]
            if (!set) bits = bits.inv()
            val count = bits.countOneBits()
            if (remaining <= count) {
                repeat(remaining - 1) { bits = bits and (bits - 1) }
                return word * 64 + bits.countTrailingZeroBits()
            }
            remaining -= count
        }
        error("Inconsistent English rank checkpoint")
    }
}
