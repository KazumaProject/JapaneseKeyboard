package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context
import android.net.Uri
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
import java.io.File

/**
 * Lite Edition provider: always returns [CandidateReranker.NO_OP] (0 KB binary, 0 RAM, 0 CPU).
 */
object CandidateRerankerProvider {
    const val isSupported: Boolean = false
    const val TARGET_GGUF_FILENAME: String = "nazuna-xsmall-q4_k_m.gguf"

    internal fun isCpuSupported(): Boolean = false

    fun hasBundledModelAsset(@Suppress("UNUSED_PARAMETER") context: Context): Boolean = false

    fun bundledModelSizeBytes(@Suppress("UNUSED_PARAMETER") context: Context): Long = -1L

    fun customModelDisplayName(@Suppress("UNUSED_PARAMETER") context: Context): String? = null

    fun clearCustomModelSelection(@Suppress("UNUSED_PARAMETER") context: Context) = Unit

    fun installCustomModelFromUri(
        @Suppress("UNUSED_PARAMETER") context: Context,
        @Suppress("UNUSED_PARAMETER") uri: Uri,
    ): File = error("Nazuna is not available in Lite edition.")

    fun ensureModelReady(
        @Suppress("UNUSED_PARAMETER") context: Context,
        @Suppress("UNUSED_PARAMETER") checkCancelled: () -> Unit = {},
    ): File? = null

    fun findInstalledModel(@Suppress("UNUSED_PARAMETER") context: Context): File? = null

    fun create(
        @Suppress("UNUSED_PARAMETER") context: Context,
        @Suppress("UNUSED_PARAMETER") posClassTableProvider: () -> PosClassTable? = { null },
    ): CandidateReranker =
        CandidateReranker.NO_OP
}
