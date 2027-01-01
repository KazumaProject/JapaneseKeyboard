package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.os.Looper
import android.os.Process
import com.kazumaproject.ai.ImeRerankerEngine
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Full Edition [ProseLmScorer] backed by `:ai-runtime`'s shared `libkeyboard_ai.so`
 * (`ime::FimReranker` / `RerankMode::PROSE`).
 *
 * Models are loaded lazily on demand and can be unloaded immediately when disabled (0 RAM when OFF).
 *
 * Note on [lengthPenalty]: defaults to `0.0f` (exact joint log-likelihood $\sum \log P(w_t \mid w_{<t})$).
 * Dividing negative log-probs by `|tokens|^alpha` (`alpha > 0`) artificially rewards rare words,
 * byte-fallback OOV kanji, and verbose hiragana/katakana splits that tokenize into more subwords,
 * whereas `alpha = 0.0f` is tokenization-invariant and aligns with Bayesian noisy-channel fusion.
 */
class AiRuntimeProseLmScorer internal constructor(
    private val defaultThreads: Int = 2,
    private val preferredMode: Int = ImeRerankerEngine.MODE_AUTO,
    private val defaultStyle: String = "standard",
    private val lengthPenalty: Float = 0.0f,
    private val nativeBridge: NativeEngineBridge = DefaultNativeEngineBridge,
    private val skipFileCheckForTest: Boolean = false,
) : ProseLmScorer, AutoCloseable {

    constructor(
        defaultThreads: Int = 2,
        preferredMode: Int = ImeRerankerEngine.MODE_AUTO,
        defaultStyle: String = "standard",
        lengthPenalty: Float = 0.0f,
    ) : this(
        defaultThreads = defaultThreads,
        preferredMode = preferredMode,
        defaultStyle = defaultStyle,
        lengthPenalty = lengthPenalty,
        nativeBridge = DefaultNativeEngineBridge,
        skipFileCheckForTest = false,
    )

    internal interface NativeEngineBridge {
        fun load(ggufPath: String, threads: Int, mode: Int, defaultStyle: String): Long
        fun effectiveMode(handle: Long): Int
        fun setThreads(handle: Long, threads: Int)
        fun setCancelRevision(handle: Long, revision: Long)
        fun score(
            handle: Long,
            leftContext: String,
            rightContext: String,
            reading: String,
            candidates: Array<String>,
            lengthPenalty: Float,
            timeoutMs: Double,
            style: String,
            expectedRevision: Long,
        ): ImeRerankerEngine.NativeScoreOutput?
        fun scoreWithTokenSpans(
            handle: Long,
            leftContext: String,
            rightContext: String,
            reading: String,
            candidates: Array<String>,
            lengthPenalty: Float,
            timeoutMs: Double,
            style: String,
            expectedRevision: Long,
        ): ImeRerankerEngine.NativeScoreOutput? = score(
            handle = handle,
            leftContext = leftContext,
            rightContext = rightContext,
            reading = reading,
            candidates = candidates,
            lengthPenalty = lengthPenalty,
            timeoutMs = timeoutMs,
            style = style,
            expectedRevision = expectedRevision,
        )
        fun unload(handle: Long)
    }

    private object DefaultNativeEngineBridge : NativeEngineBridge {
        override fun load(ggufPath: String, threads: Int, mode: Int, defaultStyle: String): Long =
            ImeRerankerEngine.load(ggufPath, threads, mode, defaultStyle)

        override fun effectiveMode(handle: Long): Int = ImeRerankerEngine.effectiveMode(handle)
        override fun setThreads(handle: Long, threads: Int) = ImeRerankerEngine.setThreads(handle, threads)
        override fun setCancelRevision(handle: Long, revision: Long) =
            ImeRerankerEngine.setCancelRevision(handle, revision)

        override fun score(
            handle: Long,
            leftContext: String,
            rightContext: String,
            reading: String,
            candidates: Array<String>,
            lengthPenalty: Float,
            timeoutMs: Double,
            style: String,
            expectedRevision: Long,
        ): ImeRerankerEngine.NativeScoreOutput? = ImeRerankerEngine.score(
            handle = handle,
            leftContext = leftContext,
            rightContext = rightContext,
            reading = reading,
            candidates = candidates,
            lengthPenalty = lengthPenalty,
            timeoutMs = timeoutMs,
            style = style,
            expectedRevision = expectedRevision,
        )

        override fun scoreWithTokenSpans(
            handle: Long,
            leftContext: String,
            rightContext: String,
            reading: String,
            candidates: Array<String>,
            lengthPenalty: Float,
            timeoutMs: Double,
            style: String,
            expectedRevision: Long,
        ): ImeRerankerEngine.NativeScoreOutput? = ImeRerankerEngine.scoreWithTokenSpans(
            handle = handle,
            leftContext = leftContext,
            rightContext = rightContext,
            reading = reading,
            candidates = candidates,
            lengthPenalty = lengthPenalty,
            timeoutMs = timeoutMs,
            style = style,
            expectedRevision = expectedRevision,
        )

        override fun unload(handle: Long) = ImeRerankerEngine.unload(handle)
    }

    // Only the inference dispatcher touches entries. Replace the cache with the model so
    // an in-flight call cannot repopulate a new model's cache, even if its handle is recycled.
    @Volatile
    private var prefixCache: BeamPrefixCache? = null

    private val handle = AtomicLong(0L)
    private val lifecycleLock = Any()
    private val loadLock = Any()
    private val unloadGeneration = AtomicLong(0L)

    @Volatile
    private var closed: Boolean = false

    @Volatile
    var loadedModelPath: String? = null
        private set

    @Volatile
    private var activeThreads: Int = defaultThreads.coerceAtLeast(1)

    private val latestCancelRevision = AtomicLong(0L)

    override val isLoaded: Boolean
        get() = handle.get() != 0L

    override val isProseMode: Boolean
        get() = isLoaded && effectiveMode() == ImeRerankerEngine.MODE_PROSE

    fun effectiveMode(): Int = nativeBridge.effectiveMode(handle.get())

    fun setThreads(threads: Int) {
        val clamped = threads.coerceIn(1, 8)
        activeThreads = clamped
        val h = handle.get()
        if (h != 0L) {
            nativeBridge.setThreads(h, clamped)
        }
    }

    override fun setCancelRevision(revision: Long) {
        val effective = if (revision <= 0L) {
            latestCancelRevision.set(0L)
            0L
        } else {
            latestCancelRevision.accumulateAndGet(revision, ::maxOf)
        }
        val h = handle.get()
        if (h != 0L) {
            nativeBridge.setCancelRevision(h, effective)
        }
    }

    fun load(ggufPath: String, threads: Int = activeThreads): Boolean {
        if (closed) return false
        val file = File(ggufPath)
        if (!skipFileCheckForTest && !file.isFile) return false
        val clampedThreads = threads.coerceIn(1, 8)
        val resolvedPath = if (skipFileCheckForTest) ggufPath else file.absolutePath
        synchronized(loadLock) {
            val loadGen = unloadGeneration.get()
            if (closed) return false
            val prevBeforeLoad = synchronized(lifecycleLock) {
                if (closed || unloadGeneration.get() != loadGen) return false
                loadedModelPath = null
                prefixCache = null
                handle.getAndSet(0L)
            }
            if (prevBeforeLoad != 0L) {
                unloadNativeHandle(prevBeforeLoad, offloadIfMainThread = false)
            }
            if (closed || unloadGeneration.get() != loadGen) return false
            // Run blocking JNI model load outside lifecycleLock so unload()/close() on the main
            // thread never blocks waiting for GGUF loading and still invalidates this load via
            // unloadGeneration / closed.
            val next = nativeBridge.load(
                ggufPath = resolvedPath,
                threads = clampedThreads,
                mode = preferredMode,
                defaultStyle = defaultStyle,
            )
            if (next == 0L) return false
            var handleToUnload = 0L
            val published = synchronized(lifecycleLock) {
                if (closed || unloadGeneration.get() != loadGen) {
                    handleToUnload = next
                    false
                } else {
                    activeThreads = clampedThreads
                    val preRev = latestCancelRevision.get()
                    if (preRev > 0L) {
                        nativeBridge.setCancelRevision(next, preRev)
                    }
                    prefixCache = BeamPrefixCache()
                    val prev = handle.getAndSet(next)
                    if (prev != 0L) {
                        handleToUnload = prev
                    }
                    // Re-sync after publishing handle (Dekker-safe with concurrent setCancelRevision).
                    val postRev = latestCancelRevision.get()
                    if (postRev > 0L) {
                        nativeBridge.setCancelRevision(next, postRev)
                    }
                    loadedModelPath = resolvedPath
                    true
                }
            }
            if (handleToUnload != 0L) {
                unloadNativeHandle(handleToUnload, offloadIfMainThread = false)
            }
            return published
        }
    }

    private fun unloadNativeHandle(handleToUnload: Long, offloadIfMainThread: Boolean) {
        if (handleToUnload == 0L) return
        // Signal INT64_MAX force-cancel (~10 ns, lock-free) so any in-flight nativeScore()
        // (even with expectedRevision == 0) aborts on the next ggml node before nativeUnload().
        nativeBridge.setCancelRevision(handleToUnload, Long.MAX_VALUE)
        val isMainThread = offloadIfMainThread && runCatching {
            val mainLooper = Looper.getMainLooper()
            mainLooper != null && Looper.myLooper() == mainLooper
        }.getOrDefault(false)
        if (isMainThread) {
            // Avoid blocking Android's main thread on holder->mu / llama_model_free during
            // IMEService.onDestroy() or UI preference toggles.
            unloadExecutor.execute {
                runCatching { nativeBridge.unload(handleToUnload) }
            }
        } else {
            nativeBridge.unload(handleToUnload)
        }
    }

    internal fun detachForUnload(markClosed: Boolean = false): Long {
        if (markClosed) {
            closed = true
        }
        unloadGeneration.incrementAndGet()
        return synchronized(lifecycleLock) {
            loadedModelPath = null
            prefixCache = null
            handle.getAndSet(0L)
        }
    }

    internal fun finishUnload(handleToUnload: Long, offloadIfMainThread: Boolean) {
        unloadNativeHandle(handleToUnload, offloadIfMainThread)
    }

    fun unload() {
        val prev = detachForUnload(markClosed = false)
        finishUnload(prev, offloadIfMainThread = true)
    }

    override fun close() {
        val prev = detachForUnload(markClosed = true)
        finishUnload(prev, offloadIfMainThread = true)
    }

    private companion object {
        val unloadExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "NazunaUnload").apply {
                isDaemon = true
            }
        }
        // Dedicated interactive-priority thread for Nazuna inference so Android's EAS scheduler
        // places thread 0 on big cores instead of background Dispatchers.Default LITTLE cores.
        val nazunaDispatcher = Executors.newSingleThreadExecutor { runnable ->
            Thread({
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) }
                runnable.run()
            }, "NazunaInference").apply {
                isDaemon = true
            }
        }.asCoroutineDispatcher()
    }

    override suspend fun scoreBeamPrefix(
        leftContext: String,
        rawInput: String,
        candidates: List<String>,
        style: String,
        timeoutMs: Long,
        expectedRevision: Long,
    ): ProseScoreResult? {
        val cache = prefixCache ?: return null
        return withContext(nazunaDispatcher) {
            fun isCurrent(): Boolean {
                val revision = latestCancelRevision.get()
                return prefixCache === cache && revision != Long.MAX_VALUE &&
                    (expectedRevision <= 0L || revision <= 0L || revision == expectedRevision)
            }

            if (!isCurrent()) return@withContext null
            if (!isProseMode || lengthPenalty != 0f) {
                return@withContext scoreCandidates(
                    leftContext, "", rawInput, candidates, style, timeoutMs, expectedRevision,
                )
            }
            cache.score(leftContext, rawInput, candidates, style, timeoutMs) { surfaces, budget ->
                if (!isCurrent()) return@score null
                scoreCandidates(leftContext, "", rawInput, surfaces, style, budget, expectedRevision)
                    ?.takeIf { isCurrent() }
            }?.takeIf { isCurrent() }
        }
    }

    override suspend fun scoreCandidates(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        candidates: List<String>,
        style: String,
        timeoutMs: Long,
    ): ProseScoreResult? = scoreCandidates(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        candidates = candidates,
        style = style,
        timeoutMs = timeoutMs,
        expectedRevision = 0L,
    )

    override suspend fun scoreCandidates(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        candidates: List<String>,
        style: String,
        timeoutMs: Long,
        expectedRevision: Long,
    ): ProseScoreResult? {
        val h = handle.get()
        if (h == 0L || candidates.isEmpty()) return null
        return withContext(nazunaDispatcher) {
            val out = nativeBridge.scoreWithTokenSpans(
                handle = h,
                leftContext = leftContext,
                rightContext = rightContext,
                reading = rawInput,
                candidates = candidates.toTypedArray(),
                lengthPenalty = lengthPenalty,
                timeoutMs = timeoutMs.toDouble(),
                style = style,
                expectedRevision = expectedRevision,
            ) ?: return@withContext null
            ProseScoreResult(
                scores = out.scores,
                elapsedMs = out.elapsedMs,
                timedOut = out.timedOut,
                tokenLogProbs = if (out.tokenLogProbs.isEmpty()) {
                    emptyList()
                } else {
                    out.tokenLogProbs.map { span ->
                        span?.let {
                            CandidateTokenLogProbs(
                                utf16Ends = it.utf16Ends,
                                logProbs = it.logProbs,
                                hoistedUtf16End = it.hoistedUtf16End,
                            )
                        }
                    }
                },
            )
        }
    }
}
