package com.kazumaproject.markdownhelperkeyboard.converter.bitset

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.LongBuffer
import java.util.BitSet
import java.util.Random

class SparseEnglishBitVectorTest {
    @Test
    fun matchesDenseIndexAcrossWordAndCheckpointBoundaries() {
        val random = Random(42)
        for (size in listOf(0, 1, 4, 5, 9)) {
            for (fill in listOf(0L, -1L, null)) {
                val words = LongArray(size) { fill ?: random.nextLong() }
                val bits = BitSet(size * 64).apply { or(BitSet.valueOf(words)) }
                val checkpoints = IntArray((size + 3) / 4) { bits.get(0, it * 256).cardinality() }
                val sparse = SparseEnglishBitVector(LongBuffer.wrap(words), checkpoints, bits.cardinality())
                val dense = SuccinctBitVector(bits)
                for (i in -1..(bits.size() + 1)) {
                    assertEquals(dense.rank1(i), sparse.rank1(i))
                    assertEquals(dense.rank0(i), sparse.rank0(i))
                    assertEquals(dense.select1(i), sparse.select1(i))
                    assertEquals(dense.select0(i), sparse.select0(i))
                }
            }
        }
    }
}
