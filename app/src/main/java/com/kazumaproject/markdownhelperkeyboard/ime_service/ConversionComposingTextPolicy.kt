package com.kazumaproject.markdownhelperkeyboard.ime_service

/**
 * Decides whether cycling candidates on Convert / Previous Candidate should keep the
 * editor's composing text unchanged until confirmation (iPhone-style conversion).
 *
 * Existing conversion features always take priority over this setting:
 * - Live conversion (`isLiveConversionEnabled`)
 * - Bunsetsu separation / bunsetsu cursor-move session (`isBunsetsuSeparationEnabled`, `isBunsetsuSessionActive`)
 * - Physical keyboard input / floating candidate path (`isPhysicalKeyboardActive`, `fromPhysicalKeyboard`)
 */
internal object ConversionComposingTextPolicy {

    fun shouldPreserveComposingText(
        keepComposingTextOnConversion: Boolean,
        isLiveConversionEnabled: Boolean,
        isBunsetsuSeparationEnabled: Boolean,
        isBunsetsuSessionActive: Boolean,
        isPhysicalKeyboardActive: Boolean,
        fromPhysicalKeyboard: Boolean = false,
    ): Boolean {
        if (!keepComposingTextOnConversion) return false
        if (isLiveConversionEnabled) return false
        if (isBunsetsuSeparationEnabled || isBunsetsuSessionActive) return false
        if (isPhysicalKeyboardActive || fromPhysicalKeyboard) return false
        return true
    }
}
