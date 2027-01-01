package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary

import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.database.RomajiEnglishBoundaryRule
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.database.RomajiEnglishBoundaryRuleDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RomajiEnglishBoundaryRuleRepository @Inject constructor(
    private val dao: RomajiEnglishBoundaryRuleDao,
) {
    fun getAllFlow(): Flow<List<RomajiEnglishBoundaryRule>> = dao.getAllFlow()

    fun getAllNativeRulesFlow(): Flow<List<BoundaryDynamicRule>> =
        dao.getAllFlow().map { list -> list.map(RomajiEnglishBoundaryRule::toNativeRule) }

    suspend fun getAll(): List<RomajiEnglishBoundaryRule> = dao.getAll()

    suspend fun upsertRule(
        word: String,
        targetLang: String,
        strength: String = RomajiEnglishBoundaryRule.STRENGTH_HARD,
        scope: String = RomajiEnglishBoundaryRule.SCOPE_SEGMENT_BOUNDARY,
        softDelta: Float = 0f,
        canonicalDisplay: String = "",
        existingId: Long = 0L,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val normalized = normalizeWordKey(word) ?: return false
        val normalizedTarget = if (targetLang.equals(RomajiEnglishBoundaryRule.TARGET_RO, ignoreCase = true)) {
            RomajiEnglishBoundaryRule.TARGET_RO
        } else {
            RomajiEnglishBoundaryRule.TARGET_EN
        }
        val normalizedStrength = BoundaryRuleStrength.fromNameOrDefault(strength).name
        val normalizedScope = BoundaryRuleScope.fromNameOrDefault(scope).name
        val clampedDelta = if (normalizedStrength == RomajiEnglishBoundaryRule.STRENGTH_SOFT) {
            softDelta.coerceIn(-6f, 6f)
        } else {
            0f
        }
        val trimmedCanon = canonicalDisplay.trim().take(MAX_KEY_LEN)
        val rule = RomajiEnglishBoundaryRule(
            id = existingId,
            word = normalized,
            targetLang = normalizedTarget,
            strength = normalizedStrength,
            scope = normalizedScope,
            softDelta = clampedDelta,
            canonicalDisplay = trimmedCanon,
            updatedAtMs = nowMs,
        )
        // If word changed or already exists with a different row id, remove duplicate before insert.
        if (existingId == 0L) {
            dao.deleteByWord(normalized)
        }
        dao.upsert(rule)
        return true
    }

    suspend fun deleteById(id: Long) {
        dao.deleteById(id)
    }

    suspend fun deleteByWord(word: String) {
        val normalized = normalizeWordKey(word) ?: return
        dao.deleteByWord(normalized)
    }

    companion object {
        const val MAX_KEY_LEN = 48

        fun normalizeWordKey(raw: String): String? {
            val trimmed = raw.trim().lowercase(Locale.ROOT)
            if (trimmed.isEmpty() || trimmed.length > MAX_KEY_LEN) return null
            if (!trimmed.all { it in 'a'..'z' || it in '0'..'9' || it == '\'' || it == '-' || it == '_' }) {
                return null
            }
            return trimmed
        }
    }
}
