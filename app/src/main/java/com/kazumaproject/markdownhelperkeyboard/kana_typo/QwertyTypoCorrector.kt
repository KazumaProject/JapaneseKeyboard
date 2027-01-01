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
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

data class QwertyEnTypoResult(
    val originalWord: String,
    val autoCorrect: String?,
    val candidates: List<String>,
    val tier: String,
    val confidence: Float,
    val passesExecuted: Int,
    val latencyMs: Long,
) {
    val hasCorrections: Boolean get() = autoCorrect != null && autoCorrect != originalWord.lowercase()
}

/** Offline English QWERTY typo correction using the shared [KanaTypoNativeEngine]. */
class QwertyTypoCorrector private constructor(
    private val resourceLoader: ResourceLoader,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : AutoCloseable {

    private val defaultParams = QwertyTypoDecodeParams.enV2Default()

    private interface ResourceLoader {
        fun openConfigJson(): InputStream?
        fun createNativeEngine(): KanaTypoNativeEngine
    }

    private class LoadedRuntime(
        val engine: KanaTypoNativeEngine,
        val maxLen: Int,
        val params: QwertyTypoDecodeParams,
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

    private val cancelRevision = AtomicLong(0L)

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
        // Dekker post-unlock re-check mirrors KanaTypoCorrector.unlockAndCloseIfClosed().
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

    fun setCancelRevision(revision: Long) {
        val effective = if (revision <= 0L) {
            cancelRevision.set(0L)
            0L
        } else {
            cancelRevision.accumulateAndGet(revision, ::maxOf)
        }
        runtime?.engine?.setCancelRevision(effective)
    }

    private fun isRevisionCancelled(expectedRevision: Long): Boolean {
        if (expectedRevision <= 0L) return false
        val cur = cancelRevision.get()
        return cur > 0L && cur != expectedRevision
    }

    suspend fun correctEnglish(
        word: String,
        leftContext: String = "",
        isWordInVocab: (String) -> Boolean,
        isPrefixInVocab: (String) -> Boolean,
        maxPasses: Int = 2,
        maxK: Int = 3,
        expectedRevision: Long = 0L,
    ): QwertyEnTypoResult = withContext(dispatcher) {
        val startNs = System.nanoTime()
        if (
            isRevisionCancelled(expectedRevision) ||
            !QwertyTypoDecoder.isValidEnglishWordInput(word)
        ) {
            return@withContext emptyEnResult(word, startNs)
        }
        val lowerOriginal = word.lowercase()
        val normCtx = QwertyTypoDecoder.normalizeEnLeftContext(leftContext)
        lifecycleMutex.withLock {
            runtimeLock.lock()
            try {
                if (closed || !isActive || isRevisionCancelled(expectedRevision)) {
                    return@withLock emptyEnResult(word, startNs)
                }
                val loaded = ensureLoadedLocked()
                var cur = lowerOriginal
                var lastTier = "keep"
                var lastConf = 1f
                var passes = 0
                val candList = LinkedHashSet<String>()
                for (pass in 1..maxPasses.coerceAtLeast(1)) {
                    if (closed || !isActive || isRevisionCancelled(expectedRevision)) break
                    val enc = QwertyTypoDecoder.safeEncodeInput(
                        leftCtx = normCtx,
                        src = cur,
                        maxLen = loaded.maxLen,
                    )
                    if (enc.clippedSrc != cur) break
                    val logits = loaded.engine.inferOrNull(enc.ids, expectedRevision)
                        ?: return@withLock emptyEnResult(word, startNs)
                    passes = pass
                    val editSlice = sliceEditLogits(logits, enc.editOffset, enc.clippedSrc.length + 1)
                        ?: break
                    val res = QwertyTypoDecoder.decodeEnProduction(
                        src = enc.clippedSrc,
                        editLogits = editSlice,
                        isWordInVocab = isWordInVocab,
                        isPrefixInVocab = isPrefixInVocab,
                        params = loaded.params,
                        maxK = maxK,
                    )
                    if (pass == 1) {
                        lastTier = res.tier
                        lastConf = res.confidence
                        for (c in res.candidates) {
                            if (c != lowerOriginal) candList.add(c)
                        }
                    } else if (res.changed) {
                        lastConf = minOf(lastConf, res.confidence)
                        candList.remove(res.autoCorrect)
                        val updated = LinkedHashSet<String>()
                        updated.add(res.autoCorrect)
                        updated.addAll(candList)
                        candList.clear()
                        candList.addAll(updated)
                    }
                    if (!res.changed || res.autoCorrect == cur) break
                    cur = res.autoCorrect
                }
                val finalAuto = if (cur != lowerOriginal) cur else null
                val finalCands = if (finalAuto != null) {
                    buildList {
                        add(finalAuto)
                        for (c in candList) {
                            if (size >= maxK) break
                            if (c != finalAuto && c != lowerOriginal) add(c)
                        }
                    }
                } else {
                    emptyList()
                }
                if (closed || !isActive || isRevisionCancelled(expectedRevision)) {
                    return@withLock emptyEnResult(word, startNs)
                }
                QwertyEnTypoResult(
                    originalWord = word,
                    autoCorrect = finalAuto,
                    candidates = finalCands,
                    tier = if (finalAuto != null) lastTier else "keep",
                    confidence = lastConf,
                    passesExecuted = passes,
                    latencyMs = (System.nanoTime() - startNs) / 1_000_000L,
                )
            } finally {
                unlockAndCloseIfClosed()
            }
        }
    }

    private fun sliceEditLogits(
        logits: Array<FloatArray>,
        editOffset: Int,
        seqLen: Int,
    ): Array<FloatArray>? {
        if (editOffset < 0 || editOffset + seqLen > logits.size) return null
        return Array(seqLen) { i -> logits[editOffset + i] }
    }

    private fun parseRuntimeConfig(input: InputStream?): Pair<Int, QwertyTypoDecodeParams> {
        if (input == null) return QwertyTypoDecoder.DEFAULT_MAX_LEN to defaultParams
        return runCatching {
            InputStreamReader(input, StandardCharsets.UTF_8).use { reader ->
                val obj = JsonParser.parseReader(reader).asJsonObject
                val maxLen = obj.get("max_len")?.asInt ?: QwertyTypoDecoder.DEFAULT_MAX_LEN
                val dpObj = obj.getAsJsonObject("decoder_params_en")
                val params = if (dpObj != null) {
                    QwertyTypoDecodeParams(
                        tau = dpObj.get("tau")?.asFloat ?: defaultParams.tau,
                        maxKeepProb = dpObj.get("max_keep_prob")?.asFloat ?: defaultParams.maxKeepProb,
                        delTau = dpObj.get("del_tau")?.asFloat ?: defaultParams.delTau,
                        twoAxisMaxKeep = dpObj.get("two_axis_max_keep")?.asFloat ?: defaultParams.twoAxisMaxKeep,
                        twoAxisMinTop1 = dpObj.get("two_axis_min_top1")?.asFloat ?: defaultParams.twoAxisMinTop1,
                    )
                } else {
                    defaultParams
                }
                maxLen to params
            }
        }.getOrDefault(QwertyTypoDecoder.DEFAULT_MAX_LEN to defaultParams)
    }

    private fun ensureLoadedLocked(): LoadedRuntime {
        runtime?.let { return it }
        val (cfgMaxLen, cfgParams) = parseRuntimeConfig(resourceLoader.openConfigJson())
        val engine = resourceLoader.createNativeEngine()
        val preRevision = cancelRevision.get()
        if (preRevision > 0L) {
            engine.setCancelRevision(preRevision)
        }
        val effectiveMaxLen = if (engine.maxLen > 0) minOf(cfgMaxLen, engine.maxLen) else cfgMaxLen
        val loaded = LoadedRuntime(engine = engine, maxLen = effectiveMaxLen, params = cfgParams)
        runtime = loaded
        val postRevision = cancelRevision.get()
        if (postRevision > 0L) {
            engine.setCancelRevision(postRevision)
        }
        return loaded
    }

    private fun emptyEnResult(word: String, startNs: Long): QwertyEnTypoResult = QwertyEnTypoResult(
        originalWord = word,
        autoCorrect = null,
        candidates = emptyList(),
        tier = "keep",
        confidence = 1f,
        passesExecuted = 0,
        latencyMs = (System.nanoTime() - startNs) / 1_000_000L,
    )

    override fun close() {
        closed = true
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
        internal const val ASSET_DIR = "qwerty_typo_en_v4"
        internal const val MODEL_FILENAME = "model_qwerty_en_v4_int8.bin"

        fun fromContext(
            context: Context,
            dispatcher: CoroutineDispatcher = Dispatchers.Default,
        ): QwertyTypoCorrector {
            val appContext = context.applicationContext ?: context
            val modelAssetPath = "$ASSET_DIR/$MODEL_FILENAME"
            val configAssetPath = "$ASSET_DIR/config.json"
            val loader = object : ResourceLoader {
                override fun openConfigJson(): InputStream? =
                    runCatching { appContext.assets.open(configAssetPath) }.getOrNull()

                override fun createNativeEngine(): KanaTypoNativeEngine {
                    val bytes = appContext.assets.open(modelAssetPath).use { it.readBytes() }
                    return KanaTypoNativeEngine.fromBytes(bytes)
                }
            }
            return QwertyTypoCorrector(resourceLoader = loader, dispatcher = dispatcher)
        }

        fun fromFiles(
            modelFile: File,
            configFile: File? = null,
            dispatcher: CoroutineDispatcher = Dispatchers.Default,
        ): QwertyTypoCorrector {
            val loader = object : ResourceLoader {
                override fun openConfigJson(): InputStream? =
                    configFile?.takeIf(File::isFile)?.inputStream()

                override fun createNativeEngine(): KanaTypoNativeEngine =
                    KanaTypoNativeEngine.fromFile(modelFile)
            }
            return QwertyTypoCorrector(resourceLoader = loader, dispatcher = dispatcher)
        }
    }
}
