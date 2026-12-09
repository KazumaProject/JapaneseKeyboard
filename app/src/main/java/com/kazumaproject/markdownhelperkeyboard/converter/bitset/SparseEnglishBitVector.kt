package com.kazumaproject.markdownhelperkeyboard.converter.bitset

import java.util.BitSet

/** KEI2 ships one rank per 256 bits. Build a smaller, per-16-bit table for fast queries. */
internal class SparseEnglishBitVector(
    private val bits: BitSet,
    private val checkpoints: IntArray,
    private val ones: Int,
) : SuccinctBitVector() {
    private val length = bits.size()
    private val offsets = ByteArray(length / 16)

    init {
        require(checkpoints.size == (length + 255) / 256 && ones == bits.cardinality())
        // The trie already owns the BitSet. Release the temporary words after building offsets.
        var rank = 0
        for ((wordIndex, word) in bits.toLongArray().withIndex()) {
            if (wordIndex % 4 == 0) rank = 0
            for (part in 0 until 4) {
                offsets[wordIndex * 4 + part] = rank.toByte()
                rank += ((word ushr (part * 16)) and 0xffff).countOneBits()
            }
        }
        // BitSet.toLongArray trims zero words even when the BitSet has reserved capacity.
        val usedWords = (bits.length() + 63) / 64
        for (group in usedWords * 4 until offsets.size) {
            offsets[group] = (ones - checkpoints[group / 16]).toByte()
        }
    }

    override fun size() = length

    private fun onesBefore(group: Int): Int = if (group == offsets.size) ones
        else checkpoints[group / 16] + (offsets[group].toInt() and 0xff)

    override fun rank1(index: Int): Int {
        if (index < 0) return 0
        if (index >= length) return ones
        val group = index / 16
        // Scan from the closer boundary, at most eight bits.
        return if ((index and 15) < 8) {
            var count = onesBefore(group)
            for (position in group * 16..index) if (bits[position]) count++
            count
        } else {
            var count = onesBefore(group + 1)
            for (position in index + 1 until (group + 1) * 16) if (bits[position]) count--
            count
        }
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
        var low = 0
        var high = checkpoints.lastIndex
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            val count = if (set) checkpoints[mid] else mid * 256 - checkpoints[mid]
            if (count < ordinal) low = mid else high = mid - 1
        }
        val first = low * 16
        val preceding = if (set) checkpoints[low] else low * 256 - checkpoints[low]
        val target = ordinal - preceding
        low = first
        high = minOf(first + 15, offsets.lastIndex)
        fun countBefore(group: Int): Int {
            val count = offsets[group].toInt() and 0xff
            return if (set) count else (group - first) * 16 - count
        }
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (countBefore(mid) < target) low = mid else high = mid - 1
        }
        var remaining = target - countBefore(low)
        for (position in low * 16 until (low + 1) * 16) {
            if (bits[position] == set && --remaining == 0) return position
        }
        error("Inconsistent English rank checkpoint")
    }
}
