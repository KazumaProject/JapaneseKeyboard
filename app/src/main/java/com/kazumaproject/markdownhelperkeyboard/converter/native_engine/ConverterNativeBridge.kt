package com.kazumaproject.markdownhelperkeyboard.converter.native_engine

import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.WeakHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * JNI bridge to `libconverter_native.so` (pure C++17 Layer A ConnectionMatrix + LexicalScorer +
 * Forward DP + Backward K-best A* engine).
 *
 * - On Full edition Android devices: loads `libconverter_native.so` automatically.
 * - On Lite / F-Droid edition: `.so` is excluded, so [isAvailable] is `false` and the pure-Kotlin
 *   implementation runs seamlessly with +0.00 MiB APK overhead.
 * - In JVM/Robolectric unit tests: loads `app/build/host-native/libconverter_native.{dylib,so}`
 *   when present so C++ vs Kotlin bit-exact parity tests run on host as well.
 */
object ConverterNativeBridge {
    @Volatile
    private var loadAttempted = false

    @Volatile
    private var loaded = false

    /** Test/benchmark toggle to force pure-Kotlin path for A/B parity & latency comparisons. */
    @Volatile
    var forceKotlinFallbackForTest: Boolean = false

    /**
     * When true (unit tests toggling [forceKotlinFallbackForTest]), retains duplicate Java arrays
     * on ConnectionMatrix / LexicalEdgeScorer after native upload. In production (false), Java
     * copies are released once copied into C++ to avoid duplicate RAM residency.
     */
    @Volatile
    var keepJavaCopiesForTest: Boolean = false

    val isAvailable: Boolean
        get() {
            if (forceKotlinFallbackForTest) return false
            if (!loadAttempted) ensureLoaded()
            return loaded
        }

    private fun ensureLoaded() {
        if (loadAttempted) return
        synchronized(this) {
            if (loadAttempted) return
            loadAttempted = true
            try {
                System.loadLibrary("converter_native")
                loaded = true
                return
            } catch (_: Throwable) {
                // Fall through to host-native test library lookup
            }
            try {
                val hostLibName = System.mapLibraryName("converter_native")
                val candidates = listOf(
                    File("build/host-native/$hostLibName"),
                    File("app/build/host-native/$hostLibName"),
                )
                val found = candidates.firstOrNull { it.isFile } ?: return
                try {
                    System.load(found.absolutePath)
                } catch (_: UnsatisfiedLinkError) {
                    val suffix = ".${found.extension.ifEmpty { "so" }}"
                    val isolatedCopy = Files.createTempFile("converter_native_", suffix).toFile().apply {
                        deleteOnExit()
                    }
                    Files.copy(found.toPath(), isolatedCopy.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    System.load(isolatedCopy.absolutePath)
                }
                loaded = true
            } catch (_: Throwable) {
                loaded = false
            }
        }
    }

    external fun nativeCreateCompactConnectionMatrix(
        data: ByteArray,
        matrixSize: Int,
        chunkBitsSize: Int,
        defaultCosts: ShortArray,
        chunkBitsOffsets: IntArray,
        compactBitsOffsets: IntArray,
        valuesOffsets: IntArray,
        chunkRankStarts: IntArray,
        compactRankStarts: IntArray,
        rankPrefixes: IntArray,
    ): Long

    external fun nativeCreateDenseConnectionMatrix(
        costs: ShortArray,
        matrixSize: Int,
    ): Long

    external fun nativeConnectionCost(handle: Long, rid: Int, lid: Int): Int

    external fun nativeReleaseConnectionMatrix(handle: Long)

    external fun nativeCreateLexicalScorer(
        vocabSize: Int,
        dim: Int,
        exactKeys: IntArray,
        exactVals: ByteArray,
        maxPpmi: Float,
        uQuant: ByteArray,
        uScale: FloatArray,
        vQuant: ByteArray,
        vScale: FloatArray,
        neutralBias: Float,
        costScale: Float,
        maxBonusCost: Int,
        maxPenaltyCost: Int,
        svdFallbackWeight: Float,
        svdMinScore: Float,
    ): Long

    external fun nativeLexicalEdgeCost(handle: Long, prevLexId: Int, currLexId: Int): Int

    external fun nativeReleaseLexicalScorer(handle: Long)

    external fun nativeSolveViterbiAStar(
        connHandle: Long,
        lexHandle: Long,
        params: IntArray,
        posOffsets: IntArray,
        nodeL: ShortArray,
        nodeR: ShortArray,
        nodeAdjScore: IntArray,
        nodeFIn: IntArray,
        nodePrevIn: IntArray,
        nodeSPos: IntArray,
        nodeLen: ShortArray,
        nodeFlags: IntArray,
        nodeLexId: IntArray,
        nodeLastLexIn: IntArray,
        nodeWordClass: IntArray,
        nodeTieRank: IntArray,
        tangoUtf16: CharArray,
        tangoOffsets: IntArray,
        tangoLens: IntArray,
        ngramRulesFlat: IntArray?,
    ): IntArray?

    external fun nativeOpenMappedSystemDictionary(
        fd: Int,
        offset: Long,
        length: Long,
    ): Long

    external fun nativeOpenMappedSystemDictionaryPath(
        path: String,
    ): Long

    external fun nativeCreateSystemDictionary(
        meta: IntArray,
        yomiLbsWords: LongArray, yomiLbsBig: IntArray, yomiLbsSmall: ByteArray,
        yomiLeafWords: LongArray, yomiLeafBig: IntArray, yomiLeafSmall: ByteArray,
        yomiLabelsRaw: CharArray?, yomiLabelsAlpha: CharArray?, yomiLabelsWords: LongArray?,
        yomiTermsRaw: IntArray?, yomiTermsWords: LongArray?,
        tokBvWords: LongArray, tokBvBig: IntArray, tokBvSmall: ByteArray,
        tokPos: ShortArray, tokCost: ShortArray,
        tokNidsRaw: IntArray?, tokNidsWords: LongArray?,
        tokLeft: ShortArray, tokRight: ShortArray,
        tangoLbsWords: LongArray, tangoLbsBig: IntArray, tangoLbsSmall: ByteArray,
        tangoLabelsRaw: CharArray?, tangoLabelsAlpha: CharArray?, tangoLabelsWords: LongArray?,
    ): Long

    external fun nativeReleaseSystemDictionary(handle: Long)

    external fun nativeSearchSystemGraph(
        handle: Long,
        params: IntArray,
        inputUtf16: CharArray,
        omissionSkipFlags: ByteArray?,
        typoOffsets: IntArray?,
        typoCh: CharArray?,
        typoPacked: IntArray?,
    ): Array<Any>?

    external fun nativeTrimMemory()

    /** Returns freed native allocator pages back to the OS kernel (Scudo `M_PURGE`). */
    fun trimNativeAllocator() {
        if (!isAvailable) return
        runCatching { nativeTrimMemory() }
    }

    private class CachedDictHandle(
        val tokenArray: TokenArray,
        val tangoTrie: LOUDS,
        val handle: Long,
    )

    private val systemDictLock = ReentrantReadWriteLock()
    private val systemDictCache = WeakHashMap<LOUDSWithTermId, CachedDictHandle>()
    private val systemDictMmapOpeners = WeakHashMap<LOUDSWithTermId, () -> Long>()

    fun registerBundledSystemMmapOpener(yomiTrie: LOUDSWithTermId, opener: () -> Long) {
        systemDictLock.write {
            systemDictMmapOpeners.putIfAbsent(yomiTrie, opener)
        }
    }

    private fun getOrCreateSystemDictionaryHandleLocked(
        yomiTrie: LOUDSWithTermId,
        tangoTrie: LOUDS,
        tokenArray: TokenArray,
        yomiLbs: SuccinctBitVector,
        yomiLeaf: SuccinctBitVector,
        tokenBv: SuccinctBitVector,
        tangoLbs: SuccinctBitVector,
    ): Long {
        val existing = systemDictCache[yomiTrie]
        if (existing != null && existing.tokenArray === tokenArray && existing.tangoTrie === tangoTrie) {
            return existing.handle
        }

        // Fast zero-copy path: mmap KDS2 directly from disk/APK (0 MiB C++ Private Dirty, <1 ms reload).
        val mmapOpener = systemDictMmapOpeners[yomiTrie]
        if (mmapOpener != null) {
            val mappedHandle = runCatching { mmapOpener.invoke() }.getOrDefault(0L)
            if (mappedHandle != 0L) {
                if (existing != null && existing.handle != 0L) {
                    runCatching { nativeReleaseSystemDictionary(existing.handle) }
                }
                systemDictCache[yomiTrie] = CachedDictHandle(tokenArray, tangoTrie, mappedHandle)
                return mappedHandle
            }
        }

        val yLbs = yomiLbs.snapshotForNative() ?: return 0L
        val yLeaf = yomiLeaf.snapshotForNative() ?: return 0L
        val tBv = tokenBv.snapshotForNative() ?: return 0L
        val gLbs = tangoLbs.snapshotForNative() ?: return 0L

        val yPackedLabels = yomiTrie.rawPackedLabels
        val yPackedTerms = yomiTrie.rawPackedTermIds
        val identityTermCount = yomiTrie.identityTermIdCount
        val sortedSiblingsFlag = if (yomiTrie.hasSortedSiblings) 1 else 0
        val tokPackedNids = tokenArray.rawPackedNodeIds
        val gPackedLabels = tangoTrie.rawPackedLabels

        val meta = intArrayOf(
            yLbs.bitLen, yLbs.totalOnes,
            yLeaf.bitLen, yLeaf.totalOnes,
            yPackedLabels?.indices?.size ?: yomiTrie.labels.size,
            yPackedLabels?.indices?.minimum ?: 0,
            yPackedLabels?.indices?.bitWidth ?: 0,
            if (identityTermCount >= 0) identityTermCount else (yPackedTerms?.size ?: yomiTrie.termIdsSaved.size),
            yPackedTerms?.minimum ?: 0,
            yPackedTerms?.bitWidth ?: 0,
            tBv.bitLen, tBv.totalOnes,
            tokPackedNids?.size ?: tokenArray.rawNodeIds.size,
            tokPackedNids?.minimum ?: 0,
            tokPackedNids?.bitWidth ?: 0,
            gLbs.bitLen, gLbs.totalOnes,
            gPackedLabels?.indices?.size ?: tangoTrie.labels.size,
            gPackedLabels?.indices?.minimum ?: 0,
            gPackedLabels?.indices?.bitWidth ?: 0,
            identityTermCount,
            sortedSiblingsFlag,
        )

        val handle = runCatching {
            nativeCreateSystemDictionary(
                meta = meta,
                yomiLbsWords = yLbs.words, yomiLbsBig = yLbs.bigBlockRanks, yomiLbsSmall = yLbs.smallBlockRanks,
                yomiLeafWords = yLeaf.words, yomiLeafBig = yLeaf.bigBlockRanks, yomiLeafSmall = yLeaf.smallBlockRanks,
                yomiLabelsRaw = if (yPackedLabels == null) yomiTrie.labels else null,
                yomiLabelsAlpha = yPackedLabels?.alphabet,
                yomiLabelsWords = yPackedLabels?.indices?.words,
                yomiTermsRaw = if (identityTermCount < 0 && yPackedTerms == null) yomiTrie.termIdsSaved else null,
                yomiTermsWords = if (identityTermCount < 0) yPackedTerms?.words else null,
                tokBvWords = tBv.words, tokBvBig = tBv.bigBlockRanks, tokBvSmall = tBv.smallBlockRanks,
                tokPos = tokenArray.rawPosTableIndices, tokCost = tokenArray.rawWordCosts,
                tokNidsRaw = if (tokPackedNids == null) tokenArray.rawNodeIds else null,
                tokNidsWords = tokPackedNids?.words,
                tokLeft = tokenArray.leftIds, tokRight = tokenArray.rightIds,
                tangoLbsWords = gLbs.words, tangoLbsBig = gLbs.bigBlockRanks, tangoLbsSmall = gLbs.smallBlockRanks,
                tangoLabelsRaw = if (gPackedLabels == null) tangoTrie.labels else null,
                tangoLabelsAlpha = gPackedLabels?.alphabet,
                tangoLabelsWords = gPackedLabels?.indices?.words,
            )
        }.getOrDefault(0L)

        if (existing != null && existing.handle != 0L) {
            runCatching { nativeReleaseSystemDictionary(existing.handle) }
        }
        systemDictCache[yomiTrie] = CachedDictHandle(tokenArray, tangoTrie, handle)
        return handle
    }

    fun getOrCreateSystemDictionaryHandle(
        yomiTrie: LOUDSWithTermId,
        tangoTrie: LOUDS,
        tokenArray: TokenArray,
        yomiLbs: SuccinctBitVector,
        yomiLeaf: SuccinctBitVector,
        tokenBv: SuccinctBitVector,
        tangoLbs: SuccinctBitVector,
    ): Long {
        if (!isAvailable) return 0L
        systemDictLock.read {
            val existing = systemDictCache[yomiTrie]
            if (existing != null && existing.tokenArray === tokenArray && existing.tangoTrie === tangoTrie) {
                return existing.handle
            }
        }
        return systemDictLock.write {
            getOrCreateSystemDictionaryHandleLocked(
                yomiTrie, tangoTrie, tokenArray, yomiLbs, yomiLeaf, tokenBv, tangoLbs,
            )
        }
    }

    /**
     * Thread-safely searches the cached C++ system dictionary under a shared read lock so
     * [releaseAllSystemDictionaries] can never free a handle mid-search.
     */
    fun searchSystemGraphSafe(
        yomiTrie: LOUDSWithTermId,
        tangoTrie: LOUDS,
        tokenArray: TokenArray,
        yomiLbs: SuccinctBitVector,
        yomiLeaf: SuccinctBitVector,
        tokenBv: SuccinctBitVector,
        tangoLbs: SuccinctBitVector,
        params: IntArray,
        inputUtf16: CharArray,
        omissionSkipFlags: ByteArray?,
        typoOffsets: IntArray?,
        typoCh: CharArray?,
        typoPacked: IntArray?,
    ): Array<Any>? {
        if (!isAvailable) return null
        // Fast path: handle already materialized
        var handle = 0L
        systemDictLock.read {
            val existing = systemDictCache[yomiTrie]
            if (existing != null && existing.tokenArray === tokenArray && existing.tangoTrie === tangoTrie) {
                handle = existing.handle
                if (handle != 0L) {
                    return nativeSearchSystemGraph(
                        handle = handle,
                        params = params,
                        inputUtf16 = inputUtf16,
                        omissionSkipFlags = omissionSkipFlags,
                        typoOffsets = typoOffsets,
                        typoCh = typoCh,
                        typoPacked = typoPacked,
                    )
                }
                return null
            }
        }
        // Slow path: materialize once under write lock, then search under read lock
        systemDictLock.write {
            getOrCreateSystemDictionaryHandleLocked(
                yomiTrie, tangoTrie, tokenArray, yomiLbs, yomiLeaf, tokenBv, tangoLbs,
            )
        }
        return systemDictLock.read {
            val h = systemDictCache[yomiTrie]
                ?.takeIf { it.tokenArray === tokenArray && it.tangoTrie === tangoTrie }
                ?.handle ?: 0L
            if (h == 0L) return null
            nativeSearchSystemGraph(
                handle = h,
                params = params,
                inputUtf16 = inputUtf16,
                omissionSkipFlags = omissionSkipFlags,
                typoOffsets = typoOffsets,
                typoCh = typoCh,
                typoPacked = typoPacked,
            )
        }
    }

    /**
     * Releases all cached native system dictionary copies (~15 MiB) when the IME goes idle.
     * Re-materializes automatically (~5 ms) on next keyboard open or conversion.
     */
    fun releaseAllSystemDictionaries(): Int {
        if (!isAvailable) return 0
        var released = 0
        systemDictLock.write {
            for (entry in systemDictCache.values) {
                if (entry.handle != 0L) {
                    runCatching { nativeReleaseSystemDictionary(entry.handle) }
                    released++
                }
            }
            systemDictCache.clear()
        }
        return released
    }
}
