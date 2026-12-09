package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.Int8BilinearLexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LexicalEdgeScorer
import timber.log.Timber
import java.io.BufferedInputStream

/**
 * Full Edition provider for Phase 2 Markov-preserving [LexicalEdgeScorer].
 * Loads `assets/lattice/lex_bigram_int8.bin` (~2.36 MiB) lazily once; falls back cleanly to
 * [LexicalEdgeScorer.NO_OP] if the asset is absent.
 */
object LexicalEdgeScorerProvider {

    const val isSupported: Boolean = true

    @Volatile
    private var cached: LexicalEdgeScorer? = null

    fun get(context: Context): LexicalEdgeScorer {
        cached?.let { return it }
        return synchronized(this) {
            cached?.let { return@synchronized it }
            val loaded = runCatching {
                val t0 = System.nanoTime()
                context.applicationContext.assets.open(Int8BilinearLexicalEdgeScorer.ASSET_PATH).use { raw ->
                    Int8BilinearLexicalEdgeScorer.fromStream(BufferedInputStream(raw, 64 * 1024))
                }.also { scorer ->
                    val ms = (System.nanoTime() - t0) / 1e6
                    Timber.i(
                        "LexicalEdgeScorer: loaded %s (V=%d, D=%d) in %.1f ms",
                        Int8BilinearLexicalEdgeScorer.ASSET_PATH,
                        scorer.vocabSize,
                        scorer.dim,
                        ms,
                    )
                }
            }.getOrElse { err ->
                Timber.w(err, "LexicalEdgeScorer: unavailable, falling back to NO_OP")
                LexicalEdgeScorer.NO_OP
            }
            cached = loaded
            loaded
        }
    }

    fun getOrNoOp(): LexicalEdgeScorer = cached ?: LexicalEdgeScorer.NO_OP
}
