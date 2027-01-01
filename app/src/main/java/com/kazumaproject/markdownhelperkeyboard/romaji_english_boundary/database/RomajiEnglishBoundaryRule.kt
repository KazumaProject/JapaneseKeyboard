package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.BoundaryDynamicRule
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.BoundaryRuleScope
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.BoundaryRuleStrength
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.BoundarySpanLang

/**
 * User-defined rule forcing or biasing an ASCII word toward English ([EN]) or Romaji ([RO])
 * during modeless Romaji/English boundary segmentation.
 */
@Entity(
    tableName = "romaji_english_boundary_rule",
    indices = [Index(value = ["word"], unique = true)],
)
data class RomajiEnglishBoundaryRule(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val word: String,
    @ColumnInfo(name = "targetLang")
    val targetLang: String = TARGET_EN,
    val strength: String = STRENGTH_HARD,
    val scope: String = SCOPE_SEGMENT_BOUNDARY,
    @ColumnInfo(name = "softDelta")
    val softDelta: Float = 0f,
    @ColumnInfo(name = "canonicalDisplay")
    val canonicalDisplay: String = "",
    @ColumnInfo(name = "updatedAtMs")
    val updatedAtMs: Long = 0L,
) {
    fun toNativeRule(): BoundaryDynamicRule = BoundaryDynamicRule(
        key = word,
        targetLang = if (targetLang.equals(TARGET_RO, ignoreCase = true)) {
            BoundarySpanLang.RO
        } else {
            BoundarySpanLang.EN
        },
        strength = BoundaryRuleStrength.fromNameOrDefault(strength),
        scope = BoundaryRuleScope.fromNameOrDefault(scope),
        softDelta = softDelta.coerceIn(-6f, 6f),
        updatedAtMs = updatedAtMs,
        canonicalDisplay = canonicalDisplay,
    )

    companion object {
        const val TARGET_EN = "EN"
        const val TARGET_RO = "RO"
        const val STRENGTH_HARD = "HARD"
        const val STRENGTH_SOFT = "SOFT"
        const val SCOPE_EXACT_ONLY = "EXACT_ONLY"
        const val SCOPE_SEGMENT_BOUNDARY = "SEGMENT_BOUNDARY"
        const val SCOPE_ANY_SUBSTRING = "ANY_SUBSTRING"
    }
}
