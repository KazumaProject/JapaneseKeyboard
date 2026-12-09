package com.kazumaproject.markdownhelperkeyboard.converter.graph

/**
 * Penalty scale in centi-units where [TypoCandidate.PENALTY_SCALE] (= 100) equals
 * `1.0x typoCorrectionOffsetScore`.
 */
enum class TypoCategory(val penalty: Int) {
    Exact(0),
    Omission(60),                    // 濁点・半濁点・小文字省略（か→が、は→ば/ぱ、つ→っ 等）
    TapKeyInFlick(100),              // 同一キー内で方向ミス（か⇄き⇄く⇄け⇄こ、や⇄ゆ⇄よ 等）
    DistanceNear(140),               // 近距離隣接キー誤タップ（同方向、マンハッタン距離1）
    TapKeyInFlickWithOmission(160),  // 同一キー方向ミス＋濁点/半濁点/小文字省略（ひ→ぶ 等）
    DistanceMiddle(220),             // 中距離キー誤タップ（同方向）
    DistanceFar(700),                // 遠距離キー誤タップ（同方向）
}

data class TypoCandidate(
    val ch: Char,
    val category: TypoCategory,
) {
    val penalty: Int get() = category.penalty

    companion object {
        const val PENALTY_SCALE: Int = 100
    }
}
