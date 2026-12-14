package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays

/**
 * Phase 2 Markov-preserving lexical co-occurrence edge scorer for [FindPath.forwardDp] and
 * [FindPath.backwardAStar].
 *
 * - Lite Edition always uses [NO_OP] (0 B asset, 0 RAM, 0 CPU).
 * - Full Edition uses [Int8BilinearLexicalEdgeScorer] backed by `assets/lattice/lex_bigram_int8.bin`
 *   (~2.8 MiB Hybrid Exact Sparse PPMI + INT8 Low-Rank SVD trained on general Japanese prose).
 */
interface LexicalEdgeScorer {
    val isReady: Boolean

    /** Identity/version signature folded into `ForwardDpCache` so swaps invalidate safely. */
    val versionHash: Int

    /** Optional native C++ handle for zero-JNI-overhead scoring inside `NativeViterbiAStar`. */
    val nativeHandle: Long get() = 0L

    /** Optional native C++ vocabulary hash table handle for resident C++ conversion sessions. */
    val nativeVocabHandle: Long get() = 0L

    /** Zero-allocation vocabulary lookup; returns `-1` for OOV / functional words. */
    fun lookupId(surface: String): Int

    /**
     * True for functional particles and short adverbs across which the preceding content word's
     * lexical ID is propagated (`雨 -> が -> 降っ`, `風邪 -> を -> 早く -> 治し`, `税金 -> を -> 期限`).
     */
    fun isBridgeToken(surface: String): Boolean

    /**
     * Returns Viterbi cost adjustment for transition `prevLexId -> currLexId`:
     * negative values reward strong semantic co-occurrence; `0` for neutral/OOV pairs.
     */
    fun edgeCost(prevLexId: Int, currLexId: Int): Int

    companion object {
        val NO_OP: LexicalEdgeScorer = object : LexicalEdgeScorer {
            override val isReady: Boolean = false
            override val versionHash: Int = 0
            override fun lookupId(surface: String): Int = -1
            override fun isBridgeToken(surface: String): Boolean = false
            override fun edgeCost(prevLexId: Int, currLexId: Int): Int = 0
        }

        /** Must stay synchronized with `BRIDGE_TOKENS` in `train_lex_bigram.py`. */
        val BRIDGE_TOKENS: Set<String> = setOf(
            "は", "が", "を", "に", "で", "の", "と", "て", "も", "へ", "や", "な", "か",
            "まで", "から", "より", "ので", "のに", "には", "では", "へと", "にて", "って",
            "よく", "早く", "速く", "すぐ", "ちょうど", "とても", "かなり", "少し", "もっと",
            "また", "もう", "まだ", "ちゃんと", "しっかり", "ずっと", "いつも",
        )

        /** Bit-exact match with Python `fnv1a_64_utf16` (UTF-16 Char stream, sentinel 0 -> 1). */
        fun fnv1a64Utf16(s: String): Long {
            var h = -3750763034362895579L // 0xCBF29CE484222325UL
            for (i in 0 until s.length) {
                h = h xor s[i].code.toLong()
                h *= 1099511628211L // 0x100000001B3L
            }
            return if (h == 0L) 1L else h
        }
    }
}

/**
 * Pure-Kotlin, zero-allocation Hybrid Lexical Co-occurrence Scorer (`SLXB` v2 binary format):
 *
 *  - **Tier 1 (Exact Sparse PPMI)**: Sorted 32-bit packed keys `(prevLexId << 15) | currLexId`
 *    mapped to `uint8` quantized PPMI (`[0..maxPpmi]`) for the strongest observed collocations
 *    (`雨->降っ`, `風邪->治し`, `薬->効き`, `医者->診`, `服->サイズ`, `地震->起き`, `服->着`).
 *  - **Tier 2 (INT8 Low-Rank SVD Fallback)**: Per-row INT8 quantized truncated SVD embeddings
 *    (`U`, `V` of shape `[V, dim]`) for smooth semantic generalization on unseen/rarer pairs.
 *
 * Returns a strictly non-positive Viterbi cost bonus (`[-maxBonusCost, 0]`) so unobserved valid
 * clean phrases (e.g., Suite D5) are never penalized.
 */
class Int8BilinearLexicalEdgeScorer(
    val vocabSize: Int,
    val dim: Int,
    private val hashTable: LongArray,
    private val idTable: ShortArray,
    private var exactKeys: IntArray,
    private var exactVals: ByteArray,
    private val maxPpmi: Float,
    private var uQuant: ByteArray,
    private var uScale: FloatArray,
    private var vQuant: ByteArray,
    private var vScale: FloatArray,
    private val neutralBias: Float = DEFAULT_NEUTRAL_BIAS,
    private val costScale: Float = DEFAULT_COST_SCALE,
    private val maxBonusCost: Int = DEFAULT_MAX_BONUS_COST,
    private val maxPenaltyCost: Int = DEFAULT_MAX_PENALTY_COST,
    private val svdFallbackWeight: Float = DEFAULT_SVD_FALLBACK_WEIGHT,
) : LexicalEdgeScorer {

    private val tableMask: Int = hashTable.size - 1
    private val ppmiUnit: Float = maxPpmi / 255.0f

    override val isReady: Boolean = vocabSize > 0 && dim > 0
    override val versionHash: Int =
        (((vocabSize * 31 + dim) * 31 + exactKeys.size) * 31 + neutralBias.toBits()) * 31 + costScale.toBits()

    @Volatile
    private var nativeHandleInitialized: Boolean = false

    @Volatile
    private var cachedNativeHandle: Long = 0L

    @Volatile
    private var nativeHandleRef: ConverterNativeBridge.OwnedNativeHandleRef? = null

    @Volatile
    private var nativeVocabInitialized: Boolean = false

    @Volatile
    private var cachedNativeVocabHandle: Long = 0L

    @Volatile
    private var nativeVocabHandleRef: ConverterNativeBridge.OwnedNativeHandleRef? = null

    override val nativeVocabHandle: Long
        get() {
            if (!isReady || !ConverterNativeBridge.isAvailable) return 0L
            if (nativeVocabInitialized) return cachedNativeVocabHandle
            synchronized(this) {
                if (nativeVocabInitialized) return cachedNativeVocabHandle
                val handle = runCatching {
                    ConverterNativeBridge.nativeCreateLexicalVocab(hashTable, idTable)
                }.getOrDefault(0L)
                cachedNativeVocabHandle = handle
                nativeVocabHandleRef = ConverterNativeBridge.trackOwnedNativeHandle(
                    owner = this,
                    handle = handle,
                    releaser = ConverterNativeBridge::nativeReleaseLexicalVocab,
                )
                nativeVocabInitialized = true
                return cachedNativeVocabHandle
            }
        }

    override val nativeHandle: Long
        get() {
            if (!isReady || !ConverterNativeBridge.isAvailable) return 0L
            if (nativeHandleInitialized) return cachedNativeHandle
            synchronized(this) {
                if (nativeHandleInitialized) return cachedNativeHandle
                val handle = runCatching {
                    ConverterNativeBridge.nativeCreateLexicalScorer(
                        vocabSize = vocabSize,
                        dim = dim,
                        exactKeys = exactKeys,
                        exactVals = exactVals,
                        maxPpmi = maxPpmi,
                        uQuant = uQuant,
                        uScale = uScale,
                        vQuant = vQuant,
                        vScale = vScale,
                        neutralBias = neutralBias,
                        costScale = costScale,
                        maxBonusCost = maxBonusCost,
                        maxPenaltyCost = maxPenaltyCost,
                        svdFallbackWeight = svdFallbackWeight,
                        svdMinScore = DEFAULT_SVD_MIN_SCORE,
                    )
                }.getOrDefault(0L)
                cachedNativeHandle = handle
                nativeHandleRef = ConverterNativeBridge.trackOwnedNativeHandle(
                    owner = this,
                    handle = handle,
                    releaser = ConverterNativeBridge::nativeReleaseLexicalScorer,
                )
                nativeHandleInitialized = true
                if (handle != 0L && !ConverterNativeBridge.keepJavaCopiesForTest) {
                    // Release duplicate Java scoring arrays now that C++ owns them.
                    exactKeys = IntArray(0)
                    exactVals = ByteArray(0)
                    uQuant = ByteArray(0)
                    uScale = FloatArray(0)
                    vQuant = ByteArray(0)
                    vScale = FloatArray(0)
                }
                return cachedNativeHandle
            }
        }

    @Volatile
    private var nativeHandlesReleased: Boolean = false

    fun releaseNativeHandles() {
        val scorerRef: ConverterNativeBridge.OwnedNativeHandleRef?
        val vocabRef: ConverterNativeBridge.OwnedNativeHandleRef?
        synchronized(this) {
            nativeHandlesReleased = true
            scorerRef = nativeHandleRef
            nativeHandleRef = null
            cachedNativeHandle = 0L
            nativeHandleInitialized = true
            vocabRef = nativeVocabHandleRef
            nativeVocabHandleRef = null
            cachedNativeVocabHandle = 0L
            nativeVocabInitialized = true
        }
        ConverterNativeBridge.releaseTrackedNativeHandle(scorerRef)
        ConverterNativeBridge.releaseTrackedNativeHandle(vocabRef)
    }

    override fun lookupId(surface: String): Int {
        if (surface.isEmpty() || surface.length > 8) return -1
        val h = LexicalEdgeScorer.fnv1a64Utf16(surface)
        var slot = (h and tableMask.toLong()).toInt()
        while (true) {
            val stored = hashTable[slot]
            if (stored == h) return idTable[slot].toInt()
            if (stored == 0L) return -1
            slot = (slot + 1) and tableMask
        }
    }

    override fun isBridgeToken(surface: String): Boolean =
        surface.length <= 4 && surface in LexicalEdgeScorer.BRIDGE_TOKENS

    fun rawDot(prevLexId: Int, currLexId: Int): Float {
        if (prevLexId < 0 || currLexId < 0 || prevLexId >= vocabSize || currLexId >= vocabSize) {
            return 0f
        }
        val uOff = prevLexId * dim
        val vOff = currLexId * dim
        var acc = 0
        for (d in 0 until dim) {
            acc += uQuant[uOff + d].toInt() * vQuant[vOff + d].toInt()
        }
        return acc * (uScale[prevLexId] * vScale[currLexId])
    }

    fun scorePpmi(prevLexId: Int, currLexId: Int): Float {
        if (prevLexId < 0 || currLexId < 0 || prevLexId >= vocabSize || currLexId >= vocabSize) {
            return 0f
        }
        if (nativeHandlesReleased) return 0f
        if (exactKeys.isNotEmpty()) {
            val key = (prevLexId shl 15) or currLexId
            val idx = Arrays.binarySearch(exactKeys, key)
            if (idx >= 0) {
                return (exactVals[idx].toInt() and 0xFF) * ppmiUnit
            }
        }
        if (uQuant.isEmpty() || vQuant.isEmpty() || uScale.isEmpty() || vScale.isEmpty()) {
            return 0f
        }
        val dot = rawDot(prevLexId, currLexId)
        val svdScore = dot * svdFallbackWeight
        return if (svdScore >= DEFAULT_SVD_MIN_SCORE) svdScore else 0f
    }

    override fun edgeCost(prevLexId: Int, currLexId: Int): Int {
        if (prevLexId < 0 || currLexId < 0 || nativeHandlesReleased) return 0
        if (nativeHandleInitialized && (!ConverterNativeBridge.forceKotlinFallbackForTest || uQuant.isEmpty())) {
            val nativeCost = ConverterNativeBridge.withNativeReadLock {
                val h = if (!nativeHandlesReleased) cachedNativeHandle else 0L
                if (h != 0L) ConverterNativeBridge.nativeLexicalEdgeCost(h, prevLexId, currLexId) else null
            }
            if (nativeCost != null) return nativeCost
        }
        if (nativeHandlesReleased) return 0
        val ppmi = scorePpmi(prevLexId, currLexId)
        val shifted = ppmi - neutralBias
        if (shifted <= 0f && maxPenaltyCost <= 0) return 0
        val rawCost = (-shifted * costScale).toInt()
        return rawCost.coerceIn(-maxBonusCost, maxPenaltyCost)
    }

    companion object {
        const val ASSET_PATH: String = "lattice/lex_bigram_int8.bin"
        private const val MAGIC: Int = 0x42584C53 // "SLXB" in little-endian
        private const val EXPECTED_VERSION: Int = 2

        const val DEFAULT_NEUTRAL_BIAS: Float = 0.0f
        const val DEFAULT_COST_SCALE: Float = 220.0f
        const val DEFAULT_MAX_BONUS_COST: Int = 1400
        const val DEFAULT_MAX_PENALTY_COST: Int = 0
        const val DEFAULT_SVD_FALLBACK_WEIGHT: Float = 0.5f
        /** Minimum Tier-2 SVD score required to emit a bonus; suppresses low-rank noise (`名前->中` = 0.65). */
        const val DEFAULT_SVD_MIN_SCORE: Float = 1.0f

        fun fromFile(
            file: File,
            neutralBias: Float = DEFAULT_NEUTRAL_BIAS,
            costScale: Float = DEFAULT_COST_SCALE,
            maxBonusCost: Int = DEFAULT_MAX_BONUS_COST,
            maxPenaltyCost: Int = DEFAULT_MAX_PENALTY_COST,
        ): Int8BilinearLexicalEdgeScorer {
            FileInputStream(file).use { fis ->
                return fromStream(
                    input = BufferedInputStream(fis, 64 * 1024),
                    neutralBias = neutralBias,
                    costScale = costScale,
                    maxBonusCost = maxBonusCost,
                    maxPenaltyCost = maxPenaltyCost,
                )
            }
        }

        fun fromStream(
            input: InputStream,
            neutralBias: Float = DEFAULT_NEUTRAL_BIAS,
            costScale: Float = DEFAULT_COST_SCALE,
            maxBonusCost: Int = DEFAULT_MAX_BONUS_COST,
            maxPenaltyCost: Int = DEFAULT_MAX_PENALTY_COST,
        ): Int8BilinearLexicalEdgeScorer {
            val dis = DataInputStream(input)
            val headerBytes = ByteArray(32)
            dis.readFully(headerBytes)
            val hdr = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = hdr.int
            require(magic == MAGIC) { "Invalid SLXB magic: 0x${magic.toString(16)}" }
            val version = hdr.int
            require(version == EXPECTED_VERSION) { "Unsupported SLXB version: $version" }
            val vocabSize = hdr.int
            val dim = hdr.int
            val tableSize = hdr.int
            val exactCount = hdr.int
            val maxPpmi = hdr.float
            require(vocabSize in 1..32767) { "Invalid vocabSize: $vocabSize" }
            require(dim in 4..256) { "Invalid dim: $dim" }
            require(tableSize > 0 && (tableSize and (tableSize - 1)) == 0) {
                "tableSize must be power of two: $tableSize"
            }
            require(exactCount >= 0) { "Invalid exactCount: $exactCount" }

            fun readFullyBytes(count: Int): ByteArray {
                val buf = ByteArray(count)
                dis.readFully(buf)
                return buf
            }

            val hashRaw = ByteBuffer.wrap(readFullyBytes(tableSize * 8)).order(ByteOrder.LITTLE_ENDIAN)
            val hashTable = LongArray(tableSize) { hashRaw.long }

            val idRaw = ByteBuffer.wrap(readFullyBytes(tableSize * 2)).order(ByteOrder.LITTLE_ENDIAN)
            val idTable = ShortArray(tableSize) { idRaw.short }

            val exactKeyRaw = ByteBuffer.wrap(readFullyBytes(exactCount * 4)).order(ByteOrder.LITTLE_ENDIAN)
            val exactKeys = IntArray(exactCount) { exactKeyRaw.int }
            val exactVals = readFullyBytes(exactCount)

            val uQuant = readFullyBytes(vocabSize * dim)
            val uScaleRaw = ByteBuffer.wrap(readFullyBytes(vocabSize * 4)).order(ByteOrder.LITTLE_ENDIAN)
            val uScale = FloatArray(vocabSize) { uScaleRaw.float }

            val vQuant = readFullyBytes(vocabSize * dim)
            val vScaleRaw = ByteBuffer.wrap(readFullyBytes(vocabSize * 4)).order(ByteOrder.LITTLE_ENDIAN)
            val vScale = FloatArray(vocabSize) { vScaleRaw.float }

            return Int8BilinearLexicalEdgeScorer(
                vocabSize = vocabSize,
                dim = dim,
                hashTable = hashTable,
                idTable = idTable,
                exactKeys = exactKeys,
                exactVals = exactVals,
                maxPpmi = maxPpmi,
                uQuant = uQuant,
                uScale = uScale,
                vQuant = vQuant,
                vScale = vScale,
                neutralBias = neutralBias,
                costScale = costScale,
                maxBonusCost = maxBonusCost,
                maxPenaltyCost = maxPenaltyCost,
            )
        }
    }
}
