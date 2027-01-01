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
 * JNI bridge to `libconverter_native.so` (pure C++17 Layer A dictionary + ConnectionMatrix +
 * LexicalScorer + Forward DP + Backward K-best A* + Post-Lattice candidate collector).
 *
 * - Packaged across Full, Lite Standard, and Lite F-Droid editions (pure MIT C++17 compiled from
 *   source via Android NDK CMake with F-Droid reproducible-build path-stripping flags and zero AI
 *   models). When native loading is unavailable or [forceKotlinFallbackForTest] is enabled, the
 *   pure-Kotlin implementation runs seamlessly as a 100% bit-exact fallback.
 * - In JVM/Robolectric unit tests: loads `app/build/host-native/libconverter_native.{dylib,so}`
 *   automatically via `buildHostConverterNative` so C++ vs Kotlin bit-exact parity tests run on host.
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

    external fun nativeCreatePosClassTable(
        flags: LongArray,
        baselineInCost: ShortArray,
    ): Long

    external fun nativeReleasePosClassTable(handle: Long)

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
        posClassTableHandle: Long = 0L,
        inputUtf16: CharArray? = null,
        nodeRawScore: IntArray? = null,
        nodeCorrMask: IntArray? = null,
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
        posClassTableHandle: Long = 0L,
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
        runNativeTailPred: Boolean,
        tailPredLookahead: Int,
        hasLeftContext: Boolean = false,
    ): Array<Any>?

    external fun nativeCreateKds2Bundle(
        fd: Int,
        offset: Long,
        length: Long,
        overrideLeftIds: ShortArray?,
        overrideRightIds: ShortArray?,
        overrideHandles: LongArray?,
        disabledMask: Int,
    ): Long

    external fun nativeReleaseKds2Bundle(handle: Long)

    external fun nativeCreateKdc1ClassifiedBundle(
        fd: Int,
        offset: Long,
        length: Long,
        kds2Handle: Long,
        overrideLeftIds: ShortArray?,
        overrideRightIds: ShortArray?,
        slotIds: Array<String>,
        slotCatOrdinals: ShortArray,
        slotOverrideHandles: LongArray?,
        slotDisabledFlags: ByteArray?,
        litSlotIndices: IntArray?,
        litNodeIds: IntArray?,
        litReadings: Array<String>?,
        litSurfaces: Array<String>?,
    ): Long

    external fun nativeReleaseKdc1ClassifiedBundle(handle: Long)

    external fun nativeSessionSetAuxiliaryDictionaries(
        sessionHandle: Long,
        kds2Handle: Long,
        sysUserHandle: Long,
        kdc1Handle: Long,
        englishReadingEnabled: Boolean,
        kdc1Mask0: Long,
        kdc1Mask1: Long,
        kdc1Mask2: Long,
    )

    external fun nativeSessionSyncInputWithNativeFlickTypo(
        handle: Long,
        inputUtf16: CharArray,
        enableTypo: Boolean,
        typoOffsetScore: Int,
        spatialPresent: ByteArray?,
        spatialCleanCenter: ByteArray?,
        spatialCommittedProb: FloatArray?,
        spatialAltOffsets: IntArray?,
        spatialAltChars: CharArray?,
        spatialAltProbs: FloatArray?,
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

    external fun nativeCollectPostLatticeCandidates(
        kds2Handle: Long,
        fallbackSysDictHandle: Long,
        sysUserDictHandle: Long,
        kdc1Handle: Long,
        connHandle: Long,
        mozcSegHandle: Long,
        sysNgramHandle: Long,
        inputUtf16: CharArray,
        hwSymbolUtf16: CharArray?,
        kdc1Mask0: Long,
        kdc1Mask1: Long,
        kdc1Mask2: Long,
        packedBoolFlags: Int,
        minInputLen: Int,
        systemCandidateLimit: Int,
        lookaheadCount: Int,
        aggressiveness: Int,
    ): Array<Any?>?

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

    internal class SessionHandleRef(
        owner: NativeResidentSession,
        val handle: Long,
        queue: ReferenceQueue<NativeResidentSession>,
    ) : WeakReference<NativeResidentSession>(owner, queue) {
        val released = java.util.concurrent.atomic.AtomicBoolean(false)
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
    private val sessionHandleRefQueue = ReferenceQueue<NativeResidentSession>()
    private val liveSessionHandleRefs = HashSet<SessionHandleRef>()
    private val systemDictMmapOpeners = WeakHashMap<LOUDSWithTermId, () -> Long>()
    private val retiredSystemDicts = java.util.Collections.newSetFromMap(WeakHashMap<LOUDSWithTermId, Boolean>())
    internal class Kds2LiveInfo(
        val handle: Long,
        val hasMappedPos: Boolean,
    )

    internal class BundleMaterialization(
        val handle: Long,
        val pinnedOwners: List<Any>? = null,
        val embeddedDictHandles: LongArray? = null,
        val hasMappedPos: Boolean = false,
        val boundKds2Handle: Long = 0L,
    )

    private class EngineBundleEntry {
        var kds2Opener: (() -> BundleMaterialization)? = null
        var kds2Handle: Long = 0L
        var kds2HasMappedPos: Boolean = false
        var kds2Ref: OwnedNativeHandleRef? = null
        var kds2PinnedOwners: List<Any>? = null
        var kds2EmbeddedDictHandles: LongArray? = null

        var kdc1Opener: ((() -> Kds2LiveInfo) -> BundleMaterialization)? = null
        var kdc1Handle: Long = 0L
        var kdc1Ref: OwnedNativeHandleRef? = null
        var kdc1PinnedOwners: List<Any>? = null
        var kdc1EmbeddedDictHandles: LongArray? = null
    }

    private val engineBundles = WeakHashMap<Any, EngineBundleEntry>()
    @Volatile
    private var cachedSystemNgramDict: com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramDictionary? = null
    @Volatile
    private var cachedSystemNgramHandle: Long = 0L

    internal fun isCachedSystemNgramReady(
        dict: com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramDictionary,
    ): Boolean = isAvailable && !disableNativeSystemNgramForTest && dict.ruleCount > 0 &&
        cachedSystemNgramDict === dict && cachedSystemNgramHandle != 0L

    private fun releaseBundleRefInWriteLock(ref: OwnedNativeHandleRef?): Boolean {
        if (ref == null) return false
        synchronized(ownedHandleLock) {
            liveOwnedHandleRefs.remove(ref)
        }
        return releaseOwnedHandleRefLocked(ref)
    }

    internal fun getOrCreateDictHandleInWriteLock(
        yomiTrie: LOUDSWithTermId,
        tangoTrie: LOUDS,
        tokenArray: TokenArray,
        yomiLbs: SuccinctBitVector,
        yomiLeaf: SuccinctBitVector,
        tokenBv: SuccinctBitVector,
        tangoLbs: SuccinctBitVector,
    ): Long = getOrCreateSystemDictionaryHandleLocked(
        yomiTrie, tangoTrie, tokenArray, yomiLbs, yomiLeaf, tokenBv, tangoLbs,
    )

    private fun invalidateBundlesReferencingDictHandleLocked(freedDictHandle: Long) {
        if (freedDictHandle == 0L) return
        val refsToRelease = ArrayList<OwnedNativeHandleRef>(2)
        synchronized(systemDictMapLock) {
            for (be in engineBundles.values) {
                val inKds2 = be.kds2EmbeddedDictHandles?.any { it == freedDictHandle } == true
                val inKdc1 = be.kdc1EmbeddedDictHandles?.any { it == freedDictHandle } == true
                if (inKds2 || inKdc1) {
                    be.kdc1Ref?.let { refsToRelease.add(it) }
                    be.kdc1Handle = 0L
                    be.kdc1Ref = null
                    be.kdc1PinnedOwners = null
                    be.kdc1EmbeddedDictHandles = null
                }
                if (inKds2) {
                    be.kds2Ref?.let { refsToRelease.add(it) }
                    be.kds2Handle = 0L
                    be.kds2HasMappedPos = false
                    be.kds2Ref = null
                    be.kds2PinnedOwners = null
                    be.kds2EmbeddedDictHandles = null
                }
            }
        }
        if (refsToRelease.isNotEmpty()) {
            systemDictGeneration.incrementAndGet()
            for (r in refsToRelease) {
                releaseBundleRefInWriteLock(r)
            }
        }
    }

    internal fun configureEngineKds2Bundle(owner: Any, opener: (() -> BundleMaterialization)?) {
        systemDictLock.write {
            drainExpiredOwnedNativeHandlesLocked()
            val entry = synchronized(systemDictMapLock) {
                engineBundles.getOrPut(owner) { EngineBundleEntry() }
            }
            val oldKds2Ref = entry.kds2Ref
            entry.kds2Handle = 0L
            entry.kds2HasMappedPos = false
            entry.kds2Ref = null
            entry.kds2PinnedOwners = null
            entry.kds2EmbeddedDictHandles = null
            entry.kds2Opener = opener
            // KDC1 shares KDS2's POS table bytes when no custom POS override is active;
            // invalidate any materialized KDC1 handle so it re-binds against the new KDS2.
            val oldKdc1Ref = entry.kdc1Ref
            entry.kdc1Handle = 0L
            entry.kdc1Ref = null
            entry.kdc1PinnedOwners = null
            entry.kdc1EmbeddedDictHandles = null
            systemDictGeneration.incrementAndGet()
            releaseBundleRefInWriteLock(oldKdc1Ref)
            releaseBundleRefInWriteLock(oldKds2Ref)
        }
    }

    internal fun configureEngineKdc1Bundle(owner: Any, opener: ((() -> Kds2LiveInfo) -> BundleMaterialization)?) {
        systemDictLock.write {
            drainExpiredOwnedNativeHandlesLocked()
            val entry = synchronized(systemDictMapLock) {
                engineBundles.getOrPut(owner) { EngineBundleEntry() }
            }
            val oldKdc1Ref = entry.kdc1Ref
            entry.kdc1Handle = 0L
            entry.kdc1Ref = null
            entry.kdc1PinnedOwners = null
            entry.kdc1EmbeddedDictHandles = null
            entry.kdc1Opener = opener
            systemDictGeneration.incrementAndGet()
            releaseBundleRefInWriteLock(oldKdc1Ref)
        }
    }

    internal fun clearEngineKdc1Bundle(owner: Any) {
        configureEngineKdc1Bundle(owner, null)
    }

    internal fun ensureEngineBundlesMaterialized(owner: Any) {
        if (!isAvailable) return
        val ready = systemDictLock.read {
            synchronized(systemDictMapLock) {
                val e = engineBundles[owner] ?: return@synchronized true
                (e.kds2Opener == null || e.kds2Handle != 0L) &&
                    (e.kdc1Opener == null || e.kdc1Handle != 0L)
            }
        }
        if (ready) return
        systemDictLock.write {
            drainExpiredOwnedNativeHandlesLocked()
            val entry = synchronized(systemDictMapLock) { engineBundles[owner] }
                ?: return@write
            if (entry.kds2Handle == 0L && entry.kds2Opener != null) {
                val mat = runCatching { entry.kds2Opener!!.invoke() }.getOrNull()
                if (mat != null && mat.handle != 0L) {
                    entry.kds2Handle = mat.handle
                    entry.kds2HasMappedPos = mat.hasMappedPos
                    entry.kds2PinnedOwners = mat.pinnedOwners
                    entry.kds2EmbeddedDictHandles = mat.embeddedDictHandles
                    entry.kds2Ref = trackOwnedNativeHandle(owner, mat.handle) { nativeReleaseKds2Bundle(it) }
                }
            }
            if (entry.kdc1Handle == 0L && entry.kdc1Opener != null) {
                val mat = runCatching {
                    entry.kdc1Opener!!.invoke { Kds2LiveInfo(entry.kds2Handle, entry.kds2HasMappedPos) }
                }.getOrNull()
                if (mat != null && mat.handle != 0L) {
                    if (mat.boundKds2Handle != 0L && entry.kds2Handle != mat.boundKds2Handle) {
                        runCatching { nativeReleaseKdc1ClassifiedBundle(mat.handle) }
                    } else {
                        entry.kdc1Handle = mat.handle
                        entry.kdc1PinnedOwners = mat.pinnedOwners
                        entry.kdc1EmbeddedDictHandles = mat.embeddedDictHandles
                        entry.kdc1Ref = trackOwnedNativeHandle(owner, mat.handle) { nativeReleaseKdc1ClassifiedBundle(it) }
                    }
                }
            }
        }
    }

    internal fun liveBundleHandleCountForTest(): Int = systemDictLock.read {
        synchronized(systemDictMapLock) {
            var cnt = 0
            for (e in engineBundles.values) {
                if (e.kds2Handle != 0L && e.kds2Ref?.released == false) cnt++
                if (e.kdc1Handle != 0L && e.kdc1Ref?.released == false) cnt++
            }
            cnt
        }
    }

    private fun releaseDictHandleRefLocked(ref: DictHandleRef): Boolean {
        ref.clear()
        if (ref.released || ref.handle == 0L) return false
        ref.released = true
        invalidateBundlesReferencingDictHandleLocked(ref.handle)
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
            invalidateBundlesReferencingDictHandleLocked(entry.handle)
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

    private fun trackSessionHandle(owner: NativeResidentSession, handle: Long): SessionHandleRef? {
        if (handle == 0L) return null
        return synchronized(ownedHandleLock) {
            SessionHandleRef(owner, handle, sessionHandleRefQueue).also {
                liveSessionHandleRefs.add(it)
            }
        }
    }

    private fun releaseSessionHandleDirect(ref: SessionHandleRef?): Boolean {
        if (ref == null) return false
        synchronized(ownedHandleLock) {
            liveSessionHandleRefs.remove(ref)
        }
        ref.clear()
        if (!ref.released.compareAndSet(false, true) || ref.handle == 0L) return false
        if (loaded) {
            runCatching { nativeReleaseConversionSession(ref.handle) }
        }
        return true
    }

    internal fun drainExpiredSessionHandles(fullScan: Boolean = false): Int {
        val expired = synchronized(ownedHandleLock) {
            val toFree = ArrayList<SessionHandleRef>()
            while (true) {
                val ref = sessionHandleRefQueue.poll() as? SessionHandleRef ?: break
                liveSessionHandleRefs.remove(ref)
                if (!ref.released.get() && ref.handle != 0L) {
                    toFree.add(ref)
                }
            }
            if (fullScan && liveSessionHandleRefs.isNotEmpty()) {
                val it = liveSessionHandleRefs.iterator()
                while (it.hasNext()) {
                    val ref = it.next()
                    if (ref.get() == null) {
                        it.remove()
                        if (!ref.released.get() && ref.handle != 0L) {
                            toFree.add(ref)
                        }
                    }
                }
            }
            toFree
        }
        if (expired.isEmpty()) return 0
        var released = 0
        for (ref in expired) {
            ref.clear()
            if (ref.released.compareAndSet(false, true) && ref.handle != 0L) {
                if (loaded) {
                    runCatching { nativeReleaseConversionSession(ref.handle) }
                }
                released++
            }
        }
        return released
    }

    internal fun liveSessionHandleCountForTest(): Int =
        synchronized(ownedHandleLock) { liveSessionHandleRefs.count { !it.released.get() } }

    private fun drainExpiredOwnedNativeHandlesLocked(): Int {
        val sessionReleased = drainExpiredSessionHandles(fullScan = true)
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
        if (expired.isEmpty()) return sessionReleased
        var released = sessionReleased
        systemDictGeneration.incrementAndGet()
        for (ref in expired) {
            if (releaseOwnedHandleRefLocked(ref)) {
                released++
            }
        }
        synchronized(systemDictMapLock) {
            @Suppress("UNUSED_EXPRESSION")
            engineBundles.size // triggers WeakHashMap.expungeStaleEntries()
            for (be in engineBundles.values) {
                if (be.kdc1Ref?.released == true) {
                    be.kdc1Handle = 0L
                    be.kdc1Ref = null
                    be.kdc1PinnedOwners = null
                    be.kdc1EmbeddedDictHandles = null
                }
                if (be.kds2Ref?.released == true) {
                    be.kds2Handle = 0L
                    be.kds2HasMappedPos = false
                    be.kds2Ref = null
                    be.kds2PinnedOwners = null
                    be.kds2EmbeddedDictHandles = null
                }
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

    internal fun drainExpiredSystemDictHandlesForTest(): Int {
        val sessions = drainExpiredSessionHandles(fullScan = true)
        return sessions + systemDictLock.write { drainExpiredSystemDictHandlesLocked() }
    }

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
        if (!isAvailable || inputUtf16.isEmpty() || inputUtf16.size > 4095) return null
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
            val bundleEntries = synchronized(systemDictMapLock) {
                engineBundles.values.toList()
            }
            for (be in bundleEntries) {
                val kdc1Ref = be.kdc1Ref
                be.kdc1Handle = 0L
                be.kdc1Ref = null
                be.kdc1PinnedOwners = null
                be.kdc1EmbeddedDictHandles = null
                if (releaseBundleRefInWriteLock(kdc1Ref)) {
                    released++
                }
                val kds2Ref = be.kds2Ref
                be.kds2Handle = 0L
                be.kds2HasMappedPos = false
                be.kds2Ref = null
                be.kds2PinnedOwners = null
                be.kds2EmbeddedDictHandles = null
                if (releaseBundleRefInWriteLock(kds2Ref)) {
                    released++
                }
            }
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

    data class NativePostLatticePack(
        val surfaceUtf16: CharArray,
        val surfaceOffsets: IntArray,
        val yomiUtf16: CharArray?,
        val yomiOffsets: IntArray?,
        val candMeta: IntArray,
        val catOffsets: IntArray?,
        val catOrdinals: IntArray?,
    )

    private val EMPTY_POST_LATTICE_PACK = NativePostLatticePack(
        surfaceUtf16 = CharArray(0),
        surfaceOffsets = IntArray(0),
        yomiUtf16 = null,
        yomiOffsets = null,
        candMeta = IntArray(0),
        catOffsets = null,
        catOrdinals = null,
    )

    @Suppress("UNCHECKED_CAST")
    internal fun collectPostLatticeCandidatesSafe(
        engineOwner: Any,
        fallbackSysTriple: com.kazumaproject.markdownhelperkeyboard.converter.engine.TripleDictionaryData?,
        sysUserTriple: com.kazumaproject.markdownhelperkeyboard.converter.engine.TripleDictionaryData?,
        connectionMatrix: com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix.CostTable?,
        mozcSegmenter: com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcSegmenter?,
        systemNgramDict: com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramDictionary?,
        inputUtf16: CharArray,
        hwSymbolUtf16: CharArray?,
        kdc1Mask0: Long,
        kdc1Mask1: Long,
        kdc1Mask2: Long,
        packedBoolFlags: Int,
        minInputLen: Int,
        systemCandidateLimit: Int,
        lookaheadCount: Int,
        aggressiveness: Int,
    ): NativePostLatticePack? {
        if (!isAvailable || inputUtf16.isEmpty()) return null
        val isClassifiedOnly = ((packedBoolFlags ushr 2) and 3) != 0
        val needClassifiedExact = ((packedBoolFlags ushr 2) and 1) == 0 &&
            (kdc1Mask0 or kdc1Mask1 or kdc1Mask2) != 0L
        val wantNgram = systemNgramDict != null && systemNgramDict.ruleCount > 0 && !disableNativeSystemNgramForTest
        var needSlowMaterialize = false

        // Fast path: single shared read lock, zero wrapper/array allocations on warm keystrokes.
        var raw: Array<Any?>? = systemDictLock.read {
            var kds2H = 0L
            var kdc1H = 0L
            var fbSysH = 0L
            var sysUserH = 0L
            var hasKds2Opener = false
            var hasKdc1Opener = false
            synchronized(systemDictMapLock) {
                val be = engineBundles[engineOwner]
                if (be != null) {
                    kds2H = be.kds2Handle
                    kdc1H = be.kdc1Handle
                    hasKds2Opener = be.kds2Opener != null
                    hasKdc1Opener = be.kdc1Opener != null
                }
                if (kds2H == 0L && !hasKds2Opener && fallbackSysTriple != null) {
                    fbSysH = systemDictCache[fallbackSysTriple.yomiTrie]
                        ?.takeIf { it.tokenArray === fallbackSysTriple.tokenArray && it.tangoTrie === fallbackSysTriple.tangoTrie }
                        ?.handle ?: 0L
                }
                if (sysUserTriple != null) {
                    sysUserH = systemDictCache[sysUserTriple.yomiTrie]
                        ?.takeIf { it.tokenArray === sysUserTriple.tokenArray && it.tangoTrie === sysUserTriple.tangoTrie }
                        ?.handle ?: 0L
                }
            }
            val ngramReady = !wantNgram || (cachedSystemNgramDict === systemNgramDict && cachedSystemNgramHandle != 0L)
            if ((hasKds2Opener && kds2H == 0L) ||
                (hasKdc1Opener && kdc1H == 0L) ||
                (!isClassifiedOnly && kds2H == 0L && fallbackSysTriple != null && fbSysH == 0L) ||
                (sysUserTriple != null && sysUserH == 0L) ||
                !ngramReady
            ) {
                needSlowMaterialize = true
                return@read null
            }
            if (!isClassifiedOnly && kds2H == 0L) return@read null
            if (isClassifiedOnly && kdc1H == 0L) return@read null
            if ((kdc1Mask0 or kdc1Mask1 or kdc1Mask2) != 0L && kdc1H == 0L && !hasKdc1Opener) return@read null
            val connH = if (connectionMatrix != null && !connectionMatrix.isNativeHandleReleased) {
                connectionMatrix.nativeHandle
            } else {
                0L
            }
            val mozcH = mozcSegmenter?.nativeHandle ?: 0L
            val ngramH = if (wantNgram && cachedSystemNgramDict === systemNgramDict) cachedSystemNgramHandle else 0L
            if (needClassifiedExact && kdc1H != 0L && (connH == 0L || (wantNgram && ngramH == 0L))) {
                return@read null
            }
            nativeCollectPostLatticeCandidates(
                kds2Handle = kds2H,
                fallbackSysDictHandle = fbSysH,
                sysUserDictHandle = sysUserH,
                kdc1Handle = kdc1H,
                connHandle = connH,
                mozcSegHandle = mozcH,
                sysNgramHandle = ngramH,
                inputUtf16 = inputUtf16,
                hwSymbolUtf16 = hwSymbolUtf16,
                kdc1Mask0 = kdc1Mask0,
                kdc1Mask1 = kdc1Mask1,
                kdc1Mask2 = kdc1Mask2,
                packedBoolFlags = packedBoolFlags,
                minInputLen = minInputLen,
                systemCandidateLimit = systemCandidateLimit,
                lookaheadCount = lookaheadCount,
                aggressiveness = aggressiveness,
            )
        }

        if (needSlowMaterialize) {
            ensureEngineBundlesMaterialized(engineOwner)
            if (fallbackSysTriple != null) {
                getOrCreateSystemDictionaryHandle(
                    fallbackSysTriple.yomiTrie,
                    fallbackSysTriple.tangoTrie,
                    fallbackSysTriple.tokenArray,
                    fallbackSysTriple.succinctBitVectorLBSYomi,
                    fallbackSysTriple.succinctBitVectorIsLeafYomi,
                    fallbackSysTriple.succinctBitVectorTokenArray,
                    fallbackSysTriple.succinctBitVectorTangoLBS,
                )
            }
            if (sysUserTriple != null) {
                getOrCreateSystemDictionaryHandle(
                    sysUserTriple.yomiTrie,
                    sysUserTriple.tangoTrie,
                    sysUserTriple.tokenArray,
                    sysUserTriple.succinctBitVectorLBSYomi,
                    sysUserTriple.succinctBitVectorIsLeafYomi,
                    sysUserTriple.succinctBitVectorTokenArray,
                    sysUserTriple.succinctBitVectorTangoLBS,
                )
            }
            if (wantNgram) {
                getOrCreateSystemNgramHandle(systemNgramDict!!)
            }
            raw = systemDictLock.read {
                var kds2H = 0L
                var kdc1H = 0L
                var fbSysH = 0L
                var sysUserH = 0L
                var hasKdc1Opener = false
                synchronized(systemDictMapLock) {
                    val be = engineBundles[engineOwner]
                    if (be != null) {
                        kds2H = be.kds2Handle
                        kdc1H = be.kdc1Handle
                        hasKdc1Opener = be.kdc1Opener != null
                    }
                    if (fallbackSysTriple != null && kds2H == 0L) {
                        fbSysH = systemDictCache[fallbackSysTriple.yomiTrie]
                            ?.takeIf { it.tokenArray === fallbackSysTriple.tokenArray && it.tangoTrie === fallbackSysTriple.tangoTrie }
                            ?.handle ?: 0L
                    }
                    if (sysUserTriple != null) {
                        sysUserH = systemDictCache[sysUserTriple.yomiTrie]
                            ?.takeIf { it.tokenArray === sysUserTriple.tokenArray && it.tangoTrie === sysUserTriple.tangoTrie }
                            ?.handle ?: 0L
                    }
                }
                if (hasKdc1Opener && kdc1H == 0L) return@read null
                if (!isClassifiedOnly && kds2H == 0L) return@read null
                if (isClassifiedOnly && kdc1H == 0L) return@read null
                if ((kdc1Mask0 or kdc1Mask1 or kdc1Mask2) != 0L && kdc1H == 0L && !hasKdc1Opener) return@read null
                val connH = if (connectionMatrix != null && !connectionMatrix.isNativeHandleReleased) {
                    connectionMatrix.nativeHandle
                } else {
                    0L
                }
                val mozcH = mozcSegmenter?.nativeHandle ?: 0L
                val ngramH = if (wantNgram && cachedSystemNgramDict === systemNgramDict) cachedSystemNgramHandle else 0L
                if (needClassifiedExact && kdc1H != 0L && (connH == 0L || (wantNgram && ngramH == 0L))) {
                    return@read null
                }
                nativeCollectPostLatticeCandidates(
                    kds2Handle = kds2H,
                    fallbackSysDictHandle = fbSysH,
                    sysUserDictHandle = sysUserH,
                    kdc1Handle = kdc1H,
                    connHandle = connH,
                    mozcSegHandle = mozcH,
                    sysNgramHandle = ngramH,
                    inputUtf16 = inputUtf16,
                    hwSymbolUtf16 = hwSymbolUtf16,
                    kdc1Mask0 = kdc1Mask0,
                    kdc1Mask1 = kdc1Mask1,
                    kdc1Mask2 = kdc1Mask2,
                    packedBoolFlags = packedBoolFlags,
                    minInputLen = minInputLen,
                    systemCandidateLimit = systemCandidateLimit,
                    lookaheadCount = lookaheadCount,
                    aggressiveness = aggressiveness,
                )
            }
        }
        val res = raw ?: return null
        if (res.isEmpty()) return EMPTY_POST_LATTICE_PACK

        val surfU16 = res[0] as? CharArray ?: return null
        val surfOff = res[1] as? IntArray ?: return null
        val yomiU16 = res[2] as? CharArray
        val yomiOff = res[3] as? IntArray
        val meta = res[4] as? IntArray ?: return null
        val catOff = res[5] as? IntArray
        val catOrd = res[6] as? IntArray
        return NativePostLatticePack(
            surfaceUtf16 = surfU16,
            surfaceOffsets = surfOff,
            yomiUtf16 = yomiU16,
            yomiOffsets = yomiOff,
            candMeta = meta,
            catOffsets = catOff,
            catOrdinals = catOrd,
        )
    }

    data class NativeRichSolveResult(
        val surfaces: Array<String>,
        val yomis: Array<String>,
        val meta: IntArray, // 5 ints per candidate: cost, (l<<16)|(r&0xFFFF), srcMask, corrMask, flags(bit0=tailInc, bit1=sysNgramHit, bit2=standaloneHit, bit3=best1StrictUnique, bit4=hasProperNounPerson, bits8..23=initialParticleDiscount)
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
        val tailPredActive: Boolean = false,
        /** Per-candidate lexical protection bits indexed by UTF-16 offset in the surface (0..63). */
        val lexicalKanaDeletionMasks: LongArray = LongArray(0),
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
        val posClassTableHandle: Long = 0L,
    ) : AutoCloseable {
        // Serializes all C++ NativeConversionSession mutating/solving operations while leaving
        // setCancelRevision() lock-free (~10 ns via handleLock.read only).
        // Strict lock order: mutatorLock -> handleLock -> systemDictLock -> systemDictMapLock.
        private val mutatorLock = Any()
        private val handleLock = ReentrantReadWriteLock()
        private var sessionHandleRef: SessionHandleRef? = trackSessionHandle(this, handle)

        val isValid: Boolean
            get() = handle != 0L && isAvailable && systemDictGeneration.get() == dictGeneration

        internal var committedInput: String = ""
        internal var lastUserDictRevision: Long = Long.MIN_VALUE
        internal var lastUserDictRepoRef: WeakReference<Any>? = null
        internal var lastUserDictEmpty: Boolean? = null
        internal var lastLearnRepoRef: WeakReference<Any>? = null
        internal var lastLearnDictRevision: Long = Long.MIN_VALUE
        internal var lastHasLearnRepo: Boolean = false
        internal var lastTypoEnabled: Boolean = false
        internal var lastTypoOffsetScore: Int = 3000
        internal var lastClassifiedGeneration: Long = Long.MIN_VALUE
        internal var lastClassifiedCategories: Set<com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory> = emptySet()
        internal var lastEnglishReadingGeneration: Long = Long.MIN_VALUE
        internal var lastSystemUserDictGeneration: Long = Long.MIN_VALUE
        private var lastAuxConfigured: Boolean = false
        private var lastAuxOwnerRef: WeakReference<Any>? = null
        private var lastAuxSysUserTriple: com.kazumaproject.markdownhelperkeyboard.converter.engine.TripleDictionaryData? = null
        private var lastAuxEngEnabled: Boolean = false
        private var lastAuxMask0: Long = 0L
        private var lastAuxMask1: Long = 0L
        private var lastAuxMask2: Long = 0L
        private var hasDirtyEphemeralTail: Boolean = false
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

        fun syncInputOnly(input: String): Boolean = synchronized(mutatorLock) {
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
            ok
        }

        internal fun setAuxiliaryDictionariesForEngine(
            engineOwner: Any,
            sysUserTriple: com.kazumaproject.markdownhelperkeyboard.converter.engine.TripleDictionaryData?,
            englishReadingEnabled: Boolean,
            kdc1Mask0: Long,
            kdc1Mask1: Long,
            kdc1Mask2: Long,
        ): Boolean {
            if (handle == 0L || !isAvailable) return false
            synchronized(mutatorLock) {
                if (lastAuxConfigured &&
                    handle != 0L &&
                    systemDictGeneration.get() == dictGeneration &&
                    lastAuxOwnerRef?.get() === engineOwner &&
                    lastAuxSysUserTriple === sysUserTriple &&
                    lastAuxEngEnabled == englishReadingEnabled &&
                    lastAuxMask0 == kdc1Mask0 &&
                    lastAuxMask1 == kdc1Mask1 &&
                    lastAuxMask2 == kdc1Mask2
                ) {
                    return true
                }
            }
            ensureEngineBundlesMaterialized(engineOwner)
            if (sysUserTriple != null) {
                getOrCreateSystemDictionaryHandle(
                    sysUserTriple.yomiTrie,
                    sysUserTriple.tangoTrie,
                    sysUserTriple.tokenArray,
                    sysUserTriple.succinctBitVectorLBSYomi,
                    sysUserTriple.succinctBitVectorIsLeafYomi,
                    sysUserTriple.succinctBitVectorTokenArray,
                    sysUserTriple.succinctBitVectorTangoLBS,
                )
            }
            return synchronized(mutatorLock) {
                val ok = handleLock.read {
                    val h = handle
                    if (h == 0L || !isAvailable) return@read false
                    systemDictLock.read {
                        if (systemDictGeneration.get() != dictGeneration) return@read false
                        var kds2H = 0L
                        var kdc1H = 0L
                        var sysUserH = 0L
                        synchronized(systemDictMapLock) {
                            val be = engineBundles[engineOwner]
                            if (be != null) {
                                kds2H = be.kds2Handle
                                kdc1H = be.kdc1Handle
                            }
                            if (sysUserTriple != null) {
                                sysUserH = systemDictCache[sysUserTriple.yomiTrie]
                                    ?.takeIf { it.tokenArray === sysUserTriple.tokenArray && it.tangoTrie === sysUserTriple.tangoTrie }
                                    ?.handle ?: 0L
                            }
                        }
                        nativeSessionSetAuxiliaryDictionaries(
                            sessionHandle = h,
                            kds2Handle = kds2H,
                            sysUserHandle = sysUserH,
                            kdc1Handle = kdc1H,
                            englishReadingEnabled = englishReadingEnabled,
                            kdc1Mask0 = kdc1Mask0,
                            kdc1Mask1 = kdc1Mask1,
                            kdc1Mask2 = kdc1Mask2,
                        )
                        true
                    }
                }
                if (ok) {
                    lastAuxConfigured = true
                    if (lastAuxOwnerRef?.get() !== engineOwner) {
                        lastAuxOwnerRef = WeakReference(engineOwner)
                    }
                    lastAuxSysUserTriple = sysUserTriple
                    lastAuxEngEnabled = englishReadingEnabled
                    lastAuxMask0 = kdc1Mask0
                    lastAuxMask1 = kdc1Mask1
                    lastAuxMask2 = kdc1Mask2
                }
                ok
            }
        }

        fun syncInputWithNativeFlickTypo(
            input: String,
            enableTypo: Boolean,
            typoOffsetScore: Int,
            spatialPriors: List<com.kazumaproject.markdownhelperkeyboard.kana_typo.SpatialCharPrior?>? = null,
            externalNodesWithEndPos: List<Pair<Int, com.kazumaproject.graph.Node>>? = null,
            timeNodesWithEndPos: List<Pair<Int, com.kazumaproject.graph.Node>>? = null,
        ): Int = synchronized(mutatorLock) {
            if (handle == 0L || !isAvailable) return -1
            val chars = input.toCharArray()
            val L = chars.size

            var spPresent: ByteArray? = null
            var spClean: ByteArray? = null
            var spCommitted: FloatArray? = null
            var spAltOff: IntArray? = null
            var spAltChars: CharArray? = null
            var spAltProbs: FloatArray? = null

            if (enableTypo && L >= 2 && !spatialPriors.isNullOrEmpty()) {
                var totalAlts = 0
                var anyNonNull = false
                for (i in 0 until L) {
                    val p = spatialPriors.getOrNull(i)
                    if (p != null) {
                        anyNonNull = true
                        for ((altStr, _) in p.alternatives) {
                            if (altStr.length == 1) totalAlts++
                        }
                    }
                }
                if (anyNonNull) {
                    spPresent = ByteArray(L)
                    spClean = ByteArray(L)
                    spCommitted = FloatArray(L) { 1.0f }
                    spAltOff = IntArray(L + 1)
                    spAltChars = CharArray(totalAlts)
                    spAltProbs = FloatArray(totalAlts)
                    var aDst = 0
                    for (i in 0 until L) {
                        spAltOff[i] = aDst
                        val p = spatialPriors.getOrNull(i)
                        if (p != null) {
                            spPresent[i] = 1
                            spClean[i] = if (p.isCleanCenter) 1 else 0
                            spCommitted[i] = p.committedProb
                            for ((altStr, altProb) in p.alternatives) {
                                if (altStr.length == 1) {
                                    spAltChars[aDst] = altStr[0]
                                    spAltProbs[aDst] = altProb
                                    aDst++
                                }
                            }
                        }
                    }
                    spAltOff[L] = aDst
                }
            }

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
                    nativeSessionSyncInputWithNativeFlickTypo(
                        handle = h,
                        inputUtf16 = chars,
                        enableTypo = enableTypo,
                        typoOffsetScore = typoOffsetScore,
                        spatialPresent = spPresent,
                        spatialCleanCenter = spClean,
                        spatialCommittedProb = spCommitted,
                        spatialAltOffsets = spAltOff,
                        spatialAltChars = spAltChars,
                        spatialAltProbs = spAltProbs,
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
            reused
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
        ): Int = synchronized(mutatorLock) {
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

        fun nonUnknownTailMask(maxTailLen: Int = 8): Int = synchronized(mutatorLock) {
            if (handle == 0L || !isAvailable) return 0
            handleLock.read {
                val h = handle
                if (h == 0L || !isAvailable) return@read 0
                systemDictLock.read {
                    if (systemDictGeneration.get() != dictGeneration) return@read 0
                    nativeSessionNonUnknownTailMask(h, maxTailLen)
                }
            }
        }

        fun clearEphemeralTail() = synchronized(mutatorLock) {
            if (!hasDirtyEphemeralTail) return
            hasDirtyEphemeralTail = false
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
        ) = synchronized(mutatorLock) {
            if (handle == 0L || !isAvailable) return
            val count = nodes.size
            if (count == 0) {
                if (ephemeral) clearEphemeralTail()
                return
            }
            if (ephemeral) {
                hasDirtyEphemeralTail = true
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
        ): NativeSessionResult? = synchronized(mutatorLock) {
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
            runNativeTailPred: Boolean = false,
            tailPredLookahead: Int = 3,
            inputHint: String? = null,
            hasLeftContext: Boolean = false,
        ): NativeRichSolveResult? {
            if (handle == 0L || !isAvailable) return null
            val useNativeSysNgram = systemNgramDict != null && (sysNgramReturnLimit > 0 || runNativeTailPred)
            if (useNativeSysNgram && !isCachedSystemNgramReady(systemNgramDict!!)) {
                // Materialize once outside mutatorLock/handleLock to respect lock order.
                getOrCreateSystemNgramHandle(systemNgramDict)
            }
            return synchronized(mutatorLock) {
                if (handle == 0L || !isAvailable) return@synchronized null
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
                        usedNativeSysNgram = ngramHandle != 0L && (sysNgramReturnLimit > 0 || runNativeTailPred)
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
                            runNativeTailPred = runNativeTailPred,
                            tailPredLookahead = tailPredLookahead,
                            hasLeftContext = hasLeftContext,
                        )
                    }
                } ?: run {
                    val curRev = lastCancelRevision.get()
                    if (nativeInvoked && expectedRevision != 0L && curRev > expectedRevision) {
                        lastSolveWasCancelled = true
                    }
                    return@synchronized null
                }
                val surfU16 = raw[0] as CharArray
                val surfOff = raw[1] as IntArray
                val yomiU16 = raw[2] as CharArray
                val yomiOff = raw[3] as IntArray
                val meta = raw[4] as IntArray
                val splitsFlat = raw[5] as IntArray?
                val segsPack = raw[6] as Array<Any>?
                val segBounds = segsPack?.get(0) as IntArray?
                val segTangos: Array<String>? = if (segsPack != null && segsPack.size >= 3) {
                    val segU16 = segsPack[1] as CharArray
                    val segOff = segsPack[2] as IntArray
                    val uCount = (segOff.size - 1).coerceAtLeast(0)
                    Array(uCount) { ui ->
                        val o0 = segOff[ui]
                        val o1 = segOff[ui + 1]
                        if (o1 > o0) String(segU16, o0, o1 - o0) else ""
                    }
                } else {
                    null
                }
                val stats = raw[7] as LongArray
                val uniqueSplitsFlat = if (raw.size > 8) raw[8] as IntArray? else null
                val candCatsFlat = if (raw.size > 9) raw[9] as IntArray? else null
                val chunkLatticePack = if (raw.size > 10) raw[10] as Array<Any?>? else null

                val count = meta.size / 5
                val refInput = inputHint ?: committedInput
                val surfaces = Array(count) { i ->
                    val s0 = surfOff[i]
                    val s1 = surfOff[i + 1]
                    if (s1 > s0) {
                        val slen = s1 - s0
                        if (slen == refInput.length && utf16EqualsString(surfU16, s0, slen, refInput)) {
                            refInput
                        } else {
                            String(surfU16, s0, slen)
                        }
                    } else {
                        ""
                    }
                }
                var prevY0 = -1
                var prevYLen = -1
                var prevYStr = ""
                val yomis = Array(count) { i ->
                    val y0 = yomiOff[i]
                    val y1 = yomiOff[i + 1]
                    val ylen = y1 - y0
                    val yStr = if (ylen <= 0) {
                        ""
                    } else if (ylen == refInput.length && utf16EqualsString(yomiU16, y0, ylen, refInput)) {
                        refInput
                    } else if (ylen == prevYLen && prevY0 >= 0 && utf16RangeEquals(yomiU16, y0, prevY0, ylen)) {
                        prevYStr
                    } else {
                        String(yomiU16, y0, ylen)
                    }
                    prevY0 = y0
                    prevYLen = ylen
                    prevYStr = yStr
                    yStr
                }

                val tailPredActive = stats.size >= 6 && stats[5] != 0L
                lastResidentMemoryBytes = stats[4]
                NativeRichSolveResult(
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
                    tailPredActive = tailPredActive,
                    lexicalKanaDeletionMasks = raw.getOrNull(11) as? LongArray ?: LongArray(0),
                )
            }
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

        fun reset() = synchronized(mutatorLock) {
            committedInput = ""
            lastTypoEnabled = false
            lastTypoOffsetScore = 3000
            hasDirtyEphemeralTail = false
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
            synchronized(mutatorLock) {
                handleLock.write {
                    val ref = sessionHandleRef
                    sessionHandleRef = null
                    val h = handle
                    handle = 0L
                    if (ref != null) {
                        releaseSessionHandleDirect(ref)
                    } else if (h != 0L && loaded) {
                        nativeReleaseConversionSession(h)
                    }
                }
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
        posClassTable: com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable? = null,
    ): NativeResidentSession? {
        if (!isAvailable || connectionMatrix.isNativeHandleReleased) return null
        drainExpiredSessionHandles(fullScan = false)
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
        var resolvedPosClassHandle = 0L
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
            resolvedPosClassHandle = posClassTable?.nativeHandle ?: 0L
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
                posClassTableHandle = resolvedPosClassHandle,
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
                posClassTableHandle = resolvedPosClassHandle,
            )
        } else {
            null
        }
    }

    private fun utf16EqualsString(buf: CharArray, off: Int, len: Int, s: String): Boolean {
        if (len != s.length) return false
        for (k in 0 until len) {
            if (buf[off + k] != s[k]) return false
        }
        return true
    }

    private fun utf16RangeEquals(buf: CharArray, offA: Int, offB: Int, len: Int): Boolean {
        for (k in 0 until len) {
            if (buf[offA + k] != buf[offB + k]) return false
        }
        return true
    }
}
