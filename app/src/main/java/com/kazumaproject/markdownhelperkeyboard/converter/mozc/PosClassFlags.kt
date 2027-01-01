package com.kazumaproject.markdownhelperkeyboard.converter.mozc

/**
 * 64-bit POS / conjugation class bit flags derived deterministically from `id.def`.
 *
 * Bit layout MUST stay identical to `generatePosClassTable` in `app/build.gradle`
 * and `converter_native::pos_flags` in `app/src/main/cpp/pos_class_table.h`.
 */
object PosClassFlags {
    const val NONE: Long = 0L

    const val PARTICLE: Long = 1L shl 0
    const val AUXILIARY_VERB: Long = 1L shl 1
    const val FUNC: Long = 1L shl 2
    const val CONTENT_NOUN: Long = 1L shl 3
    const val PROPER_NOUN_PERSON: Long = 1L shl 4
    const val PROPER_NOUN_OTHER: Long = 1L shl 5
    const val NOUN_SUFFIX: Long = 1L shl 6
    const val NOUN_SUFFIX_GENERAL: Long = 1L shl 7
    const val COUNTER_SUFFIX: Long = 1L shl 8
    const val REGION_SUFFIX: Long = 1L shl 9
    const val PERSON_SUFFIX: Long = 1L shl 10
    const val NON_INDEPENDENT: Long = 1L shl 11
    const val NUMBER: Long = 1L shl 12
    const val NUMBER_ARABIC: Long = 1L shl 13
    const val VERB: Long = 1L shl 14
    const val VERB_INDEPENDENT: Long = 1L shl 15
    const val VERB_SUFFIX: Long = 1L shl 16
    const val ADJECTIVE: Long = 1L shl 17
    const val ADJECTIVE_SUFFIX: Long = 1L shl 18
    const val PREFIX: Long = 1L shl 19
    const val NOUN_PREFIX: Long = 1L shl 20
    const val VERB_PREFIX: Long = 1L shl 21
    const val SYMBOL_GENERAL_OR_PUNCT: Long = 1L shl 22
    const val FILLER: Long = 1L shl 23
    const val CONJUNCTION: Long = 1L shl 24
    const val CONJ_TA_CONN: Long = 1L shl 25
    const val CONJ_U_CONN: Long = 1L shl 26
    const val CONJ_GARU_CONN: Long = 1L shl 27
    const val CONJ_IMPERATIVE: Long = 1L shl 28
    const val CONJ_RENYO: Long = 1L shl 29
    const val CONJ_RENYO_TE: Long = 1L shl 30
    const val CONJ_BASE: Long = 1L shl 31
    const val COPULA_DESU_DA: Long = 1L shl 32
    const val TA_AUX: Long = 1L shl 33
    const val CASE_PARTICLE: Long = 1L shl 34
    const val TE_PARTICLE: Long = 1L shl 35
    const val ALIEN_FUNC: Long = 1L shl 36
    const val TA_TE_FOLLOWABLE: Long = 1L shl 37
    const val ICHIDAN_RENYO: Long = 1L shl 38
    const val SUFFIX_RERU: Long = 1L shl 39
    const val KAGYO_TA_VERB: Long = 1L shl 40
    const val WAGYO_RENYO_VERB: Long = 1L shl 41
    const val TE_SUFFIX: Long = 1L shl 42
    const val BINDING_PARTICLE: Long = 1L shl 43
}
