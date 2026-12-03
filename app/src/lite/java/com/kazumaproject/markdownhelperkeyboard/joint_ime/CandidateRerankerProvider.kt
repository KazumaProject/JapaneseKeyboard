package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context
import java.io.File

/**
 * Lite Edition provider: always returns [CandidateReranker.NO_OP] (0 KB binary, 0 RAM, 0 CPU).
 */
object CandidateRerankerProvider {
    const val isSupported: Boolean = false

    fun findInstalledModel(@Suppress("UNUSED_PARAMETER") context: Context): File? = null

    fun create(@Suppress("UNUSED_PARAMETER") context: Context): CandidateReranker =
        CandidateReranker.NO_OP
}
