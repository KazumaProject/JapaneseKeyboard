package com.kazumaproject.markdownhelperkeyboard.converter.compact

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * Zero-copy mmap container for all bundled classified category dictionaries and `english_reading`
 * (`categories/classified.compact.kdict`, magic `KDC1`).
 *
 * Each category is sliced out of the shared read-only [ByteBuffer] only when enabled/requested,
 * sharing the system POS table without copying any trie or token arrays into Java heap.
 */
internal class CompactClassifiedDictionary(
    private val directory: Map<String, DirectoryEntry>,
    private val retained: ByteBuffer,
    private val sharedLeftIds: ShortArray,
    private val sharedRightIds: ShortArray,
) {
    internal data class DirectoryEntry(
        val flags: Int,
        val offset: Int,
        val length: Int,
    )

    private val loaded = ConcurrentHashMap<String, CompactDictionaryTriple>()

    fun contains(id: String): Boolean = id in directory

    val ids: Set<String> get() = directory.keys

    fun get(id: String): CompactDictionaryTriple? {
        val entry = directory[id] ?: return null
        return loaded.computeIfAbsent(id) {
            val slice = retained.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            slice.position(entry.offset)
            slice.limit(entry.offset + entry.length)
            CompactSystemDictionaryReader.readSection(
                section = slice.slice().order(ByteOrder.LITTLE_ENDIAN),
                flags = entry.flags,
                sharedLeftIds = sharedLeftIds,
                sharedRightIds = sharedRightIds,
            )
        }
    }
}

internal object CompactClassifiedDictionaryReader {
    private const val MAGIC_0 = 0x4B.toByte() // 'K'
    private const val MAGIC_1 = 0x44.toByte() // 'D'
    private const val MAGIC_2 = 0x43.toByte() // 'C'
    private const val MAGIC_3 = 0x31.toByte() // '1'
    private const val VERSION = 1
    private const val HEADER_BYTES = 16
    private const val DIR_ENTRY_BYTES = 20

    fun read(
        source: ByteBuffer,
        sharedLeftIds: ShortArray,
        sharedRightIds: ShortArray,
    ): CompactClassifiedDictionary {
        val base = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val totalBytes = base.remaining()
        require(totalBytes >= HEADER_BYTES) {
            "Truncated compact classified dictionary header: $totalBytes"
        }
        require(
            base.get() == MAGIC_0 &&
                base.get() == MAGIC_1 &&
                base.get() == MAGIC_2 &&
                base.get() == MAGIC_3,
        ) { "Invalid compact classified dictionary magic" }
        val version = base.int
        require(version == VERSION) {
            "Unsupported compact classified dictionary version: $version"
        }
        val entryCount = base.int
        val stringTableOffset = base.int
        require(entryCount > 0) { "Empty compact classified dictionary: $entryCount" }
        val dirEnd = HEADER_BYTES.toLong() + entryCount.toLong() * DIR_ENTRY_BYTES.toLong()
        require(stringTableOffset >= dirEnd && stringTableOffset <= totalBytes) {
            "Invalid classified dictionary string table offset: $stringTableOffset"
        }

        val directory = LinkedHashMap<String, CompactClassifiedDictionary.DirectoryEntry>(entryCount)
        val strView = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        repeat(entryCount) {
            val idOffset = base.int
            val idLength = base.int
            val flags = base.int
            val offset = base.int
            val length = base.int
            val absIdStart = stringTableOffset.toLong() + idOffset.toLong()
            require(idOffset >= 0 && idLength > 0 && absIdStart + idLength <= totalBytes) {
                "Invalid classified dictionary id range: offset=$idOffset length=$idLength"
            }
            require(offset >= 0 && length > 0 && offset.toLong() + length.toLong() <= totalBytes) {
                "Invalid classified dictionary section range: offset=$offset length=$length total=$totalBytes"
            }
            val idBytes = ByteArray(idLength)
            strView.position(absIdStart.toInt())
            strView.get(idBytes)
            val id = idBytes.toString(Charsets.UTF_8)
            require(id !in directory) { "Duplicate classified dictionary entry: $id" }
            directory[id] = CompactClassifiedDictionary.DirectoryEntry(
                flags = flags,
                offset = offset,
                length = length,
            )
        }

        return CompactClassifiedDictionary(
            directory = directory,
            retained = source.duplicate().order(ByteOrder.LITTLE_ENDIAN),
            sharedLeftIds = sharedLeftIds,
            sharedRightIds = sharedRightIds,
        )
    }
}
