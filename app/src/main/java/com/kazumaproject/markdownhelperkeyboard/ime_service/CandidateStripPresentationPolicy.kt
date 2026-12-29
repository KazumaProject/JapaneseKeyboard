package com.kazumaproject.markdownhelperkeyboard.ime_service

data class CandidateStripPresentationState(
    val candidateTabVisible: Boolean,
    val candidatesShown: Boolean,
    val resetCandidateTabSelection: Boolean,
    val shortcutToolbarVisible: Boolean,
    val shortcutToolbarIntegratedInSuggestion: Boolean,
    val inputStringEmpty: Boolean,
    val tailEmpty: Boolean,
    val clipboardPreviewShown: Boolean,
    val selectionActionsShown: Boolean,
    val suggestionsEmpty: Boolean,
    val customLayoutPickerShown: Boolean,
    val symbolKeyboardShown: Boolean = false,
    val shortcutToolbarHiddenForCandidates: Boolean = false
)

data class CandidateStripPresentation(
    val showCandidateTab: Boolean,
    val resetCandidateTabSelection: Boolean,
    val showIndependentShortcutToolbar: Boolean,
    val reserveIndependentShortcutToolbarSpace: Boolean,
    val showIntegratedShortcutItems: Boolean,
    val showIntegratedShortcutEntry: Boolean
)

internal fun resolveDockedCandidateChromeHeightPx(
    presentation: CandidateStripPresentation,
    candidateTabHeightPx: Int,
    shortcutToolbarHeightPx: Int
): Int = maxOf(
    resolveCandidateTabOffsetPx(presentation, candidateTabHeightPx),
    if (presentation.showIndependentShortcutToolbar) {
        shortcutToolbarHeightPx.coerceAtLeast(0)
    } else {
        0
    }
)

/** Reserve drawing space independently from the visible keyboard and touchable region. */
internal fun resolveDockedCandidateContainerHeightPx(
    keyboardBodyHeightPx: Int,
    emptyCandidateHeightPx: Int,
    activeCandidateHeightPx: Int,
    candidateTabHeightPx: Int,
    shortcutToolbarHeightPx: Int,
    bottomInsetPx: Int,
    normalZeroQueryEnabled: Boolean = false,
): Int = keyboardBodyHeightPx + bottomInsetPx + maxOf(
    emptyCandidateHeightPx + shortcutToolbarHeightPx,
    activeCandidateHeightPx + candidateTabHeightPx,
    // Next words can occupy the active strip while the independent toolbar is visible.
    if (normalZeroQueryEnabled) activeCandidateHeightPx + shortcutToolbarHeightPx else 0,
)

/** Stable insets prevent candidate visibility changes from resizing or panning the editor. */
internal fun resolveDockedCandidateInsetsTopPx(
    stabilizeHeight: Boolean,
    reservedTopPx: Int,
    visibleTopPx: Int
): Int = if (stabilizeHeight) reservedTopPx else visibleTopPx

internal fun resolveCandidateTabOffsetPx(
    presentation: CandidateStripPresentation,
    candidateTabHeightPx: Int
): Int = if (presentation.showCandidateTab) candidateTabHeightPx.coerceAtLeast(0) else 0

internal fun resolveCandidateStripHeightDp(
    candidatesShown: Boolean,
    candidateHeightDp: Int,
    emptyHeightDp: Int
): Int = if (candidatesShown) candidateHeightDp else emptyHeightDp

internal fun isCandidateStripActive(
    candidatesShown: Boolean,
    inputStringEmpty: Boolean,
    suggestionsSuppressed: Boolean = false
): Boolean = candidatesShown && !inputStringEmpty && !suggestionsSuppressed

/**
 * Whether the voice bar currently suppresses the candidate strip because no voice candidates
 * are active. Fullscreen candidate expansion (`suggestionViewStatus == false`) does not hide
 * the top candidate strip because row 1 remains anchored in `suggestionRecyclerView`.
 */
internal fun shouldHideCandidateStripForVoiceBar(
    voiceBarActive: Boolean,
    hasActiveVoiceBarCandidates: Boolean,
): Boolean = voiceBarActive && !hasActiveVoiceBarCandidates

/**
 * Whether `suggestionRecyclerView` should be visible.
 * Note that `suggestionViewStatus == false` represents fullscreen candidate expansion
 * (`candidatesRowView` expanded over the keyboard) and must NOT hide `suggestionRecyclerView`.
 */
internal fun shouldShowSuggestionRecyclerView(
    symbolKeyboardShown: Boolean,
    voiceBarActive: Boolean,
    hasActiveVoiceBarCandidates: Boolean,
): Boolean = !symbolKeyboardShown &&
    !shouldHideCandidateStripForVoiceBar(
        voiceBarActive = voiceBarActive,
        hasActiveVoiceBarCandidates = hasActiveVoiceBarCandidates,
    )

object CandidateStripPresentationPolicy {

    fun resolve(state: CandidateStripPresentationState): CandidateStripPresentation {
        val shortcutPresentation = ShortcutToolbarPresentationPolicy.resolve(
            ShortcutToolbarPresentationState(
                shortcutToolbarVisible = state.shortcutToolbarVisible,
                integratedInSuggestion = state.shortcutToolbarIntegratedInSuggestion,
                inputStringEmpty = state.inputStringEmpty,
                tailEmpty = state.tailEmpty,
                clipboardPreviewShown = state.clipboardPreviewShown,
                selectionActionsShown = state.selectionActionsShown,
                suggestionsEmpty = state.suggestionsEmpty,
                customLayoutPickerShown = state.customLayoutPickerShown,
                symbolKeyboardShown = state.symbolKeyboardShown
            )
        )
        val candidateStripActive = isCandidateStripActive(
            candidatesShown = state.candidatesShown,
            inputStringEmpty = state.inputStringEmpty
        )
        val hideShortcutForCandidates =
            state.shortcutToolbarHiddenForCandidates &&
                candidateStripActive &&
                !state.symbolKeyboardShown
        return CandidateStripPresentation(
            showCandidateTab = state.candidateTabVisible && candidateStripActive,
            resetCandidateTabSelection = state.resetCandidateTabSelection,
            showIndependentShortcutToolbar =
                shortcutPresentation.showIndependentToolbar && !hideShortcutForCandidates,
            reserveIndependentShortcutToolbarSpace =
                shortcutPresentation.showIndependentToolbar && hideShortcutForCandidates,
            showIntegratedShortcutItems =
                shortcutPresentation.showIntegratedShortcutItems &&
                    !hideShortcutForCandidates,
            showIntegratedShortcutEntry =
                shortcutPresentation.showIntegratedShortcutEntry &&
                    !hideShortcutForCandidates
        )
    }
}

/** Keep the docked keys below the strip even when the IME window is shorter than requested. */
internal fun fitDockedKeyboardBodyPx(
    requestedPx: Int,
    windowHeightPx: Int,
    bottomPx: Int,
    visibleChromePx: Int,
    reservedChromePx: Int,
): Int {
    val available = windowHeightPx - bottomPx - maxOf(visibleChromePx, reservedChromePx)
    return requestedPx.coerceAtMost(available.coerceAtLeast(1))
}
