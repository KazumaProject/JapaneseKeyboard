package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LexicalEdgeScorer

/**
 * Lite / F-Droid Edition stub for [LexicalEdgeScorerProvider]:
 * always returns [LexicalEdgeScorer.NO_OP] (0 B assets, 0 RAM, 0 CPU).
 */
object LexicalEdgeScorerProvider {

    const val isSupported: Boolean = false

    fun get(context: Context): LexicalEdgeScorer = LexicalEdgeScorer.NO_OP

    fun getOrNoOp(): LexicalEdgeScorer = LexicalEdgeScorer.NO_OP
}
