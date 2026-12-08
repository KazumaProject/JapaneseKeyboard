package com.kazumaproject.markdownhelperkeyboard.converter.compact

import android.content.res.AssetFileDescriptor
import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.MappedBitSet
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap

enum class CompactDictionaryKind(val id: Int) {
    SYSTEM(0),
    SINGLE_KANJI(1),
    EMOJI(2),
    EMOTICON(3),
    SYMBOL(4),
    READING_CORRECTION(5),
    KOTOWAZA(6),
    ENGLISH_READING(7),
    ;

    companion object {
        fun fromId(id: Int): CompactDictionaryKind =
            entries.firstOrNull { it.id == id }
                ?: error("Unknown compact dictionary id: $id")
    }
}

data class CompactDictionaryTriple(
    val tangoTrie: LOUDS,
    val yomiTrie: LOUDSWithTermId,
    val tokenArray: TokenArray,
    val yomiLbsIndex: SuccinctBitVector,
    val yomiLeafIndex: SuccinctBitVector,
    val tokenIndex: SuccinctBitVector,
    val tangoLbsIndex: SuccinctBitVector,
)

class CompactSystemDictionary internal constructor(
    val sharedLeftIds: ShortArray,
    val sharedRightIds: ShortArray,
    private val loader: (CompactDictionaryKind, ShortArray, ShortArray) -> CompactDictionaryTriple,
) {
    private val loaded = ConcurrentHashMap<CompactDictionaryKind, CompactDictionaryTriple>(
        CompactDictionaryKind.entries.size,
    )

    fun get(kind: CompactDictionaryKind): CompactDictionaryTriple =
        loaded.computeIfAbsent(kind) { loader(it, sharedLeftIds, sharedRightIds) }

    internal fun get(
        kind: CompactDictionaryKind,
        leftIds: ShortArray,
        rightIds: ShortArray,
    ): CompactDictionaryTriple =
        if (leftIds === sharedLeftIds && rightIds === sharedRightIds) {
            get(kind)
        } else {
            loader(kind, leftIds, rightIds)
        }

    val dictionaries: Map<CompactDictionaryKind, CompactDictionaryTriple>
        get() = CompactDictionaryKind.entries.associateWith { get(it) }
}

/**
 * Loads the bundled system dictionary in its KDS2 runtime representation (Little-Endian,
 * 8-byte aligned sections, directory-indexed for lazy per-dictionary loading and C++ mmap
 * zero-copy).
 */
object CompactSystemDictionaryReader {
    private const val MAGIC_BYTES_0 = 0x4B.toByte() // 'K'
    private const val MAGIC_BYTES_1 = 0x44.toByte() // 'D'
    private const val MAGIC_BYTES_2 = 0x53.toByte() // 'S'
    private const val MAGIC_BYTES_3 = 0x32.toByte() // '2'
    private const val VERSION = 4

    internal const val FLAG_IDENTITY_TERM_IDS = 1
    internal const val FLAG_SORTED_YOMI_SIBLINGS = 2

    private data class DirectoryEntry(
        val flags: Int,
        val offset: Int,
        val length: Int,
    )

    fun read(descriptor: AssetFileDescriptor): CompactSystemDictionary {
        require(descriptor.length > 0L) {
            "Compact system dictionary must be an uncompressed asset with a known length"
        }
        val stream = FileInputStream(descriptor.fileDescriptor)
        return stream.channel.use { channel ->
            read(
                channel.map(
                    FileChannel.MapMode.READ_ONLY,
                    descriptor.startOffset,
                    descriptor.length,
                ),
            )
        }
    }

    internal fun read(source: ByteBuffer): CompactSystemDictionary {
        val base = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val totalBytes = base.remaining()
        require(totalBytes >= 24) { "Truncated compact system dictionary header: $totalBytes" }
        require(
            base.get() == MAGIC_BYTES_0 &&
                base.get() == MAGIC_BYTES_1 &&
                base.get() == MAGIC_BYTES_2 &&
                base.get() == MAGIC_BYTES_3,
        ) { "Invalid compact system dictionary magic" }
        val version = base.int
        require(version == VERSION) {
            "Unsupported compact system dictionary version: $version"
        }
        val dictionaryCount = base.int
        require(dictionaryCount == CompactDictionaryKind.entries.size) {
            "Unexpected compact dictionary count: $dictionaryCount"
        }
        val posTableCount = base.int
        val posLeftOffset = base.int
        val posRightOffset = base.int
        require(posTableCount >= 0) { "Invalid POS table count: $posTableCount" }
        val posByteLen = posTableCount * Short.SIZE_BYTES
        require(posLeftOffset >= 0 && posLeftOffset + posByteLen <= totalBytes) {
            "Invalid POS left table range"
        }
        require(posRightOffset >= 0 && posRightOffset + posByteLen <= totalBytes) {
            "Invalid POS right table range"
        }

        val directory = LinkedHashMap<CompactDictionaryKind, DirectoryEntry>(dictionaryCount)
        repeat(dictionaryCount) {
            val kind = CompactDictionaryKind.fromId(base.int)
            val flags = base.int
            val offset = base.int
            val length = base.int
            require(kind !in directory) { "Duplicate compact dictionary: $kind" }
            require(offset >= 0 && length > 0 && offset + length <= totalBytes) {
                "Invalid section range for $kind: offset=$offset length=$length total=$totalBytes"
            }
            directory[kind] = DirectoryEntry(flags = flags, offset = offset, length = length)
        }

        val sharedLeftIds = readShortSlice(base, posLeftOffset, posTableCount)
        val sharedRightIds = readShortSlice(base, posRightOffset, posTableCount)

        // Retain a read-only base buffer so every section is decoded zero-copy on demand.
        val retained = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        return CompactSystemDictionary(
            sharedLeftIds = sharedLeftIds,
            sharedRightIds = sharedRightIds,
        ) { kind, leftIds, rightIds ->
            val entry = directory[kind] ?: error("Compact dictionary is missing: $kind")
            val slice = retained.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            slice.position(entry.offset)
            slice.limit(entry.offset + entry.length)
            readSection(
                section = slice.slice().order(ByteOrder.LITTLE_ENDIAN),
                flags = entry.flags,
                sharedLeftIds = leftIds,
                sharedRightIds = rightIds,
            )
        }
    }

    internal fun readSection(
        section: ByteBuffer,
        flags: Int,
        sharedLeftIds: ShortArray,
        sharedRightIds: ShortArray,
    ): CompactDictionaryTriple = Cursor(section).readDictionaryTriple(
        flags = flags,
        sharedLeftIds = sharedLeftIds,
        sharedRightIds = sharedRightIds,
    )

    private fun readShortSlice(source: ByteBuffer, offset: Int, count: Int): ShortArray {
        val dup = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        dup.position(offset)
        dup.limit(offset + count * Short.SIZE_BYTES)
        return ShortArray(count).also { dup.asShortBuffer().get(it) }
    }

    private class Cursor(private val buffer: ByteBuffer) {
        fun readInt(): Int {
            requireRemaining(Int.SIZE_BYTES)
            return buffer.int
        }

        fun align8() {
            val rem = buffer.position() and 7
            if (rem != 0) {
                val pad = 8 - rem
                requireRemaining(pad)
                buffer.position(buffer.position() + pad)
            }
        }

        fun readDictionaryTriple(
            flags: Int,
            sharedLeftIds: ShortArray,
            sharedRightIds: ShortArray,
        ): CompactDictionaryTriple {
            val (tangoLbsBitSet, tangoLbsIndex) = readSuccinctSection()
            val tangoLabels = readPackedCharSection()
            val tangoTrie = LOUDS.fromPacked(
                LBS = tangoLbsBitSet,
                isLeaf = BitSet(),
                labels = tangoLabels,
            )

            val (yomiLbsBitSet, yomiLbsIndex) = readSuccinctSection()
            val (yomiLeafBitSet, yomiLeafIndex) = readSuccinctSection()
            val yomiLabels = readPackedCharSection()

            val identityTermIds = (flags and FLAG_IDENTITY_TERM_IDS) != 0
            val sortedSiblings = (flags and FLAG_SORTED_YOMI_SIBLINGS) != 0
            val yomiTrie = if (identityTermIds) {
                val termIdCount = readInt()
                readInt() // pad4
                require(termIdCount >= 0) { "Invalid identity termIdCount: $termIdCount" }
                LOUDSWithTermId.fromPacked(
                    LBS = yomiLbsBitSet,
                    isLeaf = yomiLeafBitSet,
                    labels = yomiLabels,
                    termIds = null,
                    identityTermIdCount = termIdCount,
                    sortedSiblings = sortedSiblings,
                )
            } else {
                LOUDSWithTermId.fromPacked(
                    LBS = yomiLbsBitSet,
                    isLeaf = yomiLeafBitSet,
                    labels = yomiLabels,
                    termIds = readPackedIntSection(),
                    identityTermIdCount = -1,
                    sortedSiblings = sortedSiblings,
                )
            }

            val (tokenBitSet, tokenIndex) = readSuccinctSection()
            val (posTableIndicesBuf, posCount) = readShortSliceSection()
            val (wordCostsBuf, costCount) = readShortSliceSection()
            require(posCount == costCount) {
                "Token POS/cost size mismatch: $posCount != $costCount"
            }
            val nodeIds = readPackedIntSection()
            val tokenArray = TokenArray.fromMapped(
                posTableIndicesBuf = posTableIndicesBuf,
                wordCostsBuf = wordCostsBuf,
                tokenCount = posCount,
                nodeIds = nodeIds,
                bitvector = tokenBitSet,
                leftIds = sharedLeftIds,
                rightIds = sharedRightIds,
            )

            require(buffer.remaining() == 0) {
                "Compact dictionary section has ${buffer.remaining()} trailing bytes"
            }

            return CompactDictionaryTriple(
                tangoTrie = tangoTrie,
                yomiTrie = yomiTrie,
                tokenArray = tokenArray,
                yomiLbsIndex = yomiLbsIndex,
                yomiLeafIndex = yomiLeafIndex,
                tokenIndex = tokenIndex,
                tangoLbsIndex = tangoLbsIndex,
            )
        }

        private fun readSuccinctSection(): Pair<BitSet, SuccinctBitVector> {
            val wordCount = readInt()
            val totalOnes = readInt()
            val bigBlockCount = readInt()
            readInt() // pad4
            require(wordCount >= 0 && wordCount <= buffer.remaining() / Long.SIZE_BYTES) {
                "Invalid succinct word count: $wordCount"
            }
            val wordsBuf = take(wordCount * Long.SIZE_BYTES)
            require(bigBlockCount >= 0 && bigBlockCount <= buffer.remaining() / Int.SIZE_BYTES) {
                "Invalid succinct big-block count: $bigBlockCount"
            }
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

        private fun readPackedCharSection(): PackedCharArray {
            val alphabetLen = readInt()
            val size = readInt()
            val minimum = readInt()
            val bitWidth = readInt()
            val wordCount = readInt()
            readInt() // pad4
            val alphabet = readCharArrayExact(alphabetLen)
            align8()
            require(wordCount >= 0 && wordCount <= buffer.remaining() / Long.SIZE_BYTES) {
                "Invalid packed char word count: $wordCount"
            }
            val wordsBuf = take(wordCount * Long.SIZE_BYTES)
            return PackedCharArray.fromEncoded(
                alphabet,
                PackedIntArray.fromMapped(size, minimum, bitWidth, wordsBuf, wordCount),
            )
        }

        private fun readPackedIntSection(): PackedIntArray {
            val size = readInt()
            val minimum = readInt()
            val bitWidth = readInt()
            val wordCount = readInt()
            require(wordCount >= 0 && wordCount <= buffer.remaining() / Long.SIZE_BYTES) {
                "Invalid packed int word count: $wordCount"
            }
            val wordsBuf = take(wordCount * Long.SIZE_BYTES)
            return PackedIntArray.fromMapped(size, minimum, bitWidth, wordsBuf, wordCount)
        }

        private fun readShortSliceSection(): Pair<ByteBuffer, Int> {
            val count = readInt()
            readInt() // pad4
            require(count >= 0 && count <= buffer.remaining() / Short.SIZE_BYTES) {
                "Invalid short array size: $count"
            }
            val slice = take(count * Short.SIZE_BYTES)
            align8()
            return slice to count
        }

        private fun readCharArrayExact(size: Int): CharArray {
            require(size >= 0 && size <= buffer.remaining() / Char.SIZE_BYTES) {
                "Invalid char array size: $size"
            }
            return CharArray(size).also { values ->
                take(size * Char.SIZE_BYTES).asCharBuffer().get(values)
            }
        }

        private fun take(byteCount: Int): ByteBuffer {
            requireRemaining(byteCount)
            val result = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
            result.limit(byteCount)
            buffer.position(buffer.position() + byteCount)
            return result
        }

        private fun requireRemaining(byteCount: Int) {
            require(byteCount >= 0 && buffer.remaining() >= byteCount) {
                "Truncated compact system dictionary: need=$byteCount remaining=${buffer.remaining()}"
            }
        }
    }
}
