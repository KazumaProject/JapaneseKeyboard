package com.kazumaproject.markdownhelperkeyboard.kana_typo

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * JNI wrapper around the pure-C++ ARM NEON `kana_typo_v4` INT8 Transformer runtime
 * (`libkana_typo_neon.so` on Android; falls back cleanly to host `.dylib`/`.so` in JVM unit tests).
 */
internal class KanaTypoNativeEngine private constructor(
    @Volatile
    private var handle: Long,
) : AutoCloseable {

    val numTags: Int by lazy { nativeGetNumTags(handle) }
    val maxLen: Int by lazy { nativeGetMaxLen(handle) }

    /** Lock-free cooperative cancellation signal (~10 ns, never blocks on inference lock). */
    fun setCancelRevision(revision: Long) {
        val h = handle
        if (h != 0L) {
            nativeSetCancelRevision(h, revision)
        }
    }

    @Synchronized
    fun infer(inputIds: IntArray): Array<FloatArray> =
        inferOrNull(inputIds, expectedRevision = 0L)
            ?: error("Native kana_typo_neon inference failed for seq_len=${inputIds.size}")

    @Synchronized
    fun inferOrNull(inputIds: IntArray, expectedRevision: Long = 0L): Array<FloatArray>? {
        val h = handle
        check(h != 0L) { "KanaTypoNativeEngine has been closed" }
        val flat = nativeInfer(h, inputIds, expectedRevision) ?: return null
        val seqLen = inputIds.size
        val tags = numTags
        require(tags > 0 && flat.size == seqLen * tags) {
            "Unexpected native logits shape: size=${flat.size}, expected=${seqLen * tags}"
        }
        return Array(seqLen) { row ->
            val out = FloatArray(tags)
            System.arraycopy(flat, row * tags, out, 0, tags)
            out
        }
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            nativeRelease(handle)
            handle = 0L
        }
    }

    private external fun nativeLoadFromBytes(modelBytes: ByteArray): Long
    private external fun nativeLoadFromFile(path: String): Long
    private external fun nativeGetNumTags(handle: Long): Int
    private external fun nativeGetMaxLen(handle: Long): Int
    private external fun nativeSetCancelRevision(handle: Long, revision: Long)
    private external fun nativeInfer(handle: Long, inputIds: IntArray, expectedRevision: Long): FloatArray?
    private external fun nativeRelease(handle: Long)

    companion object {
        @Volatile
        private var libLoaded = false

        private fun ensureLibraryLoaded() {
            if (libLoaded) return
            synchronized(this) {
                if (libLoaded) return
                try {
                    System.loadLibrary("kana_typo_neon")
                    libLoaded = true
                } catch (e: UnsatisfiedLinkError) {
                    // JVM/Robolectric unit test fallback
                    val hostLibName = System.mapLibraryName("kana_typo_neon")
                    val hostCandidates = listOf(
                        File("build/host-native/$hostLibName"),
                        File("app/build/host-native/$hostLibName"),
                    )
                    val found = hostCandidates.firstOrNull { it.isFile }
                        ?: throw UnsatisfiedLinkError(
                            "${e.message} (checked host libs: ${hostCandidates.map { it.absolutePath }})"
                        )
                    try {
                        System.load(found.absolutePath)
                    } catch (reloaded: UnsatisfiedLinkError) {
                        // Multiple Robolectric SandboxClassLoaders in the same JVM cannot load the same path twice;
                        // load an isolated temporary copy for this ClassLoader.
                        val suffix = ".${found.extension.ifEmpty { "so" }}"
                        val isolatedCopy = Files.createTempFile("kana_typo_neon_", suffix).toFile().apply {
                            deleteOnExit()
                        }
                        Files.copy(found.toPath(), isolatedCopy.toPath(), StandardCopyOption.REPLACE_EXISTING)
                        System.load(isolatedCopy.absolutePath)
                    }
                    libLoaded = true
                }
            }
        }

        fun fromBytes(bytes: ByteArray): KanaTypoNativeEngine {
            ensureLibraryLoaded()
            val instance = KanaTypoNativeEngine(0L)
            val h = instance.nativeLoadFromBytes(bytes)
            check(h != 0L) { "Failed to load KTV4 INT8 model from bytes (${bytes.size} bytes)" }
            instance.handle = h
            return instance
        }

        fun fromFile(file: File): KanaTypoNativeEngine {
            ensureLibraryLoaded()
            val instance = KanaTypoNativeEngine(0L)
            val h = instance.nativeLoadFromFile(file.absolutePath)
            check(h != 0L) { "Failed to load KTV4 INT8 model from file: ${file.absolutePath}" }
            instance.handle = h
            return instance
        }
    }
}
