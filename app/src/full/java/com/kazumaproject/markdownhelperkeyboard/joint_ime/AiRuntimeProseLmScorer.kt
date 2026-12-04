package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.ai.ImeRerankerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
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

    override val isLoaded: Boolean
        get() = handle.get() != 0L

    fun effectiveMode(): Int = ImeRerankerEngine.effectiveMode(handle.get())

    fun load(ggufPath: String, threads: Int = defaultThreads): Boolean {
        val file = File(ggufPath)
        if (!file.isFile) return false
        synchronized(lifecycleLock) {
            val prev = handle.getAndSet(0L)
            if (prev != 0L) {
                ImeRerankerEngine.unload(prev)
                loadedModelPath = null
            }
            val next = ImeRerankerEngine.load(
                ggufPath = file.absolutePath,
                threads = threads,
                mode = preferredMode,
                defaultStyle = defaultStyle,
            )
            if (next == 0L) return false
            handle.set(next)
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

    override suspend fun scoreCandidates(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        candidates: List<String>,
        style: String,
        timeoutMs: Long,
    ): ProseScoreResult? {
        val h = handle.get()
        if (h == 0L || candidates.isEmpty()) return null
        return withContext(Dispatchers.Default) {
            val out = ImeRerankerEngine.score(
                handle = h,
                leftContext = leftContext,
                rightContext = rightContext,
                reading = rawInput,
                candidates = candidates.toTypedArray(),
                lengthPenalty = lengthPenalty,
                timeoutMs = timeoutMs.toDouble(),
                style = style,
            ) ?: return@withContext null
            ProseScoreResult(
                scores = out.scores,
                elapsedMs = out.elapsedMs,
                timedOut = out.timedOut,
            )
        }
    }
}
