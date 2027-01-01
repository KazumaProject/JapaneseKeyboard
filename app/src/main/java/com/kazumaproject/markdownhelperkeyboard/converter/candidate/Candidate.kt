package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.converter.utility.FormulaCandidatePresentation
import com.kazumaproject.markdownhelperkeyboard.converter.date.DateCandidateFormat

/**
 * [type] is a legacy behavior/source ID; see CandidateTypes.kt. Character forms are derived
 * from the displayed text, independently of this ID and of [dictionaryOrigins].
 **/
data class Candidate(
    val string: String,
    val type: Byte,
    val length: UByte,
    val score: Int,
    val yomi: String? = null,
    val leftId: Short? = null,
    val rightId: Short? = null,
    /** Stable source identity for action candidates whose display string must never be committed. */
    val sourceId: Long? = null,
    /** Text sent to InputConnection. Defaults to the legacy candidate string. */
    val commitText: String = string,
    /** Optional non-text presentation, currently used by formula candidates. */
    val presentation: FormulaCandidatePresentation? = null,
    /** Exact conversion path for matching the converted text to its reading. */
    val conversionSegments: List<CandidateConversionSegment> = emptyList(),
    /** Date format identity for daily date candidates that can be reordered or disabled. */
    val dateFormat: DateCandidateFormat? = null,
    /** Whole-input standalone unigram match with the original literal input. Never changes score. */
    val standaloneUnigramMatched: Boolean = false,
    val dictionaryCategories: Set<DictionaryCategory> = emptySet(),
    val dictionaryOrigins: Set<CandidateDictionaryOrigin> = dictionaryOriginsForType(type),
    val correctionMask: Int = 0,
    /** True when the path ends with an incomplete/unnatural tail signal (high EOS cost, unknown, or tail typo). */
    val tailIncompleteSignal: Boolean = false,
    /** True when backed by a learned entry whose score was manually fixed by the user. */
    val isManualLearnedScore: Boolean = false,
    /**
     * Exact reading length when input may exceed [UByte.MAX_VALUE] (255 chars).
     * Defaults to `-1` for legacy callers so existing `UByte` constructors stay binary-compatible.
     */
    val fullLength: Int = -1,
    /** True when any real node along the conversion path carries `PosClassFlags.PROPER_NOUN_PERSON`. */
    val hasProperNounPerson: Boolean = false,
    /** Initial connection cost removed during path search. Retained across copies for typo verification. */
    val initialParticleDiscount: Int = 0,
    /** One-based dictionary rank before a verified correction moved this entry. Zero when not promoted. */
    val rankBeforeCorrection: Int = 0,
    /** UTF-16 surface positions in a lexical unit or bound affix, for the 64-position flick model. */
    val lexicalKanaDeletionMask: Long = 0L,
) {
    /**
     * Exact reading length without 8-bit `UByte` wraparound on 256+ char inputs.
     * Falls back to [yomi] length when `yomi.length > 255` and wraps to [length].
     */
    val effectiveLength: Int
        get() = when {
            fullLength >= 0 -> fullLength
            yomi != null && yomi.length > UByte.MAX_VALUE.toInt() && yomi.length.toUByte() == length -> yomi.length
            else -> length.toInt()
        }
}
