package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context

/**
 * Lite Edition provider: always returns [CandidateReranker.NO_OP] (0 KB binary, 0 RAM, 0 CPU).
 */
object CandidateRerankerProvider {
    fun create(@Suppress("UNUSED_PARAMETER") context: Context): CandidateReranker =
        CandidateReranker.NO_OP
}
