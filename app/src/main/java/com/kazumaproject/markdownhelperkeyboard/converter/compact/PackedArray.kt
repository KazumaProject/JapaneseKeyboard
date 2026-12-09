package com.kazumaproject.markdownhelperkeyboard.converter.compact

import java.nio.ByteBuffer

/** Exact fixed-width storage for integer arrays whose value range is narrower than 32 bits. */
class PackedIntArray private constructor(
    val size: Int,
    internal val minimum: Int,
    internal val bitWidth: Int,
    private val arrayWords: LongArray,
    private val mappedWords: ByteBuffer? = null,
    private val mappedWordCount: Int = 0,
) {
    internal val words: LongArray
        get() = if (mappedWords != null) {
            LongArray(mappedWordCount) { i -> mappedWords.getLong(i shl 3) }
        } else {
            arrayWords
        }

    operator fun get(index: Int): Int {
        require(index in 0 until size) { "PackedIntArray index out of bounds: $index/$size" }
        if (bitWidth == 0) return minimum
        val bitIndex = index.toLong() * bitWidth
        val wordIndex = (bitIndex ushr 6).toInt()
        val shift = (bitIndex and 63L).toInt()
        val buf = mappedWords
        var encoded = if (buf != null) {
            buf.getLong(wordIndex shl 3) ushr shift
        } else {
            arrayWords[wordIndex] ushr shift
        }
        if (shift + bitWidth > Long.SIZE_BITS) {
            val nextWord = if (buf != null) {
                buf.getLong((wordIndex + 1) shl 3)
            } else {
                arrayWords[wordIndex + 1]
            }
            encoded = encoded or (nextWord shl (Long.SIZE_BITS - shift))
        }
        return (encoded and mask(bitWidth)).toInt() + minimum
    }

    fun toIntArray(): IntArray = IntArray(size) { get(it) }

    companion object {
        private val EMPTY_LONGS = LongArray(0)

        fun fromEncoded(
            size: Int,
            minimum: Int,
            bitWidth: Int,
            words: LongArray,
        ): PackedIntArray {
            require(size >= 0) { "PackedIntArray size must be non-negative: $size" }
            require(bitWidth in 0..Int.SIZE_BITS) {
                "PackedIntArray bit width must be in 0..32: $bitWidth"
            }
            val expectedWordCount = if (size == 0 || bitWidth == 0) {
                0
            } else {
                ((size.toLong() * bitWidth + Long.SIZE_BITS - 1) / Long.SIZE_BITS).toInt()
            }
            require(words.size == expectedWordCount) {
                "PackedIntArray word count mismatch: ${words.size} != $expectedWordCount"
            }
            return PackedIntArray(size, minimum, bitWidth, words)
        }

        internal fun fromMapped(
            size: Int,
            minimum: Int,
            bitWidth: Int,
            wordsBuf: ByteBuffer,
            wordCount: Int,
        ): PackedIntArray {
            require(size >= 0) { "PackedIntArray size must be non-negative: $size" }
            require(bitWidth in 0..Int.SIZE_BITS) {
                "PackedIntArray bit width must be in 0..32: $bitWidth"
            }
            val expectedWordCount = if (size == 0 || bitWidth == 0) {
                0
            } else {
                ((size.toLong() * bitWidth + Long.SIZE_BITS - 1) / Long.SIZE_BITS).toInt()
            }
            require(wordCount == expectedWordCount) {
                "PackedIntArray word count mismatch: $wordCount != $expectedWordCount"
            }
            return PackedIntArray(size, minimum, bitWidth, EMPTY_LONGS, wordsBuf, wordCount)
        }

        fun from(values: IntArray): PackedIntArray {
            val minimum = values.minOrNull() ?: 0
            val maximum = values.maxOrNull() ?: minimum
            return from(values.size, minimum, maximum) { values[it] }
        }

        internal fun from(
            size: Int,
            minimum: Int,
            maximum: Int,
            valueAt: (Int) -> Int,
        ): PackedIntArray {
            require(size >= 0)
            require(maximum >= minimum)
            val range = maximum.toLong() - minimum.toLong()
            val bitWidth = if (range == 0L) 0 else Long.SIZE_BITS - java.lang.Long.numberOfLeadingZeros(range)
            val wordCount = if (bitWidth == 0 || size == 0) {
                0
            } else {
                ((size.toLong() * bitWidth + Long.SIZE_BITS - 1) / Long.SIZE_BITS).toInt()
            }
            val words = LongArray(wordCount)
            if (bitWidth > 0) {
                for (index in 0 until size) {
                    val encoded = valueAt(index).toLong() - minimum.toLong()
                    require(encoded in 0..range) {
                        "Packed value out of range at $index: ${valueAt(index)} not in $minimum..$maximum"
                    }
                    val bitIndex = index.toLong() * bitWidth
                    val wordIndex = (bitIndex ushr 6).toInt()
                    val shift = (bitIndex and 63L).toInt()
                    words[wordIndex] = words[wordIndex] or (encoded shl shift)
                    if (shift + bitWidth > Long.SIZE_BITS) {
                        words[wordIndex + 1] = words[wordIndex + 1] or
                            (encoded ushr (Long.SIZE_BITS - shift))
                    }
                }
            }
            return PackedIntArray(size, minimum, bitWidth, words)
        }

        private fun mask(bitWidth: Int): Long =
            if (bitWidth == Long.SIZE_BITS) -1L else (1L shl bitWidth) - 1L
    }
}

/** Exact character storage using a per-array alphabet and packed alphabet indices. */
class PackedCharArray private constructor(
    internal val alphabet: CharArray,
    internal val indices: PackedIntArray,
) {
    val size: Int
        get() = indices.size

    operator fun get(index: Int): Char = alphabet[indices[index]]

    fun toCharArray(): CharArray = CharArray(size) { get(it) }

    companion object {
        fun fromEncoded(alphabet: CharArray, indices: PackedIntArray): PackedCharArray {
            require(indices.size == 0 || alphabet.isNotEmpty()) {
                "A non-empty PackedCharArray requires an alphabet"
            }
            return PackedCharArray(alphabet, indices)
        }

        fun from(values: CharArray): PackedCharArray {
            if (values.isEmpty()) {
                return PackedCharArray(charArrayOf(), PackedIntArray.from(intArrayOf()))
            }
            val present = BooleanArray(Char.MAX_VALUE.code + 1)
            values.forEach { present[it.code] = true }
            val alphabet = CharArray(present.count { it })
            val indexByChar = IntArray(present.size)
            var alphabetIndex = 0
            present.indices.forEach { charCode ->
                if (present[charCode]) {
                    alphabet[alphabetIndex] = charCode.toChar()
                    indexByChar[charCode] = alphabetIndex++
                }
            }
            val indices = PackedIntArray.from(
                size = values.size,
                minimum = 0,
                maximum = alphabet.lastIndex,
            ) { index -> indexByChar[values[index].code] }
            return PackedCharArray(alphabet, indices)
        }
    }
}
