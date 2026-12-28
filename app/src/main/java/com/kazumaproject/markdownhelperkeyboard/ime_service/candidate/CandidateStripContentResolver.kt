package com.kazumaproject.markdownhelperkeyboard.ime_service.candidate

import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType

object CandidateStripContentResolver {

    fun resolve(
        state: CandidateStripInputState,
        awaitingCandidates: Boolean = false,
        allowAwaitingWithTail: Boolean = false,
    ): CandidateStripContent {
        if (awaitingCandidates && state.candidatesShown && !state.inputStringEmpty &&
            (state.tailEmpty || allowAwaitingWithTail) && !state.symbolKeyboardShown && !state.selectionActionsShown &&
            !state.editorTextSelected
        ) {
            return CandidateStripContent.AwaitingCandidates(
                shortcutItems = if (state.shortcutToolbarVisible && state.shortcutToolbarIntegratedInSuggestion) {
                    // Both actions require an empty preedit, even while the editor write is deferred.
                    state.shortcutItems.filterNot {
                        it == ShortcutType.SELECT_ALL || it == ShortcutType.INPUT_BEHAVIOR_TOGGLE
                    }
                } else emptyList(),
                inlineSuggestionToggle = state.inlineSuggestionToggle,
            )
        }
        if (shouldShowExpandedShortcutEntry(state)) {
            return CandidateStripContent.ExpandedShortcutEntry(
                shortcutItems = state.shortcutItems,
                inlineSuggestionToggle = state.inlineSuggestionToggle,
            )
        }
        if (state.candidates.isNotEmpty()) {
            if (state.selectionActionsShown) {
                return CandidateStripContent.SelectionActions(
                    actions = state.candidates,
                    showShortcutEntry = shouldShowShortcutEntryWithSelectionActions(state),
                    inlineSuggestionToggle = state.inlineSuggestionToggle,
                )
            }
            return CandidateStripContent.Candidates(
                candidates = state.candidates,
                inlineSuggestionToggle = state.inlineSuggestionToggle,
            )
        }
        if (shouldShowZeroQuerySuggestions(state)) {
            return CandidateStripContent.ZeroQuerySuggestions(
                candidates = state.zeroQueryCandidates,
                inlineSuggestionToggle = state.inlineSuggestionToggle,
                useNormalCandidateStyle = state.zeroQueryDisplayAsNormalCandidate,
                showToggle = canToggleZeroQuery(state),
            )
        }
        if (state.customLayoutPickerShown) {
            return CandidateStripContent.CustomLayoutPicker(
                layouts = state.customLayouts,
                inlineSuggestionToggle = state.inlineSuggestionToggle,
            )
        }
        val showZeroQueryToggle = !state.zeroQueryVisible &&
            canShowZeroQuerySurface(state) && canToggleZeroQuery(state)
        // An explicit switch to shortcuts should open the toolbar even with a pending clip.
        val showZeroQueryShortcuts = showZeroQueryToggle && state.zeroQueryDisplayAsNormalCandidate
        val clipboardPreview = if (showZeroQueryShortcuts) null else resolveClipboardPreviewOrNull(state)
        val quickActions = resolveQuickActions(state)
        val showShortcutEntry = shouldShowShortcutEntryForEmptyState(
            state = state,
            clipboardPreview = clipboardPreview
        )
        val showIntegratedShortcuts = shouldShowIntegratedShortcutItems(
            state = state,
            clipboardPreview = clipboardPreview
        )
        if (
            clipboardPreview != null ||
            quickActions.hasAnyAction ||
            showShortcutEntry ||
            showIntegratedShortcuts ||
            showZeroQueryToggle ||
            state.inlineSuggestionToggle != null
        ) {
            return CandidateStripContent.EmptyState(
                showShortcutEntry = showShortcutEntry,
                quickActions = quickActions,
                clipboardPreview = clipboardPreview,
                shortcutItems = state.shortcutItems,
                showIntegratedShortcuts = showIntegratedShortcuts,
                showZeroQueryToggle = showZeroQueryToggle,
                useNormalZeroQueryToggleIcon = showZeroQueryShortcuts,
                inlineSuggestionToggle = state.inlineSuggestionToggle,
            )
        }
        return CandidateStripContent.Empty
    }

    private fun shouldShowExpandedShortcutEntry(state: CandidateStripInputState): Boolean {
        if (!state.integratedShortcutEntryExpanded) return false
        if (!canShowShortcutEntry(state)) return false
        return hasSwitchableShortcutEntryContent(state)
    }

    private fun shouldShowShortcutEntryWithSelectionActions(
        state: CandidateStripInputState
    ): Boolean = canShowShortcutEntry(state)

    private fun canShowShortcutEntry(state: CandidateStripInputState): Boolean {
        if (!state.shortcutToolbarVisible) return false
        if (!state.shortcutToolbarIntegratedInSuggestion) return false
        if (state.symbolKeyboardShown) return false
        if (!state.inputStringEmpty) return false
        if (!state.tailEmpty) return false
        if (state.customLayoutPickerShown) return false
        return state.shortcutItems.isNotEmpty()
    }

    private fun hasSwitchableShortcutEntryContent(
        state: CandidateStripInputState
    ): Boolean {
        val hasSelectionActions =
            state.candidates.isNotEmpty() && state.selectionActionsShown
        return hasSelectionActions || resolveClipboardPreviewOrNull(state) != null
    }

    private fun shouldShowZeroQuerySuggestions(state: CandidateStripInputState): Boolean {
        // A retained list must not be stranded if the toolbar is disabled or becomes empty.
        return canShowZeroQuerySurface(state) && (state.zeroQueryVisible || !canSwitchToShortcuts(state))
    }

    private fun canSwitchToShortcuts(state: CandidateStripInputState): Boolean =
        state.zeroQueryToggleEnabled && canShowShortcutEntry(state)

    private fun canToggleZeroQuery(state: CandidateStripInputState): Boolean =
        state.includeZeroQueryToggle && canSwitchToShortcuts(state)

    private fun canShowZeroQuerySurface(state: CandidateStripInputState): Boolean {
        if (!state.includeZeroQuery) return false
        if (state.zeroQueryCandidates.isEmpty()) return false
        if (!state.inputStringEmpty) return false
        if (!state.tailEmpty) return false
        if (state.candidatesShown) return false
        if (state.symbolKeyboardShown) return false
        if (state.customLayoutPickerShown) return false
        if (state.selectionActionsShown) return false
        if (state.editorTextSelected) return false
        return true
    }

    private fun resolveClipboardPreviewOrNull(
        state: CandidateStripInputState
    ): ClipboardPreviewState? {
        if (!state.clipboardPreviewEnabled) return null
        if (!state.inputStringEmpty) return null
        if (!state.tailEmpty) return null
        if (state.candidatesShown) return null
        if (state.symbolKeyboardShown) return null
        if (state.customLayoutPickerShown) return null
        if (state.selectionActionsShown) return null
        if (state.editorTextSelected) return null
        val hasContent = state.clipboardBitmap != null || state.clipboardText.isNotBlank()
        if (!hasContent) return null
        if (state.clipboardPreviewTapToDelete && state.clipboardTextIsLastPasted) return null
        return ClipboardPreviewState(
            text = state.clipboardText,
            bitmap = state.clipboardBitmap,
            descriptionShown = state.clipboardPreviewDescriptionShown,
            tapToDelete = state.clipboardPreviewTapToDelete
        )
    }

    private fun resolveQuickActions(state: CandidateStripInputState): QuickActionsState {
        val canShowQuickActions =
            !state.symbolKeyboardShown &&
                state.inputStringEmpty &&
                state.tailEmpty &&
                !state.candidatesShown &&
                !state.customLayoutPickerShown &&
                !state.selectionActionsShown
        return QuickActionsState(
            incognitoVisible = canShowQuickActions && state.incognitoVisible,
            undoEnabled = canShowQuickActions && state.undoEnabled,
            redoEnabled = canShowQuickActions && state.redoEnabled,
            reconvertEnabled = canShowQuickActions && state.reconvertEnabled,
            undoText = state.undoText,
            redoText = state.redoText,
        )
    }

    private fun shouldShowShortcutEntryForEmptyState(
        state: CandidateStripInputState,
        clipboardPreview: ClipboardPreviewState?
    ): Boolean {
        return state.shortcutToolbarVisible &&
            state.shortcutToolbarIntegratedInSuggestion &&
            state.shortcutItems.isNotEmpty() &&
            clipboardPreview != null
    }

    private fun shouldShowIntegratedShortcutItems(
        state: CandidateStripInputState,
        clipboardPreview: ClipboardPreviewState?
    ): Boolean {
        if (!state.shortcutToolbarVisible) return false
        if (!state.shortcutToolbarIntegratedInSuggestion) return false
        if (state.shortcutItems.isEmpty()) return false
        if (state.symbolKeyboardShown) return false
        if (clipboardPreview != null) return false
        if (!state.inputStringEmpty) return false
        if (!state.tailEmpty) return false
        if (state.candidatesShown) return false
        if (state.customLayoutPickerShown) return false
        if (state.selectionActionsShown) return false
        return true
    }
}
