package com.kazumaproject.core.data.floating_candidate

data class CandidateItem(
    val word: String,
    val length: UByte,
    val candidateType: Byte = 0,
    val sourceId: Long? = null,
    /** Normalized bare TeX used by the app-side Canvas renderer, when this is a formula item. */
    val formulaSource: String? = null,
    /** Commit/display fallback kept so a renderer failure never loses the candidate text. */
    val formulaFallbackText: String? = null,
    /** Localized supplementary labels without character type labels. */
    val label: String = "",
    /** Alternate label with character type labels; allows rebinding existing rows. */
    val characterLabel: String = label,
    /**
     * Exact reading length when input may exceed [UByte.MAX_VALUE] (255 chars).
     * Defaults to `-1` for legacy callers so existing constructors stay binary-compatible.
     */
    val fullLength: Int = -1,
) {
    /** Exact reading length without 8-bit `UByte` wraparound on 256+ char inputs. */
    val effectiveLength: Int
        get() = if (fullLength >= 0) fullLength else length.toInt()
}
