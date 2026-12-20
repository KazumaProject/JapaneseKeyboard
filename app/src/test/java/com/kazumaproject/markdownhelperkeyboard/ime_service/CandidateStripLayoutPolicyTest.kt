package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.QuickActionsState
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateStripLayoutPolicyTest {

    @Test
    fun selectionActionsUseLinearHorizontalLayout() {
        assertTrue(
            CandidateStripLayoutPolicy.shouldUseLinearHorizontalLayout(
                CandidateStripContent.SelectionActions(
                    actions = listOf(candidate("Translate")),
                    showShortcutEntry = false
                )
            )
        )
    }

    @Test
    fun visibleZeroQuerySuggestionsUseLinearHorizontalLayout() {
        assertTrue(
            CandidateStripLayoutPolicy.shouldUseLinearHorizontalLayout(
                CandidateStripContent.ZeroQuerySuggestions(
                    candidates = listOf(candidate("候補1"), candidate("候補2"))
                )
            )
        )
    }

    @Test
    fun normalStyleZeroQuerySuggestionsUseConfiguredCandidateRows() {
        assertFalse(
            CandidateStripLayoutPolicy.shouldUseLinearHorizontalLayout(
                CandidateStripContent.ZeroQuerySuggestions(
                    candidates = listOf(candidate("候補1"), candidate("候補2")),
                    useNormalCandidateStyle = true,
                )
            )
        )
    }

    @Test
    fun normalCandidatesStillUseConfiguredCandidateRows() {
        assertFalse(
            CandidateStripLayoutPolicy.shouldUseLinearHorizontalLayout(
                CandidateStripContent.Candidates(
                    candidates = listOf(candidate("候補1"), candidate("候補2"))
                )
            )
        )
    }

    @Test
    fun normalZeroQueryKeepsActiveHeightUntilTheReturnButtonIsGone() {
        val words = CandidateStripContent.ZeroQuerySuggestions(
            candidates = listOf(candidate("の")), useNormalCandidateStyle = true
        )
        val toolbar = CandidateStripContent.EmptyState(
            showShortcutEntry = false,
            quickActions = QuickActionsState(false, false, false, false, "", ""),
            clipboardPreview = null,
            shortcutItems = listOf(ShortcutType.SETTINGS),
            showIntegratedShortcuts = true,
            showZeroQueryToggle = true,
            useNormalZeroQueryToggleIcon = true,
        )
        assertTrue(CandidateStripLayoutPolicy.usesNormalZeroQueryHeight(words))
        assertTrue(CandidateStripLayoutPolicy.usesNormalZeroQueryHeight(words.copy(showToggle = false)))
        assertTrue(CandidateStripLayoutPolicy.usesNormalZeroQueryHeight(toolbar))
        assertFalse(CandidateStripLayoutPolicy.usesNormalZeroQueryHeight(toolbar.copy(showZeroQueryToggle = false)))
        assertFalse(CandidateStripLayoutPolicy.usesNormalZeroQueryHeight(toolbar.copy(useNormalZeroQueryToggleIcon = false)))
        assertFalse(CandidateStripLayoutPolicy.usesNormalZeroQueryHeight(words.copy(useNormalCandidateStyle = false)))
        assertFalse(CandidateStripLayoutPolicy.usesNormalZeroQueryHeight(CandidateStripContent.Empty))
    }

    @Test
    fun hiddenZeroQueryToggleUsesLinearHorizontalLayout() {
        assertTrue(
            CandidateStripLayoutPolicy.shouldUseLinearHorizontalLayout(
                CandidateStripContent.EmptyState(
                    showShortcutEntry = false,
                    quickActions = QuickActionsState(
                        incognitoVisible = false,
                        undoEnabled = false,
                        redoEnabled = false,
                        reconvertEnabled = false,
                        undoText = "",
                        redoText = "",
                    ),
                    clipboardPreview = null,
                    shortcutItems = emptyList(),
                    showIntegratedShortcuts = false,
                    showZeroQueryToggle = true,
                )
            )
        )
    }

    @Test
    fun emptyStateAndExpandedShortcutEntryUseLinearHorizontalLayout() {
        assertTrue(
            CandidateStripLayoutPolicy.shouldUseLinearHorizontalLayout(
                CandidateStripContent.EmptyState(
                    showShortcutEntry = true,
                    quickActions = QuickActionsState(
                        incognitoVisible = false,
                        undoEnabled = false,
                        redoEnabled = false,
                        reconvertEnabled = false,
                        undoText = "",
                        redoText = "",
                    ),
                    clipboardPreview = null,
                    shortcutItems = listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI),
                    showIntegratedShortcuts = true,
                    showZeroQueryToggle = false,
                )
            )
        )
        assertTrue(
            CandidateStripLayoutPolicy.shouldUseLinearHorizontalLayout(
                CandidateStripContent.ExpandedShortcutEntry(
                    shortcutItems = listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI)
                )
            )
        )
    }

    private fun candidate(string: String): Candidate {
        return Candidate(
            string = string,
            type = 1.toByte(),
            length = string.length.toUByte(),
            score = 0,
            yomi = string
        )
    }
}
