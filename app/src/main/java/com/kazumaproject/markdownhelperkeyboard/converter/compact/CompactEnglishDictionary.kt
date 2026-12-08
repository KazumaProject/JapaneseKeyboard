package com.kazumaproject.markdownhelperkeyboard.converter.compact

import android.content.res.AssetFileDescriptor
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.MappedBitSet
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SparseEnglishBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.EnglishLoudsLabels
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.LOUDS
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.louds_with_term_id.LOUDSWithTermId
import com.kazumaproject.markdownhelperkeyboard.converter.english.tokenArray.TokenArray
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.BitSet

data class CompactEnglishDictionary(
    val readingTrie: LOUDSWithTermId,
    val wordTrie: LOUDS,
    val tokenArray: TokenArray,
    val readingLbsIndex: SuccinctBitVector,
    val readingLeafIndex: SuccinctBitVector,
    val wordLbsIndex: SuccinctBitVector,
    val tokenIndex: SuccinctBitVector,
    val wordCompletionBounds: EnglishCompletionBounds? = null,
    val phraseCompletionBounds: EnglishCompletionBounds? = null,
)

fun interface EnglishCompletionBounds {
    operator fun get(labelIndex: Int): Int
}

/** Maps the bundled English dictionary arrays and precomputed lookup index. */
internal object BundledEnglishDictionaryReader {
    private const val DENSE_INDEX = 0x4B454931 // KEI1
    private const val SPARSE_INDEX = 0x4B454932 // KEI2

    fun readIndex(
        descriptor: AssetFileDescriptor,
        reading: LOUDSWithTermId,
        word: LOUDS,
        token: TokenArray,
    ): CompactEnglishDictionary = readIndex(map(descriptor), reading, word, token)

    internal fun readIndex(
        source: ByteBuffer,
        reading: LOUDSWithTermId,
        word: LOUDS,
        token: TokenArray,
    ): CompactEnglishDictionary {
        val input = Cursor(source)
        val format = input.readInt()
        require(format == DENSE_INDEX || format == SPARSE_INDEX) { "Invalid English lookup index magic" }
        // The build indexes the used words of each BitSet. A serialized BitSet may
        // also retain spare words that would make its runtime rank table larger.
        reading.LBS = reading.LBS.withoutSpareCapacity()
        reading.isLeaf = reading.isLeaf.withoutSpareCapacity()
        word.LBS = word.LBS.withoutSpareCapacity()
        word.isLeaf = word.isLeaf.withoutSpareCapacity()
        token.bitvector = token.bitvector.withoutSpareCapacity()
        val result = CompactEnglishDictionary(
            readingTrie = reading,
            wordTrie = word,
            tokenArray = token,
            readingLbsIndex = input.readSuccinctBitVector(reading.LBS, format),
            readingLeafIndex = input.readSuccinctBitVector(reading.isLeaf, format),
            wordLbsIndex = input.readSuccinctBitVector(word.LBS, format),
            tokenIndex = input.readSuccinctBitVector(token.bitvector, format),
            wordCompletionBounds = input.readBounds(reading.labelCount),
            phraseCompletionBounds = input.readBounds(reading.labelCount),
        )
        require(input.remaining == 0) {
            "English lookup index has ${input.remaining} trailing bytes"
        }
        return result
    }

    private fun BitSet.withoutSpareCapacity(): BitSet = when {
        this is MappedBitSet -> this
        size() == (length() + Long.SIZE_BITS - 1) / Long.SIZE_BITS * Long.SIZE_BITS -> this
        else -> BitSet.valueOf(toLongArray())
    }

    fun readReading(descriptor: AssetFileDescriptor): LOUDSWithTermId = readReading(map(descriptor))

    internal fun readReading(
        source: ByteBuffer,
        validateLabelIndices: Boolean = true,
    ): LOUDSWithTermId = read(source, 0x4B455232) {
        val lbs = readMappedBitSet()
        val leaves = readMappedBitSet()
        val labels = readMappedLabels(validateLabelIndices)
        val (termIdsBuf, termCount) = readIntSlice()
        LOUDSWithTermId(lbs, labels, leaves, termIdsBuf, termCount)
    }

    fun readWord(descriptor: AssetFileDescriptor): LOUDS = readWord(map(descriptor))

    internal fun readWord(
        source: ByteBuffer,
        validateLabelIndices: Boolean = true,
    ): LOUDS = read(source, 0x4B455732) {
        val lbs = readMappedBitSet()
        val leaves = readMappedBitSet()
        LOUDS(lbs, readMappedLabels(validateLabelIndices), leaves)
    }

    fun readToken(descriptor: AssetFileDescriptor): TokenArray = readToken(map(descriptor))

    internal fun readToken(source: ByteBuffer): TokenArray = read(source, 0x4B455431) {
        val (wordCostsBuf, costCount) = readShortSlice()
        val (nodeIdsBuf, nidCount) = readIntSlice()
        require(costCount == nidCount) {
            "English token cost/node size mismatch: $costCount != $nidCount"
        }
        TokenArray.fromMapped(wordCostsBuf, nodeIdsBuf, costCount, readMappedBitSet())
    }

    private inline fun <T> read(
        source: ByteBuffer,
        magic: Int,
        decode: Cursor.() -> T,
    ): T {
        val input = Cursor(source)
        require(input.readInt() == magic) { "Invalid bundled English dictionary header" }
        return input.decode().also {
            require(input.remaining == 0) { "Unexpected trailing English dictionary data" }
        }
    }

    private fun map(descriptor: AssetFileDescriptor): ByteBuffer =
        FileInputStream(descriptor.fileDescriptor).channel.use { channel ->
            require(descriptor.length > 0L) { "English dictionary asset must have a known length" }
            channel.map(FileChannel.MapMode.READ_ONLY, descriptor.startOffset, descriptor.length)
        }

    private class Cursor(source: ByteBuffer) {
        constructor(descriptor: AssetFileDescriptor) : this(map(descriptor))

        private val buffer = source.duplicate().order(ByteOrder.BIG_ENDIAN)

        val remaining: Int
            get() = buffer.remaining()

        fun readInt(): Int {
            requireRemaining(Int.SIZE_BYTES)
            return buffer.int
        }

        fun readSuccinctBitVector(bitSet: BitSet, format: Int): SuccinctBitVector {
            val totalOnes = readInt()
            if (bitSet is MappedBitSet) {
                val (bigBlockRanksBuf, blockCount) = readIntSlice()
                if (format == DENSE_INDEX) {
                    val smallSize = readSizedCount(Byte.SIZE_BYTES)
                    take(smallSize)
                }
                return SuccinctBitVector.fromMapped(
                    wordsBuf = bitSet.wordsBuf,
                    wordCount = bitSet.wordCount,
                    bigBlockRanksBuf = bigBlockRanksBuf,
                    bigBlockCount = blockCount,
                    totalOnes = totalOnes,
                )
            }
            if (format == SPARSE_INDEX) return SparseEnglishBitVector(bitSet, readIntArray(), totalOnes)
            return SuccinctBitVector.fromPrecomputed(
                bitSet = bitSet,
                bigBlockRanks = readIntArray(),
                smallBlockRanks = readByteArray(),
                totalOnes = totalOnes,
            )
        }

        fun readMappedBitSet(): MappedBitSet {
            val size = readSizedCount(Long.SIZE_BYTES)
            return MappedBitSet(take(size * Long.SIZE_BYTES), size)
        }

        fun readCharArray(): CharArray {
            val size = readSizedCount(Char.SIZE_BYTES)
            return CharArray(size).also { take(size * Char.SIZE_BYTES).asCharBuffer().get(it) }
        }

        fun readMappedLabels(validateIndices: Boolean): EnglishLoudsLabels {
            val alphabet = readCharArray()
            require(alphabet.size <= 256) { "Invalid English label alphabet" }
            if (alphabet.isEmpty()) {
                val count = readSizedCount(Char.SIZE_BYTES)
                return EnglishLoudsLabels.MappedChars(take(count * Char.SIZE_BYTES), count)
            }
            val count = readSizedCount(Byte.SIZE_BYTES)
            val indices = take(count)
            if (validateIndices && alphabet.size < 256) {
                for (i in 0 until count) {
                    val index = indices.get(i).toInt() and 0xff
                    require(index < alphabet.size) { "Invalid English label index: $index" }
                }
            }
            return EnglishLoudsLabels.MappedIndexed(indices, count, alphabet)
        }

        fun readShortSlice(): Pair<ByteBuffer, Int> {
            val size = readSizedCount(Short.SIZE_BYTES)
            return take(size * Short.SIZE_BYTES) to size
        }

        fun readIntSlice(): Pair<ByteBuffer, Int> {
            val size = readSizedCount(Int.SIZE_BYTES)
            return take(size * Int.SIZE_BYTES) to size
        }

        fun readIntArray(): IntArray {
            val size = readSizedCount(Int.SIZE_BYTES)
            return IntArray(size).also { take(size * Int.SIZE_BYTES).asIntBuffer().get(it) }
        }

        fun readBounds(labelCount: Int): EnglishCompletionBounds {
            val ranks = readIntArray()
            require(ranks.size <= 65_536) { "Invalid English completion rank table" }
            val elementBytes = when {
                ranks.isEmpty() -> Int.SIZE_BYTES
                ranks.size <= 256 -> Byte.SIZE_BYTES
                else -> Short.SIZE_BYTES
            }
            val size = readSizedCount(elementBytes)
            require(size == labelCount) { "English completion bounds do not match reading labels" }
            val data = take(size * elementBytes)
            return when (elementBytes) {
                Int.SIZE_BYTES -> {
                    val bounds = data.asIntBuffer()
                    EnglishCompletionBounds { bounds.get(it) }
                }
                Byte.SIZE_BYTES -> EnglishCompletionBounds { ranks[data.get(it).toInt() and 0xff] }
                else -> {
                    val bounds = data.asShortBuffer()
                    EnglishCompletionBounds { ranks[bounds.get(it).toInt() and 0xffff] }
                }
            }
        }

        private fun readByteArray(): ByteArray {
            val size = readSizedCount(Byte.SIZE_BYTES)
            return ByteArray(size).also(buffer::get)
        }

        private fun readSizedCount(elementBytes: Int): Int {
            val size = readInt()
            require(size >= 0 && size <= remaining / elementBytes) {
                "Invalid English dictionary array size: $size elements of $elementBytes bytes"
            }
            return size
        }

        private fun take(byteCount: Int): ByteBuffer {
            requireRemaining(byteCount)
            val result = buffer.slice().order(buffer.order())
            result.limit(byteCount)
            buffer.position(buffer.position() + byteCount)
            return result
        }

        private fun requireRemaining(byteCount: Int) {
            require(byteCount >= 0 && buffer.remaining() >= byteCount) {
                "Truncated English dictionary data: need=$byteCount remaining=${buffer.remaining()}"
            }
        }
    }
}
