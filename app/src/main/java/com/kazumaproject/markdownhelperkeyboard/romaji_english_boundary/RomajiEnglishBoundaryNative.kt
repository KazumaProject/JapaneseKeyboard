package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary

import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge

/**
 * Low-level JNI bindings for the zero-dependency C++17 Romaji/English boundary engine
 * bundled inside `libconverter_native`.
 */
internal object RomajiEnglishBoundaryNative {
    val isAvailable: Boolean
        get() = ConverterNativeBridge.isAvailable

    @JvmStatic
    external fun nativeCreateFromBytes(modelBytes: ByteArray): Long

    @JvmStatic
    external fun nativeCreateFromFd(fd: Int, offset: Long, length: Long): Long

    @JvmStatic
    external fun nativeDestroy(handle: Long)

    @JvmStatic
    external fun nativeSetDynamicRules(
        handle: Long,
        keys: Array<String>,
        targetLangs: IntArray,
        strengths: IntArray,
        scopes: IntArray,
        softDeltas: FloatArray,
        updatedAtMs: LongArray,
        canonicalDisplays: Array<String>,
    )

    @JvmStatic
    external fun nativeSegment(
        handle: Long,
        leftCtx: String,
        rawAscii: String,
        prevTailStart: Int,
        prevTailLang: Int,
        stickyBonus: Float,
        computeTop2: Boolean,
    ): IntArray?

    @JvmStatic
    external fun nativeSegmentWithProbs(
        handle: Long,
        leftCtx: String,
        rawAscii: String,
        prevTailStart: Int,
        prevTailLang: Int,
        stickyBonus: Float,
        computeTop2: Boolean,
    ): IntArray?

    @JvmStatic
    external fun nativeCanonicalForEnWord(
        handle: Long,
        lowerWord: String,
    ): String?

    @JvmStatic
    external fun nativeGetThresholds(handle: Long): FloatArray?
}
