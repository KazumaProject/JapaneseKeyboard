package com.kazumaproject.markdownhelperkeyboard.converter.native_engine

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * JNI bridge to `libconverter_native.so` (pure C++17 Layer A ConnectionMatrix + LexicalScorer +
 * Forward DP + Backward K-best A* engine).
 *
 * - On Full edition Android devices: loads `libconverter_native.so` automatically.
 * - On Lite / F-Droid edition: `.so` is excluded, so [isAvailable] is `false` and the pure-Kotlin
 *   implementation runs seamlessly with +0.00 MiB APK overhead.
 * - In JVM/Robolectric unit tests: loads `app/build/host-native/libconverter_native.{dylib,so}`
 *   when present so C++ vs Kotlin bit-exact parity tests run on host as well.
 */
object ConverterNativeBridge {
    @Volatile
    private var loadAttempted = false

    @Volatile
    private var loaded = false

    /** Test/benchmark toggle to force pure-Kotlin path for A/B parity & latency comparisons. */
    @Volatile
    var forceKotlinFallbackForTest: Boolean = false

    val isAvailable: Boolean
        get() {
            if (forceKotlinFallbackForTest) return false
            if (!loadAttempted) ensureLoaded()
            return loaded
        }

    private fun ensureLoaded() {
        if (loadAttempted) return
        synchronized(this) {
            if (loadAttempted) return
            loadAttempted = true
            try {
                System.loadLibrary("converter_native")
                loaded = true
                return
            } catch (_: Throwable) {
                // Fall through to host-native test library lookup
            }
            try {
                val hostLibName = System.mapLibraryName("converter_native")
                val candidates = listOf(
                    File("build/host-native/$hostLibName"),
                    File("app/build/host-native/$hostLibName"),
                )
                val found = candidates.firstOrNull { it.isFile } ?: return
                try {
                    System.load(found.absolutePath)
                } catch (_: UnsatisfiedLinkError) {
                    val suffix = ".${found.extension.ifEmpty { "so" }}"
                    val isolatedCopy = Files.createTempFile("converter_native_", suffix).toFile().apply {
                        deleteOnExit()
                    }
                    Files.copy(found.toPath(), isolatedCopy.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    System.load(isolatedCopy.absolutePath)
                }
                loaded = true
            } catch (_: Throwable) {
                loaded = false
            }
        }
    }

    external fun nativeCreateCompactConnectionMatrix(
        data: ByteArray,
        matrixSize: Int,
        chunkBitsSize: Int,
        defaultCosts: ShortArray,
        chunkBitsOffsets: IntArray,
        compactBitsOffsets: IntArray,
        valuesOffsets: IntArray,
        chunkRankStarts: IntArray,
        compactRankStarts: IntArray,
        rankPrefixes: IntArray,
    ): Long

    external fun nativeCreateDenseConnectionMatrix(
        costs: ShortArray,
        matrixSize: Int,
    ): Long

    external fun nativeConnectionCost(handle: Long, rid: Int, lid: Int): Int

    external fun nativeReleaseConnectionMatrix(handle: Long)

    external fun nativeCreateLexicalScorer(
        vocabSize: Int,
        dim: Int,
        exactKeys: IntArray,
        exactVals: ByteArray,
        maxPpmi: Float,
        uQuant: ByteArray,
        uScale: FloatArray,
        vQuant: ByteArray,
        vScale: FloatArray,
        neutralBias: Float,
        costScale: Float,
        maxBonusCost: Int,
        maxPenaltyCost: Int,
        svdFallbackWeight: Float,
        svdMinScore: Float,
    ): Long

    external fun nativeLexicalEdgeCost(handle: Long, prevLexId: Int, currLexId: Int): Int

    external fun nativeReleaseLexicalScorer(handle: Long)

    external fun nativeSolveViterbiAStar(
        connHandle: Long,
        lexHandle: Long,
        params: IntArray,
        posOffsets: IntArray,
        nodeL: ShortArray,
        nodeR: ShortArray,
        nodeAdjScore: IntArray,
        nodeFIn: IntArray,
        nodePrevIn: IntArray,
        nodeSPos: IntArray,
        nodeLen: ShortArray,
        nodeFlags: IntArray,
        nodeLexId: IntArray,
        nodeLastLexIn: IntArray,
        nodeWordClass: IntArray,
        nodeTieRank: IntArray,
        tangoUtf16: CharArray,
        tangoOffsets: IntArray,
        tangoLens: IntArray,
        ngramRulesFlat: IntArray?,
    ): IntArray?
}
