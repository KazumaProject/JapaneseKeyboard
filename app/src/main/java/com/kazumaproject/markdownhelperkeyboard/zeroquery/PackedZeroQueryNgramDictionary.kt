package com.kazumaproject.markdownhelperkeyboard.zeroquery

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32

internal const val ZERO_QUERY_NGRAM_ASSET_PATH = "mozc/zero_query/zero_query_ngram.dat"

enum class ZeroQueryNgramKind(val code: Int) {
    Bigram(0),
    Trigram(1),
    Curated(2),
    ParticleOrPunct(3),
    ;

    companion object {
        fun fromCode(code: Int): ZeroQueryNgramKind =
            values().firstOrNull { it.code == code }
                ?: error("Invalid ZeroQueryNgramKind code: $code")
    }
}

data class ZeroQueryNgramEntry(
    val value: String,
    val score: Int,
    val kind: ZeroQueryNgramKind,
)

/**
 * Zero-copy, 4-byte-aligned `ZQNG` v1 binary dictionary reader for Bigram & Trigram zero-query
 * next-word prediction.
 *
 * Keeps the raw asset byte array in place without materializing `String` pools or token lists on
 * the heap, and uses a `ThreadLocal` UTF-8 scratch buffer so binary searches allocate zero objects.
 */
class PackedZeroQueryNgramDictionary private constructor(
    private val bytes: ByteArray,
) {
    private val buffer: ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val stringCount: Int
    val keyCount: Int
    val edgeCount: Int
    private val stringBytesSize: Int
    private val offsetsPos: Int
    private val poolPos: Int
    private val keysPos: Int
    private val edgesPos: Int

    private val scratchKey = ThreadLocal.withInitial { ByteArray(96) }

    init {
        if (bytes.isEmpty()) {
            stringCount = 0
            keyCount = 0
            edgeCount = 0
            stringBytesSize = 0
            offsetsPos = 0
            poolPos = 0
            keysPos = 0
            edgesPos = 0
        } else {
            require(bytes.size >= HEADER_SIZE) { "Truncated ZQNG header: size=${bytes.size}" }
            require(buffer.getInt(0) == MAGIC) {
                "Invalid ZQNG magic: 0x${Integer.toHexString(buffer.getInt(0))}"
            }
            require(buffer.getInt(4) == VERSION) {
                "Unsupported ZQNG version: ${buffer.getInt(4)}"
            }
            stringCount = buffer.getInt(8)
            keyCount = buffer.getInt(12)
            edgeCount = buffer.getInt(16)
            stringBytesSize = buffer.getInt(20)
            val expectedCrc = buffer.getInt(24).toUInt().toLong()
            require(buffer.getInt(28) == 0) { "Unsupported ZQNG header flags" }

            require(stringCount in 1 until MAX_STRING_COUNT) { "Invalid ZQNG stringCount: $stringCount" }
            require(keyCount in 1..stringCount) { "Invalid ZQNG keyCount: $keyCount" }
            require(edgeCount >= keyCount) { "Invalid ZQNG edgeCount: $edgeCount" }
            require(stringBytesSize >= stringCount) { "Invalid ZQNG stringBytesSize: $stringBytesSize" }

            offsetsPos = HEADER_SIZE
            poolPos = offsetsPos + (stringCount + 1) * 4
            val paddedPool = (stringBytesSize + 3) and -4
            keysPos = poolPos + paddedPool
            edgesPos = keysPos + (keyCount + 1) * 8
            val expectedTotal = edgesPos + edgeCount * 4
            require(bytes.size == expectedTotal) {
                "ZQNG size mismatch: expected=$expectedTotal, actual=${bytes.size}"
            }

            val crc = CRC32().apply {
                update(bytes, HEADER_SIZE, bytes.size - HEADER_SIZE)
            }
            require(crc.value == expectedCrc) {
                "ZQNG CRC32 mismatch: expected=$expectedCrc, actual=${crc.value}"
            }
            require(
                buffer.getInt(offsetsPos) == 0 &&
                    buffer.getInt(offsetsPos + stringCount * 4) == stringBytesSize
            ) {
                "Invalid ZQNG string offset boundaries"
            }
            var prevOffset = 0
            for (i in 1..stringCount) {
                val nextOffset = buffer.getInt(offsetsPos + i * 4)
                require(nextOffset in prevOffset..stringBytesSize) {
                    "Non-monotonic ZQNG string offset at index $i: prev=$prevOffset, curr=$nextOffset"
                }
                prevOffset = nextOffset
            }
            require(
                buffer.getInt(keysPos + keyCount * 8) == stringCount &&
                    buffer.getInt(keysPos + keyCount * 8 + 4) == edgeCount
            ) {
                "Invalid ZQNG key table sentinel"
            }
            var prevKeyStrId = -1
            var prevEdgeStart = 0
            for (k in 0 until keyCount) {
                val keyStrId = buffer.getInt(keysPos + k * 8)
                val edgeStart = buffer.getInt(keysPos + k * 8 + 4)
                require(keyStrId in (prevKeyStrId + 1) until stringCount) {
                    "Invalid or unsorted ZQNG keyStringId at key $k: $keyStrId"
                }
                require(edgeStart in prevEdgeStart..edgeCount) {
                    "Non-monotonic ZQNG edgeStartIndex at key $k: $edgeStart"
                }
                prevKeyStrId = keyStrId
                prevEdgeStart = edgeStart
            }
        }
    }

    val isEmpty: Boolean
        get() = keyCount == 0

    fun lookup(key: String): List<ZeroQueryNgramEntry> {
        if (keyCount == 0 || key.isEmpty()) return emptyList()
        val direct = lookupExact(key)
        if (direct.isNotEmpty()) return direct

        val halfWidth = normalizeFullWidthAsciiOrNull(key) ?: return emptyList()
        return lookupExact(halfWidth)
    }

    private fun lookupExact(key: String): List<ZeroQueryNgramEntry> {
        val maxBytes = key.length * 3
        val scratch = if (maxBytes <= MAX_THREAD_LOCAL_SCRATCH_BYTES) {
            var cached = checkNotNull(scratchKey.get())
            if (cached.size < maxBytes) {
                cached = ByteArray(MAX_THREAD_LOCAL_SCRATCH_BYTES)
                scratchKey.set(cached)
            }
            cached
        } else {
            ByteArray(maxBytes)
        }
        val utf8Len = encodeUtf8Into(key, scratch)
        if (utf8Len <= 0) return emptyList()

        val keyIdx = binarySearchKey(scratch, utf8Len)
        if (keyIdx < 0) return emptyList()

        val startEdge = buffer.getInt(keysPos + keyIdx * 8 + 4)
        val endEdge = buffer.getInt(keysPos + (keyIdx + 1) * 8 + 4)
        require(startEdge in 0..endEdge && endEdge <= edgeCount) {
            "Corrupted ZQNG edge range: $startEdge..$endEdge (edgeCount=$edgeCount)"
        }
        if (startEdge == endEdge) return emptyList()

        val result = ArrayList<ZeroQueryNgramEntry>(endEdge - startEdge)
        for (edgeIdx in startEdge until endEdge) {
            val packed = buffer.getInt(edgesPos + edgeIdx * 4)
            val kindCode = (packed ushr 30) and 0x3
            val score = (packed ushr 18) and 0xfff
            val targetId = packed and 0x3ffff
            result += ZeroQueryNgramEntry(
                value = decodeString(targetId),
                score = score,
                kind = ZeroQueryNgramKind.fromCode(kindCode),
            )
        }
        return result
    }

    private fun binarySearchKey(targetUtf8: ByteArray, targetLen: Int): Int {
        var low = 0
        var high = keyCount - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val strId = buffer.getInt(keysPos + mid * 8)
            val cmp = comparePoolString(strId, targetUtf8, targetLen)
            when {
                cmp < 0 -> low = mid + 1
                cmp > 0 -> high = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    private fun comparePoolString(stringId: Int, query: ByteArray, queryLen: Int): Int {
        require(stringId in 0 until stringCount) { "Invalid ZQNG key stringId: $stringId" }
        val start = buffer.getInt(offsetsPos + stringId * 4)
        val end = buffer.getInt(offsetsPos + (stringId + 1) * 4)
        require(start in 0..end && end <= stringBytesSize) { "Corrupted ZQNG string offsets: $start..$end" }
        val poolLen = end - start
        val minLen = minOf(poolLen, queryLen)
        val base = poolPos + start
        for (i in 0 until minLen) {
            val a = bytes[base + i].toInt() and 0xff
            val b = query[i].toInt() and 0xff
            if (a != b) return a - b
        }
        return poolLen - queryLen
    }

    private fun decodeString(stringId: Int): String {
        require(stringId in 0 until stringCount) { "Invalid ZQNG target stringId: $stringId" }
        val start = buffer.getInt(offsetsPos + stringId * 4)
        val end = buffer.getInt(offsetsPos + (stringId + 1) * 4)
        require(start in 0..end && end <= stringBytesSize) { "Corrupted ZQNG string offsets: $start..$end" }
        return String(bytes, poolPos + start, end - start, StandardCharsets.UTF_8)
    }

    private fun encodeUtf8Into(str: String, dst: ByteArray): Int {
        var pos = 0
        var i = 0
        while (i < str.length) {
            val ch = str[i]
            val cp = if (ch.isHighSurrogate() && i + 1 < str.length && str[i + 1].isLowSurrogate()) {
                Character.toCodePoint(ch, str[++i])
            } else if (ch.isSurrogate()) {
                return -1
            } else {
                ch.code
            }
            when {
                cp < 0x80 -> dst[pos++] = cp.toByte()
                cp < 0x800 -> {
                    dst[pos++] = (0xc0 or (cp ushr 6)).toByte()
                    dst[pos++] = (0x80 or (cp and 0x3f)).toByte()
                }
                cp < 0x10000 -> {
                    dst[pos++] = (0xe0 or (cp ushr 12)).toByte()
                    dst[pos++] = (0x80 or ((cp ushr 6) and 0x3f)).toByte()
                    dst[pos++] = (0x80 or (cp and 0x3f)).toByte()
                }
                else -> {
                    dst[pos++] = (0xf0 or (cp ushr 18)).toByte()
                    dst[pos++] = (0x80 or ((cp ushr 12) and 0x3f)).toByte()
                    dst[pos++] = (0x80 or ((cp ushr 6) and 0x3f)).toByte()
                    dst[pos++] = (0x80 or (cp and 0x3f)).toByte()
                }
            }
            i++
        }
        return pos
    }

    private fun normalizeFullWidthAsciiOrNull(key: String): String? {
        var changed = false
        for (i in key.indices) {
            val c = key[i].code
            if (c in 0xFF01..0xFF5E) {
                changed = true
                break
            }
        }
        if (!changed) return null
        val sb = StringBuilder(key.length)
        for (i in key.indices) {
            val c = key[i].code
            if (c in 0xFF01..0xFF5E) {
                sb.append((c - 0xFEE0).toChar())
            } else {
                sb.append(key[i])
            }
        }
        return sb.toString()
    }

    companion object {
        const val MAGIC: Int = 0x474E515A
        const val VERSION: Int = 1
        const val HEADER_SIZE: Int = 32
        const val MAX_STRING_COUNT: Int = 1 shl 18
        private const val MAX_THREAD_LOCAL_SCRATCH_BYTES: Int = 256

        val EMPTY: PackedZeroQueryNgramDictionary = PackedZeroQueryNgramDictionary(ByteArray(0))

        fun read(bytes: ByteArray): PackedZeroQueryNgramDictionary =
            if (bytes.isEmpty()) EMPTY else PackedZeroQueryNgramDictionary(bytes)
    }
}
