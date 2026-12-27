package com.kazumaproject.markdownhelperkeyboard.kana_typo

import android.content.Context
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

data class KanaTypoResult(
    val mode: KanaTypoMode,
    val originalInput: String,
    val normalizedInput: String,
    val correctedReading: String,
    val changed: Boolean,
    val passesExecuted: Int,
    val guardrailReverted: Boolean,
    val latencyMs: Long,
)

data class KanaTypoTopKResult(
    val mode: KanaTypoMode,
    val originalInput: String,
    val normalizedInput: String,
    val candidates: List<ReadingCandidate>,
    val passesExecuted: Int,
    val guardrailReverted: Boolean,
    val latencyMs: Long,
) {
    val hasCorrections: Boolean get() = candidates.isNotEmpty()
    val primaryReading: String get() = candidates.firstOrNull()?.reading ?: originalInput
}

/**
 * Completely offline 12-key Flick reading typo corrector backed by a zero-dependency
 * pure-C++ ARM NEON INT8 inference engine ([KanaTypoNativeEngine]).
 *
 * Architecture:
 * - Pure C++ ARM NEON INT8 Transformer runtime lives in `libkana_typo_neon.so` (zero ORT bloat).
 * - 2-axis + `<BOS>` + `$SWAP_NEXT` + Top-K branching decode lives in [KanaTypoDecoder].
 * - Length-aware Viterbi cost verification & ranking live in [ViterbiCorrectionVerifier].
 */
class KanaTypoCorrector private constructor(
    private val resourceLoader: ResourceLoader,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val decodeConfig: KanaTypoDecodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
) : AutoCloseable {

    private interface ResourceLoader {
        fun openCharVocab(): InputStream
        fun openTagVocab(): InputStream
        fun createNativeEngine(): KanaTypoNativeEngine
    }

    private class LoadedRuntime(
        val engine: KanaTypoNativeEngine,
        val charVocab: Map<String, Int>,
        val bosId: Int,
        val unkId: Int,
        val idToTag: Array<String>,
    ) : AutoCloseable {
        override fun close() {
            runCatching { engine.close() }
        }
    }

    private val lifecycleMutex = Mutex()
    private val runtimeLock = ReentrantLock()

    @Volatile
    private var runtime: LoadedRuntime? = null

    @Volatile
    private var closed: Boolean = false

    private val cancelRevision = java.util.concurrent.atomic.AtomicLong(0L)

    val isInitialized: Boolean
        get() = runtime != null

    private fun unlockAndCloseIfClosed() {
        var pendingClose = if (closed) {
            val r = runtime
            runtime = null
            r
        } else {
            null
        }
        runtimeLock.unlock()
        // Dekker post-unlock re-check: closes the narrow window where close() set closed=true
        // and observed tryLock()==false between our pre-unlock read of closed and unlock().
        if (pendingClose == null && closed && runtime != null) {
            runtimeLock.lock()
            try {
                if (closed) {
                    pendingClose = runtime
                    runtime = null
                }
            } finally {
                runtimeLock.unlock()
            }
        }
        pendingClose?.close()
    }

    /**
     * Eagerly loads the vocabularies and native NEON model on [dispatcher] off the main thread
     * so the first conversion request never blocks waiting for cold asset/model initialization.
     */
    suspend fun prewarm(): Boolean = withContext(dispatcher) {
        if (closed || !isActive) return@withContext false
        if (runtime != null) return@withContext true
        lifecycleMutex.withLock {
            runtimeLock.lock()
            try {
                if (closed || !isActive) return@withLock false
                ensureLoadedLocked()
                !closed
            } finally {
                unlockAndCloseIfClosed()
            }
        }
    }

    /**
     * Abort stale inference between layers. A release confirming the exact flick
     * in progress can use its raw logits. Only that pass may finish on its original
     * native revision. The worker forwards the new revision before releasing the lock.
     */
    fun setCancelRevision(revision: Long, confirmedFlick: String? = null) {
        val effective = if (revision <= 0L) {
            cancelRevision.set(0L)
            0L
        } else {
            cancelRevision.accumulateAndGet(revision, ::maxOf)
        }
        val pass = prepared.get()
        if (pass != null && revision == effective && revision > 0L) {
            if (pass.input != confirmedFlick) {
                prepared.compareAndSet(pass, null)
            } else if (pass.logits == null && prepared.get() === pass) {
                return
            }
        } else if (effective == 0L) {
            discardPreparedPass()
        }
        runtime?.engine?.setCancelRevision(effective)
    }

    private fun isRevisionCancelled(expectedRevision: Long): Boolean {
        if (expectedRevision <= 0L) return false
        val cur = cancelRevision.get()
        return cur > 0L && cur != expectedRevision
    }

    /**
     * Convenience wrapper returning only the top-1 primary reading candidate.
     */
    suspend fun correct(
        rawReading: String,
        mode: KanaTypoMode = KanaTypoMode.FLICK,
        maxPasses: Int = MAX_PASSES_V4,
    ): KanaTypoResult {
        val topK = correctTopK(rawReading = rawReading, mode = mode, maxPasses = maxPasses)
        val primary = topK.candidates.firstOrNull { it.isPrimary }
        val changed = primary != null && primary.reading != topK.normalizedInput && primary.reading != rawReading
        return KanaTypoResult(
            mode = mode,
            originalInput = rawReading,
            normalizedInput = topK.normalizedInput,
            correctedReading = if (changed) primary!!.reading else rawReading,
            changed = changed,
            passesExecuted = topK.passesExecuted,
            guardrailReverted = topK.guardrailReverted,
            latencyMs = topK.latencyMs,
        )
    }

    // Only the raw model scores are independent of the final touch coordinates.
    // Keep one gesture's scores on the worker and consume them at most once.
    private class FirstPass(val input: String) {
        @Volatile var logits: Array<FloatArray>? = null
    }

    private val prepared = AtomicReference<FirstPass?>()

    internal fun discardPreparedPass() {
        prepared.set(null)
    }

    internal suspend fun prepareFlickPass(input: String, revision: Long) = withContext(dispatcher) {
        if (closed || !isActive || isRevisionCancelled(revision) || !runtimeLock.tryLock()) {
            return@withContext
        }
        try {
            val loaded = runtime ?: return@withContext
            val chars = splitCodePoints(KanaInputNormalizer.normalize(input))
            if (chars.size !in MIN_INPUT_CHARS..MAX_V4_INPUT_CHARS) return@withContext
            val pass = FirstPass(input)
            prepared.set(pass)
            try {
                if (!isActive || closed || isRevisionCancelled(revision)) return@withContext
                pass.logits = inferLogitsOrNull(loaded, chars, revision)
            } finally {
                if (pass.logits == null || !isActive || closed) prepared.compareAndSet(pass, null)
                loaded.engine.setCancelRevision(cancelRevision.get())
            }
        } finally {
            unlockAndCloseIfClosed()
        }
    }

    /**
     * Runs 2-axis decoding with Top-K reading branching and up to [maxPasses] iterative refinement
     * passes using the pure-C++ ARM NEON engine.
     */
    suspend fun correctTopK(
        rawReading: String,
        mode: KanaTypoMode = KanaTypoMode.FLICK,
        maxPasses: Int = MAX_PASSES_V4,
        spatialPriors: List<SpatialCharPrior?>? = null,
        maxPass2Candidates: Int = Int.MAX_VALUE,
        maxReturnedCandidates: Int = Int.MAX_VALUE,
        expectedRevision: Long = 0L,
    ): KanaTypoTopKResult = withContext(dispatcher) {
        val startNs = System.nanoTime()
        if (isRevisionCancelled(expectedRevision)) {
            return@withContext emptyTopKResult(mode, rawReading, rawReading, startNs)
        }
        val normalized = KanaInputNormalizer.normalize(rawReading)
        val initialChars = splitCodePoints(normalized)
        if (initialChars.size < MIN_INPUT_CHARS || initialChars.size > MAX_V4_INPUT_CHARS) {
            return@withContext emptyTopKResult(mode, rawReading, normalized, startNs)
        }

        lifecycleMutex.withLock {
            runtimeLock.lock()
            try {
                if (closed || !isActive || isRevisionCancelled(expectedRevision)) {
                    return@withLock emptyTopKResult(mode, rawReading, normalized, startNs)
                }
                val loaded = ensureLoadedLocked()
                val inputDigits = KanaInputNormalizer.digitSpansSignature(normalized)

                val pass1Logits = prepared.getAndSet(null)?.takeIf {
                    mode == KanaTypoMode.FLICK && it.input == rawReading
                }?.logits ?: inferLogitsOrNull(loaded, initialChars, expectedRevision)
                    ?: return@withLock emptyTopKResult(mode, rawReading, normalized, startNs)
                val pass1Out = KanaTypoDecoder.decodePass(
                    chars = initialChars,
                    inputText = normalized,
                    mode = mode,
                    logits = pass1Logits,
                    idToTag = loaded.idToTag,
                    config = decodeConfig,
                    allowBranching = true,
                    spatialPriors = spatialPriors,
                    isV4BosFormat = true,
                )

                var passesExecuted = 1
                var guardrailReverted = pass1Out.guardrailReverted

                if (isRevisionCancelled(expectedRevision)) {
                    return@withLock emptyTopKResult(mode, rawReading, normalized, startNs)
                }
                if (pass1Out.candidates.isEmpty() || maxPasses < 2 || maxPass2Candidates <= 0 || closed || !isActive) {
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                    return@withLock KanaTypoTopKResult(
                        mode = mode,
                        originalInput = rawReading,
                        normalizedInput = normalized,
                        candidates = pass1Out.candidates.take(maxReturnedCandidates),
                        passesExecuted = passesExecuted,
                        guardrailReverted = guardrailReverted,
                        latencyMs = elapsedMs,
                    )
                }

                val refined = LinkedHashMap<String, ReadingCandidate>()
                val pass2SpatialFallbacks = ArrayList<ReadingCandidate>()
                val deferredFallbacks = ArrayList<ReadingCandidate>()
                var pass2CandidatesRefined = 0
                for (cand in pass1Out.candidates) {
                    if (isRevisionCancelled(expectedRevision)) {
                        return@withLock emptyTopKResult(mode, rawReading, normalized, startNs)
                    }
                    if (closed || !isActive) break
                    if (cand.viaSoftRescue) {
                        deferredFallbacks.add(cand)
                        continue
                    }

                    // Keep non-spatial exploratory single-edit branches as-is for downstream Viterbi verification.
                    // Also stop launching additional Pass-2 neural passes once maxPass2Candidates is reached
                    // (keeps inline IME latency strictly bounded during rapid typing).
                    if (
                        (cand.viaBranch && !cand.viaTwoAxis && !cand.viaSpatialRescue) ||
                        pass2CandidatesRefined >= maxPass2Candidates
                    ) {
                        mergeReadingCandidate(refined, cand)
                        continue
                    }
                    pass2CandidatesRefined++

                    var current = cand
                    val visited = HashSet<String>().apply {
                        add(normalized)
                        add(cand.reading)
                    }

                    for (passNum in 2..maxPasses) {
                        if (isRevisionCancelled(expectedRevision)) {
                            return@withLock emptyTopKResult(mode, rawReading, normalized, startNs)
                        }
                        if (closed || !isActive) break
                        val curChars = splitCodePoints(current.reading)
                        if (curChars.size < MIN_INPUT_CHARS || curChars.size > MAX_V4_INPUT_CHARS) {
                            break
                        }

                        val nextLogits = inferLogitsOrNull(loaded, curChars, expectedRevision)
                            ?: return@withLock emptyTopKResult(mode, rawReading, normalized, startNs)
                        if (passNum > passesExecuted) passesExecuted = passNum
                        // Preserve untouched spatial priors for same-length Pass 2 refinement so
                        // multi-slip physical touch sentences can resolve their 2nd slip too.
                        val pass2SpatialPriors = if (
                            spatialPriors != null &&
                            curChars.size == initialChars.size &&
                            spatialPriors.size == initialChars.size
                        ) {
                            List(curChars.size) { idx ->
                                if (curChars[idx] == initialChars[idx]) spatialPriors[idx] else null
                            }.takeIf { list -> list.any { it != null } }
                        } else {
                            null
                        }
                        val nextOut = KanaTypoDecoder.decodePass(
                            chars = curChars,
                            inputText = current.reading,
                            mode = mode,
                            logits = nextLogits,
                            idToTag = loaded.idToTag,
                            config = decodeConfig,
                            allowBranching = false,
                            isPass2 = true,
                            allowSoftRescue = false,
                            spatialPriors = pass2SpatialPriors,
                            isV4BosFormat = true,
                        )
                        if (nextOut.guardrailReverted) {
                            guardrailReverted = true
                        }

                        val nextPrimary = nextOut.candidates.firstOrNull { !it.viaSoftRescue && !it.viaSpatialRescue }
                        val nextSpatialList = nextOut.candidates.filter { it.viaSpatialRescue }
                        for (spCand in nextSpatialList) {
                            if (
                                spCand.reading != normalized &&
                                spCand.reading != current.reading &&
                                KanaInputNormalizer.digitSpansSignature(spCand.reading) == inputDigits
                            ) {
                                pass2SpatialFallbacks.add(
                                    ReadingCandidate(
                                        reading = spCand.reading,
                                        confidence = minOf(current.confidence, spCand.confidence),
                                        maxKeepProbAtEdits = maxOf(current.maxKeepProbAtEdits, spCand.maxKeepProbAtEdits),
                                        isPrimary = false,
                                        viaTwoAxis = current.viaTwoAxis,
                                        viaBranch = true,
                                        editCount = current.editCount + spCand.editCount,
                                        viaSoftRescue = false,
                                        viaSpatialRescue = true,
                                        lengthDelta = spCand.reading.length - normalized.length,
                                        hasSwapEdit = current.hasSwapEdit || spCand.hasSwapEdit,
                                        hasDeleteEdit = current.hasDeleteEdit || spCand.hasDeleteEdit,
                                        hasLeadingBosAppend = current.hasLeadingBosAppend || spCand.hasLeadingBosAppend,
                                        touchesTrailingEdge = current.touchesTrailingEdge || spCand.touchesTrailingEdge,
                                    )
                                )
                            }
                        }

                        if (nextOut.guardrailReverted || nextPrimary == null) {
                            break
                        }

                        if (
                            !visited.add(nextPrimary.reading) ||
                            KanaInputNormalizer.digitSpansSignature(nextPrimary.reading) != inputDigits
                        ) {
                            break
                        }

                        current = ReadingCandidate(
                            reading = nextPrimary.reading,
                            confidence = minOf(current.confidence, nextPrimary.confidence),
                            maxKeepProbAtEdits = maxOf(current.maxKeepProbAtEdits, nextPrimary.maxKeepProbAtEdits),
                            isPrimary = cand.isPrimary,
                            viaTwoAxis = current.viaTwoAxis || nextPrimary.viaTwoAxis,
                            viaBranch = cand.viaBranch,
                            editCount = current.editCount + nextPrimary.editCount,
                            viaSoftRescue = false,
                            viaSpatialRescue = current.viaSpatialRescue,
                            lengthDelta = nextPrimary.reading.length - normalized.length,
                            hasSwapEdit = current.hasSwapEdit || nextPrimary.hasSwapEdit,
                            hasDeleteEdit = current.hasDeleteEdit || nextPrimary.hasDeleteEdit,
                            hasLeadingBosAppend = current.hasLeadingBosAppend || nextPrimary.hasLeadingBosAppend,
                            touchesTrailingEdge = current.touchesTrailingEdge || nextPrimary.touchesTrailingEdge,
                        )
                    }

                    mergeReadingCandidate(refined, current)
                    if (current.reading != cand.reading) {
                        deferredFallbacks.add(cand.copy(isPrimary = false, viaBranch = true))
                    }
                }
                for (spFb in pass2SpatialFallbacks) {
                    mergeReadingCandidate(refined, spFb)
                }
                for (fb in deferredFallbacks) {
                    mergeReadingCandidate(refined, fb)
                }

                val defaultFinalCap = if (spatialPriors != null) {
                    decodeConfig.maxReadingCandidates + 4
                } else {
                    decodeConfig.maxReadingCandidates
                }
                val finalCap = minOf(defaultFinalCap, maxReturnedCandidates)
                val finalCandidates = refined.values
                    .take(finalCap)
                    .toList()
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                KanaTypoTopKResult(
                    mode = mode,
                    originalInput = rawReading,
                    normalizedInput = normalized,
                    candidates = finalCandidates,
                    passesExecuted = passesExecuted,
                    guardrailReverted = guardrailReverted,
                    latencyMs = elapsedMs,
                )
            } finally {
                unlockAndCloseIfClosed()
            }
        }
    }

    private fun mergeReadingCandidate(
        map: LinkedHashMap<String, ReadingCandidate>,
        candidate: ReadingCandidate,
    ) {
        val existing = map[candidate.reading]
        if (existing == null || candidate.confidence > existing.confidence) {
            map[candidate.reading] = candidate
        }
    }

    private fun inferLogitsOrNull(
        loaded: LoadedRuntime,
        chars: List<String>,
        expectedRevision: Long = 0L,
    ): Array<FloatArray>? {
        val seqLen = chars.size + 1
        val inputIds = IntArray(seqLen)
        inputIds[0] = loaded.bosId
        for (i in chars.indices) {
            inputIds[i + 1] = loaded.charVocab[chars[i]] ?: loaded.unkId
        }
        return loaded.engine.inferOrNull(inputIds, expectedRevision)
    }

    private fun parseVocabJson(input: InputStream): Map<String, Int> {
        InputStreamReader(input, StandardCharsets.UTF_8).use { reader ->
            val elem = JsonParser.parseReader(reader)
            return if (elem.isJsonArray) {
                val arr = elem.asJsonArray
                LinkedHashMap<String, Int>(arr.size()).apply {
                    for (i in 0 until arr.size()) {
                        put(arr[i].asString, i)
                    }
                }
            } else {
                val obj = elem.asJsonObject
                LinkedHashMap<String, Int>(obj.size()).apply {
                    for (entry in obj.entrySet()) {
                        put(entry.key, entry.value.asInt)
                    }
                }
            }
        }
    }

    private fun ensureLoadedLocked(): LoadedRuntime {
        runtime?.let { return it }

        val charVocab: Map<String, Int> = resourceLoader.openCharVocab().use(::parseVocabJson)
        val tagVocab: Map<String, Int> = resourceLoader.openTagVocab().use(::parseVocabJson)

        require(tagVocab.isNotEmpty()) { "kana_typo tag_vocab.json is empty" }
        val maxTagId = tagVocab.values.max()
        val idToTag = Array(maxTagId + 1) { KanaTypoDecoder.TAG_KEEP }
        for ((tag, id) in tagVocab) {
            if (id in idToTag.indices) {
                idToTag[id] = tag
            }
        }

        val bosId = charVocab["<BOS>"] ?: error("Missing <BOS> in char_vocab.json")
        val unkId = charVocab["<UNK>"] ?: error("Missing <UNK> in char_vocab.json")
        val engine = resourceLoader.createNativeEngine()
        val preRevision = cancelRevision.get()
        if (preRevision > 0L) {
            engine.setCancelRevision(preRevision)
        }

        val loaded = LoadedRuntime(
            engine = engine,
            charVocab = charVocab,
            bosId = bosId,
            unkId = unkId,
            idToTag = idToTag,
        )
        runtime = loaded
        // Re-sync after publishing runtime so a concurrent setCancelRevision cannot be missed.
        val postRevision = cancelRevision.get()
        if (postRevision > 0L) {
            engine.setCancelRevision(postRevision)
        }
        return loaded
    }

    private fun emptyTopKResult(
        mode: KanaTypoMode,
        rawReading: String,
        normalized: String,
        startNs: Long,
    ): KanaTypoTopKResult = KanaTypoTopKResult(
        mode = mode,
        originalInput = rawReading,
        normalizedInput = normalized,
        candidates = emptyList(),
        passesExecuted = 0,
        guardrailReverted = false,
        latencyMs = (System.nanoTime() - startNs) / 1_000_000L,
    )

    override fun close() {
        closed = true
        discardPreparedPass()
        if (runtimeLock.tryLock()) {
            val current = try {
                val r = runtime
                runtime = null
                r
            } finally {
                runtimeLock.unlock()
            }
            current?.close()
        }
    }

    companion object {
        const val FLICK_V4_ASSET_DIR: String = "kana_typo_flick_v4"
        const val MODEL_BIN_FILENAME: String = "model_v4_int8.bin"

        const val MIN_INPUT_CHARS: Int = 3
        const val MAX_V4_INPUT_CHARS: Int = 64
        const val MAX_INPUT_CHARS: Int = MAX_V4_INPUT_CHARS
        const val MAX_PASSES_V4: Int = 2

        fun fromContext(
            context: Context,
            assetDir: String = FLICK_V4_ASSET_DIR,
            dispatcher: CoroutineDispatcher = Dispatchers.Default,
            decodeConfig: KanaTypoDecodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
        ): KanaTypoCorrector {
            val appContext = context.applicationContext ?: context
            val modelAssetPath = "$assetDir/$MODEL_BIN_FILENAME"
            val charVocabAssetPath = "$assetDir/char_vocab.json"
            val tagVocabAssetPath = "$assetDir/tag_vocab.json"
            val loader = object : ResourceLoader {
                override fun openCharVocab(): InputStream = appContext.assets.open(charVocabAssetPath)
                override fun openTagVocab(): InputStream = appContext.assets.open(tagVocabAssetPath)
                override fun createNativeEngine(): KanaTypoNativeEngine {
                    val bytes = appContext.assets.open(modelAssetPath).use { it.readBytes() }
                    return KanaTypoNativeEngine.fromBytes(bytes)
                }
            }
            return KanaTypoCorrector(
                resourceLoader = loader,
                dispatcher = dispatcher,
                decodeConfig = decodeConfig,
            )
        }

        fun fromFiles(
            modelFile: File,
            charVocabFile: File,
            tagVocabFile: File,
            dispatcher: CoroutineDispatcher = Dispatchers.Default,
            decodeConfig: KanaTypoDecodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
        ): KanaTypoCorrector {
            val loader = object : ResourceLoader {
                override fun openCharVocab(): InputStream = FileInputStream(charVocabFile)
                override fun openTagVocab(): InputStream = FileInputStream(tagVocabFile)
                override fun createNativeEngine(): KanaTypoNativeEngine =
                    KanaTypoNativeEngine.fromFile(modelFile)
            }
            return KanaTypoCorrector(
                resourceLoader = loader,
                dispatcher = dispatcher,
                decodeConfig = decodeConfig,
            )
        }

        private fun splitCodePoints(text: String): List<String> {
            val list = ArrayList<String>(text.length)
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val count = Character.charCount(cp)
                list.add(text.substring(i, i + count))
                i += count
            }
            return list
        }
    }
}
