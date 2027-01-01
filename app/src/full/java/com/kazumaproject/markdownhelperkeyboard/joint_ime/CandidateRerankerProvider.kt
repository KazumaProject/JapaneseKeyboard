package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.preference.PreferenceManager
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassFlags
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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

    fun create(
        context: Context,
        posClassTableProvider: () -> PosClassTable? = { null },
    ): CandidateReranker =
        LazyAiRuntimeCandidateReranker(
            appContext = context.applicationContext,
            posClassTableProvider = posClassTableProvider,
        )

    internal fun createForTest(
        context: Context,
        scorer: AiRuntimeProseLmScorer,
        cpuSupported: () -> Boolean = { true },
        readThreads: () -> Int = { 2 },
        findModel: () -> File?,
        ensureModel: (checkCancelled: () -> Unit) -> File?,
        posClassTableProvider: () -> PosClassTable? = { null },
    ): CandidateReranker = LazyAiRuntimeCandidateReranker(
        appContext = context,
        scorerOverride = scorer,
        cpuSupportedProvider = cpuSupported,
        configuredThreadsProvider = readThreads,
        installedModelFinder = findModel,
        ensureModelReadyProvider = ensureModel,
        posClassTableProvider = posClassTableProvider,
    )

    /**
     * Explicit factory for Full Edition benchmark / instrumentation evaluation.
     * Returns `null` if [ggufFile] does not exist or fails to load.
     */
    fun createLoaded(
        ggufFile: File,
        threads: Int = 2,
        fusionConfig: JointCandidateFusion.Config = JointCandidateFusion.Config(),
        posClassTableProvider: () -> PosClassTable? = { null },
    ): Pair<CandidateReranker, AiRuntimeProseLmScorer>? {
        val scorer = AiRuntimeProseLmScorer(defaultThreads = threads)
        if (!scorer.load(ggufFile.absolutePath, threads)) {
            scorer.close()
            return null
        }
        return ProseBayesianCandidateReranker(scorer, fusionConfig, posClassTableProvider) to scorer
    }

    internal fun buildRerankCacheKey(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
        posClassTable: PosClassTable? = null,
    ): String {
        val clippedLeft = CandidateReranker.clipLeftContext(leftContext)
        val clippedRight = CandidateReranker.clipRightContext(rightContext)
        val normalizedStyle = style.ifEmpty { "standard" }
        val includeParticlePos = candidates.any { it.candidate.initialParticleDiscount > 0 }
        val includePos = includeParticlePos ||
            (JointCandidateFusion.isShortFormalReading(normalizedStyle, rawInput) &&
                JointCandidateFusion.hasEffectiveExternalContext(clippedLeft, clippedRight))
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
                // A cached exclusion must not outlive a change in the candidate's pruning protection.
                val leftFlags = c.candidate.leftId?.let { posClassTable?.flagsFor(it.toInt()) } ?: 0L
                val isPerson = c.candidate.hasProperNounPerson || (leftFlags and PosClassFlags.PROPER_NOUN_PERSON) != 0L
                append(if (isPerson) '1' else '0')
                append(if (c.candidate.dictionaryOrigins.isNotEmpty()) '1' else '0')
                append(c.candidate.type).append('\u001D')
                append(c.candidate.correctionMask).append('\u001D')
                append(c.sourceBucket.ordinal)
                if (c.suggestionOnly) append('s')
                // POS also distinguishes a particle-led phrase from a single homophone.
                if (c.candidate.initialParticleDiscount > 0) append('p')
                if (includePos) {
                    append('\u001D').append(c.candidate.leftId).append('/').append(c.candidate.rightId)
                }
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

    internal data class CachedRerankEntry(
        val selections: List<CachedRerankSelection>,
        val prunedSurfaces: Set<String> = emptySet(),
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

    internal fun resolveRerankCacheOutcome(
        entry: CachedRerankEntry,
        candidates: List<RerankCandidateInput>,
    ): RerankOutcome? {
        val bySurface = candidates.associateBy { it.surface }
        val resolved = ArrayList<Candidate>(entry.selections.size)
        val selectedSurfaces = HashSet<String>(entry.selections.size * 2)
        for (sel in entry.selections) {
            val item = bySurface[sel.surface] ?: return null
            val cand = if (sel.hypothesisIndex == 0) {
                item.candidate
            } else {
                item.alternateHypotheses.getOrNull(sel.hypothesisIndex - 1)?.candidate ?: return null
            }
            selectedSurfaces.add(sel.surface)
            resolved.add(cand)
        }
        if (entry.prunedSurfaces.any { it !in bySurface || it in selectedSurfaces }) return null
        if (resolved.size + entry.prunedSurfaces.size != candidates.size) return null
        return RerankOutcome(candidates = resolved, prunedSurfaces = entry.prunedSurfaces)
    }

    internal fun buildBeamCacheKey(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        chunkLattice: ChunkLattice,
    ): String {
        val clippedLeft = CandidateReranker.clipLeftContext(leftContext)
        val clippedRight = CandidateReranker.clipRightContext(rightContext)
        val normalizedStyle = style.ifEmpty { "standard" }
        return buildString(clippedLeft.length + clippedRight.length + rawInput.length + 128) {
            append(normalizedStyle).append('\u001F')
            append(clippedLeft).append('\u001F')
            append(clippedRight).append('\u001F')
            append(rawInput).append('\u001F')
            append(if (chunkLattice.tailPredActive) '1' else '0').append('\u001F')
            for (c in chunkLattice.bosCosts) append(c).append(',')
            append('\u001F')
            for (c in chunkLattice.eosCosts) append(c).append(',')
            append('\u001F')
            for (chunk in chunkLattice.chunks) {
                for (opt in chunk) {
                    append(opt.surface).append('\u001D')
                    append(opt.yomi).append('\u001D')
                    append(opt.internalCost).append('\u001D')
                    append(opt.leftId).append('\u001D')
                    append(opt.rightId).append('\u001D')
                    append(opt.correctionMask).append('\u001D')
                    append(opt.sourceMask).append('\u001D')
                    append(if (opt.isTailPred) '1' else '0')
                    append(if (opt.tailIncompleteSignal) '1' else '0').append('\u001C')
                }
                append('\u001E')
            }
            for (table in chunkLattice.boundaryCosts) {
                for (c in table) append(c).append(',')
                append('\u001E')
            }
        }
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
    scorerOverride: AiRuntimeProseLmScorer? = null,
    private val cpuSupportedProvider: () -> Boolean = { CandidateRerankerProvider.isCpuSupported() },
    private val configuredThreadsProvider: (() -> Int)? = null,
    private val installedModelFinder: (() -> File?)? = null,
    private val ensureModelReadyProvider: ((checkCancelled: () -> Unit) -> File?)? = null,
    private val posClassTableProvider: () -> PosClassTable? = { null },
) : CandidateReranker {

    private companion object {
        const val PREF_THREADS: String = "joint_ime_reranker_threads_preference"
        fun defaultNazunaThreads(
            availableProcessors: Int = Runtime.getRuntime().availableProcessors(),
        ): Int = CandidateReranker.defaultNazunaThreads(availableProcessors)
    }

    private fun readConfiguredThreads(): Int {
        configuredThreadsProvider?.let { return it().coerceIn(1, 4) }
        val prefs = PreferenceManager.getDefaultSharedPreferences(appContext)
        val defaultThreads = defaultNazunaThreads()
        val raw = runCatching { prefs.getString(PREF_THREADS, null)?.toIntOrNull() }.getOrNull()
            ?: runCatching { prefs.getInt(PREF_THREADS, defaultThreads) }.getOrNull()
            ?: defaultThreads
        return raw.coerceIn(1, 4)
    }

    private fun findInstalledModelFile(): File? =
        installedModelFinder?.invoke() ?: CandidateRerankerProvider.findInstalledModel(appContext)

    private fun ensureModelReadyFile(checkCancelled: () -> Unit): File? =
        ensureModelReadyProvider?.invoke(checkCancelled)
            ?: CandidateRerankerProvider.ensureModelReady(appContext, checkCancelled = checkCancelled)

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
    // Leaf lock synchronizing stateSeq/disableGeneration transitions with scorer.detachForUnload()
    // (strict lock order: stateLock -> scorer.lifecycleLock; never held across I/O or JNI).
    private val stateLock = Any()
    // Incremented on every state transition (enable/disable/unload/close) so a stale
    // syncEnabled(false) queued behind lifecycleMutex cannot tear down a newer syncEnabled(true).
    private val stateSeq = java.util.concurrent.atomic.AtomicLong(0L)
    // Incremented only on disable/unload/close so concurrent duplicate syncEnabled(true) calls
    // do not invalidate each other, while any disable/unload/close invalidates in-flight loads.
    private val disableGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile
    private var closed: Boolean = false
    private val scorer = scorerOverride ?: AiRuntimeProseLmScorer(defaultThreads = threads)
    private val delegate = ProseBayesianCandidateReranker(scorer, fusionConfig, posClassTableProvider)
    private val cacheLock = Any()
    private val rerankCache = object : LinkedHashMap<String, CandidateRerankerProvider.CachedRerankEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, CandidateRerankerProvider.CachedRerankEntry>?,
        ): Boolean = size > 64
    }
    // Match the final-order cache so intermediate readings of a long sentence
    // do not evict its completed beam before that order can be reused.
    private val beamDecodeCache = object : LinkedHashMap<String, BunsetsuNazunaBeamDecoder.BeamDecodeResult>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, BunsetsuNazunaBeamDecoder.BeamDecodeResult>?,
        ): Boolean = size > 64
    }

    private fun clearAllCaches() {
        synchronized(cacheLock) {
            rerankCache.clear()
            beamDecodeCache.clear()
        }
    }

    @Volatile
    private var missingModelLogged: Boolean = false

    private class LoadInvalidatedException : CancellationException("Nazuna load invalidated")

    override val isReady: Boolean
        get() {
            if (closed || !scorer.isLoaded) return false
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
        posClassTable = posClassTableProvider(),
    )

    override fun getCachedRerank(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
    ): List<Candidate>? = getCachedRerankOutcome(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
    )?.candidates

    override fun getCachedRerankOutcome(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
    ): RerankOutcome? {
        if (!isReady || candidates.size <= 1) return null
        val key = buildCacheKey(leftContext, rightContext, rawInput, style, candidates)
        val entry = synchronized(cacheLock) { rerankCache[key] } ?: return null
        return CandidateRerankerProvider.resolveRerankCacheOutcome(entry, candidates)
    }

    override suspend fun syncEnabled(enabled: Boolean): Boolean {
        if (!enabled) {
            val (mySeq, prevHandle) = synchronized(stateLock) {
                val seq = stateSeq.incrementAndGet()
                disableGeneration.incrementAndGet()
                seq to scorer.detachForUnload(markClosed = false)
            }
            clearAllCaches()
            if (prevHandle != 0L) {
                Timber.i("JointReranker: unloading model")
                scorer.finishUnload(prevHandle, offloadIfMainThread = true)
            }
            lifecycleMutex.withLock {
                val residual = synchronized(stateLock) {
                    if (stateSeq.get() == mySeq) {
                        scorer.detachForUnload(markClosed = false)
                    } else {
                        0L
                    }
                }
                if (residual != 0L) {
                    Timber.i("JointReranker: unloading residual model")
                    scorer.finishUnload(residual, offloadIfMainThread = true)
                }
                if (stateSeq.get() == mySeq) {
                    clearAllCaches()
                }
            }
            missingModelLogged = false
            return false
        }

        if (closed || !cpuSupportedProvider()) {
            return false
        }

        // Capture startDisableGen atomically with stateSeq++ BEFORE any disk I/O so a
        // concurrent syncEnabled(false)/unload() always advances disableGeneration past it.
        val startDisableGen = synchronized(stateLock) {
            if (closed) return false
            stateSeq.incrementAndGet()
            disableGeneration.get()
        }

        val configuredThreads = readConfiguredThreads()
        setThreads(configuredThreads)

        val quickTarget = findInstalledModelFile()
        if (!closed &&
            disableGeneration.get() == startDisableGen &&
            scorer.isLoaded &&
            quickTarget != null &&
            scorer.loadedModelPath == quickTarget.absolutePath
        ) {
            return true
        }

        return lifecycleMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (closed || disableGeneration.get() != startDisableGen) {
                return@withLock false
            }
            val activeThreads = readConfiguredThreads()
            setThreads(activeThreads)
            val callerContext = currentCoroutineContext()
            val modelFile = try {
                withContext(Dispatchers.IO) {
                    callerContext.ensureActive()
                    ensureModelReadyFile {
                        callerContext.ensureActive()
                        if (closed || disableGeneration.get() != startDisableGen) {
                            throw LoadInvalidatedException()
                        }
                    }
                }
            } catch (_: LoadInvalidatedException) {
                return@withLock false
            }
            currentCoroutineContext().ensureActive()
            if (closed || disableGeneration.get() != startDisableGen) {
                return@withLock false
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
            clearAllCaches()
            val t0 = System.nanoTime()
            val ok = withContext(Dispatchers.IO) {
                callerContext.ensureActive()
                if (closed || disableGeneration.get() != startDisableGen) {
                    false
                } else {
                    val loaded = scorer.load(modelFile.absolutePath, threads = activeThreads)
                    // Check invalidation synchronously inside the IO block BEFORE withContext
                    // resumes on the caller dispatcher, so coroutine cancellation on resume
                    // can never skip unloading a stale handle.
                    if (loaded) {
                        val (invalidated, staleHandle) = synchronized(stateLock) {
                            if (closed || disableGeneration.get() != startDisableGen) {
                                true to scorer.detachForUnload(markClosed = false)
                            } else {
                                false to 0L
                            }
                        }
                        if (staleHandle != 0L) {
                            scorer.finishUnload(staleHandle, offloadIfMainThread = false)
                        }
                        !invalidated
                    } else {
                        false
                    }
                }
            }
            val loadMs = (System.nanoTime() - t0) / 1e6
            if (ok) {
                val (invalidated, staleHandle) = synchronized(stateLock) {
                    if (closed || disableGeneration.get() != startDisableGen) {
                        true to scorer.detachForUnload(markClosed = false)
                    } else {
                        false to 0L
                    }
                }
                if (staleHandle != 0L) {
                    scorer.finishUnload(staleHandle, offloadIfMainThread = true)
                }
                if (invalidated) {
                    return@withLock false
                }
                Timber.i(
                    "JointReranker: loaded %s (%.1f MiB) in %.1f ms (threads=%d, mode=%d)",
                    modelFile.name,
                    modelFile.length() / (1024.0 * 1024.0),
                    loadMs,
                    activeThreads,
                    scorer.effectiveMode(),
                )
            } else if (!closed && disableGeneration.get() == startDisableGen) {
                Timber.e("JointReranker: failed to load %s", modelFile.absolutePath)
            }
            ok
        }
    }

    override fun unload() {
        val prevHandle = synchronized(stateLock) {
            stateSeq.incrementAndGet()
            disableGeneration.incrementAndGet()
            scorer.detachForUnload(markClosed = false)
        }
        clearAllCaches()
        if (prevHandle != 0L) {
            Timber.i("JointReranker: unloading model")
            scorer.finishUnload(prevHandle, offloadIfMainThread = true)
        }
    }

    override fun close() {
        val prevHandle = synchronized(stateLock) {
            closed = true
            stateSeq.incrementAndGet()
            disableGeneration.incrementAndGet()
            scorer.detachForUnload(markClosed = true)
        }
        clearAllCaches()
        if (prevHandle != 0L) {
            Timber.i("JointReranker: closing model")
            scorer.finishUnload(prevHandle, offloadIfMainThread = true)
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
    ): List<Candidate>? = rerankOutcomeWithPrecomputedScores(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
        precomputedLmScores = precomputedLmScores,
        timeoutMs = timeoutMs,
        expectedRevision = expectedRevision,
    )?.candidates

    override suspend fun rerankOutcome(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
        timeoutMs: Long,
        expectedRevision: Long,
    ): RerankOutcome? = rerankOutcomeWithPrecomputedScores(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        candidates = candidates,
        precomputedLmScores = emptyMap(),
        timeoutMs = timeoutMs,
        expectedRevision = expectedRevision,
    )

    override suspend fun rerankOutcomeWithPrecomputedScores(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        candidates: List<RerankCandidateInput>,
        precomputedLmScores: Map<String, Float>,
        timeoutMs: Long,
        expectedRevision: Long,
        precomputedTokenLogProbs: Map<String, CandidateTokenLogProbs>,
    ): RerankOutcome? {
        if (!isReady || candidates.size <= 1) return null
        val effectiveStyle = style.ifEmpty { "standard" }
        getCachedRerankOutcome(leftContext, rightContext, rawInput, effectiveStyle, candidates)?.let { return it }
        val startGen = disableGeneration.get()
        val t0 = System.nanoTime()
        val beforeTop1 = candidates.firstOrNull()?.surface
        val outcome = delegate.rerankOutcomeWithPrecomputedScores(
            leftContext = leftContext,
            rightContext = rightContext,
            rawInput = rawInput,
            style = effectiveStyle,
            candidates = candidates,
            precomputedLmScores = precomputedLmScores,
            timeoutMs = timeoutMs,
            expectedRevision = expectedRevision,
            precomputedTokenLogProbs = precomputedTokenLogProbs,
        )
        val elapsedMs = (System.nanoTime() - t0) / 1e6
        if (outcome != null) {
            val key = buildCacheKey(leftContext, rightContext, rawInput, effectiveStyle, candidates)
            synchronized(cacheLock) {
                if (!closed && disableGeneration.get() == startGen && scorer.isLoaded) {
                    rerankCache[key] = CandidateRerankerProvider.CachedRerankEntry(
                        selections = CandidateRerankerProvider.encodeRerankCacheSelection(outcome.candidates, candidates),
                        prunedSurfaces = if (outcome.prunedSurfaces.isEmpty()) emptySet() else outcome.prunedSurfaces.toSet(),
                    )
                }
            }
            Timber.d(
                "JointReranker: K=%d pruned=%d %.1fms style=%s left='%s'(%d) '%s' -> '%s' (was '%s')",
                candidates.size,
                outcome.prunedSurfaces.size,
                elapsedMs,
                effectiveStyle,
                leftContext.takeLast(8),
                leftContext.length,
                rawInput,
                outcome.candidates.firstOrNull()?.string,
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
        return outcome
    }

    override suspend fun decodeChunkLattice(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        chunkLattice: ChunkLattice?,
        timeoutMs: Long,
        expectedRevision: Long,
    ): List<Candidate> = decodeChunkLatticeWithScores(
        leftContext = leftContext,
        rightContext = rightContext,
        rawInput = rawInput,
        style = style,
        chunkLattice = chunkLattice,
        timeoutMs = timeoutMs,
        expectedRevision = expectedRevision,
    ).candidates

    override suspend fun decodeChunkLatticeWithScores(
        leftContext: String,
        rightContext: String,
        rawInput: String,
        style: String,
        chunkLattice: ChunkLattice?,
        timeoutMs: Long,
        expectedRevision: Long,
    ): BunsetsuNazunaBeamDecoder.BeamDecodeResult {
        if (!isReady ||
            chunkLattice == null ||
            rawInput.length < 8 ||
            !chunkLattice.hasMultiChunkAmbiguity()
        ) {
            return BunsetsuNazunaBeamDecoder.BeamDecodeResult(emptyList(), 0.0, false)
        }
        val effectiveStyle = style.ifEmpty { "standard" }
        val key = CandidateRerankerProvider.buildBeamCacheKey(
            leftContext = leftContext,
            rightContext = rightContext,
            rawInput = rawInput,
            style = effectiveStyle,
            chunkLattice = chunkLattice,
        )
        synchronized(cacheLock) { beamDecodeCache[key] }?.let { return it }
        val startGen = disableGeneration.get()
        val res = delegate.decodeChunkLatticeWithScores(
            leftContext = leftContext,
            rightContext = rightContext,
            rawInput = rawInput,
            style = effectiveStyle,
            chunkLattice = chunkLattice,
            timeoutMs = timeoutMs,
            expectedRevision = expectedRevision,
        )
        if (!res.timedOut && res.candidates.isNotEmpty()) {
            val cachedRes = res.copy(elapsedMs = 0.0)
            synchronized(cacheLock) {
                if (!closed && disableGeneration.get() == startGen && scorer.isLoaded) {
                    beamDecodeCache[key] = cachedRes
                }
            }
        }
        return res
    }
}
