package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context

/**
 * Full Edition provider: returns [CandidateReranker.NO_OP] until Phase 2 connects the
 * `ai-runtime` shared `llama.cpp` `FimReranker` (`PROSE`) JNI scorer and `v5_xsmall` GGUF.
 */
object CandidateRerankerProvider {
    fun create(@Suppress("UNUSED_PARAMETER") context: Context): CandidateReranker =
        CandidateReranker.NO_OP
}
