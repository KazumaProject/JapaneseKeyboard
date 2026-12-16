package com.kazumaproject.markdownhelperkeyboard.converter

import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object ConnectionMatrix {
    interface CostTable {
        val matrixSize: Int
        val entryCount: Int
        val nativeHandle: Long get() = 0L
        val isNativeHandleReleased: Boolean get() = false
        fun releaseNativeHandle() {}
        fun cost(rid: Int, lid: Int): Int
    }

    fun inferMatrixSize(connectionIdsSize: Int): Int? {
        if (connectionIdsSize <= 0) return null
        val matrixSize = sqrt(connectionIdsSize.toDouble()).toInt()
        return if (matrixSize.toLong() * matrixSize.toLong() == connectionIdsSize.toLong()) {
            matrixSize
        } else {
            null
        }
    }

    fun inferMatrixSize(connectionIds: ShortArray): Int? =
        inferMatrixSize(connectionIds.size)

    fun fromShortArray(
        connectionIds: ShortArray,
        matrixSize: Int = inferMatrixSize(connectionIds)
            ?: error("connectionId.dat size ${connectionIds.size} is not a valid square matrix"),
    ): CostTable = ShortArrayCostTable(connectionIds, matrixSize)

    fun fromCompactInputStream(input: InputStream): CostTable =
        CompactCostTable(input.readBytes())

    fun fromCompactInputStreams(data: InputStream, index: InputStream): CostTable =
        CompactCostTable(
            data.readBytes(),
            readCompactIndex(ByteBuffer.wrap(index.readBytes())),
        )

    private class ShortArrayCostTable(
        private val connectionIds: ShortArray,
        override val matrixSize: Int,
    ) : CostTable {
        override val entryCount: Int = connectionIds.size
        @Volatile
        private var nativeHandleInitialized: Boolean = false

        @Volatile
        private var nativeHandleReleased: Boolean = false

        @Volatile
        private var cachedNativeHandle: Long = 0L

        private var trackedNativeHandleRef: ConverterNativeBridge.OwnedNativeHandleRef? = null

        override val isNativeHandleReleased: Boolean
            get() = nativeHandleReleased

        override val nativeHandle: Long
            get() {
                if (!ConverterNativeBridge.isAvailable || nativeHandleReleased) return 0L
                if (nativeHandleInitialized) return cachedNativeHandle
                synchronized(this) {
                    if (nativeHandleReleased) return 0L
                    if (nativeHandleInitialized) return cachedNativeHandle
                    val handle = runCatching {
                        ConverterNativeBridge.nativeCreateDenseConnectionMatrix(connectionIds, matrixSize)
                    }.getOrDefault(0L)
                    cachedNativeHandle = handle
                    if (handle != 0L) {
                        trackedNativeHandleRef = ConverterNativeBridge.trackOwnedNativeHandle(
                            owner = this,
                            handle = handle,
                            releaser = { ConverterNativeBridge.nativeReleaseConnectionMatrix(it) },
                        )
                    }
                    nativeHandleInitialized = true
                    return cachedNativeHandle
                }
            }

        override fun releaseNativeHandle() {
            val (handleToRelease, trackedRef) = synchronized(this) {
                nativeHandleReleased = true
                nativeHandleInitialized = true
                val h = cachedNativeHandle
                cachedNativeHandle = 0L
                val ref = trackedNativeHandleRef
                trackedNativeHandleRef = null
                h to ref
            }
            if (trackedRef != null) {
                ConverterNativeBridge.releaseTrackedNativeHandle(trackedRef)
            } else if (handleToRelease != 0L && ConverterNativeBridge.isNativeLibraryLoaded) {
                runCatching { ConverterNativeBridge.nativeReleaseConnectionMatrix(handleToRelease) }
            }
        }

        override fun cost(rid: Int, lid: Int): Int {
            val index = indexOf(rid, lid, matrixSize, entryCount)
            return connectionIds[index].toInt()
        }
    }

    /**
     * Exact, non-quantized port of Mozc's compressed Connector layout.
     *
     * Each row stores its most frequent cost as a default. Two succinct bit vectors identify
     * the exceptional cells, followed by the original UInt16 cost values. No candidate, POS or
     * cost information is discarded.
     */
    private class CompactCostTable(
        data: ByteArray,
        precomputed: CompactIndex? = null,
    ) : CostTable {
        override val matrixSize: Int
        override val entryCount: Int

        private class JavaBackingData(
            val data: ByteArray,
            val defaultCosts: ShortArray,
            val chunkBitsOffsets: IntArray,
            val compactBitsOffsets: IntArray,
            val valuesOffsets: IntArray,
            val chunkRankStarts: IntArray,
            val compactRankStarts: IntArray,
            val rankPrefixes: IntArray,
            val cacheKeys: IntArray = IntArray(CACHE_SIZE) { -1 },
            val cacheValues: IntArray = IntArray(CACHE_SIZE),
        )

        private val resolution: Int
        private val chunkBitsSize: Int
        @Volatile
        private var javaData: JavaBackingData?

        @Volatile
        private var nativeHandleInitialized: Boolean = false

        @Volatile
        private var nativeHandleReleased: Boolean = false

        @Volatile
        private var cachedNativeHandle: Long = 0L

        private var trackedNativeHandleRef: ConverterNativeBridge.OwnedNativeHandleRef? = null

        override val isNativeHandleReleased: Boolean
            get() = nativeHandleReleased

        override val nativeHandle: Long
            get() {
                if (!ConverterNativeBridge.isAvailable || nativeHandleReleased) return 0L
                if (nativeHandleInitialized) return cachedNativeHandle
                synchronized(this) {
                    if (nativeHandleReleased) return 0L
                    if (nativeHandleInitialized) return cachedNativeHandle
                    val backing = javaData
                    val handle = if (backing != null) {
                        runCatching {
                            ConverterNativeBridge.nativeCreateCompactConnectionMatrix(
                                data = backing.data,
                                matrixSize = matrixSize,
                                chunkBitsSize = chunkBitsSize,
                                defaultCosts = backing.defaultCosts,
                                chunkBitsOffsets = backing.chunkBitsOffsets,
                                compactBitsOffsets = backing.compactBitsOffsets,
                                valuesOffsets = backing.valuesOffsets,
                                chunkRankStarts = backing.chunkRankStarts,
                                compactRankStarts = backing.compactRankStarts,
                                rankPrefixes = backing.rankPrefixes,
                            )
                        }.getOrDefault(0L)
                    } else {
                        0L
                    }
                    cachedNativeHandle = handle
                    if (handle != 0L) {
                        trackedNativeHandleRef = ConverterNativeBridge.trackOwnedNativeHandle(
                            owner = this,
                            handle = handle,
                            releaser = { ConverterNativeBridge.nativeReleaseConnectionMatrix(it) },
                        )
                    }
                    nativeHandleInitialized = true
                    if (handle != 0L && !ConverterNativeBridge.keepJavaCopiesForTest) {
                        // Release duplicate Java copies atomically now that C++ owns the compact matrix.
                        this.javaData = null
                    }
                    return cachedNativeHandle
                }
            }

        override fun releaseNativeHandle() {
            val (handleToRelease, trackedRef) = synchronized(this) {
                nativeHandleReleased = true
                nativeHandleInitialized = true
                val h = cachedNativeHandle
                cachedNativeHandle = 0L
                val ref = trackedNativeHandleRef
                trackedNativeHandleRef = null
                h to ref
            }
            if (trackedRef != null) {
                ConverterNativeBridge.releaseTrackedNativeHandle(trackedRef)
            } else if (handleToRelease != 0L && ConverterNativeBridge.isNativeLibraryLoaded) {
                runCatching { ConverterNativeBridge.nativeReleaseConnectionMatrix(handleToRelease) }
            }
        }

        init {
            require(data.size >= HEADER_SIZE) { "Compact connection matrix header is truncated" }
            require(readUInt16(data, 0) == MAGIC) {
                "Invalid compact connection matrix magic: ${readUInt16(data, 0)}"
            }
            resolution = readUInt16(data, 2)
            require(resolution == 1) {
                "Only exact compact connection matrices are supported: resolution=$resolution"
            }
            val rSize = readUInt16(data, 4)
            val lSize = readUInt16(data, 6)
            require(rSize > 0 && rSize == lSize) {
                "Compact connection matrix must be a non-empty square: rSize=$rSize lSize=$lSize"
            }
            matrixSize = rSize
            entryCount = rSize * lSize
            if (precomputed != null) {
                require(precomputed.matrixSize == matrixSize) {
                    "Compact connection index matrix size mismatch"
                }
                require(precomputed.entryCount == entryCount) {
                    "Compact connection index entry count mismatch"
                }
                require(precomputed.defaultCosts.size == matrixSize) {
                    "Compact connection default-cost size mismatch"
                }
                listOf(
                    precomputed.chunkBitsOffsets,
                    precomputed.compactBitsOffsets,
                    precomputed.valuesOffsets,
                    precomputed.chunkRankStarts,
                    precomputed.compactRankStarts,
                ).forEach { values ->
                    require(values.size == matrixSize) {
                        "Compact connection row-index size mismatch"
                    }
                }
                precomputed.chunkBitsOffsets.forEach { requireAvailable(data, it, precomputed.chunkBitsSize) }
                precomputed.compactBitsOffsets.forEach { requireAvailable(data, it, 0) }
                precomputed.valuesOffsets.forEach { requireAvailable(data, it, 0) }
                require(
                    precomputed.chunkRankStarts.all { it in precomputed.rankPrefixes.indices } &&
                        precomputed.compactRankStarts.all { it in precomputed.rankPrefixes.indices },
                ) { "Compact connection rank index is out of range" }
                chunkBitsSize = precomputed.chunkBitsSize
                javaData = JavaBackingData(
                    data = data,
                    defaultCosts = precomputed.defaultCosts,
                    chunkBitsOffsets = precomputed.chunkBitsOffsets,
                    compactBitsOffsets = precomputed.compactBitsOffsets,
                    valuesOffsets = precomputed.valuesOffsets,
                    chunkRankStarts = precomputed.chunkRankStarts,
                    compactRankStarts = precomputed.compactRankStarts,
                    rankPrefixes = precomputed.rankPrefixes,
                )
            } else {
                val defaultCosts = ShortArray(matrixSize)
                var cursor = HEADER_SIZE
                defaultCosts.indices.forEach { index ->
                    requireAvailable(data, cursor, Short.SIZE_BYTES)
                    defaultCosts[index] = readUInt16(data, cursor).toShort()
                    cursor += Short.SIZE_BYTES
                }
                if ((matrixSize and 1) != 0) {
                    requireAvailable(data, cursor, Short.SIZE_BYTES)
                    cursor += Short.SIZE_BYTES
                }

                val chunkBitCount = (matrixSize + 7) / 8
                chunkBitsSize = ((chunkBitCount + 31) / 32) * Int.SIZE_BYTES
                val chunkBitsOffsets = IntArray(matrixSize)
                val compactBitsOffsets = IntArray(matrixSize)
                val valuesOffsets = IntArray(matrixSize)
                val compactBitsSizes = IntArray(matrixSize)
                for (rid in 0 until matrixSize) {
                    requireAvailable(data, cursor, 2 * Short.SIZE_BYTES)
                    val compactBitsSize = readUInt16(data, cursor)
                    val valuesSize = readUInt16(data, cursor + Short.SIZE_BYTES)
                    require(compactBitsSize % Int.SIZE_BYTES == 0) {
                        "Compact bit vector for row $rid is not 32-bit aligned: $compactBitsSize"
                    }
                    require(valuesSize % Short.SIZE_BYTES == 0) {
                        "Compact values for row $rid are not UInt16 aligned: $valuesSize"
                    }
                    cursor += 2 * Short.SIZE_BYTES
                    requireAvailable(data, cursor, chunkBitsSize + compactBitsSize + valuesSize)
                    chunkBitsOffsets[rid] = cursor
                    cursor += chunkBitsSize
                    compactBitsOffsets[rid] = cursor
                    compactBitsSizes[rid] = compactBitsSize
                    cursor += compactBitsSize
                    valuesOffsets[rid] = cursor
                    cursor += valuesSize
                }
                require(cursor == data.size) {
                    "Compact connection matrix has trailing bytes: parsed=$cursor size=${data.size}"
                }

                val rankBuilder = IntArrayBuilder()
                val chunkRankStarts = IntArray(matrixSize)
                val compactRankStarts = IntArray(matrixSize)
                for (rid in 0 until matrixSize) {
                    chunkRankStarts[rid] = rankBuilder.size
                    appendRankPrefixes(data, chunkBitsOffsets[rid], chunkBitsSize, rankBuilder)
                    compactRankStarts[rid] = rankBuilder.size
                    appendRankPrefixes(data, compactBitsOffsets[rid], compactBitsSizes[rid], rankBuilder)
                }
                javaData = JavaBackingData(
                    data = data,
                    defaultCosts = defaultCosts,
                    chunkBitsOffsets = chunkBitsOffsets,
                    compactBitsOffsets = compactBitsOffsets,
                    valuesOffsets = valuesOffsets,
                    chunkRankStarts = chunkRankStarts,
                    compactRankStarts = compactRankStarts,
                    rankPrefixes = rankBuilder.toIntArray(),
                )
            }
        }

        override fun cost(rid: Int, lid: Int): Int {
            indexOf(rid, lid, matrixSize, entryCount)
            val backing = javaData
            val nativeCost = ConverterNativeBridge.withNativeReadLock {
                val h = if (nativeHandleInitialized) cachedNativeHandle else 0L
                if (h != 0L && (!ConverterNativeBridge.forceKotlinFallbackForTest || backing == null)) {
                    ConverterNativeBridge.nativeConnectionCost(h, rid, lid)
                } else {
                    null
                }
            }
            if (nativeCost != null) {
                return nativeCost
            }
            if (backing == null) {
                if (nativeHandleReleased) {
                    throw java.util.concurrent.CancellationException(
                        "ConnectionMatrix native handle was released during dictionary reload"
                    )
                }
                return 0
            }
            val key = (rid shl 16) or lid
            val bucket = (3 * rid + lid) and CACHE_MASK
            val firstKey = backing.cacheKeys[bucket]
            if (firstKey == key) {
                val cached = backing.cacheValues[bucket]
                if (backing.cacheKeys[bucket] == firstKey) return cached
            }
            val value = lookupCost(backing, rid, lid)
            // Cost is written before its key and the read path verifies the key twice. This keeps
            // concurrent readers exact without allocating an AtomicLongArray for the hot cache.
            backing.cacheValues[bucket] = value
            backing.cacheKeys[bucket] = key
            return value
        }

        private fun lookupCost(backing: JavaBackingData, rid: Int, lid: Int): Int {
            val chunkBitPosition = lid / 8
            val chunkOffset = backing.chunkBitsOffsets[rid]
            if (!getBit(backing.data, chunkOffset, chunkBitPosition)) {
                return backing.defaultCosts[rid].toInt() and 0xFFFF
            }
            val compactBitPosition =
                rank1(
                    backing = backing,
                    dataOffset = chunkOffset,
                    bitPosition = chunkBitPosition,
                    rankStart = backing.chunkRankStarts[rid],
                ) * 8 + lid % 8
            val compactOffset = backing.compactBitsOffsets[rid]
            if (!getBit(backing.data, compactOffset, compactBitPosition)) {
                return backing.defaultCosts[rid].toInt() and 0xFFFF
            }
            val valuePosition = rank1(
                backing = backing,
                dataOffset = compactOffset,
                bitPosition = compactBitPosition,
                rankStart = backing.compactRankStarts[rid],
            )
            return readUInt16(backing.data, backing.valuesOffsets[rid] + valuePosition * Short.SIZE_BYTES) * resolution
        }

        private fun rank1(
            backing: JavaBackingData,
            dataOffset: Int,
            bitPosition: Int,
            rankStart: Int,
        ): Int {
            val bytePosition = bitPosition / Byte.SIZE_BITS
            val rankBlock = bytePosition / RANK_BLOCK_BYTES
            var result = backing.rankPrefixes[rankStart + rankBlock]
            val firstWord = rankBlock * RANK_BLOCK_BYTES / Int.SIZE_BYTES
            val lastFullWord = bitPosition / Int.SIZE_BITS
            for (wordIndex in firstWord until lastFullWord) {
                result += Integer.bitCount(readInt32(backing.data, dataOffset + wordIndex * Int.SIZE_BYTES))
            }
            val remainingBits = bitPosition and (Int.SIZE_BITS - 1)
            if (remainingBits > 0) {
                val mask = (1L shl remainingBits) - 1L
                result += Integer.bitCount(
                    readInt32(backing.data, dataOffset + lastFullWord * Int.SIZE_BYTES) and mask.toInt(),
                )
            }
            return result
        }

        private fun appendRankPrefixes(
            bytes: ByteArray,
            dataOffset: Int,
            byteSize: Int,
            destination: IntArrayBuilder,
        ) {
            var cumulative = 0
            var blockOffset = 0
            while (blockOffset < byteSize) {
                destination.add(cumulative)
                val blockEnd = minOf(blockOffset + RANK_BLOCK_BYTES, byteSize)
                var wordOffset = blockOffset
                while (wordOffset < blockEnd) {
                    cumulative += Integer.bitCount(readInt32(bytes, dataOffset + wordOffset))
                    wordOffset += Int.SIZE_BYTES
                }
                blockOffset = blockEnd
            }
        }

        private fun getBit(bytes: ByteArray, offset: Int, position: Int): Boolean =
            ((bytes[offset + position / Byte.SIZE_BITS].toInt() ushr (position and 7)) and 1) != 0

        private fun readUInt16(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8)

        private fun readInt32(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)

        private fun requireAvailable(bytes: ByteArray, offset: Int, byteCount: Int) {
            require(offset >= 0 && byteCount >= 0 && offset <= bytes.size - byteCount) {
                "Compact connection matrix is truncated at offset=$offset bytes=$byteCount size=${bytes.size}"
            }
        }
    }

    private data class CompactIndex(
        val matrixSize: Int,
        val entryCount: Int,
        val chunkBitsSize: Int,
        val defaultCosts: ShortArray,
        val chunkBitsOffsets: IntArray,
        val compactBitsOffsets: IntArray,
        val valuesOffsets: IntArray,
        val chunkRankStarts: IntArray,
        val compactRankStarts: IntArray,
        val rankPrefixes: IntArray,
    )

    private fun readCompactIndex(data: ByteBuffer): CompactIndex {
        val input = data.duplicate().order(ByteOrder.BIG_ENDIAN)
        fun requireRemaining(byteCount: Int) {
            require(byteCount >= 0 && input.remaining() >= byteCount) {
                "Truncated compact connection index: need=$byteCount remaining=${input.remaining()}"
            }
        }
        fun readInt(): Int {
            requireRemaining(Int.SIZE_BYTES)
            return input.int
        }
        fun readIntArray(): IntArray {
            val size = readInt()
            require(size >= 0 && size <= input.remaining() / Int.SIZE_BYTES) {
                "Invalid compact connection IntArray size: $size"
            }
            return IntArray(size) { readInt() }
        }
        fun readShortArray(): ShortArray {
            val size = readInt()
            require(size >= 0 && size <= input.remaining() / Short.SIZE_BYTES) {
                "Invalid compact connection ShortArray size: $size"
            }
            return ShortArray(size) {
                requireRemaining(Short.SIZE_BYTES)
                input.short
            }
        }

        require(readInt() == INDEX_MAGIC) { "Invalid compact connection index magic" }
        require(readInt() == INDEX_VERSION) { "Unsupported compact connection index version" }
        val result = CompactIndex(
            matrixSize = readInt(),
            entryCount = readInt(),
            chunkBitsSize = readInt(),
            defaultCosts = readShortArray(),
            chunkBitsOffsets = readIntArray(),
            compactBitsOffsets = readIntArray(),
            valuesOffsets = readIntArray(),
            chunkRankStarts = readIntArray(),
            compactRankStarts = readIntArray(),
            rankPrefixes = readIntArray(),
        )
        require(!input.hasRemaining()) {
            "Compact connection index has ${input.remaining()} trailing bytes"
        }
        return result
    }

    private class IntArrayBuilder(initialCapacity: Int = 4096) {
        private var values = IntArray(initialCapacity)
        var size: Int = 0
            private set

        fun add(value: Int) {
            if (size == values.size) {
                values = values.copyOf((values.size * 2).coerceAtLeast(1))
            }
            values[size++] = value
        }

        fun toIntArray(): IntArray = values.copyOf(size)
    }

    private fun indexOf(
        rid: Int,
        lid: Int,
        matrixSize: Int,
        entryCount: Int,
    ): Int {
        require(matrixSize > 0) { "connectionMatrixSize must be positive: $matrixSize" }
        require(rid in 0 until matrixSize && lid in 0 until matrixSize) {
            "connection id out of range: rid=$rid, lid=$lid, matrixSize=$matrixSize"
        }
        val index = rid * matrixSize + lid
        require(index in 0 until entryCount) {
            "connection index out of range: index=$index, size=$entryCount, matrixSize=$matrixSize"
        }
        return index
    }

    private const val MAGIC = 0xCDAB
    private const val INDEX_MAGIC = 0x4B434931
    private const val INDEX_VERSION = 1
    private const val HEADER_SIZE = 8
    private const val RANK_BLOCK_BYTES = 32
    private const val CACHE_SIZE = 1024
    private const val CACHE_MASK = CACHE_SIZE - 1
}
