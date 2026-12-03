package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context
import java.io.File

/**
 * Full Edition provider for Layer C [CandidateReranker].
 *
 * Keeps default OFF (0 MB RAM / 0 CPU) until the user enables the PROSE reranker and a GGUF
 * artifact (`v5_xsmall-q4_k_m.gguf` or downloaded model) is configured.
 */
object CandidateRerankerProvider {

    const val MODEL_SUBDIR: String = "ime_reranker"
    const val TARGET_GGUF_FILENAME: String = "v5_xsmall-q4_k_m.gguf"

    fun create(@Suppress("UNUSED_PARAMETER") context: Context): CandidateReranker =
        CandidateReranker.NO_OP

    /**
     * Explicit factory for Full Edition runtime activation / device & benchmark evaluation.
     * Returns `null` if [ggufFile] does not exist or fails to load.
     */
    fun createLoaded(
        ggufFile: File,
        threads: Int = 4,
        fusionConfig: JointCandidateFusion.Config = JointCandidateFusion.Config(),
    ): Pair<CandidateReranker, AiRuntimeProseLmScorer>? {
        val scorer = AiRuntimeProseLmScorer(defaultThreads = threads)
        if (!scorer.load(ggufFile.absolutePath, threads)) {
            scorer.close()
            return null
        }
        return ProseBayesianCandidateReranker(scorer, fusionConfig) to scorer
    }
}
