package com.kazumaproject.markdownhelperkeyboard.converter.native_engine

import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import java.io.File
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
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

    /** Test/benchmark toggle to disable Phase 2/3 Resident Session fast path for A/B comparison. */
    @Volatile
    var disableResidentSessionForTest: Boolean = false

    /** Test/benchmark toggle to disable Phase 1 native bunsetsu path for A/B comparison. */
    @Volatile
    var disableNativeBunsetsuForTest: Boolean = false

    /**
     * When true (unit tests toggling [forceKotlinFallbackForTest]), retains duplicate Java arrays
     * on ConnectionMatrix / LexicalEdgeScorer after native upload. In production (false), Java
     * copies are released once copied into C++ to avoid duplicate RAM residency.
     */
    @Volatile
    var keepJavaCopiesForTest: Boolean = false

    internal val isNativeLibraryLoaded: Boolean
        get() = loaded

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

    external fun nativeCreateMozcSegmenter(
        lNumElements: Int,
        lTable: IntArray,
        rTable: IntArray,
        bitArrayData: ByteArray,
        boundaryData: IntArray,
    ): Long

    external fun nativeReleaseMozcSegmenter(handle: Long)

    external fun nativeSolveViterbiAStar(
        connHandle: Long,
        lexHandle: Long,
        mozcSegmenterHandle: Long,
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

    external fun nativeCreateLexicalVocab(
        hashTable: LongArray,
        idTable: ShortArray,
    ): Long

    external fun nativeReleaseLexicalVocab(handle: Long)

    external fun nativeCreateConversionSession(
        dictHandle: Long,
        connHandle: Long,
        lexHandle: Long,
        vocabHandle: Long,
        mozcSegmenterHandle: Long,
        mozcBoundaryMode: Int,
        beamWidth: Int,
        enableOmission: Boolean,
        omissionOffsetScore: Int,
        keepAllNodes: Boolean,
        useCustomNgramRules: Boolean,
        ngramRulesFlat: IntArray?,
        ngramWordHashes: LongArray?,
        ngramWordClasses: IntArray?,
    ): Long

    external fun nativeReleaseConversionSession(handle: Long)

    external fun nativeResetConversionSession(handle: Long)

    external fun nativeSessionSetCancelRevision(handle: Long, revision: Long)

    external fun nativeSessionSyncInput(handle: Long, inputUtf16: CharArray): Int

    external fun nativeSessionSyncInputWithFlickTypo(
        handle: Long,
        inputUtf16: CharArray,
        enableTypo: Boolean,
        typoOffsetScore: Int,
        typoOffsets: IntArray?,
        typoCh: CharArray?,
        typoPacked: IntArray?,
        extEndPos: IntArray?,
        extSPos: IntArray?,
        extLen: ShortArray?,
        extL: ShortArray?,
        extR: ShortArray?,
        extBaseCost: IntArray?,
        extFlags: IntArray?,
        extCorrMask: IntArray?,
        extTangoUtf16: CharArray?,
        extTangoOffsets: IntArray?,
        extTangoLens: IntArray?,
        extYomiUtf16: CharArray?,
        extYomiOffsets: IntArray?,
        extYomiLens: IntArray?,
        extCatIds: ShortArray?,
    ): Int

    external fun nativeSessionInjectExternalNodes(
        handle: Long,
        endPos: Int,
        sPos: IntArray?,
        len: ShortArray?,
        l: ShortArray?,
        r: ShortArray?,
        baseCost: IntArray?,
        flags: IntArray?,
        corrMask: IntArray?,
        tangoUtf16: CharArray?,
        tangoOffsets: IntArray?,
        tangoLens: IntArray?,
        yomiUtf16: CharArray?,
        yomiOffsets: IntArray?,
        yomiLens: IntArray?,
        ephemeral: Boolean,
    )

    external fun nativeSessionNonUnknownTailMask(
        handle: Long,
        maxTailLen: Int,
    ): Int

    external fun nativeCreateSystemNgramDictionary(
        blobs: Array<ByteArray>,
        standaloneFlags: BooleanArray,
    ): Long

    external fun nativeReleaseSystemNgramDictionary(handle: Long)

    external fun nativeSessionSolveRich(
        handle: Long,
        expectedRevision: Long,
        mode: Int,
        nBest: Int,
        confluenceWindow: Int,
        collectSplits: Boolean,
        collectSegments: Boolean,
        tailPredRequestedN: Int,
        sysNgramHandle: Long,
        sysNgramReturnLimit: Int,
        homophoneRequestedN: Int,
        collectChunkLattice: Boolean,
    ): Array<Any>?

    external fun nativeSessionSolve(
        handle: Long,
        inputUtf16: CharArray,
        nBest: Int,
        confluenceWindow: Int,
        best1Only: Boolean,
    ): Array<Any>?

    /** Returns freed native allocator pages back to the OS kernel (Scudo `M_PURGE`). */
    fun trimNativeAllocator() {
        if (!isAvailable) return
        runCatching { nativeTrimMemory() }
    }

    private class DictHandleRef(
        key: LOUDSWithTermId,
        val handle: Long,
        queue: ReferenceQueue<LOUDSWithTermId>,
    ) : WeakReference<LOUDSWithTermId>(key, queue) {
        var released: Boolean = false
    }

    internal class OwnedNativeHandleRef(
        owner: Any,
        val handle: Long,
        val releaser: (Long) -> Unit,
        queue: ReferenceQueue<Any>,
    ) : WeakReference<Any>(owner, queue) {
        @Volatile
        var released: Boolean = false
    }

    private class CachedDictHandle(
        val tokenArray: TokenArray,
        val tangoTrie: LOUDS,
        val handle: Long,
        val handleRef: DictHandleRef?,
    )

    private val systemDictLock = ReentrantReadWriteLock()
    // Inner leaf lock protecting WeakHashMap mutations (including expungeStaleEntries() inside
    // get()/contains()) when multiple threads hold systemDictLock.read concurrently.
    // Lock order is strictly: handleLock -> systemDictLock -> systemDictMapLock.
    private val systemDictMapLock = Any()
    private val systemDictGeneration = java.util.concurrent.atomic.AtomicLong(1L)
    private val systemDictCache = WeakHashMap<LOUDSWithTermId, CachedDictHandle>()
    private val systemDictRefQueue = ReferenceQueue<LOUDSWithTermId>()
    private val liveSystemDictRefs = HashSet<DictHandleRef>()
    // Strict leaf lock protecting liveOwnedHandleRefs/ownedHandleRefQueue.
    // Never acquires systemDictLock while held, so trackOwnedNativeHandle() can be called safely
    // from inside withNativeReadLock / systemDictLock.read without read-to-write lock upgrade deadlock.
    private val ownedHandleLock = Any()
    private val ownedHandleRefQueue = ReferenceQueue<Any>()
    private val liveOwnedHandleRefs = HashSet<OwnedNativeHandleRef>()
    private val systemDictMmapOpeners = WeakHashMap<LOUDSWithTermId, () -> Long>()
    private val retiredSystemDicts = java.util.Collections.newSetFromMap(WeakHashMap<LOUDSWithTermId, Boolean>())
    private var cachedSystemNgramDict: com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramDictionary? = null
    private var cachedSystemNgramHandle: Long = 0L

    private fun releaseDictHandleRefLocked(ref: DictHandleRef): Boolean {
        ref.clear()
        if (ref.released || ref.handle == 0L) return false
        ref.released = true
        if (loaded) {
            runCatching { nativeReleaseSystemDictionary(ref.handle) }
        }
        return true
    }

    private fun releaseCachedEntryLocked(entry: CachedDictHandle?, bumpGeneration: Boolean): Boolean {
        if (entry == null) return false
        val ref = entry.handleRef
        if (ref != null) {
            liveSystemDictRefs.remove(ref)
            val released = releaseDictHandleRefLocked(ref)
            if (released && bumpGeneration) {
                systemDictGeneration.incrementAndGet()
            }
            return released
        }
        if (entry.handle != 0L) {
            if (bumpGeneration) {
                systemDictGeneration.incrementAndGet()
            }
            if (loaded) {
                runCatching { nativeReleaseSystemDictionary(entry.handle) }
            }
            return true
        }
        return false
    }

    /**
     * Reclaims native `NativeSystemDictionary*` handles whose `LOUDSWithTermId` keys were GC'd
     * before an explicit [releaseDictionaryResources] / [releaseAllSystemDictionaries] call.
     * Must be invoked while holding [systemDictLock.writeLock].
     */
    private fun drainExpiredSystemDictHandlesLocked(): Int {
        var released = 0
        var bumped = false
        while (true) {
            val ref = systemDictRefQueue.poll() as? DictHandleRef ?: break
            liveSystemDictRefs.remove(ref)
            if (!ref.released && ref.handle != 0L) {
                if (!bumped) {
                    systemDictGeneration.incrementAndGet()
                    bumped = true
                }
                if (releaseDictHandleRefLocked(ref)) {
                    released++
                }
            }
        }
        // Also sweep any tracked WeakReferences already cleared by GC before ReferenceHandler
        // enqueued them onto systemDictRefQueue.
        val iterator = liveSystemDictRefs.iterator()
        while (iterator.hasNext()) {
            val ref = iterator.next()
            if (ref.get() == null) {
                iterator.remove()
                if (!ref.released && ref.handle != 0L) {
                    if (!bumped) {
                        systemDictGeneration.incrementAndGet()
                        bumped = true
                    }
                    if (releaseDictHandleRefLocked(ref)) {
                        released++
                    }
                }
            }
        }
        return released
    }

    private fun releaseOwnedHandleRefLocked(ref: OwnedNativeHandleRef): Boolean {
        ref.clear()
        if (ref.released || ref.handle == 0L) return false
        ref.released = true
        if (loaded) {
            runCatching { ref.releaser(ref.handle) }
        }
        return true
    }

    private fun drainExpiredOwnedNativeHandlesLocked(): Int {
        val expired = synchronized(ownedHandleLock) {
            val toFree = ArrayList<OwnedNativeHandleRef>()
            while (true) {
                val ref = ownedHandleRefQueue.poll() as? OwnedNativeHandleRef ?: break
                liveOwnedHandleRefs.remove(ref)
                if (!ref.released && ref.handle != 0L) {
                    toFree.add(ref)
                }
            }
            val iterator = liveOwnedHandleRefs.iterator()
            while (iterator.hasNext()) {
                val ref = iterator.next()
                if (ref.get() == null) {
                    iterator.remove()
                    if (!ref.released && ref.handle != 0L) {
                        toFree.add(ref)
                    }
                }
            }
            toFree
        }
        if (expired.isEmpty()) return 0
        var released = 0
        systemDictGeneration.incrementAndGet()
        for (ref in expired) {
            if (releaseOwnedHandleRefLocked(ref)) {
                released++
            }
        }
        return released
    }

    internal fun trackOwnedNativeHandle(
        owner: Any,
        handle: Long,
        releaser: (Long) -> Unit,
    ): OwnedNativeHandleRef? {
        if (handle == 0L) return null
        return synchronized(ownedHandleLock) {
            OwnedNativeHandleRef(owner, handle, releaser, ownedHandleRefQueue).also {
                liveOwnedHandleRefs.add(it)
            }
        }
    }

    internal fun releaseTrackedNativeHandle(ref: OwnedNativeHandleRef?): Boolean {
        if (ref == null) return false
        return systemDictLock.write {
            synchronized(ownedHandleLock) {
                liveOwnedHandleRefs.remove(ref)
            }
            val released = releaseOwnedHandleRefLocked(ref)
            if (released) {
                systemDictGeneration.incrementAndGet()
            }
            released
        }
    }

    internal fun drainExpiredOwnedNativeHandles(): Int {
        if (!loaded) return 0
        return systemDictLock.write {
            drainExpiredOwnedNativeHandlesLocked()
        }
    }

    private fun storeCachedDictHandleLocked(
        yomiTrie: LOUDSWithTermId,
        tokenArray: TokenArray,
        tangoTrie: LOUDS,
        handle: Long,
        existing: CachedDictHandle?,
    ) {
        if (existing != null) {
            releaseCachedEntryLocked(existing, bumpGeneration = true)
        }
        val ref = if (handle != 0L) {
            DictHandleRef(yomiTrie, handle, systemDictRefQueue).also { liveSystemDictRefs.add(it) }
        } else {
            null
        }
        synchronized(systemDictMapLock) {
            systemDictCache[yomiTrie] = CachedDictHandle(tokenArray, tangoTrie, handle, ref)
        }
    }

    internal fun drainExpiredSystemDictHandlesForTest(): Int =
        systemDictLock.write { drainExpiredSystemDictHandlesLocked() }

    internal fun liveSystemDictHandleCountForTest(): Int =
        systemDictLock.read { liveSystemDictRefs.size }

    @Volatile
    internal var disableNativeSystemNgramForTest: Boolean = false

    fun getOrCreateSystemNgramHandle(
        dict: com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramDictionary,
    ): Long {
        if (!isAvailable || disableNativeSystemNgramForTest || dict.ruleCount == 0) return 0L
        systemDictLock.read {
            if (cachedSystemNgramDict === dict && cachedSystemNgramHandle != 0L) {
                return cachedSystemNgramHandle
            }
        }
        val tables = dict.rawPackedTables()
        if (tables.isEmpty()) return 0L
        return systemDictLock.write {
            if (cachedSystemNgramDict === dict && cachedSystemNgramHandle != 0L) {
                return@write cachedSystemNgramHandle
            }
            val oldHandle = cachedSystemNgramHandle
            cachedSystemNgramDict = null
            cachedSystemNgramHandle = 0L
            if (oldHandle != 0L) {
                // Bump generation so existing resident sessions invalidate cached per-node states
                // and cannot experience pointer-reuse ABA after oldHandle is freed.
                systemDictGeneration.incrementAndGet()
                runCatching { nativeReleaseSystemNgramDictionary(oldHandle) }
            }
            val blobs = Array(tables.size) { tables[it].first }
            val flags = BooleanArray(tables.size) { tables[it].second }
            val h = runCatching {
                nativeCreateSystemNgramDictionary(blobs, flags)
            }.getOrDefault(0L)
            if (h != 0L) {
                cachedSystemNgramDict = dict
                cachedSystemNgramHandle = h
            }
            h
        }
    }

    fun registerBundledSystemMmapOpener(yomiTrie: LOUDSWithTermId, opener: () -> Long) {
        systemDictLock.write {
            synchronized(systemDictMapLock) {
                systemDictMmapOpeners.putIfAbsent(yomiTrie, opener)
            }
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
        drainExpiredSystemDictHandlesLocked()
        val (retired, existing, mmapOpener) = synchronized(systemDictMapLock) {
            Triple(
                yomiTrie in retiredSystemDicts,
                systemDictCache[yomiTrie],
                systemDictMmapOpeners[yomiTrie],
            )
        }
        if (retired) return 0L
        if (existing != null && existing.tokenArray === tokenArray && existing.tangoTrie === tangoTrie) {
            return existing.handle
        }

        // Fast zero-copy path: mmap KDS2 directly from disk/APK (0 MiB C++ Private Dirty, <1 ms reload).
        if (mmapOpener != null) {
            val mappedHandle = runCatching { mmapOpener.invoke() }.getOrDefault(0L)
            if (mappedHandle != 0L) {
                storeCachedDictHandleLocked(yomiTrie, tokenArray, tangoTrie, mappedHandle, existing)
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

        storeCachedDictHandleLocked(yomiTrie, tokenArray, tangoTrie, handle, existing)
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
            val (retired, existing) = synchronized(systemDictMapLock) {
                (yomiTrie in retiredSystemDicts) to systemDictCache[yomiTrie]
            }
            if (retired) return 0L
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
            val (retired, existing) = synchronized(systemDictMapLock) {
                (yomiTrie in retiredSystemDicts) to systemDictCache[yomiTrie]
            }
            if (retired) return null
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
            val h = synchronized(systemDictMapLock) {
                systemDictCache[yomiTrie]
                    ?.takeIf { it.tokenArray === tokenArray && it.tangoTrie === tangoTrie }
                    ?.handle ?: 0L
            }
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

    fun <T> withNativeReadLock(block: () -> T): T = systemDictLock.read(block)

    /**
     * Releases a replaced system dictionary and/or connection matrix handle under the exclusive
     * native write lock so active searches, Viterbi solves, and resident sessions cannot observe
     * freed native pointers.
     */
    fun releaseDictionaryResources(
        yomiTrie: LOUDSWithTermId?,
        connectionMatrix: com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix.CostTable?,
    ) {
        if (yomiTrie == null && connectionMatrix == null) return
        systemDictLock.write {
            drainExpiredSystemDictHandlesLocked()
            var generationBumped = false
            if (yomiTrie != null) {
                val removed = synchronized(systemDictMapLock) {
                    retiredSystemDicts.add(yomiTrie)
                    systemDictMmapOpeners.remove(yomiTrie)
                    systemDictCache.remove(yomiTrie)
                }
                if (releaseCachedEntryLocked(removed, bumpGeneration = true)) {
                    generationBumped = true
                }
            }
            if (connectionMatrix != null) {
                if (!generationBumped) {
                    systemDictGeneration.incrementAndGet()
                }
                connectionMatrix.releaseNativeHandle()
            }
        }
    }

    /**
     * Releases all cached native system dictionary copies (~15 MiB) when the IME goes idle.
     * Re-materializes automatically (~5 ms) on next keyboard open or conversion.
     */
    fun releaseAllSystemDictionaries(): Int {
        if (!loaded) return 0
        var released = 0
        systemDictLock.write {
            systemDictGeneration.incrementAndGet()
            released += drainExpiredSystemDictHandlesLocked()
            released += drainExpiredOwnedNativeHandlesLocked()
            val entries = synchronized(systemDictMapLock) {
                val snapshot = systemDictCache.values.toList()
                systemDictCache.clear()
                snapshot
            }
            for (entry in entries) {
                if (releaseCachedEntryLocked(entry, bumpGeneration = false)) {
                    released++
                }
            }
            if (liveSystemDictRefs.isNotEmpty()) {
                for (ref in liveSystemDictRefs) {
                    if (releaseDictHandleRefLocked(ref)) {
                        released++
                    }
                }
                liveSystemDictRefs.clear()
            }
            val ngramHandle = cachedSystemNgramHandle
            cachedSystemNgramDict = null
            cachedSystemNgramHandle = 0L
            if (ngramHandle != 0L) {
                runCatching { nativeReleaseSystemNgramDictionary(ngramHandle) }
            }
        }
        return released
    }

    data class NativeSessionResult(
        val surfaces: Array<String>,
        val costs: IntArray,
        val searchNs: Long,
        val fwdDpNs: Long,
        val solveNs: Long,
        val confluencePos: Int,
        val residentMemoryBytes: Long,
    )

    data class NativeRichSolveResult(
        val surfaces: Array<String>,
        val yomis: Array<String>,
        val meta: IntArray, // 5 ints per candidate: cost, (l<<16)|(r&0xFFFF), srcMask, corrMask, flags(bit0=tailInc, bit1=sysNgramHit, bit2=standaloneHit)
        val splitsFlat: IntArray?,
        val segBounds: IntArray?,
        val segTangos: Array<String>?,
        val searchNs: Long,
        val fwdDpNs: Long,
        val solveNs: Long,
        val confluencePos: Int,
        val residentMemoryBytes: Long,
        val usedNativeSystemNgram: Boolean = false,
        val uniqueSplitsFlat: IntArray? = null,
        val candCatsFlat: IntArray? = null,
        val chunkLatticePack: Array<Any?>? = null,
    )

    class NativeResidentSession internal constructor(
        @Volatile
        private var handle: Long,
        private val dictGeneration: Long,
        val beamWidth: Int,
        val enableOmission: Boolean,
        val omissionOffsetScore: Int,
        val mozcSegmenterHandle: Long,
        val mozcBoundaryMode: Int,
        val keepAllNodes: Boolean = false,
        val lexHandle: Long = 0L,
        val vocabHandle: Long = 0L,
        val ngramRuleScorerIdentity: Any? = null,
    ) : AutoCloseable {
        private val handleLock = ReentrantReadWriteLock()
        private var trackedHandleRef: OwnedNativeHandleRef? = trackOwnedNativeHandle(
            owner = this,
            handle = handle,
            releaser = { nativeReleaseConversionSession(it) },
        )

        val isValid: Boolean
            get() = handle != 0L && isAvailable && systemDictGeneration.get() == dictGeneration

        internal var committedInput: String = ""
        internal var lastUserDictRevision: Long = Long.MIN_VALUE
        internal var lastLearnDictRevision: Long = Long.MIN_VALUE
        internal var lastHasLearnRepo: Boolean = false
        internal var lastTypoEnabled: Boolean = false
        internal var lastTypoOffsetScore: Int = 3000
        internal var lastClassifiedGeneration: Long = Long.MIN_VALUE
        internal var lastClassifiedCategories: Set<com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory> = emptySet()
        internal var lastEnglishReadingGeneration: Long = Long.MIN_VALUE
        internal var lastSystemUserDictGeneration: Long = Long.MIN_VALUE
        internal val lastCancelRevision = java.util.concurrent.atomic.AtomicLong(0L)
        @Volatile
        internal var lastSolveWasCancelled: Boolean = false
        @Volatile
        internal var lastResidentMemoryBytes: Long = 0L

        fun setCancelRevision(revision: Long) {
            if (revision == 0L) return
            var prev = lastCancelRevision.get()
            while (prev < revision && !lastCancelRevision.compareAndSet(prev, revision)) {
                prev = lastCancelRevision.get()
            }
            val monotonicRev = maxOf(prev, revision)
            if (handle == 0L || !loaded) return
            handleLock.read {
                val h = handle
                if (h != 0L && loaded) {
                    nativeSessionSetCancelRevision(h, monotonicRev)
                }
            }
        }

        fun syncInputOnly(input: String): Boolean {
            if (handle == 0L || !isAvailable) return false
            val chars = input.toCharArray()
            val ok = handleLock.read {
                val h = handle
                if (h == 0L || !isAvailable) return@read false
                systemDictLock.read {
                    if (systemDictGeneration.get() != dictGeneration) return@read false
                    nativeSessionSyncInput(h, chars) >= 0
                }
            }
            if (ok) {
                committedInput = input
                lastTypoEnabled = false
            }
            return ok
        }

        /**
         * Syncs input with optional Japanese flick typo correction (including spatial priors)
         * and optional batch of pre-collected external (User / Learn) nodes across positions.
         * Returns the actual reused prefix length (>= 0), or -1 on failure.
         */
        fun syncInputWithFlickTypo(
            input: String,
            enableTypo: Boolean,
            typoOffsetScore: Int,
            typoOffsets: IntArray?,
            typoCh: CharArray?,
            typoPacked: IntArray?,
            externalNodesWithEndPos: List<Pair<Int, com.kazumaproject.graph.Node>>? = null,
            timeNodesWithEndPos: List<Pair<Int, com.kazumaproject.graph.Node>>? = null,
        ): Int {
            if (handle == 0L || !isAvailable) return -1
            val chars = input.toCharArray()
            val personalCount = externalNodesWithEndPos?.size ?: 0
            val timeCount = timeNodesWithEndPos?.size ?: 0
            val count = personalCount + timeCount
            var extEndPos: IntArray? = null
            var sPos: IntArray? = null
            var len: ShortArray? = null
            var l: ShortArray? = null
            var r: ShortArray? = null
            var baseCost: IntArray? = null
            var flags: IntArray? = null
            var corrMask: IntArray? = null
            var tangoUtf16: CharArray? = null
            var tangoOffsets: IntArray? = null
            var tangoLens: IntArray? = null
            var yomiUtf16: CharArray? = null
            var yomiOffsets: IntArray? = null
            var yomiLens: IntArray? = null
            var catIds: ShortArray? = null
            if (count > 0) {
                extEndPos = IntArray(count)
                sPos = IntArray(count)
                len = ShortArray(count)
                l = ShortArray(count)
                r = ShortArray(count)
                baseCost = IntArray(count)
                flags = IntArray(count)
                corrMask = IntArray(count)
                var totalTango = 0
                var totalYomi = 0
                var hasAnyCat = false
                if (externalNodesWithEndPos != null) {
                    for (i in 0 until personalCount) {
                        val n = externalNodesWithEndPos[i].second
                        totalTango += n.tango.length
                        totalYomi += n.yomiUsed.length
                        if (n.dictionaryCategories.isNotEmpty()) hasAnyCat = true
                    }
                }
                if (timeNodesWithEndPos != null) {
                    for (i in 0 until timeCount) {
                        val n = timeNodesWithEndPos[i].second
                        totalTango += n.tango.length
                        totalYomi += n.yomiUsed.length
                    }
                }
                tangoUtf16 = CharArray(totalTango)
                tangoOffsets = IntArray(count)
                tangoLens = IntArray(count)
                yomiUtf16 = CharArray(totalYomi)
                yomiOffsets = IntArray(count)
                yomiLens = IntArray(count)
                if (hasAnyCat) {
                    catIds = ShortArray(count) { (-1).toShort() }
                }
                var tOff = 0
                var yOff = 0
                var dst = 0
                fun packOne(ep: Int, n: com.kazumaproject.graph.Node, isTimeInject: Boolean) {
                    val i = dst++
                    extEndPos[i] = ep
                    sPos[i] = n.sPos
                    len[i] = n.len
                    l[i] = n.l
                    r[i] = n.r
                    baseCost[i] = n.score
                    val srcBit = when (n.candidateSource) {
                        com.kazumaproject.graph.CandidateSource.SYSTEM -> 1
                        com.kazumaproject.graph.CandidateSource.UNKNOWN -> 2
                        com.kazumaproject.graph.CandidateSource.USER_DICTIONARY -> 4
                        com.kazumaproject.graph.CandidateSource.LEARNED_DICTIONARY -> 8
                        com.kazumaproject.graph.CandidateSource.WEAK_LEARNED_DICTIONARY -> 16
                    }
                    val nt = when (n.mozcNodeType) {
                        com.kazumaproject.graph.MozcNodeType.BOS -> 1
                        com.kazumaproject.graph.MozcNodeType.EOS -> 2
                        com.kazumaproject.graph.MozcNodeType.CON -> 3
                        else -> 0
                    }
                    var fl = (srcBit shl 8) or (nt shl 16)
                    if ((n.correctionMask and 4) != 0) fl = fl or (1 shl 2)
                    if (isTimeInject) fl = fl or (1 shl 4)
                    if (n.yomiUsed.isNotEmpty()) {
                        val c0 = n.yomiUsed[0]
                        val c1 = n.yomiUsed[n.yomiUsed.length - 1]
                        if (c0 in 'a'..'z' || c0 in 'A'..'Z') fl = fl or (1 shl 20)
                        if (c1 in 'a'..'z' || c1 in 'A'..'Z') fl = fl or (1 shl 21)
                    }
                    flags[i] = fl
                    corrMask[i] = n.correctionMask
                    tangoOffsets[i] = tOff
                    tangoLens[i] = n.tango.length
                    n.tango.toCharArray(tangoUtf16, tOff)
                    tOff += n.tango.length
                    yomiOffsets[i] = yOff
                    yomiLens[i] = n.yomiUsed.length
                    n.yomiUsed.toCharArray(yomiUtf16, yOff)
                    yOff += n.yomiUsed.length
                    if (catIds != null && n.dictionaryCategories.isNotEmpty()) {
                        catIds[i] = n.dictionaryCategories.first().ordinal.toShort()
                    }
                }
                if (externalNodesWithEndPos != null) {
                    for (i in 0 until personalCount) {
                        val (ep, n) = externalNodesWithEndPos[i]
                        packOne(ep, n, isTimeInject = false)
                    }
                }
                if (timeNodesWithEndPos != null) {
                    for (i in 0 until timeCount) {
                        val (ep, n) = timeNodesWithEndPos[i]
                        packOne(ep, n, isTimeInject = true)
                    }
                }
            }
            val reused = handleLock.read {
                val h = handle
                if (h == 0L || !isAvailable) return@read -1
                systemDictLock.read {
                    if (systemDictGeneration.get() != dictGeneration) return@read -1
                    nativeSessionSyncInputWithFlickTypo(
                        handle = h,
                        inputUtf16 = chars,
                        enableTypo = enableTypo,
                        typoOffsetScore = typoOffsetScore,
                        typoOffsets = typoOffsets,
                        typoCh = typoCh,
                        typoPacked = typoPacked,
                        extEndPos = extEndPos,
                        extSPos = sPos,
                        extLen = len,
                        extL = l,
                        extR = r,
                        extBaseCost = baseCost,
                        extFlags = flags,
                        extCorrMask = corrMask,
                        extTangoUtf16 = tangoUtf16,
                        extTangoOffsets = tangoOffsets,
                        extTangoLens = tangoLens,
                        extYomiUtf16 = yomiUtf16,
                        extYomiOffsets = yomiOffsets,
                        extYomiLens = yomiLens,
                        extCatIds = catIds,
                    )
                }
            }
            if (reused >= 0) {
                committedInput = input
                lastTypoEnabled = enableTypo
                lastTypoOffsetScore = typoOffsetScore
            }
            return reused
        }

        fun nonUnknownTailMask(maxTailLen: Int = 8): Int {
            if (handle == 0L || !isAvailable) return 0
            return handleLock.read {
                val h = handle
                if (h == 0L || !isAvailable) return@read 0
                systemDictLock.read {
                    if (systemDictGeneration.get() != dictGeneration) return@read 0
                    nativeSessionNonUnknownTailMask(h, maxTailLen)
                }
            }
        }

        fun clearEphemeralTail() {
            if (handle == 0L || !isAvailable) return
            handleLock.read {
                val h = handle
                if (h == 0L || !isAvailable) return@read
                systemDictLock.read {
                    if (systemDictGeneration.get() != dictGeneration) return@read
                    nativeSessionInjectExternalNodes(
                        handle = h, endPos = 0,
                        sPos = null, len = null, l = null, r = null, baseCost = null,
                        flags = null, corrMask = null, tangoUtf16 = null, tangoOffsets = null,
                        tangoLens = null, yomiUtf16 = null, yomiOffsets = null, yomiLens = null,
                        ephemeral = true,
                    )
                }
            }
        }

        fun injectExternalNodes(
            endPos: Int,
            nodes: List<com.kazumaproject.graph.Node>,
            ephemeral: Boolean,
        ) {
            if (handle == 0L || !isAvailable) return
            val count = nodes.size
            if (count == 0) {
                if (ephemeral) clearEphemeralTail()
                return
            }
            val sPos = IntArray(count)
            val len = ShortArray(count)
            val l = ShortArray(count)
            val r = ShortArray(count)
            val baseCost = IntArray(count)
            val flags = IntArray(count)
            val corrMask = IntArray(count)
            var totalTango = 0
            var totalYomi = 0
            for (i in 0 until count) {
                totalTango += nodes[i].tango.length
                totalYomi += nodes[i].yomiUsed.length
            }
            val tangoUtf16 = CharArray(totalTango)
            val tangoOffsets = IntArray(count)
            val tangoLens = IntArray(count)
            val yomiUtf16 = CharArray(totalYomi)
            val yomiOffsets = IntArray(count)
            val yomiLens = IntArray(count)
            var tOff = 0
            var yOff = 0
            for (i in 0 until count) {
                val n = nodes[i]
                sPos[i] = n.sPos
                len[i] = n.len
                l[i] = n.l
                r[i] = n.r
                baseCost[i] = n.score
                val srcBit = when (n.candidateSource) {
                    com.kazumaproject.graph.CandidateSource.SYSTEM -> 1
                    com.kazumaproject.graph.CandidateSource.UNKNOWN -> 2
                    com.kazumaproject.graph.CandidateSource.USER_DICTIONARY -> 4
                    com.kazumaproject.graph.CandidateSource.LEARNED_DICTIONARY -> 8
                    com.kazumaproject.graph.CandidateSource.WEAK_LEARNED_DICTIONARY -> 16
                }
                val nt = when (n.mozcNodeType) {
                    com.kazumaproject.graph.MozcNodeType.BOS -> 1
                    com.kazumaproject.graph.MozcNodeType.EOS -> 2
                    com.kazumaproject.graph.MozcNodeType.CON -> 3
                    else -> 0
                }
                var fl = (srcBit shl 8) or (nt shl 16)
                if ((n.correctionMask and 4) != 0) fl = fl or (1 shl 2)
                if (n.yomiUsed.isNotEmpty()) {
                    val c0 = n.yomiUsed[0]
                    val c1 = n.yomiUsed[n.yomiUsed.length - 1]
                    if (c0 in 'a'..'z' || c0 in 'A'..'Z') fl = fl or (1 shl 20)
                    if (c1 in 'a'..'z' || c1 in 'A'..'Z') fl = fl or (1 shl 21)
                }
                flags[i] = fl
                corrMask[i] = n.correctionMask
                tangoOffsets[i] = tOff
                tangoLens[i] = n.tango.length
                n.tango.toCharArray(tangoUtf16, tOff)
                tOff += n.tango.length
                yomiOffsets[i] = yOff
                yomiLens[i] = n.yomiUsed.length
                n.yomiUsed.toCharArray(yomiUtf16, yOff)
                yOff += n.yomiUsed.length
            }
            handleLock.read {
                val h = handle
                if (h == 0L || !isAvailable) return@read
                systemDictLock.read {
                    if (systemDictGeneration.get() != dictGeneration) return@read
                    nativeSessionInjectExternalNodes(
                        handle = h,
                        endPos = endPos,
                        sPos = sPos,
                        len = len,
                        l = l,
                        r = r,
                        baseCost = baseCost,
                        flags = flags,
                        corrMask = corrMask,
                        tangoUtf16 = tangoUtf16,
                        tangoOffsets = tangoOffsets,
                        tangoLens = tangoLens,
                        yomiUtf16 = yomiUtf16,
                        yomiOffsets = yomiOffsets,
                        yomiLens = yomiLens,
                        ephemeral = ephemeral,
                    )
                }
            }
        }

        @Suppress("UNCHECKED_CAST")
        fun solve(
            input: String,
            nBest: Int = 8,
            confluenceWindow: Int = 0,
            best1Only: Boolean = false,
        ): NativeSessionResult? {
            if (handle == 0L || !isAvailable) return null
            val chars = input.toCharArray()
            val raw = handleLock.read {
                val h = handle
                if (h == 0L || !isAvailable) return@read null
                systemDictLock.read {
                    if (systemDictGeneration.get() != dictGeneration) return@read null
                    nativeSessionSolve(
                        handle = h,
                        inputUtf16 = chars,
                        nBest = nBest,
                        confluenceWindow = confluenceWindow,
                        best1Only = best1Only,
                    )
                }
            } ?: return null
            val surfaces = raw[0] as Array<String>
            val costs = raw[1] as IntArray
            val stats = raw[2] as LongArray
            return NativeSessionResult(
                surfaces = surfaces,
                costs = costs,
                searchNs = stats[0],
                fwdDpNs = stats[1],
                solveNs = stats[2],
                confluencePos = stats[3].toInt(),
                residentMemoryBytes = stats[4],
            )
        }

        @Suppress("UNCHECKED_CAST")
        fun solveRichAlreadySynced(
            expectedRevision: Long = 0L,
            mode: Int = 1,
            nBest: Int = 8,
            confluenceWindow: Int = 0,
            collectSplits: Boolean = false,
            collectSegments: Boolean = false,
            tailPredRequestedN: Int = 0,
            systemNgramDict: com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramDictionary? = null,
            sysNgramReturnLimit: Int = 0,
            homophoneRequestedN: Int = 0,
            collectChunkLattice: Boolean = false,
        ): NativeRichSolveResult? {
            if (handle == 0L || !isAvailable) return null
            val useNativeSysNgram = systemNgramDict != null && sysNgramReturnLimit > 0
            if (useNativeSysNgram) {
                // Materialize once outside handleLock to respect lock order (handleLock -> systemDictLock).
                getOrCreateSystemNgramHandle(systemNgramDict!!)
            }
            var usedNativeSysNgram = false
            var nativeInvoked = false
            lastSolveWasCancelled = false
            val raw = handleLock.read {
                val h = handle
                if (h == 0L || !isAvailable) return@read null
                systemDictLock.read {
                    if (systemDictGeneration.get() != dictGeneration) return@read null
                    val ngramHandle = if (useNativeSysNgram && !disableNativeSystemNgramForTest &&
                        cachedSystemNgramDict === systemNgramDict
                    ) {
                        cachedSystemNgramHandle
                    } else {
                        0L
                    }
                    usedNativeSysNgram = ngramHandle != 0L && sysNgramReturnLimit > 0
                    nativeInvoked = true
                    nativeSessionSolveRich(
                        handle = h,
                        expectedRevision = expectedRevision,
                        mode = mode,
                        nBest = nBest,
                        confluenceWindow = confluenceWindow,
                        collectSplits = collectSplits,
                        collectSegments = collectSegments,
                        tailPredRequestedN = tailPredRequestedN,
                        sysNgramHandle = ngramHandle,
                        sysNgramReturnLimit = if (usedNativeSysNgram) sysNgramReturnLimit else 0,
                        homophoneRequestedN = homophoneRequestedN,
                        collectChunkLattice = collectChunkLattice,
                    )
                }
            } ?: run {
                val curRev = lastCancelRevision.get()
                if (nativeInvoked && expectedRevision != 0L && curRev > expectedRevision) {
                    lastSolveWasCancelled = true
                }
                return null
            }
            val surfaces = raw[0] as Array<String>
            val yomis = raw[1] as Array<String>
            val meta = raw[2] as IntArray
            val splitsFlat = raw[3] as IntArray?
            val segsPack = raw[4] as Array<Any>?
            val segBounds = segsPack?.get(0) as IntArray?
            val segTangos = segsPack?.get(1) as Array<String>?
            val stats = raw[5] as LongArray
            val uniqueSplitsFlat = if (raw.size > 6) raw[6] as IntArray? else null
            val candCatsFlat = if (raw.size > 7) raw[7] as IntArray? else null
            val chunkLatticePack = if (raw.size > 8) raw[8] as Array<Any?>? else null
            lastResidentMemoryBytes = stats[4]
            return NativeRichSolveResult(
                surfaces = surfaces,
                yomis = yomis,
                meta = meta,
                splitsFlat = splitsFlat,
                segBounds = segBounds,
                segTangos = segTangos,
                searchNs = stats[0],
                fwdDpNs = stats[1],
                solveNs = stats[2],
                confluencePos = stats[3].toInt(),
                residentMemoryBytes = stats[4],
                usedNativeSystemNgram = usedNativeSysNgram,
                uniqueSplitsFlat = uniqueSplitsFlat,
                candCatsFlat = candCatsFlat,
                chunkLatticePack = chunkLatticePack,
            )
        }

        @Suppress("UNCHECKED_CAST")
        fun syncAndSolveRich(
            input: String,
            expectedRevision: Long = 0L,
            mode: Int = 1, // 0=BEST1_PREVIEW, 1=EXACT_KBEST, 2=WINDOWED_KBEST
            nBest: Int = 8,
            confluenceWindow: Int = 0,
            collectSplits: Boolean = false,
            collectSegments: Boolean = false,
            tailPredRequestedN: Int = 0,
        ): NativeRichSolveResult? {
            if (!syncInputOnly(input)) return null
            return solveRichAlreadySynced(
                expectedRevision = expectedRevision,
                mode = mode,
                nBest = nBest,
                confluenceWindow = confluenceWindow,
                collectSplits = collectSplits,
                collectSegments = collectSegments,
                tailPredRequestedN = tailPredRequestedN,
            )
        }

        fun reset() {
            committedInput = ""
            lastTypoEnabled = false
            lastTypoOffsetScore = 3000
            if (handle == 0L || !isAvailable) return
            handleLock.read {
                val h = handle
                if (h != 0L && isAvailable) {
                    nativeResetConversionSession(h)
                }
            }
        }

        override fun close() {
            if (handle == 0L) return
            setCancelRevision(Long.MAX_VALUE)
            val (h, trackedRef) = handleLock.write {
                val existingHandle = handle
                handle = 0L
                val ref = trackedHandleRef
                trackedHandleRef = null
                existingHandle to ref
            }
            if (trackedRef != null) {
                releaseTrackedNativeHandle(trackedRef)
            } else if (h != 0L && loaded) {
                nativeReleaseConversionSession(h)
            }
        }
    }

    fun createResidentSession(
        yomiTrie: LOUDSWithTermId,
        tangoTrie: LOUDS,
        tokenArray: TokenArray,
        yomiLbs: SuccinctBitVector,
        yomiLeaf: SuccinctBitVector,
        tokenBv: SuccinctBitVector,
        tangoLbs: SuccinctBitVector,
        connectionMatrix: com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix.CostTable,
        lexHandle: Long = 0L,
        vocabHandle: Long = 0L,
        mozcSegmenterHandle: Long = 0L,
        mozcBoundaryMode: Int = 0,
        beamWidth: Int = 20,
        enableOmission: Boolean = false,
        omissionOffsetScore: Int = 1900,
        keepAllNodes: Boolean = false,
        ngramRuleScorer: com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.NgramRuleScorer? = null,
        lexicalScorer: com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LexicalEdgeScorer? = null,
        mozcSegmenter: com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcSegmenter? = null,
    ): NativeResidentSession? {
        if (!isAvailable || connectionMatrix.isNativeHandleReleased) return null
        val dictHandle = getOrCreateSystemDictionaryHandle(
            yomiTrie = yomiTrie,
            tangoTrie = tangoTrie,
            tokenArray = tokenArray,
            yomiLbs = yomiLbs,
            yomiLeaf = yomiLeaf,
            tokenBv = tokenBv,
            tangoLbs = tangoLbs,
        )
        if (dictHandle == 0L) return null
        var capturedGen = 0L
        var resolvedLexHandle = lexHandle
        var resolvedVocabHandle = vocabHandle
        var resolvedMozcHandle = mozcSegmenterHandle
        var resolvedMozcMode = mozcBoundaryMode
        val h = systemDictLock.read {
            val activeDictHandle = synchronized(systemDictMapLock) {
                systemDictCache[yomiTrie]
                    ?.takeIf { it.tokenArray === tokenArray && it.tangoTrie === tangoTrie }
                    ?.handle ?: 0L
            }
            if (activeDictHandle == 0L) return@read 0L
            val connHandle = connectionMatrix.nativeHandle
            if (connHandle == 0L) return@read 0L
            if (lexicalScorer != null) {
                resolvedLexHandle = lexicalScorer.nativeHandle
                resolvedVocabHandle = lexicalScorer.nativeVocabHandle
            }
            if (mozcSegmenter != null) {
                resolvedMozcHandle = mozcSegmenter.nativeHandle
                resolvedMozcMode = if (resolvedMozcHandle != 0L) mozcBoundaryMode else 0
            }
            capturedGen = systemDictGeneration.get()
            nativeCreateConversionSession(
                dictHandle = activeDictHandle,
                connHandle = connHandle,
                lexHandle = resolvedLexHandle,
                vocabHandle = resolvedVocabHandle,
                mozcSegmenterHandle = resolvedMozcHandle,
                mozcBoundaryMode = resolvedMozcMode,
                beamWidth = beamWidth,
                enableOmission = enableOmission,
                omissionOffsetScore = omissionOffsetScore,
                keepAllNodes = keepAllNodes,
                useCustomNgramRules = ngramRuleScorer != null,
                ngramRulesFlat = ngramRuleScorer?.serializedRulesForNative,
                ngramWordHashes = ngramRuleScorer?.relevantWordHashesForNative,
                ngramWordClasses = ngramRuleScorer?.relevantWordClassesForNative,
            )
        }
        return if (h != 0L) {
            NativeResidentSession(
                handle = h,
                dictGeneration = capturedGen,
                beamWidth = beamWidth,
                enableOmission = enableOmission,
                omissionOffsetScore = omissionOffsetScore,
                mozcSegmenterHandle = resolvedMozcHandle,
                mozcBoundaryMode = resolvedMozcMode,
                keepAllNodes = keepAllNodes,
                lexHandle = resolvedLexHandle,
                vocabHandle = resolvedVocabHandle,
                ngramRuleScorerIdentity = ngramRuleScorer,
            )
        } else {
            null
        }
    }
}
