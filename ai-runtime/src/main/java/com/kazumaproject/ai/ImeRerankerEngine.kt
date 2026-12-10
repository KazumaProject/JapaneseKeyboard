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

    data class NativeScoreOutput(
        val scores: FloatArray,
        val elapsedMs: Double,
        val timedOut: Boolean,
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

    private external fun nativeUnload(handle: Long)
}
