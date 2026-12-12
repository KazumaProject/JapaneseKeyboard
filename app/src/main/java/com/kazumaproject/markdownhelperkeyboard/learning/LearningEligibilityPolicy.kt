package com.kazumaproject.markdownhelperkeyboard.learning

import com.kazumaproject.data.emoji.EmojiCategory
import com.kazumaproject.data.emoticon.EmoticonCategory
import com.kazumaproject.domain.categorizeEmoji
import com.kazumaproject.domain.toEmoticonCategory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_EMOJI
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_EMOTICON
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_FULL_WIDTH_SYMBOL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_HALF_WIDTH_SYMBOL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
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
    if (effectiveLength == input.length) return input.takeIf { yomi == null || yomi == it }
    return yomi?.takeIf {
        it.length == effectiveLength && it.length <= ConversionLearningSession.MAX_PHRASE_READING_LENGTH &&
            it.startsWith(input)
    }
}

data class LearningEligibilityPolicy(
    val allowMixed: Boolean = true,
    val modes: Map<SpecialCandidateKind, LearningMode> = emptyMap(),
    val emoticons: Set<String> = emptySet(),
    val symbolReadings: Map<String, Set<String>> = emptyMap(),
) {
    private fun modeFor(kind: SpecialCandidateKind) = modes[kind] ?: LearningMode.OFF

    fun mode(input: String, output: String, type: Byte? = null): LearningMode {
        if (input.isBlank() || output.isBlank()) return LearningMode.OFF
        val learned = type == CANDIDATE_TYPE_LEARNED_DICTIONARY
        val source = if (learned && input in symbolReadings[output].orEmpty()) {
            SpecialCandidateKind.SYMBOL
        } else {
            SpecialCandidateKind.fromType(type)
        }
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
        var hasMark = false
        var index = 0
        while (index < output.length) {
            val cp = output.codePointAt(index)
            when {
                // U+2139 is both a Unicode letter and an emoji base.
                cp == 0x2139 -> hasSymbol = true
                Character.isLetter(cp) -> hasLetter = true
                Character.getType(cp) == Character.NON_SPACING_MARK.toInt() -> hasMark = true
                cp.isNumber() -> hasNumber = true
                cp.isPunctuationOrSymbol() || cp == 0x20E3 || !Character.isDefined(cp) -> hasSymbol = true
            }
            index += Character.charCount(cp)
        }
        if (hasSymbol || hasMark) {
            if (output.isEmoticon()) return modeFor(SpecialCandidateKind.EMOTICON)
            if (output.isEmojiSequence()) return modeFor(SpecialCandidateKind.EMOJI)
        }
        if (hasLetter) {
            if (!allowMixed && (hasNumber || hasSymbol)) return LearningMode.OFF
            // A previously learned phrase may be selected again as a single candidate after a
            // switch changes. Do not reinforce that phrase via the ordinary mixed-word rule.
            if (learned && containsRestrictedCandidate(input, output, hasSymbol || hasMark)) {
                return LearningMode.OFF
            }
            return LearningMode.CONTEXT
        }
        if (hasNumber || !output.codePoints().allMatch { it.isPunctuationOrSymbol() }) return LearningMode.OFF
        // A run of emoji must never become eligible just because symbol learning is on.
        if (output.codePointCount(0, output.length) > 1 && output.codePoints().anyMatch {
                String(Character.toChars(it)).isEmojiSequence()
            }
        ) return LearningMode.OFF
        return modeFor(SpecialCandidateKind.SYMBOL)
    }

    private fun String.isEmoticon() =
        this in emoticons || toEmoticonCategory() != EmoticonCategory.UNKNOWN

    private fun containsRestrictedCandidate(input: String, output: String, checkSequences: Boolean): Boolean {
        if (!checkSequences && symbolReadings.isEmpty()) return false
        // Match whole tokens first. A face can start/end in letters, and a keycap can start
        // with a digit. Checking the punctuation between the outer letters loses both.
        var start = 0
        while (start < output.length) {
            val cp = output.codePointAt(start)
            val next = start + Character.charCount(cp)
            val symbol = cp.isPunctuationOrSymbol() || cp == 0x2139 || !Character.isDefined(cp)
            var end = minOf(output.length, start + ConversionLearningSession.MAX_PHRASE_OUTPUT_LENGTH)
            while (end >= next) {
                val token = output.substring(start, end)
                val readings = symbolReadings[token]
                val symbolMatch = readings?.any { reading ->
                    token.length < output.length && reading.length < input.length && when {
                        start == 0 -> input.startsWith(reading)
                        end == output.length -> input.endsWith(reading)
                        // An unanchored letter in mixed text can match another token's reading,
                        // e.g. 日 (ぶしゅ) inside 今日🇦🇪 (きょうあらぶしゅちょうこくれんぽう).
                        else -> (!checkSequences || !Character.isLetter(cp)) && input.contains(reading)
                    }
                } == true
                val kind = when {
                    symbolMatch -> SpecialCandidateKind.SYMBOL
                    checkSequences && token.isEmoticon() -> SpecialCandidateKind.EMOTICON
                    (symbol || Character.isDigit(cp)) && token.isEmojiSequence() -> SpecialCandidateKind.EMOJI
                    // A known punctuation mark without its reading may be part of a word (C++).
                    end == next && symbol && readings == null -> SpecialCandidateKind.SYMBOL
                    else -> null
                }
                if (kind != null) {
                    if (!allowMixed || modeFor(kind) != LearningMode.CONTEXT) return true
                    break
                }
                end -= Character.charCount(output.codePointBefore(end))
            }
            start = maxOf(next, end)
        }
        return false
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
