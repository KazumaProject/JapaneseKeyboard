package com.kazumaproject.markdownhelperkeyboard.learning

import com.kazumaproject.data.emoji.EmojiCategory
import com.kazumaproject.data.emoticon.EmoticonCategory
import com.kazumaproject.domain.categorizeEmoji
import com.kazumaproject.domain.toEmoticonCategory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_EMOJI
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_EMOTICON
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_FULL_WIDTH_SYMBOL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_HALF_WIDTH_SYMBOL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_SYMBOL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isNumber
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isPunctuationOrSymbol
import com.kazumaproject.markdownhelperkeyboard.learning.session.ConversionLearningSession

enum class LearningMode { OFF, STANDALONE, CONTEXT }

enum class SpecialCandidateKind(key: String) {
    SYMBOL("symbol"),
    EMOJI("emoji"),
    EMOTICON("emoticon");

    val enabledKey = "learn_dictionary_${key}_preference"
    val standaloneKey = "learn_dictionary_${key}_standalone_preference"

    companion object {
        fun fromType(type: Byte?): SpecialCandidateKind? = when (type) {
            CANDIDATE_TYPE_SYMBOL, CANDIDATE_TYPE_FULL_WIDTH_SYMBOL, CANDIDATE_TYPE_HALF_WIDTH_SYMBOL -> SYMBOL
            CANDIDATE_TYPE_EMOJI -> EMOJI
            CANDIDATE_TYPE_EMOTICON -> EMOTICON
            else -> null
        }
    }
}

/** Never bind a completion to a typed prefix, or to a stale candidate's unrelated reading. */
internal fun Candidate.learningReading(input: String): String? {
    if (input.isBlank()) return null
    if (effectiveLength == input.length) return input
    return yomi?.takeIf {
        it.length == effectiveLength && it.length <= ConversionLearningSession.MAX_PHRASE_READING_LENGTH &&
            it.startsWith(input)
    }
}

data class LearningEligibilityPolicy(
    val allowMixed: Boolean = true,
    val modes: Map<SpecialCandidateKind, LearningMode> = emptyMap(),
) {
    private fun modeFor(kind: SpecialCandidateKind) = modes[kind] ?: LearningMode.OFF

    fun mode(input: String, output: String, type: Byte? = null): LearningMode {
        if (input.isBlank() || output.isBlank()) return LearningMode.OFF
        val source = SpecialCandidateKind.fromType(type)
        if (source != null) {
            if (source == SpecialCandidateKind.SYMBOL && output.codePoints().allMatch { it.isNumber() }) {
                return LearningMode.OFF
            }
            return modeFor(source)
        }

        // Learned candidates no longer carry the original dictionary type. Inspect code points,
        // not UTF-16 halves, and recognize complete emoji sequences before testing for digits.
        var hasLetter = false
        var hasSymbol = false
        var hasNumber = false
        var index = 0
        while (index < output.length) {
            val cp = output.codePointAt(index)
            when {
                Character.isLetter(cp) -> hasLetter = true
                cp.isNumber() -> hasNumber = true
                cp.isPunctuationOrSymbol() || cp == 0x20E3 || !Character.isDefined(cp) -> hasSymbol = true
            }
            index += Character.charCount(cp)
        }
        if (!hasSymbol) {
            return if (hasLetter && (!hasNumber || allowMixed)) LearningMode.CONTEXT else LearningMode.OFF
        }
        if (output.toEmoticonCategory() != EmoticonCategory.UNKNOWN) return modeFor(SpecialCandidateKind.EMOTICON)
        if (hasLetter) return if (allowMixed) LearningMode.CONTEXT else LearningMode.OFF
        if (output.isEmojiSequence()) return modeFor(SpecialCandidateKind.EMOJI)
        if (hasNumber || !output.codePoints().allMatch { it.isPunctuationOrSymbol() }) return LearningMode.OFF
        // A run of emoji must never become eligible just because symbol learning is on.
        if (output.codePointCount(0, output.length) > 1 && output.codePoints().anyMatch {
                String(Character.toChars(it)).isEmojiSequence()
            }
        ) return LearningMode.OFF
        return modeFor(SpecialCandidateKind.SYMBOL)
    }

    // The bundled dictionary also contains the four standalone hair components.
    private fun String.isEmojiSequence(): Boolean =
        categorizeEmoji(this) != EmojiCategory.UNKNOWN ||
            (length == 2 && codePointAt(0) in 0x1F9B0..0x1F9B3)

    companion object {
        fun isEligible(input: String, output: String, allowJapaneseWithSymbolsAndNumbers: Boolean): Boolean =
            LearningEligibilityPolicy(allowMixed = allowJapaneseWithSymbolsAndNumbers)
                .mode(input, output) != LearningMode.OFF
    }
}
