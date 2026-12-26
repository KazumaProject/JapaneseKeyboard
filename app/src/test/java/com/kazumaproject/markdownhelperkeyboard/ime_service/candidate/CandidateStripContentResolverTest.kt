package com.kazumaproject.markdownhelperkeyboard.ime_service.candidate

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateStripContentResolverTest {

    @Test
    fun waitingForConversionHidesStaleCandidatesWithoutExposingIdleActions() {
        val state = baseState(
            candidates = listOf(candidate("前")),
            candidatesShown = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = true,
            shortcutItems = listOf(ShortcutType.SETTINGS),
            clipboardPreviewEnabled = true,
            clipboardText = "clip",
            undoEnabled = true,
            zeroQueryVisible = true,
            includeZeroQuery = true,
            zeroQueryCandidates = listOf(candidate("後続候補")),
        )

        val toggle = InlineSuggestionToggle("自動入力")
        assertEquals(
            CandidateStripContent.AwaitingCandidates(state.shortcutItems, toggle),
            CandidateStripContentResolver.resolve(state.copy(inlineSuggestionToggle = toggle), awaitingCandidates = true)
        )
        assertEquals(
            CandidateStripContent.Candidates(state.candidates),
            CandidateStripContentResolver.resolve(state)
        )
        for (hidden in listOf(
            state.copy(shortcutToolbarVisible = false),
            state.copy(shortcutToolbarIntegratedInSuggestion = false),
            state.copy(shortcutItems = emptyList()),
        )) {
            assertEquals(
                CandidateStripContent.AwaitingCandidates(),
                CandidateStripContentResolver.resolve(hidden, awaitingCandidates = true)
            )
        }
        for (excluded in listOf(
            state.copy(tailEmpty = false),
            state.copy(symbolKeyboardShown = true),
            state.copy(editorTextSelected = true),
            state.copy(selectionActionsShown = true),
            state.copy(inputStringEmpty = true, candidatesShown = false, candidates = emptyList()),
        )) {
            assertEquals(
                CandidateStripContentResolver.resolve(excluded),
                CandidateStripContentResolver.resolve(excluded, awaitingCandidates = true)
            )
        }
    }

    @Test
    fun waitingOmitsActionsThatRequireEmptyPreeditAndRestoresThemWhenIdle() {
        val state = baseState(
            candidatesShown = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = true,
            shortcutItems = listOf(
                ShortcutType.SELECT_ALL, ShortcutType.SETTINGS,
                ShortcutType.INPUT_BEHAVIOR_TOGGLE, ShortcutType.LIVE_CONVERSION_TOGGLE,
            ),
        )
        assertEquals(
            CandidateStripContent.AwaitingCandidates(
                listOf(ShortcutType.SETTINGS, ShortcutType.LIVE_CONVERSION_TOGGLE)
            ),
            CandidateStripContentResolver.resolve(state, awaitingCandidates = true),
        )
        val idle = state.copy(inputStringEmpty = true, candidatesShown = false)
        val content = CandidateStripContentResolver.resolve(idle).asEmptyState()
        assertTrue(content.showIntegratedShortcuts)
        assertEquals(state.shortcutItems, content.shortcutItems)
    }

    @Test
    fun clipboardPreviewShown_whenInputEmptyAndUndoEnabled() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello",
            undoEnabled = true
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertNotNull(emptyState.clipboardPreview)
        assertTrue(emptyState.quickActions.undoEnabled)
    }

    @Test
    fun clipboardPreviewShown_whenInputEmptyAndRedoEnabled() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello",
            redoEnabled = true
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertNotNull(emptyState.clipboardPreview)
        assertTrue(emptyState.quickActions.redoEnabled)
    }

    @Test
    fun clipboardPreviewShown_whenInputEmptyAndReconvertEnabled() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello",
            reconvertEnabled = true
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertNotNull(emptyState.clipboardPreview)
        assertTrue(emptyState.quickActions.reconvertEnabled)
    }

    @Test
    fun clipboardPreviewShown_whenInputEmptyAndIncognitoVisible() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello",
            incognitoVisible = true
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertNotNull(emptyState.clipboardPreview)
        assertTrue(emptyState.quickActions.incognitoVisible)
    }

    @Test
    fun emptyStateActionsShown_whenClipboardUnavailableAndUndoEnabled() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "",
            clipboardBitmap = null,
            undoEnabled = true
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertNull(emptyState.clipboardPreview)
        assertTrue(emptyState.quickActions.undoEnabled)
    }

    @Test
    fun emptyStateActionsKeepAllQuickActions_whenClipboardUnavailable() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "",
            clipboardBitmap = null,
            incognitoVisible = true,
            undoEnabled = true,
            redoEnabled = true,
            reconvertEnabled = true
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertNull(emptyState.clipboardPreview)
        assertTrue(emptyState.quickActions.incognitoVisible)
        assertTrue(emptyState.quickActions.undoEnabled)
        assertTrue(emptyState.quickActions.redoEnabled)
        assertTrue(emptyState.quickActions.reconvertEnabled)
    }

    @Test
    fun candidatesWinOverClipboardPreview() {
        val state = baseState(
            candidates = listOf(candidate("候補")),
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello"
        )
        val content = CandidateStripContentResolver.resolve(state)

        assertTrue(content is CandidateStripContent.Candidates)
    }

    @Test
    fun customLayoutPickerWinsOverClipboardPreview() {
        val state = baseState(
            customLayoutPickerShown = true,
            customLayouts = listOf(customLayout("layout")),
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello"
        )
        val content = CandidateStripContentResolver.resolve(state)

        assertTrue(content is CandidateStripContent.CustomLayoutPicker)
    }

    @Test
    fun editorTextSelectedSuppressesClipboardPreview() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            candidatesShown = false,
            symbolKeyboardShown = false,
            customLayoutPickerShown = false,
            selectionActionsShown = false,
            editorTextSelected = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello"
        )
        val content = CandidateStripContentResolver.resolve(state)

        assertFalse(
            content is CandidateStripContent.EmptyState &&
                content.clipboardPreview != null
        )
    }

    @Test
    fun clipboardPreviewShown_whenNoEditorTextSelected() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            candidatesShown = false,
            symbolKeyboardShown = false,
            customLayoutPickerShown = false,
            selectionActionsShown = false,
            editorTextSelected = false,
            clipboardPreviewEnabled = true,
            clipboardText = "hello"
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertNotNull(emptyState.clipboardPreview)
    }

    @Test
    fun selectionActionsWinOverClipboardPreview_whenEditorTextSelected() {
        val actions = listOf(candidate("Translate"))
        val state = baseState(
            candidates = actions,
            inputStringEmpty = true,
            tailEmpty = true,
            selectionActionsShown = true,
            editorTextSelected = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello"
        )
        val content = CandidateStripContentResolver.resolve(state)

        assertTrue(content is CandidateStripContent.SelectionActions)
        assertTrue((content as CandidateStripContent.SelectionActions).actions == actions)
    }

    @Test
    fun inlineSuggestionToggleIsIncludedWithNormalCandidates() {
        val toggle = InlineSuggestionToggle(
            contentDescription = "インライン自動入力候補を表示",
            badge = "⇄",
        )
        val state = baseState(
            candidates = listOf(candidate("通常候補")),
            candidatesShown = true,
            inputStringEmpty = false,
            inlineSuggestionToggle = toggle,
        )

        val content = CandidateStripContentResolver.resolve(state)

        assertTrue(content is CandidateStripContent.Candidates)
        assertEquals(toggle, (content as CandidateStripContent.Candidates).inlineSuggestionToggle)
    }

    @Test
    fun inlineSuggestionToggleKeepsAnOtherwiseEmptyCandidateStripVisible() {
        val toggle = InlineSuggestionToggle(
            contentDescription = "インライン自動入力候補を表示",
            badge = "⇄",
        )

        val content = CandidateStripContentResolver.resolve(
            baseState(inlineSuggestionToggle = toggle)
        )

        assertTrue(content is CandidateStripContent.EmptyState)
        assertEquals(toggle, (content as CandidateStripContent.EmptyState).inlineSuggestionToggle)
    }

    @Test
    fun inlineSuggestionToggleIsIncludedWithCustomLayoutPicker() {
        val toggle = InlineSuggestionToggle(
            contentDescription = "インライン自動入力候補を表示",
            badge = "⇄",
        )

        val content = CandidateStripContentResolver.resolve(
            baseState(
                customLayoutPickerShown = true,
                customLayouts = listOf(customLayout("カスタム")),
                inlineSuggestionToggle = toggle,
            )
        )

        assertEquals(
            toggle,
            (content as CandidateStripContent.CustomLayoutPicker).inlineSuggestionToggle
        )
    }

    @Test
    fun clipboardPreviewShown_whenClipboardTextIsLastPastedAndTapToDeleteDisabled() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello",
            clipboardTextIsLastPasted = true,
            clipboardPreviewTapToDelete = false,
            undoEnabled = true
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertNotNull(emptyState.clipboardPreview)
        assertTrue(emptyState.quickActions.undoEnabled)
    }

    @Test
    fun clipboardPreviewHidden_whenClipboardTextIsLastPastedAndTapToDeleteEnabled() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello",
            clipboardTextIsLastPasted = true,
            clipboardPreviewTapToDelete = true,
            undoEnabled = true
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertNull(emptyState.clipboardPreview)
        assertTrue(emptyState.quickActions.undoEnabled)
    }

    @Test
    fun clipboardPreviewHasShortcutEntry_whenIntegratedShortcutEnabled() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello",
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = true,
            shortcutItems = listOf(ShortcutType.SETTINGS)
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertTrue(emptyState.showShortcutEntry)
        assertNotNull(emptyState.clipboardPreview)
        assertFalse(emptyState.showIntegratedShortcuts)
    }

    @Test
    fun emptyStateActionsIncludeShortcuts_whenIntegratedShortcutEnabled() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "",
            undoEnabled = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = true,
            shortcutItems = listOf(ShortcutType.SETTINGS)
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertFalse(emptyState.showShortcutEntry)
        assertNull(emptyState.clipboardPreview)
        assertTrue(emptyState.quickActions.undoEnabled)
        assertTrue(emptyState.showIntegratedShortcuts)
        assertFalse(emptyState.shortcutItems.isEmpty())
    }

    @Test
    fun clipboardPreviewHidden_whenSymbolKeyboardShown() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello",
            symbolKeyboardShown = true
        )
        val content = CandidateStripContentResolver.resolve(state)

        assertFalse(
            content is CandidateStripContent.EmptyState &&
                content.clipboardPreview != null
        )
    }

    @Test
    fun emptyStateOrdersShortcutEntryUndoAndClipboardPreview_whenIntegratedShortcutAndUndoAndClipboardAvailable() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello",
            undoEnabled = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = true,
            shortcutItems = listOf(ShortcutType.SETTINGS)
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertTrue(emptyState.showShortcutEntry)
        assertTrue(emptyState.quickActions.undoEnabled)
        assertNotNull(emptyState.clipboardPreview)
        assertFalse(emptyState.showIntegratedShortcuts)
    }

    @Test
    fun emptyStateKeepsUndoAndClipboardPreview_whenShortcutIntegrationOff() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello",
            undoEnabled = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = false
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertFalse(emptyState.showShortcutEntry)
        assertTrue(emptyState.quickActions.undoEnabled)
        assertNotNull(emptyState.clipboardPreview)
    }

    @Test
    fun emptyStateKeepsClipboardPreviewAndAllQuickActions() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "hello",
            incognitoVisible = true,
            undoEnabled = true,
            redoEnabled = true,
            reconvertEnabled = true
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertNotNull(emptyState.clipboardPreview)
        assertTrue(emptyState.quickActions.incognitoVisible)
        assertTrue(emptyState.quickActions.undoEnabled)
        assertTrue(emptyState.quickActions.redoEnabled)
        assertTrue(emptyState.quickActions.reconvertEnabled)
    }

    @Test
    fun emptyStateShowsQuickActionsThenShortcutItems_whenClipboardPreviewUnavailable() {
        val state = baseState(
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "",
            undoEnabled = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = true,
            shortcutItems = listOf(ShortcutType.SETTINGS)
        )
        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertFalse(emptyState.showShortcutEntry)
        assertNull(emptyState.clipboardPreview)
        assertTrue(emptyState.quickActions.undoEnabled)
        assertTrue(emptyState.showIntegratedShortcuts)
    }

    @Test
    fun zeroQueryToggleRequiresAUsableIntegratedToolbarInBothDirections() {
        val words = listOf(candidate("おめでとうございます"))
        for (normal in listOf(false, true)) {
            val ready = baseState(
                zeroQueryVisible = true,
                zeroQueryCandidates = words,
                includeZeroQuery = true,
                inputStringEmpty = true,
                shortcutToolbarVisible = true,
                shortcutToolbarIntegratedInSuggestion = true,
                shortcutItems = listOf(ShortcutType.SETTINGS),
            ).copy(zeroQueryDisplayAsNormalCandidate = normal)

            val shown = CandidateStripContentResolver.resolve(ready) as CandidateStripContent.ZeroQuerySuggestions
            assertEquals(words, shown.candidates)
            assertEquals(normal, shown.useNormalCandidateStyle)
            assertTrue(shown.showToggle)
            val hidden = CandidateStripContentResolver.resolve(ready.copy(zeroQueryVisible = false)).asEmptyState()
            assertTrue(hidden.showIntegratedShortcuts)
            assertTrue(hidden.showZeroQueryToggle)
            assertEquals(normal, hidden.useNormalZeroQueryToggleIcon)

            for (unavailable in listOf(
                ready.copy(zeroQueryToggleEnabled = false),
                ready.copy(shortcutToolbarVisible = false),
                ready.copy(shortcutToolbarIntegratedInSuggestion = false),
                ready.copy(shortcutItems = emptyList()),
            )) {
                for (visible in listOf(true, false)) {
                    val restored = CandidateStripContentResolver.resolve(
                        unavailable.copy(zeroQueryVisible = visible)
                    ) as CandidateStripContent.ZeroQuerySuggestions
                    assertFalse(restored.showToggle)
                    assertEquals(words, restored.candidates)
                    assertEquals(normal, restored.useNormalCandidateStyle)
                }
            }
        }
    }

    @Test
    fun expandedListNeverOffersEitherToggle() {
        val expanded = baseState(
            zeroQueryVisible = true,
            zeroQueryCandidates = listOf(candidate("の")),
            includeZeroQuery = true,
            inputStringEmpty = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = true,
            shortcutItems = listOf(ShortcutType.SETTINGS),
        ).copy(zeroQueryDisplayAsNormalCandidate = true, includeZeroQueryToggle = false)

        val shown = CandidateStripContentResolver.resolve(expanded) as CandidateStripContent.ZeroQuerySuggestions
        assertTrue(shown.useNormalCandidateStyle)
        assertFalse(shown.showToggle)
        val hidden = CandidateStripContentResolver.resolve(expanded.copy(zeroQueryVisible = false)).asEmptyState()
        assertFalse(hidden.showZeroQueryToggle)
        assertFalse(hidden.useNormalZeroQueryToggleIcon)
    }

    @Test
    fun explicitSwitchShowsShortcutsAndRestoresClipboardAfterZeroQueryEnds() {
        val state = baseState(
            zeroQueryVisible = false,
            zeroQueryCandidates = listOf(candidate("の")),
            includeZeroQuery = true,
            inputStringEmpty = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = true,
            shortcutItems = listOf(ShortcutType.SETTINGS),
            clipboardPreviewEnabled = true,
            clipboardText = "clip",
            undoEnabled = true,
        ).copy(zeroQueryDisplayAsNormalCandidate = true)

        val toolbar = CandidateStripContentResolver.resolve(state).asEmptyState()
        assertTrue(toolbar.showIntegratedShortcuts)
        assertTrue(toolbar.quickActions.undoEnabled)
        assertTrue(toolbar.showZeroQueryToggle)
        assertNull(toolbar.clipboardPreview)
        val idle = CandidateStripContentResolver.resolve(state.copy(zeroQueryCandidates = emptyList())).asEmptyState()
        assertFalse(idle.showZeroQueryToggle)
        assertEquals("clip", idle.clipboardPreview?.text)
        assertTrue(CandidateStripContentResolver.resolve(
            state.copy(inputStringEmpty = false, candidates = listOf(candidate("今日")))
        ) is CandidateStripContent.Candidates)
    }

    @Test
    fun hiddenZeroQueryKeepsEmptyStateContentWithReturnToggle() {
        val state = baseState(
            zeroQueryVisible = false,
            zeroQueryCandidates = listOf(candidate("おめでとうございます")),
            includeZeroQuery = true,
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "clip",
            undoEnabled = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = true,
            shortcutItems = listOf(ShortcutType.SETTINGS)
        )

        val emptyState = CandidateStripContentResolver.resolve(state).asEmptyState()

        assertTrue(emptyState.showZeroQueryToggle)
        assertTrue(emptyState.showShortcutEntry)
        assertTrue(emptyState.quickActions.undoEnabled)
        assertNotNull(emptyState.clipboardPreview)
        assertFalse(emptyState.showIntegratedShortcuts)
    }

    @Test
    fun candidatesWinOverZeroQuerySuggestions() {
        val state = baseState(
            candidates = listOf(candidate("通常候補")),
            zeroQueryVisible = true,
            zeroQueryCandidates = listOf(candidate("後続候補")),
            includeZeroQuery = true,
            inputStringEmpty = true,
            tailEmpty = true
        )

        val content = CandidateStripContentResolver.resolve(state)

        assertTrue(content is CandidateStripContent.Candidates)
    }

    @Test
    fun expandedShortcutEntryWinsOverZeroQuerySuggestions() {
        val state = baseState(
            zeroQueryVisible = true,
            zeroQueryCandidates = listOf(candidate("後続候補")),
            includeZeroQuery = true,
            inputStringEmpty = true,
            tailEmpty = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = true,
            integratedShortcutEntryExpanded = true,
            clipboardPreviewEnabled = true,
            clipboardText = "clip",
            shortcutItems = listOf(ShortcutType.SETTINGS)
        )

        val content = CandidateStripContentResolver.resolve(state)

        assertTrue(content is CandidateStripContent.ExpandedShortcutEntry)
    }

    @Test
    fun zeroQuerySuggestionsWinOverEmptyStateContent() {
        val state = baseState(
            zeroQueryVisible = true,
            zeroQueryCandidates = listOf(candidate("後続候補")),
            includeZeroQuery = true,
            inputStringEmpty = true,
            tailEmpty = true,
            clipboardPreviewEnabled = true,
            clipboardText = "clip",
            undoEnabled = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegratedInSuggestion = true,
            shortcutItems = listOf(ShortcutType.SETTINGS)
        )

        val content = CandidateStripContentResolver.resolve(state)

        assertTrue(content is CandidateStripContent.ZeroQuerySuggestions)
    }

    @Test
    fun zeroQuerySuggestionsHidden_whenIncludeZeroQueryIsFalse() {
        val state = baseState(
            zeroQueryVisible = true,
            zeroQueryCandidates = listOf(candidate("後続候補")),
            includeZeroQuery = false,
            inputStringEmpty = true,
            tailEmpty = true
        )

        val content = CandidateStripContentResolver.resolve(state)

        assertTrue(content is CandidateStripContent.Empty)
    }

    @Test
    fun zeroQuerySuggestionsHidden_whenInputOrTailBlocksIt() {
        val blockedByInput = baseState(
            zeroQueryVisible = true,
            zeroQueryCandidates = listOf(candidate("後続候補")),
            includeZeroQuery = true,
            inputStringEmpty = false,
            tailEmpty = true
        )
        val blockedByTail = baseState(
            zeroQueryVisible = true,
            zeroQueryCandidates = listOf(candidate("後続候補")),
            includeZeroQuery = true,
            inputStringEmpty = true,
            tailEmpty = false
        )

        assertTrue(CandidateStripContentResolver.resolve(blockedByInput) is CandidateStripContent.Empty)
        assertTrue(CandidateStripContentResolver.resolve(blockedByTail) is CandidateStripContent.Empty)
    }

    @Test
    fun zeroQuerySuggestionsHidden_whenUiStateBlocksIt() {
        val candidates = listOf(candidate("後続候補"))
        val base = baseState(
            zeroQueryVisible = true,
            zeroQueryCandidates = candidates,
            includeZeroQuery = true,
            inputStringEmpty = true,
            tailEmpty = true
        )

        assertTrue(
            CandidateStripContentResolver.resolve(
                base.copy(candidatesShown = true)
            ) is CandidateStripContent.Empty
        )
        assertTrue(
            CandidateStripContentResolver.resolve(
                base.copy(symbolKeyboardShown = true)
            ) is CandidateStripContent.Empty
        )
        assertTrue(
            CandidateStripContentResolver.resolve(
                base.copy(selectionActionsShown = true)
            ) is CandidateStripContent.Empty
        )
        assertTrue(
            CandidateStripContentResolver.resolve(
                base.copy(editorTextSelected = true)
            ) is CandidateStripContent.Empty
        )
    }

    @Test
    fun customLayoutPickerShown_whenZeroQueryBlockedByPickerState() {
        val state = baseState(
            zeroQueryVisible = true,
            zeroQueryCandidates = listOf(candidate("後続候補")),
            includeZeroQuery = true,
            inputStringEmpty = true,
            tailEmpty = true,
            customLayoutPickerShown = true,
            customLayouts = listOf(customLayout("layout"))
        )

        val content = CandidateStripContentResolver.resolve(state)

        assertTrue(content is CandidateStripContent.CustomLayoutPicker)
    }

    private fun baseState(
        candidates: List<Candidate> = emptyList(),
        zeroQueryVisible: Boolean = false,
        zeroQueryCandidates: List<Candidate> = emptyList(),
        includeZeroQuery: Boolean = false,
        inputStringEmpty: Boolean = false,
        tailEmpty: Boolean = true,
        candidatesShown: Boolean = false,
        symbolKeyboardShown: Boolean = false,
        customLayoutPickerShown: Boolean = false,
        customLayouts: List<CustomKeyboardLayout> = emptyList(),
        selectionActionsShown: Boolean = false,
        editorTextSelected: Boolean = false,
        clipboardPreviewEnabled: Boolean = false,
        clipboardPreviewDescriptionShown: Boolean = true,
        clipboardPreviewTapToDelete: Boolean = false,
        clipboardText: String = "",
        clipboardBitmap: android.graphics.Bitmap? = null,
        clipboardTextIsLastPasted: Boolean = false,
        incognitoVisible: Boolean = false,
        undoEnabled: Boolean = false,
        redoEnabled: Boolean = false,
        reconvertEnabled: Boolean = false,
        undoText: String = "元に戻す",
        redoText: String = "やり直す",
        shortcutToolbarVisible: Boolean = false,
        shortcutToolbarIntegratedInSuggestion: Boolean = false,
        integratedShortcutEntryExpanded: Boolean = false,
        shortcutItems: List<ShortcutType> = emptyList(),
        inlineSuggestionToggle: InlineSuggestionToggle? = null,
    ): CandidateStripInputState =
        CandidateStripInputState(
            candidates = candidates,
            zeroQueryVisible = zeroQueryVisible,
            zeroQueryCandidates = zeroQueryCandidates,
            includeZeroQuery = includeZeroQuery,
            inputStringEmpty = inputStringEmpty,
            tailEmpty = tailEmpty,
            candidatesShown = candidatesShown,
            symbolKeyboardShown = symbolKeyboardShown,
            customLayoutPickerShown = customLayoutPickerShown,
            customLayouts = customLayouts,
            selectionActionsShown = selectionActionsShown,
            editorTextSelected = editorTextSelected,
            clipboardPreviewEnabled = clipboardPreviewEnabled,
            clipboardPreviewDescriptionShown = clipboardPreviewDescriptionShown,
            clipboardPreviewTapToDelete = clipboardPreviewTapToDelete,
            clipboardText = clipboardText,
            clipboardBitmap = clipboardBitmap,
            clipboardTextIsLastPasted = clipboardTextIsLastPasted,
            incognitoVisible = incognitoVisible,
            undoEnabled = undoEnabled,
            redoEnabled = redoEnabled,
            reconvertEnabled = reconvertEnabled,
            undoText = undoText,
            redoText = redoText,
            shortcutToolbarVisible = shortcutToolbarVisible,
            shortcutToolbarIntegratedInSuggestion = shortcutToolbarIntegratedInSuggestion,
            integratedShortcutEntryExpanded = integratedShortcutEntryExpanded,
            shortcutItems = shortcutItems,
            inlineSuggestionToggle = inlineSuggestionToggle,
        )

    private fun candidate(text: String): Candidate =
        Candidate(
            string = text,
            type = 1.toByte(),
            length = text.length.toUByte(),
            score = 0,
            yomi = text
        )

    private fun customLayout(name: String): CustomKeyboardLayout =
        CustomKeyboardLayout(
            name = name,
            columnCount = 5,
            rowCount = 4
        )

    private fun CandidateStripContent.asEmptyState(): CandidateStripContent.EmptyState =
        this as? CandidateStripContent.EmptyState
            ?: throw AssertionError("Expected EmptyState but was $this")
}
