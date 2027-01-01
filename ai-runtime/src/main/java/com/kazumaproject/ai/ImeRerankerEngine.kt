package com.kazumaproject.ai

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * JNI bridge for `ime::FimReranker` (`RerankMode::PROSE` / `FIM` / `AUTO`), compiled directly
 * into `:ai-runtime`'s shared `libkeyboard_ai.so` (ADR-1: zero llama.cpp `.so` duplication).
 *
 * Falls back cleanly to a host `.dylib`/`.so` (`build/host-native/libime_reranker_jni.*`) in
 * JVM / Robolectric unit tests so Suite D can evaluate Layer C on desktop.
 */
object ImeRerankerEngine {

    const val MODE_AUTO: Int = 0
    const val MODE_FIM: Int = 1
    const val MODE_PROSE: Int = 2

    data class CandidateTokenLogProbs(
        val utf16Ends: IntArray,
        val logProbs: FloatArray,
        val hoistedUtf16End: Int = 0,
    ) {
        fun exactTailLogProbFrom(splitUtf16: Int): Float? {
            if (utf16Ends.isEmpty() || utf16Ends.size != logProbs.size) return null
            if (hoistedUtf16End < 0 || splitUtf16 < hoistedUtf16End) return null
            val startIdx = if (splitUtf16 == 0) {
                0
            } else {
                var found = -1
                for (i in utf16Ends.indices) {
                    if (utf16Ends[i] == splitUtf16) {
                        found = i + 1
                        break
                    }
                }
                found
            }
            if (startIdx < 0 || startIdx >= logProbs.size) return null
            var sum = 0.0
            for (i in startIdx until logProbs.size) {
                val lp = logProbs[i]
                if (lp.isNaN() || lp.isInfinite()) return null
                sum += lp
            }
            return sum.toFloat()
        }

        fun shifted(utf16Delta: Int): CandidateTokenLogProbs = if (utf16Delta == 0) {
            this
        } else {
            CandidateTokenLogProbs(
                utf16Ends = IntArray(utf16Ends.size) { i ->
                    if (utf16Ends[i] >= 0) utf16Ends[i] + utf16Delta else -1
                },
                logProbs = logProbs,
                hoistedUtf16End = if (hoistedUtf16End >= 0) hoistedUtf16End + utf16Delta else -1,
            )
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is CandidateTokenLogProbs) return false
            return hoistedUtf16End == other.hoistedUtf16End &&
                utf16Ends.contentEquals(other.utf16Ends) &&
                logProbs.contentEquals(other.logProbs)
        }

        override fun hashCode(): Int {
            var result = utf16Ends.contentHashCode()
            result = 31 * result + logProbs.contentHashCode()
            result = 31 * result + hoistedUtf16End
            return result
        }
    }

    data class NativeScoreOutput(
        val scores: FloatArray,
        val elapsedMs: Double,
        val timedOut: Boolean,
        val tokenLogProbs: List<CandidateTokenLogProbs?> = emptyList(),
    )

    @Volatile
    private var libLoaded: Boolean = false

    fun ensureLibraryLoaded() {
        if (libLoaded) return
        synchronized(this) {
            if (libLoaded) return
            try {
                System.loadLibrary("keyboard_ai")
                libLoaded = true
            } catch (e: UnsatisfiedLinkError) {
                val hostLibName = System.mapLibraryName("ime_reranker_jni")
                val hostCandidates = listOf(
                    File("build/host-native/$hostLibName"),
                    File("app/build/host-native/$hostLibName"),
                    File("ai-runtime/build/host-native/$hostLibName"),
                )
                val found = hostCandidates.firstOrNull { it.isFile }
                    ?: throw UnsatisfiedLinkError(
                        "${e.message} (checked host libs: ${hostCandidates.map { it.absolutePath }})"
                    )
                try {
                    System.load(found.absolutePath)
                } catch (_: UnsatisfiedLinkError) {
                    val suffix = ".${found.extension.ifEmpty { "so" }}"
                    val isolatedCopy = Files.createTempFile("ime_reranker_jni_", suffix).toFile().apply {
                        deleteOnExit()
                    }
                    Files.copy(found.toPath(), isolatedCopy.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    System.load(isolatedCopy.absolutePath)
                }
                libLoaded = true
            }
        }
    }

    fun load(
        ggufPath: String,
        threads: Int = 4,
        mode: Int = MODE_AUTO,
        defaultStyle: String = "",
    ): Long {
        ensureLibraryLoaded()
        return nativeLoad(ggufPath, threads, mode, defaultStyle)
    }

    fun effectiveMode(handle: Long): Int {
        if (handle == 0L) return -1
        ensureLibraryLoaded()
        return nativeEffectiveMode(handle)
    }

    fun setThreads(handle: Long, threads: Int) {
        if (handle == 0L) return
        ensureLibraryLoaded()
        nativeSetThreads(handle, threads.coerceAtLeast(1))
    }

    /**
     * Lock-free cooperative cancellation signal (~10 ns, never acquires the scoring mutex).
     * Any in-flight [score] call with a different `expectedRevision` (> 0) aborts cleanly on the
     * next ggml graph node while preserving committed prefix KV cache.
     */
    fun setCancelRevision(handle: Long, revision: Long) {
        if (handle == 0L) return
        ensureLibraryLoaded()
        nativeSetCancelRevision(handle, revision)
    }

    fun score(
        handle: Long,
        leftContext: String,
        rightContext: String,
        reading: String,
        candidates: Array<String>,
        lengthPenalty: Float = 0.7f,
        timeoutMs: Double = 35.0,
        style: String = "",
        expectedRevision: Long = 0L,
    ): NativeScoreOutput? {
        if (handle == 0L || candidates.isEmpty()) return null
        ensureLibraryLoaded()
        val packed = nativeScore(
            handle = handle,
            leftContext = leftContext,
            rightContext = rightContext,
            reading = reading,
            candidates = candidates,
            lengthPenalty = lengthPenalty,
            timeoutMs = timeoutMs,
            style = style,
            expectedRevision = expectedRevision,
        ) ?: return null
        if (packed.size != candidates.size + 2) return null
        val scores = FloatArray(candidates.size)
        System.arraycopy(packed, 2, scores, 0, candidates.size)
        return NativeScoreOutput(
            scores = scores,
            elapsedMs = packed[0].toDouble(),
            timedOut = packed[1] > 0.5f,
        )
    }

    fun scoreWithTokenSpans(
        handle: Long,
        leftContext: String,
        rightContext: String,
        reading: String,
        candidates: Array<String>,
        lengthPenalty: Float = 0.0f,
        timeoutMs: Double = 35.0,
        style: String = "",
        expectedRevision: Long = 0L,
    ): NativeScoreOutput? {
        if (handle == 0L || candidates.isEmpty()) return null
        ensureLibraryLoaded()
        val k = candidates.size
        val packed = try {
            nativeScoreWithTokenSpans(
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
        } catch (_: UnsatisfiedLinkError) {
            return score(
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
        } ?: return null
        val header = 2 + k * 3
        if (packed.size < header) return null
        val scores = FloatArray(k)
        System.arraycopy(packed, 2, scores, 0, k)
        val countsOff = 2 + k
        val hoistedOff = 2 + k * 2
        val timedOut = packed[1] > 0.5f
        val spans = if (timedOut) {
            emptyList()
        } else {
            var cursor = header
            val outSpans = ArrayList<CandidateTokenLogProbs?>(k)
            for (i in 0 until k) {
                val nTok = packed[countsOff + i].toInt()
                val hoisted = packed[hoistedOff + i].toInt()
                if (nTok <= 0 || hoisted < 0 || cursor + nTok * 2 > packed.size) {
                    outSpans.add(null)
                    if (nTok > 0 && cursor + nTok * 2 <= packed.size) {
                        cursor += nTok * 2
                    }
                    continue
                }
                val ends = IntArray(nTok)
                val lps = FloatArray(nTok)
                for (j in 0 until nTok) {
                    ends[j] = packed[cursor++].toInt()
                    lps[j] = packed[cursor++]
                }
                outSpans.add(CandidateTokenLogProbs(ends, lps, hoisted))
            }
            outSpans
        }
        return NativeScoreOutput(
            scores = scores,
            elapsedMs = packed[0].toDouble(),
            timedOut = timedOut,
            tokenLogProbs = spans,
        )
    }

    fun unload(handle: Long) {
        if (handle == 0L) return
        ensureLibraryLoaded()
        nativeUnload(handle)
    }

    private external fun nativeLoad(
        ggufPath: String,
        threads: Int,
        mode: Int,
        defaultStyle: String,
    ): Long

    private external fun nativeEffectiveMode(handle: Long): Int

    private external fun nativeSetThreads(handle: Long, threads: Int)

    private external fun nativeSetCancelRevision(handle: Long, revision: Long)

    private external fun nativeScore(
        handle: Long,
        leftContext: String,
        rightContext: String,
        reading: String,
        candidates: Array<String>,
        lengthPenalty: Float,
        timeoutMs: Double,
        style: String,
        expectedRevision: Long,
    ): FloatArray?

    private external fun nativeScoreWithTokenSpans(
        handle: Long,
        leftContext: String,
        rightContext: String,
        reading: String,
        candidates: Array<String>,
        lengthPenalty: Float,
        timeoutMs: Double,
        style: String,
        expectedRevision: Long,
    ): FloatArray?

    private external fun nativeUnload(handle: Long)
}
