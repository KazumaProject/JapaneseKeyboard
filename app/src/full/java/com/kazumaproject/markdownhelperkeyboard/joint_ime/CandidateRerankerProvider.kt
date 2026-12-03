package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

/**
 * Full Edition provider for Layer C [CandidateReranker] (**Nazuna / なずな**).
 *
 * Searches `<filesDir>/nazuna/` and `<externalFilesDir>/nazuna/` first (with automatic fallback
 * to legacy `ime_reranker/`) for a Nazuna GGUF artifact (e.g. `nazuna-xsmall-q8_0.gguf`).
 */
object CandidateRerankerProvider {

    const val isSupported: Boolean = true
    const val MODEL_NAME: String = "Nazuna"
    const val MODEL_SUBDIR: String = "nazuna"
    const val LEGACY_MODEL_SUBDIR: String = "ime_reranker"
    const val TARGET_GGUF_FILENAME: String = "nazuna-xsmall-q8_0.gguf"

    private val PREFERRED_MODEL_FILENAMES: List<String> = listOf(
        "nazuna-xsmall-q8_0.gguf",
        "nazuna-xsmall-q4_k_m.gguf",
        "nazuna-v6-xsmall-q8_0.gguf",
        "nazuna-v6-xsmall-q4_k_m.gguf",
        "nazuna-small-q8_0.gguf",
        "nazuna-small-q4_k_m.gguf",
        "nazuna-v6-small-q8_0.gguf",
        "nazuna-v6-small-q4_k_m.gguf",
        "v6_xsmall-q8_0.gguf",
        "v6_xsmall-q4_k_m.gguf",
        "v5_xsmall-q8_0.gguf",
        "v5_xsmall-q4_k_m.gguf",
        "v5_small-q4_k_m.gguf",
        "v5_small-q8_0.gguf",
    )

    fun searchDirectories(context: Context): List<File> = buildList {
        add(File(context.filesDir, MODEL_SUBDIR))
        context.getExternalFilesDir(null)?.let { add(File(it, MODEL_SUBDIR)) }
        add(File(context.filesDir, LEGACY_MODEL_SUBDIR))
        context.getExternalFilesDir(null)?.let { add(File(it, LEGACY_MODEL_SUBDIR)) }
    }

    fun findInstalledModel(context: Context): File? {
        for (dir in searchDirectories(context)) {
            if (!dir.isDirectory) continue
            for (name in PREFERRED_MODEL_FILENAMES) {
                val f = File(dir, name)
                if (f.isFile && f.length() > 0L) return f
            }
            val anyGguf = dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) && it.length() > 0L }
                ?.minByOrNull { it.name }
            if (anyGguf != null) return anyGguf
        }
        return null
    }

    fun create(context: Context): CandidateReranker =
        LazyAiRuntimeCandidateReranker(context.applicationContext)

    /**
     * Explicit factory for Full Edition benchmark / instrumentation evaluation.
     * Returns `null` if [ggufFile] does not exist or fails to load.
     */
    fun createLoaded(
        ggufFile: File,
        threads: Int = 2,
        fusionConfig: JointCandidateFusion.Config = JointCandidateFusion.Config(),
    ): Pair<CandidateReranker, AiRuntimeProseLmScorer>? {
        val scorer = AiRuntimeProseLmScorer(defaultThreads = threads)
        if (!scorer.load(ggufFile.absolutePath, threads)) {
            scorer.close()
            return null
        }
        return ProseBayesianCandidateReranker(scorer, fusionConfig) to scorer
    }
}

/**
 * On-demand lazy wrapper around [AiRuntimeProseLmScorer] + [ProseBayesianCandidateReranker].
 * Allocates 0 RAM while disabled; unloads immediately when disabled or destroyed.
 */
private class LazyAiRuntimeCandidateReranker(
    private val appContext: Context,
    private val threads: Int = 2,
    private val fusionConfig: JointCandidateFusion.Config = JointCandidateFusion.Config(),
) : CandidateReranker {

    private val lifecycleMutex = Mutex()
    private val scorer = AiRuntimeProseLmScorer(defaultThreads = threads)
    private val delegate = ProseBayesianCandidateReranker(scorer, fusionConfig)
    private val cacheLock = Any()
    private val rerankCache = object : LinkedHashMap<String, List<String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean =
            size > 64
    }

    @Volatile
    private var missingModelLogged: Boolean = false

    override val isReady: Boolean
        get() = scorer.isLoaded

    private fun buildCacheKey(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
    ): String {
        val clippedLeft = CandidateReranker.clipLeftContext(leftContext)
        val clippedRight = CandidateReranker.clipRightContext(rightContext)
        val normalizedStyle = style.ifEmpty { "standard" }
        return buildString(clippedLeft.length + clippedRight.length + rawInput.length + normalizedStyle.length + candidates.size * 8) {
            append(normalizedStyle).append('\u001F')
            append(clippedLeft).append('\u001F')
            append(clippedRight).append('\u001F')
            append(rawInput).append('\u001F')
            for (c in candidates) {
                append(c.surface).append('\u001E')
            }
        }
    }

    override fun getCachedRerank(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
    ): List<Candidate>? {
        if (!scorer.isLoaded || candidates.size <= 1) return null
        val key = buildCacheKey(leftContext, rightContext, rawInput, style, candidates)
        val orderedSurfaces = synchronized(cacheLock) { rerankCache[key] } ?: return null
        val bySurface = candidates.associateBy { it.surface }
        val resolved = orderedSurfaces.mapNotNull { bySurface[it]?.candidate }
        return if (resolved.size == candidates.size) resolved else null
    }

    override suspend fun syncEnabled(enabled: Boolean): Boolean {
        if (!enabled) {
            if (scorer.isLoaded) {
                lifecycleMutex.withLock {
                    if (scorer.isLoaded) {
                        Timber.i("JointReranker: unloading %s", scorer.loadedModelPath)
                        scorer.unload()
                    }
                }
            }
            missingModelLogged = false
            return false
        }
        if (scorer.isLoaded) return true

        return lifecycleMutex.withLock {
            if (scorer.isLoaded) return@withLock true
            val modelFile = CandidateRerankerProvider.findInstalledModel(appContext)
            if (modelFile == null) {
                if (!missingModelLogged) {
                    missingModelLogged = true
                    Timber.w(
                        "JointReranker: enabled but no .gguf found in %s",
                        CandidateRerankerProvider.searchDirectories(appContext).joinToString { it.absolutePath },
                    )
                }
                return@withLock false
            }
            missingModelLogged = false
            val t0 = System.nanoTime()
            val ok = withContext(Dispatchers.IO) {
                scorer.load(modelFile.absolutePath, threads = threads)
            }
            val loadMs = (System.nanoTime() - t0) / 1e6
            if (ok) {
                Timber.i(
                    "JointReranker: loaded %s (%.1f MiB) in %.1f ms (threads=%d, mode=%d)",
                    modelFile.name,
                    modelFile.length() / (1024.0 * 1024.0),
                    loadMs,
                    threads,
                    scorer.effectiveMode(),
                )
            } else {
                Timber.e("JointReranker: failed to load %s", modelFile.absolutePath)
            }
            ok
        }
    }

    override fun unload() {
        synchronized(cacheLock) { rerankCache.clear() }
        if (scorer.isLoaded) {
            Timber.i("JointReranker: unloading %s", scorer.loadedModelPath)
            scorer.unload()
        }
    }

    override suspend fun rerank(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
        timeoutMs: Long,
    ): List<Candidate>? {
        if (!scorer.isLoaded || candidates.size <= 1) return null
        val effectiveStyle = style.ifEmpty { "standard" }
        getCachedRerank(leftContext, rightContext, rawInput, effectiveStyle, candidates)?.let { return it }
        val t0 = System.nanoTime()
        val beforeTop1 = candidates.firstOrNull()?.surface
        val reranked = delegate.rerank(
            leftContext = leftContext,
            rightContext = rightContext,
            rawInput = rawInput,
            style = effectiveStyle,
            candidates = candidates,
            timeoutMs = timeoutMs,
        )
        val elapsedMs = (System.nanoTime() - t0) / 1e6
        if (reranked != null) {
            val key = buildCacheKey(leftContext, rightContext, rawInput, effectiveStyle, candidates)
            synchronized(cacheLock) {
                rerankCache[key] = reranked.map { it.string }
            }
            Timber.d(
                "JointReranker: K=%d %.1fms style=%s left='%s'(%d) '%s' -> '%s' (was '%s')",
                candidates.size,
                elapsedMs,
                effectiveStyle,
                leftContext.takeLast(8),
                leftContext.length,
                rawInput,
                reranked.firstOrNull()?.string,
                beforeTop1,
            )
        } else {
            Timber.d(
                "JointReranker: FALLBACK/TIMEOUT K=%d %.1fms (limit=%dms) left=%d '%s' (kept '%s')",
                candidates.size,
                elapsedMs,
                timeoutMs,
                leftContext.length,
                rawInput,
                beforeTop1,
            )
        }
        return reranked
    }
}
