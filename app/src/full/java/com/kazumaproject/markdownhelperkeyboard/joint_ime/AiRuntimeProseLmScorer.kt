package com.kazumaproject.markdownhelperkeyboard.joint_ime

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
class AiRuntimeProseLmScorer(
    private val defaultThreads: Int = 2,
    private val preferredMode: Int = ImeRerankerEngine.MODE_AUTO,
    private val defaultStyle: String = "standard",
    private val lengthPenalty: Float = 0.0f,
) : ProseLmScorer, AutoCloseable {

    private val handle = AtomicLong(0L)
    private val lifecycleLock = Any()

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

    fun effectiveMode(): Int = ImeRerankerEngine.effectiveMode(handle.get())

    fun setThreads(threads: Int) {
        val clamped = threads.coerceIn(1, 8)
        activeThreads = clamped
        val h = handle.get()
        if (h != 0L) {
            ImeRerankerEngine.setThreads(h, clamped)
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
            ImeRerankerEngine.setCancelRevision(h, effective)
        }
    }

    fun load(ggufPath: String, threads: Int = activeThreads): Boolean {
        val file = File(ggufPath)
        if (!file.isFile) return false
        val clampedThreads = threads.coerceIn(1, 8)
        synchronized(lifecycleLock) {
            val prev = handle.getAndSet(0L)
            if (prev != 0L) {
                ImeRerankerEngine.unload(prev)
                loadedModelPath = null
            }
            val next = ImeRerankerEngine.load(
                ggufPath = file.absolutePath,
                threads = clampedThreads,
                mode = preferredMode,
                defaultStyle = defaultStyle,
            )
            if (next == 0L) return false
            activeThreads = clampedThreads
            val preRev = latestCancelRevision.get()
            if (preRev > 0L) {
                ImeRerankerEngine.setCancelRevision(next, preRev)
            }
            handle.getAndSet(next)
            // Re-sync after publishing handle (Dekker-safe with concurrent setCancelRevision).
            val postRev = latestCancelRevision.get()
            if (postRev > 0L) {
                ImeRerankerEngine.setCancelRevision(next, postRev)
            }
            loadedModelPath = file.absolutePath
            return true
        }
    }

    fun unload() {
        synchronized(lifecycleLock) {
            val prev = handle.getAndSet(0L)
            loadedModelPath = null
            if (prev != 0L) {
                ImeRerankerEngine.unload(prev)
            }
        }
    }

    override fun close() = unload()

    private companion object {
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
            val out = ImeRerankerEngine.score(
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
            )
        }
    }
}
