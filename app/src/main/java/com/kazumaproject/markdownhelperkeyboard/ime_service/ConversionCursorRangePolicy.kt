package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.ime_service.state.PreeditSnapshot

internal enum class ConversionCursorResizeDirection {
    SHRINK_LEFT,
    EXTEND_RIGHT,
}

/**
 * Decides whether pressing cursor keys (◀ / ▶) during conversion mode (`isHenkan == true`)
 * should resize the active composing conversion range (Gboard-style) instead of cycling
 * candidates.
 *
 * Existing dedicated navigation modes take priority over this setting:
 * - Bunsetsu cursor-move session (`isBunsetsuSessionActive`) keeps segment focus movement.
 * - Physical keyboard floating-candidate navigation (`fromPhysicalKeyboard && isPhysicalFloatingCandidateActive`)
 *   keeps PC-style candidate navigation.
 */
internal object ConversionCursorRangePolicy {

    fun shouldResizeRangeOnCursorKey(
        cursorResizeRangeEnabled: Boolean,
        isHenkan: Boolean,
        isBunsetsuSessionActive: Boolean,
        fromPhysicalKeyboard: Boolean = false,
        isPhysicalFloatingCandidateActive: Boolean = false,
    ): Boolean {
        if (!cursorResizeRangeEnabled) return false
        if (!isHenkan) return false
        if (isBunsetsuSessionActive) return false
        if (fromPhysicalKeyboard && isPhysicalFloatingCandidateActive) return false
        return true
    }

    /**
     * Resolves a single 1-character (UTF-16 surrogate-pair safe) range resize step while keeping
     * the full reading intact across `(input, tail)`.
     *
     * - If a partial candidate (`highlightedPartialLength`) is currently highlighted over a prefix
     *   of [input], the visual highlight boundary is used as the starting split so shrinking/extending
     *   matches what the user sees on screen.
     * - [ConversionCursorResizeDirection.SHRINK_LEFT] clamps at a minimum of 1 character in
     *   conversion mode (matching Gboard), returning `null` when already at the 1-character bound.
     * - [ConversionCursorResizeDirection.EXTEND_RIGHT] clamps when [tail] is empty, returning `null`.
     */
    fun resolveResizeStep(
        input: String,
        tail: String,
        direction: ConversionCursorResizeDirection,
        highlightedPartialLength: Int? = null,
    ): PreeditSnapshot? {
        if (input.isEmpty()) return null

        val base = if (
            highlightedPartialLength != null &&
            highlightedPartialLength in 1 until input.length &&
            !isInsideSurrogatePair(input, highlightedPartialLength)
        ) {
            PreeditSnapshot(
                input = input.substring(0, highlightedPartialLength),
                tail = input.substring(highlightedPartialLength) + tail,
            )
        } else {
            PreeditSnapshot(input = input, tail = tail)
        }

        return when (direction) {
            ConversionCursorResizeDirection.SHRINK_LEFT -> {
                val shrunk = base.shrinkLeft()
                if (shrunk.input.isEmpty() || shrunk == base) null else shrunk
            }

            ConversionCursorResizeDirection.EXTEND_RIGHT -> {
                val extended = base.extendRight()
                if (extended == base) null else extended
            }
        }
    }

    private fun isInsideSurrogatePair(text: String, position: Int): Boolean {
        if (position <= 0 || position >= text.length) return false
        return Character.isLowSurrogate(text[position]) && Character.isHighSurrogate(text[position - 1])
    }
}
