package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.preference.PreferenceManager
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.security.DigestInputStream
import java.security.MessageDigest

/**
 * Full Edition provider for Layer C [CandidateReranker] (**Nazuna / なずな**).
 *
 * Resolution priority:
 *  1. User-selected external GGUF cached in `<filesDir>/nazuna/custom/` (`nazuna_custom_model_path_preference`)
 *  2. Built-in bundled asset `assets/nazuna/nazuna-xsmall-q4_k_m.gguf`, automatically extracted to
 *     `<filesDir>/nazuna/nazuna-xsmall-q4_k_m.gguf` on first use (and refreshed if asset size changes)
 *  3. Manual drop-in `.gguf` inside `<filesDir>/nazuna/` or legacy `ime_reranker/`.
 */
object CandidateRerankerProvider {

    const val isSupported: Boolean = true

    /**
     * Native `arm64-v8a` builds enable ARMv8.2 `dotprod` + `fp16` (`vdotq_s32` / FP16 NEON) for
     * ~3x faster Nazuna inference (~7-10ms on Pixel 6). Guard legacy pre-2018 ARMv8.0 devices
     * via `/proc/cpuinfo` before loading the native context so they never hit SIGILL.
     */
    internal fun isCpuSupported(): Boolean {
        val abi = runCatching { android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty() }.getOrDefault("")
        if (abi != "arm64-v8a") return true
        return runCatching {
            val features = File("/proc/cpuinfo")
                .useLines { lines -> lines.firstOrNull { it.startsWith("Features") } }
                .orEmpty()
            features.isEmpty() || (features.contains("asimddp") && features.contains("asimdhp"))
        }.getOrDefault(true)
    }
    const val MODEL_NAME: String = "Nazuna"
    const val MODEL_SUBDIR: String = "nazuna"
    const val LEGACY_MODEL_SUBDIR: String = "ime_reranker"
    const val TARGET_GGUF_FILENAME: String = "nazuna-xsmall-q4_k_m.gguf"
    const val BUNDLED_ASSET_PATH: String = "$MODEL_SUBDIR/$TARGET_GGUF_FILENAME"
    private const val PREF_CUSTOM_MODEL_PATH: String = "nazuna_custom_model_path_preference"
    private const val PREF_CUSTOM_MODEL_NAME: String = "nazuna_custom_model_name_preference"

    private val extractLock = Any()

    @Volatile
    private var bundledAssetCached: Boolean? = null

    private val PREFERRED_MODEL_FILENAMES: List<String> = listOf(
        "nazuna-xsmall-q4_k_m.gguf",
        "nazuna-xsmall-q8_0.gguf",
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

    fun hasBundledModelAsset(context: Context): Boolean {
        bundledAssetCached?.let { return it }
        val present = runCatching {
            context.assets.list(MODEL_SUBDIR)?.contains(TARGET_GGUF_FILENAME) == true
        }.getOrDefault(false)
        bundledAssetCached = present
        return present
    }

    /**
     * Lightweight target-path check for hot-swapping models without AssetManager JNI per keystroke.
     */
    internal fun expectedModelPath(context: Context): String? {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val customPath = prefs.getString(PREF_CUSTOM_MODEL_PATH, "").orEmpty()
        if (customPath.isNotBlank()) return customPath
        if (hasBundledModelAsset(context)) {
            return File(File(context.filesDir, MODEL_SUBDIR), TARGET_GGUF_FILENAME).absolutePath
        }
        return null
    }

    fun bundledModelSizeBytes(context: Context): Long = runCatching {
        context.assets.openFd(BUNDLED_ASSET_PATH).use { it.length }
    }.getOrDefault(-1L)

    fun customModelDisplayName(context: Context): String? {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val path = prefs.getString(PREF_CUSTOM_MODEL_PATH, "").orEmpty()
        if (path.isBlank() || !File(path).isFile) return null
        return prefs.getString(PREF_CUSTOM_MODEL_NAME, "").orEmpty().ifBlank { File(path).name }
    }

    fun clearCustomModelSelection(context: Context) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit()
            .putString(PREF_CUSTOM_MODEL_PATH, "")
            .putString(PREF_CUSTOM_MODEL_NAME, "")
            .apply()
    }

    fun installCustomModelFromUri(context: Context, uri: Uri): File {
        val displayName = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "custom-nazuna.gguf"

        val customDir = File(File(context.filesDir, MODEL_SUBDIR), "custom").apply { mkdirs() }
        val tmp = File.createTempFile("nazuna_custom_", ".tmp", customDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Unable to open input stream for $uri" }
                DigestInputStream(input, digest).use { dis ->
                    FileOutputStream(tmp).use { out -> dis.copyTo(out) }
                }
            }
            require(tmp.length() > 0L) { "Selected Nazuna model file is empty." }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }.take(16)
            val dest = File(customDir, "nazuna_custom_$hash.gguf")
            if (!dest.isFile || dest.length() != tmp.length()) {
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
            } else {
                tmp.delete()
            }
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(PREF_CUSTOM_MODEL_PATH, dest.absolutePath)
                .putString(PREF_CUSTOM_MODEL_NAME, displayName)
                .apply()
            return dest
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /**
     * Ensures the active Nazuna GGUF exists on disk (extracting the bundled APK asset atomically
     * on first run or after an app update changes asset byte size). Safe to call on Dispatchers.IO.
     */
    fun ensureModelReady(
        context: Context,
        checkCancelled: () -> Unit = {},
    ): File? {
        checkCancelled()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val customPath = prefs.getString(PREF_CUSTOM_MODEL_PATH, "").orEmpty()
        if (customPath.isNotBlank()) {
            val customFile = File(customPath)
            if (customFile.isFile && customFile.length() > 0L) return customFile
        }

        if (hasBundledModelAsset(context)) {
            synchronized(extractLock) {
                checkCancelled()
                val destDir = File(context.filesDir, MODEL_SUBDIR).apply { mkdirs() }
                val dest = File(destDir, TARGET_GGUF_FILENAME)
                val expectedSize = bundledModelSizeBytes(context)
                val needsExtract = !dest.isFile ||
                    dest.length() <= 0L ||
                    (expectedSize > 0L && dest.length() != expectedSize)
                if (needsExtract) {
                    val tmp = File(destDir, "$TARGET_GGUF_FILENAME.tmp")
                    try {
                        context.assets.open(BUNDLED_ASSET_PATH).use { input ->
                            checkCancelled()
                            FileOutputStream(tmp).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    checkCancelled()
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    checkCancelled()
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        checkCancelled()
                        if (!tmp.renameTo(dest)) {
                            tmp.copyTo(dest, overwrite = true)
                            tmp.delete()
                        }
                        Timber.i(
                            "Nazuna: extracted bundled %s (%.1f MiB)",
                            dest.name,
                            dest.length() / (1024.0 * 1024.0),
                        )
                    } catch (cancellation: CancellationException) {
                        tmp.delete()
                        throw cancellation
                    } catch (t: Throwable) {
                        tmp.delete()
                        Timber.e(t, "Nazuna: failed to extract bundled asset %s", BUNDLED_ASSET_PATH)
                    }
                }
                if (dest.isFile && dest.length() > 0L) return dest
            }
        }
        return findInstalledModel(context)
    }

    fun findInstalledModel(context: Context): File? {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val customPath = prefs.getString(PREF_CUSTOM_MODEL_PATH, "").orEmpty()
        if (customPath.isNotBlank()) {
            val customFile = File(customPath)
            if (customFile.isFile && customFile.length() > 0L) return customFile
        }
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

    internal fun buildRerankCacheKey(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
    ): String {
        val clippedLeft = CandidateReranker.clipLeftContext(leftContext)
        val clippedRight = CandidateReranker.clipRightContext(rightContext)
        val normalizedStyle = style.ifEmpty { "standard" }
        return buildString(clippedLeft.length + clippedRight.length + rawInput.length + normalizedStyle.length + candidates.size * 32) {
            append(normalizedStyle).append('\u001F')
            append(clippedLeft).append('\u001F')
            append(clippedRight).append('\u001F')
            append(rawInput).append('\u001F')
            fun appendCandidateFeatures(c: RerankCandidateInput) {
                append(c.surface).append('\u001D')
                append(c.reading).append('\u001D')
                append(c.viterbiCost).append('\u001D')
                append(if (c.typoChannelCost == 0f) 0 else c.typoChannelCost.toBits()).append('\u001D')
                append(c.predictedExtraChars).append('\u001D')
                append(if (c.isUserOrLearnedExact) '1' else '0')
                append(if (c.isStandaloneUnigram) '1' else '0').append('\u001D')
                append(c.candidate.correctionMask).append('\u001D')
                append(c.sourceBucket.ordinal)
            }
            for (c in candidates) {
                appendCandidateFeatures(c)
                if (c.alternateHypotheses.isNotEmpty()) {
                    for (alt in c.alternateHypotheses) {
                        append('\u001C')
                        appendCandidateFeatures(alt)
                    }
                }
                append('\u001E')
            }
        }
    }

    internal data class CachedRerankSelection(
        val surface: String,
        /** `0` = primary [RerankCandidateInput.candidate], `1..k` = `alternateHypotheses[idx - 1].candidate`. */
        val hypothesisIndex: Int = 0,
    )

    internal fun encodeRerankCacheSelection(
        reranked: List<Candidate>,
        candidates: List<RerankCandidateInput>,
    ): List<CachedRerankSelection> {
        val bySurface = candidates.associateBy { it.surface }
        return reranked.map { chosen ->
            val entry = bySurface[chosen.string]
            val hypIdx = when {
                entry == null -> 0
                entry.candidate === chosen -> 0
                else -> {
                    val altRefIdx = entry.alternateHypotheses.indexOfFirst { it.candidate === chosen }
                    when {
                        altRefIdx >= 0 -> altRefIdx + 1
                        entry.candidate == chosen -> 0
                        else -> {
                            val altEqIdx = entry.alternateHypotheses.indexOfFirst { it.candidate == chosen }
                            if (altEqIdx >= 0) altEqIdx + 1 else 0
                        }
                    }
                }
            }
            CachedRerankSelection(surface = chosen.string, hypothesisIndex = hypIdx)
        }
    }

    internal fun resolveRerankCacheSelection(
        selections: List<CachedRerankSelection>,
        candidates: List<RerankCandidateInput>,
    ): List<Candidate>? {
        val bySurface = candidates.associateBy { it.surface }
        val resolved = ArrayList<Candidate>(selections.size)
        for (sel in selections) {
            val entry = bySurface[sel.surface] ?: return null
            val cand = if (sel.hypothesisIndex == 0) {
                entry.candidate
            } else {
                entry.alternateHypotheses.getOrNull(sel.hypothesisIndex - 1)?.candidate ?: return null
            }
            resolved.add(cand)
        }
        return if (resolved.size == candidates.size) resolved else null
    }
}

/**
 * On-demand lazy wrapper around [AiRuntimeProseLmScorer] + [ProseBayesianCandidateReranker].
 * Allocates 0 RAM while disabled; unloads immediately when disabled or destroyed.
 */
private class LazyAiRuntimeCandidateReranker(
    private val appContext: Context,
    @Volatile
    private var threads: Int = defaultNazunaThreads(),
    private val fusionConfig: JointCandidateFusion.Config = JointCandidateFusion.Config(),
) : CandidateReranker {

    private companion object {
        const val PREF_THREADS: String = "joint_ime_reranker_threads_preference"
        fun defaultNazunaThreads(
            availableProcessors: Int = Runtime.getRuntime().availableProcessors(),
        ): Int = CandidateReranker.defaultNazunaThreads(availableProcessors)
    }

    private fun readConfiguredThreads(): Int {
        val prefs = PreferenceManager.getDefaultSharedPreferences(appContext)
        val defaultThreads = defaultNazunaThreads()
        val raw = runCatching { prefs.getString(PREF_THREADS, null)?.toIntOrNull() }.getOrNull()
            ?: runCatching { prefs.getInt(PREF_THREADS, defaultThreads) }.getOrNull()
            ?: defaultThreads
        return raw.coerceIn(1, 4)
    }

    override fun setThreads(threads: Int) {
        val clamped = threads.coerceIn(1, 4)
        if (this.threads == clamped) return
        this.threads = clamped
        scorer.setThreads(clamped)
    }

    override fun setCancelRevision(revision: Long) {
        scorer.setCancelRevision(revision)
    }

    private val lifecycleMutex = Mutex()
    private val scorer = AiRuntimeProseLmScorer(defaultThreads = threads)
    private val delegate = ProseBayesianCandidateReranker(scorer, fusionConfig)
    private val cacheLock = Any()
    private val rerankCache = object : LinkedHashMap<String, List<CandidateRerankerProvider.CachedRerankSelection>>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, List<CandidateRerankerProvider.CachedRerankSelection>>?,
        ): Boolean = size > 64
    }

    @Volatile
    private var missingModelLogged: Boolean = false

    override val isReady: Boolean
        get() {
            if (!scorer.isLoaded) return false
            val expected = CandidateRerankerProvider.expectedModelPath(appContext) ?: return true
            return scorer.loadedModelPath == expected
        }

    private fun buildCacheKey(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
    ): String = CandidateRerankerProvider.buildRerankCacheKey(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
    )

    override fun getCachedRerank(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
    ): List<Candidate>? {
        if (!isReady || candidates.size <= 1) return null
        val key = buildCacheKey(leftContext, rightContext, rawInput, style, candidates)
        val selections = synchronized(cacheLock) { rerankCache[key] } ?: return null
        return CandidateRerankerProvider.resolveRerankCacheSelection(selections, candidates)
    }

    override suspend fun syncEnabled(enabled: Boolean): Boolean {
        if (!enabled) {
            if (scorer.isLoaded) {
                lifecycleMutex.withLock {
                    if (scorer.isLoaded) {
                        Timber.i("JointReranker: unloading %s", scorer.loadedModelPath)
                        scorer.unload()
                        synchronized(cacheLock) { rerankCache.clear() }
                    }
                }
            }
            missingModelLogged = false
            return false
        }

        if (!CandidateRerankerProvider.isCpuSupported()) {
            return false
        }

        val configuredThreads = readConfiguredThreads()
        setThreads(configuredThreads)

        val quickTarget = CandidateRerankerProvider.findInstalledModel(appContext)
        if (scorer.isLoaded && quickTarget != null && scorer.loadedModelPath == quickTarget.absolutePath) {
            return true
        }

        return lifecycleMutex.withLock {
            val activeThreads = readConfiguredThreads()
            setThreads(activeThreads)
            val modelFile = withContext(Dispatchers.IO) {
                CandidateRerankerProvider.ensureModelReady(appContext)
            }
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
            if (scorer.isLoaded && scorer.loadedModelPath == modelFile.absolutePath) {
                return@withLock true
            }
            missingModelLogged = false
            synchronized(cacheLock) { rerankCache.clear() }
            val t0 = System.nanoTime()
            val ok = withContext(Dispatchers.IO) {
                scorer.load(modelFile.absolutePath, threads = activeThreads)
            }
            val loadMs = (System.nanoTime() - t0) / 1e6
            if (ok) {
                Timber.i(
                    "JointReranker: loaded %s (%.1f MiB) in %.1f ms (threads=%d, mode=%d)",
                    modelFile.name,
                    modelFile.length() / (1024.0 * 1024.0),
                    loadMs,
                    activeThreads,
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
        expectedRevision: Long,
    ): List<Candidate>? = rerankWithPrecomputedScores(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
        precomputedLmScores = emptyMap(),
        timeoutMs = timeoutMs,
        expectedRevision = expectedRevision,
    )

    override suspend fun rerankWithPrecomputedScores(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
        precomputedLmScores: Map<String, Float>,
        timeoutMs: Long,
        expectedRevision: Long,
    ): List<Candidate>? {
        if (!isReady || candidates.size <= 1) return null
        val effectiveStyle = style.ifEmpty { "standard" }
        getCachedRerank(leftContext, rightContext, rawInput, effectiveStyle, candidates)?.let { return it }
        val t0 = System.nanoTime()
        val beforeTop1 = candidates.firstOrNull()?.surface
        val reranked = delegate.rerankWithPrecomputedScores(
            leftContext = leftContext,
            rightContext = rightContext,
            rawInput = rawInput,
            style = effectiveStyle,
            candidates = candidates,
            precomputedLmScores = precomputedLmScores,
            timeoutMs = timeoutMs,
            expectedRevision = expectedRevision,
        )
        val elapsedMs = (System.nanoTime() - t0) / 1e6
        if (reranked != null) {
            val key = buildCacheKey(leftContext, rightContext, rawInput, effectiveStyle, candidates)
            synchronized(cacheLock) {
                rerankCache[key] = CandidateRerankerProvider.encodeRerankCacheSelection(reranked, candidates)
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

    override suspend fun decodeChunkLattice(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        chunkLattice: ChunkLattice?,
        timeoutMs: Long,
    ): List<Candidate> = decodeChunkLatticeWithScores(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        chunkLattice = chunkLattice,
        timeoutMs = timeoutMs,
    ).candidates

    override suspend fun decodeChunkLatticeWithScores(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        chunkLattice: ChunkLattice?,
        timeoutMs: Long,
    ): BunsetsuNazunaBeamDecoder.BeamDecodeResult {
        if (!isReady || chunkLattice == null) {
            return BunsetsuNazunaBeamDecoder.BeamDecodeResult(emptyList(), 0.0, false)
        }
        val effectiveStyle = style.ifEmpty { "standard" }
        return delegate.decodeChunkLatticeWithScores(
            leftContext = leftContext,
            rightContext = rightContext,
            rawInput = rawInput,
            style = effectiveStyle,
            chunkLattice = chunkLattice,
            timeoutMs = timeoutMs,
        )
    }
}
