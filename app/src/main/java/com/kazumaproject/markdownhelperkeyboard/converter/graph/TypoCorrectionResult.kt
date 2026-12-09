package com.kazumaproject.markdownhelperkeyboard.converter.graph

data class TypoCorrectionResult(
    val yomi: String,
    val penaltyUsed: Int,
    /** LOUDS bit position reached by this result. Avoids traversing [yomi] a second time. */
    val nodeIndex: Int = -1,
    /** Number of dakuten / handakuten / small-kana omissions along this match. */
    val omissionCount: Int = 0,
    /** Cumulative flick-direction / adjacent-key slip penalty (100 = 1 standard flick slip). */
    val slipPenalty: Int = penaltyUsed,
)
