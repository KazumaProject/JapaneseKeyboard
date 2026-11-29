package com.kazumaproject.markdownhelperkeyboard.converter.compact

import android.content.res.AssetFileDescriptor
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SparseEnglishBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.EnglishLoudsLabels
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.LOUDS
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.louds_with_term_id.LOUDSWithTermId
import com.kazumaproject.markdownhelperkeyboard.converter.english.tokenArray.TokenArray
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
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

    internal fun readDictionary(
        index: ByteBuffer,
        readingSource: ByteBuffer,
        wordSource: ByteBuffer,
        tokenSource: ByteBuffer,
    ): CompactEnglishDictionary {
        val input = Cursor(index)
        val magic = input.readInt()
        require(magic == DENSE_INDEX || magic == SPARSE_INDEX) { "Invalid English lookup index magic" }
        val words = if (magic == SPARSE_INDEX) mutableListOf<LongBuffer>() else null
        val reading = readReading(readingSource, words)
        val word = readWord(wordSource, words)
        val token = readToken(tokenSource, words)
        val wordIterator = words?.iterator()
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
            readingLbsIndex = input.readSuccinctBitVector(reading.LBS, wordIterator?.next()),
            readingLeafIndex = input.readSuccinctBitVector(reading.isLeaf, wordIterator?.next()),
            wordLbsIndex = input.readSuccinctBitVector(word.LBS, wordIterator?.next()),
            tokenIndex = input.readSuccinctBitVector(token.bitvector, wordIterator?.next()),
            wordCompletionBounds = input.readBounds(reading.labelCount),
            phraseCompletionBounds = input.readBounds(reading.labelCount),
        )
        require(input.remaining == 0) {
            "English lookup index has ${input.remaining} trailing bytes"
        }
        return result
    }

    private fun BitSet.withoutSpareCapacity(): BitSet =
        if (size() == (length() + Long.SIZE_BITS - 1) / Long.SIZE_BITS * Long.SIZE_BITS) this
        else BitSet.valueOf(toLongArray())

    fun readReading(descriptor: AssetFileDescriptor): LOUDSWithTermId = readReading(map(descriptor))

    internal fun readReading(source: ByteBuffer, words: MutableList<LongBuffer>? = null): LOUDSWithTermId = read(source, 0x4B455232) {
        val lbs = readBitSet(words)
        val leaves = readBitSet(words)
        LOUDSWithTermId(lbs, readLabels(), leaves, readIntArray())
    }

    fun readWord(descriptor: AssetFileDescriptor): LOUDS = readWord(map(descriptor))

    internal fun readWord(source: ByteBuffer, words: MutableList<LongBuffer>? = null): LOUDS = read(source, 0x4B455732) {
        val lbs = readBitSet(words)
        val leaves = readBitSet()
        LOUDS(lbs, readLabels(), leaves)
    }

    fun readToken(descriptor: AssetFileDescriptor): TokenArray = readToken(map(descriptor))

    internal fun readToken(source: ByteBuffer, words: MutableList<LongBuffer>? = null): TokenArray = read(source, 0x4B455431) {
        TokenArray.fromArrays(readShortArray(), readIntArray(), readBitSet(words))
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

        fun readSuccinctBitVector(bitSet: BitSet, words: LongBuffer?): SuccinctBitVector {
            val totalOnes = readInt()
            if (words != null) {
                require(totalOnes == bitSet.cardinality())
                return SparseEnglishBitVector(words, readIntArray(), totalOnes)
            }
            return SuccinctBitVector.fromPrecomputed(
                bitSet = bitSet,
                bigBlockRanks = readIntArray(),
                smallBlockRanks = readByteArray(),
                totalOnes = totalOnes,
            )
        }

        fun readBitSet(retain: MutableList<LongBuffer>? = null): BitSet {
            val size = readSizedCount(Long.SIZE_BYTES)
            val words = take(size * Long.SIZE_BYTES).asLongBuffer()
            val bits = BitSet.valueOf(words)
            // A heap fallback buffer may contain an entire decoded asset. Retain just its bitmap.
            retain?.add(if (words.isDirect) words else LongBuffer.wrap(bits.toLongArray()))
            return bits
        }

        fun readCharArray(): CharArray {
            val size = readSizedCount(Char.SIZE_BYTES)
            return CharArray(size).also { take(size * Char.SIZE_BYTES).asCharBuffer().get(it) }
        }

        fun readLabels(): EnglishLoudsLabels {
            val alphabet = readCharArray()
            require(alphabet.size <= 256) { "Invalid English label alphabet" }
            if (alphabet.isEmpty()) return EnglishLoudsLabels.Chars(readCharArray())
            // Keep the bundled alphabet indices rather than expanding each into a UTF-16 char.
            val indices = readByteArray()
            for (value in indices) {
                val index = value.toInt() and 0xff
                require(index < alphabet.size) { "Invalid English label index: $index" }
            }
            return EnglishLoudsLabels.Indexed(indices, alphabet)
        }

        fun readShortArray(): ShortArray {
            val size = readSizedCount(Short.SIZE_BYTES)
            return ShortArray(size).also { take(size * Short.SIZE_BYTES).asShortBuffer().get(it) }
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
