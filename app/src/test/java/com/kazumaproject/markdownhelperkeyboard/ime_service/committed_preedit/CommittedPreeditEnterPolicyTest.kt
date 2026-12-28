package com.kazumaproject.markdownhelperkeyboard.ime_service.committed_preedit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommittedPreeditEnterPolicyTest {

    @Test
    fun parsesPreferenceValuesAndDefaultsUnknownToNewline() {
        assertEquals(
            CommittedPreeditEnterBehavior.NEWLINE,
            CommittedPreeditEnterBehavior.fromPreferenceValue(null),
        )
        assertEquals(
            CommittedPreeditEnterBehavior.NEWLINE,
            CommittedPreeditEnterBehavior.fromPreferenceValue(""),
        )
        assertEquals(
            CommittedPreeditEnterBehavior.NEWLINE,
            CommittedPreeditEnterBehavior.fromPreferenceValue("unknown"),
        )
        assertEquals(
            CommittedPreeditEnterBehavior.NEWLINE,
            CommittedPreeditEnterBehavior.fromPreferenceValue("newline"),
        )
        assertEquals(
            CommittedPreeditEnterBehavior.COMMIT,
            CommittedPreeditEnterBehavior.fromPreferenceValue("commit"),
        )
        assertEquals(
            CommittedPreeditEnterBehavior.SWIPE,
            CommittedPreeditEnterBehavior.fromPreferenceValue("swipe"),
        )
    }

    @Test
    fun resolvesEditorEnterDispatchForAllModesAndGuards() {
        // Inactive session never dispatches editor Enter after commit.
        assertFalse(
            CommittedPreeditEnterPolicy.shouldDispatchEditorEnterAfterCommit(
                committedPreeditSessionActive = false,
                behavior = CommittedPreeditEnterBehavior.NEWLINE,
                isDownSwipe = true,
                isForceNewLineAction = true,
                hadRemainingTailAfterCommit = false,
                isHenkanCandidateSelection = false,
            ),
        )

        // Remaining tail or active candidate selection always suppresses newline/action.
        assertFalse(
            CommittedPreeditEnterPolicy.shouldDispatchEditorEnterAfterCommit(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.NEWLINE,
                isDownSwipe = false,
                isForceNewLineAction = false,
                hadRemainingTailAfterCommit = true,
                isHenkanCandidateSelection = false,
            ),
        )
        assertFalse(
            CommittedPreeditEnterPolicy.shouldDispatchEditorEnterAfterCommit(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.NEWLINE,
                isDownSwipe = true,
                isForceNewLineAction = true,
                hadRemainingTailAfterCommit = false,
                isHenkanCandidateSelection = true,
            ),
        )

        // ForceNewLine overrides commit and swipe modes when no tail/candidate selection remains.
        assertTrue(
            CommittedPreeditEnterPolicy.shouldDispatchEditorEnterAfterCommit(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.COMMIT,
                isDownSwipe = false,
                isForceNewLineAction = true,
                hadRemainingTailAfterCommit = false,
                isHenkanCandidateSelection = false,
            ),
        )

        // Standard mode matrix.
        assertTrue(
            CommittedPreeditEnterPolicy.shouldDispatchEditorEnterAfterCommit(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.NEWLINE,
                isDownSwipe = false,
                isForceNewLineAction = false,
                hadRemainingTailAfterCommit = false,
                isHenkanCandidateSelection = false,
            ),
        )
        assertFalse(
            CommittedPreeditEnterPolicy.shouldDispatchEditorEnterAfterCommit(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.COMMIT,
                isDownSwipe = true,
                isForceNewLineAction = false,
                hadRemainingTailAfterCommit = false,
                isHenkanCandidateSelection = false,
            ),
        )
        assertFalse(
            CommittedPreeditEnterPolicy.shouldDispatchEditorEnterAfterCommit(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.SWIPE,
                isDownSwipe = false,
                isForceNewLineAction = false,
                hadRemainingTailAfterCommit = false,
                isHenkanCandidateSelection = false,
            ),
        )
        assertTrue(
            CommittedPreeditEnterPolicy.shouldDispatchEditorEnterAfterCommit(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.SWIPE,
                isDownSwipe = true,
                isForceNewLineAction = false,
                hadRemainingTailAfterCommit = false,
                isHenkanCandidateSelection = false,
            ),
        )
    }

    @Test
    fun usesEditorEnterPresentationOnlyInNewlineModeWithoutTailOrHenkan() {
        assertTrue(
            CommittedPreeditEnterPolicy.shouldUseEditorEnterPresentationWhileOpen(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.NEWLINE,
                hasTail = false,
                isHenkan = false,
            ),
        )
        assertFalse(
            CommittedPreeditEnterPolicy.shouldUseEditorEnterPresentationWhileOpen(
                committedPreeditSessionActive = false,
                behavior = CommittedPreeditEnterBehavior.NEWLINE,
                hasTail = false,
                isHenkan = false,
            ),
        )
        assertFalse(
            CommittedPreeditEnterPolicy.shouldUseEditorEnterPresentationWhileOpen(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.COMMIT,
                hasTail = false,
                isHenkan = false,
            ),
        )
        assertFalse(
            CommittedPreeditEnterPolicy.shouldUseEditorEnterPresentationWhileOpen(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.SWIPE,
                hasTail = false,
                isHenkan = false,
            ),
        )
        assertFalse(
            CommittedPreeditEnterPolicy.shouldUseEditorEnterPresentationWhileOpen(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.NEWLINE,
                hasTail = true,
                isHenkan = false,
            ),
        )
        assertFalse(
            CommittedPreeditEnterPolicy.shouldUseEditorEnterPresentationWhileOpen(
                committedPreeditSessionActive = true,
                behavior = CommittedPreeditEnterBehavior.NEWLINE,
                hasTail = false,
                isHenkan = true,
            ),
        )
    }
}
