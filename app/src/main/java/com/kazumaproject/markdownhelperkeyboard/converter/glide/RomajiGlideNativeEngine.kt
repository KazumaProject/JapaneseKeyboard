package com.kazumaproject.markdownhelperkeyboard.converter.glide

import android.content.Context
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.QWERTY_GLIDE_CANDIDATE_TYPE
import com.kazumaproject.qwerty_keyboard.glide.QwertyInputPointers
import com.kazumaproject.qwerty_keyboard.glide.QwertyKeyboardProximityInfo
import timber.log.Timber
import java.util.Arrays
import java.util.concurrent.locks.ReentrantLock

data class RomajiGlideReadingCandidate(
    val hiragana: String,
    val totalScore: Float,
    val ctcScore: Float,
)

data class EnglishGlideWordCandidate(
    val word: String,
    val totalScore: Float,
    val ctcScore: Float,
)

class RomajiGlideNativeEngine(
    private val appContext: Context,
    private val isBundledEnglishDictionaryActive: () -> Boolean = { true },
) : QwertyGlideCandidateProvider, AutoCloseable {

    private val nativeLock = ReentrantLock()
    private val caseExpander = QwertyGlideCandidateCaseExpander()
    @Volatile
    private var closed: Boolean = false
    @Volatile
    private var nativeHandle: Long = 0L
    @Volatile
    private var loadAttempted: Boolean = false
    @Volatile
    private var englishLoaded: Boolean = false
    @Volatile
    private var englishLoadAttempted: Boolean = false
    private var lastLayoutFingerprint: Int = 0
    private var hasAppliedLayout: Boolean = false

    internal val isClosed: Boolean
        get() = closed

    private fun unlockAndCloseIfClosed() {
        var handleToDestroy = 0L
        if (closed) {
            handleToDestroy = nativeHandle
            nativeHandle = 0L
            englishLoaded = false
            hasAppliedLayout = false
        }
        nativeLock.unlock()
        // Dekker post-unlock re-check: closes the narrow window where close() set closed=true
        // and observed tryLock()==false between our pre-unlock read of closed and unlock().
        if (handleToDestroy == 0L && closed && nativeHandle != 0L) {
            nativeLock.lock()
            try {
                if (closed) {
                    handleToDestroy = nativeHandle
                    nativeHandle = 0L
                    englishLoaded = false
                    hasAppliedLayout = false
                }
            } finally {
                nativeLock.unlock()
            }
        }
        if (handleToDestroy != 0L) {
            nativeDestroy(handleToDestroy)
        }
    }

    private data class NormalizedSwipe(
        val coords: FloatArray,
        val mask: ByteArray,
        val layoutFingerprint: Int,
        val packedPoints: FloatArray,
    )

    fun ensureLoaded(): Boolean {
        if (closed) return false
        if (nativeHandle != 0L) return true
        nativeLock.lock()
        try {
            if (closed) return false
            if (nativeHandle != 0L) return true
            if (loadAttempted) return false
            loadAttempted = true
            if (!isNativeLibraryLoaded) {
                Timber.w("RomajiGlideNativeEngine: libsumire_glide.so not loaded.")
                return false
            }
            return try {
                val assets = appContext.assets
                val sgmBytes = assets.open(ASSET_SGM_PATH).use { it.readBytes() }
                val slmBytes = assets.open(ASSET_SLM_PATH).use { it.readBytes() }
                if (closed) return false
                val handle = nativeCreate(sgmBytes, slmBytes)
                if (handle == 0L) {
                    Timber.e("RomajiGlideNativeEngine: nativeCreate returned 0.")
                    false
                } else {
                    nativeHandle = handle
                    hasAppliedLayout = false
                    Timber.i(
                        "RomajiGlideNativeEngine loaded (sgm=%d bytes, slm=%d bytes)",
                        sgmBytes.size,
                        slmBytes.size,
                    )
                    !closed
                }
            } catch (error: Throwable) {
                Timber.e(error, "RomajiGlideNativeEngine failed to load assets.")
                false
            }
        } finally {
            unlockAndCloseIfClosed()
        }
    }

    fun ensureEnglishLoaded(): Boolean {
        if (closed || !isBundledEnglishDictionaryActive()) return false
        if (englishLoaded && nativeHandle != 0L) return true
        if (!ensureLoaded()) return false
        nativeLock.lock()
        try {
            if (closed) return false
            if (englishLoaded && nativeHandle != 0L) return true
            if (englishLoadAttempted) return false
            englishLoadAttempted = true
            val handle = nativeHandle
            if (handle == 0L) return false
            return try {
                val qgixBytes = appContext.assets.open(ASSET_ENGLISH_QGIX_PATH).use { it.readBytes() }
                if (closed) return false
                val ok = nativeLoadEnglishDictionary(handle, qgixBytes)
                englishLoaded = ok
                if (ok) {
                    Timber.i("RomajiGlideNativeEngine loaded English QGIX (%d bytes)", qgixBytes.size)
                } else {
                    Timber.e("RomajiGlideNativeEngine: nativeLoadEnglishDictionary failed.")
                }
                ok && !closed
            } catch (error: Throwable) {
                Timber.e(error, "RomajiGlideNativeEngine failed to load English QGIX asset.")
                false
            }
        } finally {
            unlockAndCloseIfClosed()
        }
    }

    private fun normalizeSwipe(
        inputPointers: QwertyInputPointers,
        proximityInfo: QwertyKeyboardProximityInfo,
    ): NormalizedSwipe? {
        if (inputPointers.points.size < 2) return null
        val letterKeys = proximityInfo.keys.filter { it.char in 'a'..'z' || it.char == '-' }
        if (letterKeys.size < 10) return null

        val minLeft = letterKeys.minOf { it.centerX - it.width * 0.5f }
        val maxRight = letterKeys.maxOf { it.centerX + it.width * 0.5f }
        val minTop = letterKeys.minOf { it.centerY - it.height * 0.5f }
        val maxBottom = letterKeys.maxOf { it.centerY + it.height * 0.5f }
        val gridWidth = (maxRight - minLeft).coerceAtLeast(1f)
        val gridHeight = (maxBottom - minTop).coerceAtLeast(1f)

        val coords = FloatArray(NUM_KEYS * 2)
        val mask = ByteArray(NUM_KEYS)
        for (key in letterKeys) {
            val idx = keyCharToIndex(key.char)
            if (idx < 0) continue
            coords[idx * 2] = ((key.centerX - minLeft) / gridWidth).coerceIn(0f, 1f)
            coords[idx * 2 + 1] = ((key.centerY - minTop) / gridHeight).coerceIn(0f, 1f)
            mask[idx] = 1
        }
        val layoutFingerprint = Arrays.hashCode(coords) * 31 + Arrays.hashCode(mask)

        val points = inputPointers.points
        val packed = FloatArray(points.size * 3)
        var prevTime = points[0].time
        for (i in points.indices) {
            val p = points[i]
            val nx = ((p.x.toFloat() - minLeft) / gridWidth).coerceIn(-0.15f, 1.15f)
            val ny = ((p.y.toFloat() - minTop) / gridHeight).coerceIn(-0.15f, 1.15f)
            val dtMs = if (i == 0) 0f else (p.time - prevTime).coerceIn(0, 500).toFloat()
            prevTime = p.time
            packed[i * 3] = nx
            packed[i * 3 + 1] = ny
            packed[i * 3 + 2] = dtMs
        }
        return NormalizedSwipe(
            coords = coords,
            mask = mask,
            layoutFingerprint = layoutFingerprint,
            packedPoints = packed,
        )
    }

    fun decodeReadings(
        inputPointers: QwertyInputPointers,
        proximityInfo: QwertyKeyboardProximityInfo,
        topK: Int = 8,
    ): List<RomajiGlideReadingCandidate> {
        if (!ensureLoaded()) return emptyList()
        val allowBundledEnglish = isBundledEnglishDictionaryActive()
        if (allowBundledEnglish) {
            ensureEnglishLoaded()
        }
        val norm = normalizeSwipe(inputPointers, proximityInfo) ?: return emptyList()

        val rows: Array<String> = run {
            nativeLock.lock()
            try {
                if (closed) return emptyList()
                val handle = nativeHandle
                if (handle == 0L) return emptyList()
                if (!hasAppliedLayout || norm.layoutFingerprint != lastLayoutFingerprint) {
                    nativeSetLayout(handle, norm.coords, norm.mask)
                    lastLayoutFingerprint = norm.layoutFingerprint
                    hasAppliedLayout = true
                }
                nativeDecodeSwipe(
                    handle,
                    norm.packedPoints,
                    topK.coerceIn(1, 16),
                    allowBundledEnglish && englishLoaded,
                )
            } finally {
                unlockAndCloseIfClosed()
            }
        }

        val results = ArrayList<RomajiGlideReadingCandidate>(rows.size)
        for (row in rows) {
            val parts = row.split('\t')
            if (parts.isEmpty()) continue
            val hiragana = parts[0]
            if (hiragana.isEmpty()) continue
            val totalScore = parts.getOrNull(1)?.toFloatOrNull() ?: 0f
            val ctcScore = parts.getOrNull(2)?.toFloatOrNull() ?: 0f
            results.add(
                RomajiGlideReadingCandidate(
                    hiragana = hiragana,
                    totalScore = totalScore,
                    ctcScore = ctcScore,
                )
            )
        }
        return results
    }

    fun decodeEnglishWords(
        inputPointers: QwertyInputPointers,
        proximityInfo: QwertyKeyboardProximityInfo,
        topK: Int = 12,
    ): List<EnglishGlideWordCandidate> {
        if (!isBundledEnglishDictionaryActive()) return emptyList()
        if (!ensureEnglishLoaded()) return emptyList()
        val norm = normalizeSwipe(inputPointers, proximityInfo) ?: return emptyList()

        val rows: Array<String> = run {
            nativeLock.lock()
            try {
                if (closed) return emptyList()
                val handle = nativeHandle
                if (handle == 0L || !englishLoaded) return emptyList()
                if (!hasAppliedLayout || norm.layoutFingerprint != lastLayoutFingerprint) {
                    nativeSetLayout(handle, norm.coords, norm.mask)
                    lastLayoutFingerprint = norm.layoutFingerprint
                    hasAppliedLayout = true
                }
                nativeDecodeEnglishSwipe(handle, norm.packedPoints, topK.coerceIn(1, 16))
            } finally {
                unlockAndCloseIfClosed()
            }
        }

        val results = ArrayList<EnglishGlideWordCandidate>(rows.size)
        for (row in rows) {
            val parts = row.split('\t')
            if (parts.isEmpty()) continue
            val word = parts[0]
            if (word.isEmpty()) continue
            val totalScore = parts.getOrNull(1)?.toFloatOrNull() ?: 0f
            val ctcScore = parts.getOrNull(2)?.toFloatOrNull() ?: 0f
            results.add(
                EnglishGlideWordCandidate(
                    word = word,
                    totalScore = totalScore,
                    ctcScore = ctcScore,
                )
            )
        }
        return results
    }

    override suspend fun getGlideCandidates(
        inputPointers: QwertyInputPointers,
        proximityInfo: QwertyKeyboardProximityInfo,
        previousText: String,
        limit: Int,
    ): List<Candidate> {
        val readings = decodeReadings(
            inputPointers = inputPointers,
            proximityInfo = proximityInfo,
            topK = limit.coerceIn(1, 12),
        )
        return readings.map { item ->
            Candidate(
                string = item.hiragana,
                type = QWERTY_GLIDE_CANDIDATE_TYPE,
                length = item.hiragana.length.coerceAtMost(255).toUByte(),
                score = (-item.totalScore * 100f).toInt(),
                yomi = item.hiragana,
            )
        }
    }

    suspend fun getEnglishGlideCandidates(
        inputPointers: QwertyInputPointers,
        proximityInfo: QwertyKeyboardProximityInfo,
        limit: Int = 12,
    ): List<Candidate> {
        val words = decodeEnglishWords(
            inputPointers = inputPointers,
            proximityInfo = proximityInfo,
            topK = (limit * 2).coerceIn(6, 16),
        )
        if (words.isEmpty()) return emptyList()
        val bestScore = words.first().totalScore
        val baseCandidates = words.map { item ->
            val relativeCost = ((bestScore - item.totalScore) * 800f).toInt().coerceAtLeast(0)
            Candidate(
                string = item.word,
                type = QWERTY_GLIDE_CANDIDATE_TYPE,
                length = item.word.length.coerceAtMost(255).toUByte(),
                score = 1000 + relativeCost,
            )
        }
        return caseExpander.expand(baseCandidates, limit)
    }

    override fun close() {
        closed = true
        loadAttempted = true
        englishLoadAttempted = true
        if (nativeLock.tryLock()) {
            val handleToDestroy: Long
            try {
                handleToDestroy = nativeHandle
                nativeHandle = 0L
                englishLoaded = false
                hasAppliedLayout = false
            } finally {
                nativeLock.unlock()
            }
            if (handleToDestroy != 0L) {
                nativeDestroy(handleToDestroy)
            }
        }
        // If tryLock() returned false, the worker thread holding nativeLock will observe
        // closed == true in unlockAndCloseIfClosed() (with Dekker post-unlock re-check) and
        // immediately call nativeDestroy() off the main thread without blocking close().
    }

    private external fun nativeCreate(sgmBytes: ByteArray, slmBytes: ByteArray?): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeSetLayout(handle: Long, coords: FloatArray, mask: ByteArray)
    private external fun nativeDecodeSwipe(
        handle: Long,
        packedPoints: FloatArray,
        topK: Int,
        allowEnglish: Boolean,
    ): Array<String>
    private external fun nativeLoadEnglishDictionary(handle: Long, qgixBytes: ByteArray): Boolean
    private external fun nativeDecodeEnglishSwipe(handle: Long, packedPoints: FloatArray, topK: Int): Array<String>

    companion object {
        private const val NUM_KEYS = 27
        private const val ASSET_SGM_PATH = "glide/sumire_glide_v1.sgm"
        private const val ASSET_SLM_PATH = "glide/sumire_kana_v1.slm"
        private const val ASSET_ENGLISH_QGIX_PATH = "english/qwerty_glide_index.dat"

        private val isNativeLibraryLoaded: Boolean = try {
            System.loadLibrary("sumire_glide")
            true
        } catch (error: Throwable) {
            Timber.e(error, "Failed to load native library sumire_glide")
            false
        }

        private fun keyCharToIndex(ch: Char): Int = when {
            ch in 'a'..'z' -> ch - 'a'
            ch == '-' -> 26
            else -> -1
        }
    }
}
