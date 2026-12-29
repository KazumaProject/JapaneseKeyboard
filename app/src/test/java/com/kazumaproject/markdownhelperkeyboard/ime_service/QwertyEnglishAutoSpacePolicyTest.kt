package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.QWERTY_GLIDE_CANDIDATE_TYPE
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QwertyEnglishAutoSpacePolicyTest {

    @Test
    fun iThenGlideHaveCommitsIWithSpace() {
        val decision = QwertyEnglishAutoSpacePolicy.resolveBeforeNewGlide(
            autoSpaceAfterCommitPreference = true,
            isEligibleContext = true,
            qwertyGlideInputPreference = true,
            qwertyGlideCommitPreviousCandidateOnNewGlidePreference = true,
            qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference = true,
            inputString = "I",
            stringInTail = "",
            currentQwertyRomajiModeForSession = false,
            firstCandidate = candidate("I'm", type = 1, length = 1),
            currentQwertyGlideCompositionText = null,
            hasPendingAutoSpace = false,
        )

        assertEquals(QwertyEnglishAutoSpaceBeforeNewGlideDecision.CommitComposing("I "), decision)
    }

    @Test
    fun glideHaveThenTapACommitsHaveWithSpace() {
        val decision = QwertyEnglishAutoSpacePolicy.resolveBeforeTapChar(
            autoSpaceAfterCommitPreference = true,
            isEligibleContext = true,
            tappedChar = 'a',
            inputString = "have",
            stringInTail = "",
            isHenkan = false,
            isBunsetsuSessionActive = false,
            currentQwertyGlideCompositionText = "have",
            hasPendingAutoSpace = false,
        )

        assertEquals(
            QwertyEnglishAutoSpaceBeforeTapDecision.CommitGlideComposingAndReset("have "),
            decision,
        )
    }

    @Test
    fun aThenGlidePenCommitsAWithSpace() {
        val decision = QwertyEnglishAutoSpacePolicy.resolveBeforeNewGlide(
            autoSpaceAfterCommitPreference = true,
            isEligibleContext = true,
            qwertyGlideInputPreference = true,
            qwertyGlideCommitPreviousCandidateOnNewGlidePreference = true,
            qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference = false,
            inputString = "a",
            stringInTail = "",
            currentQwertyRomajiModeForSession = false,
            firstCandidate = candidate("and", type = 1, length = 1),
            currentQwertyGlideCompositionText = null,
            hasPendingAutoSpace = false,
        )

        assertEquals(QwertyEnglishAutoSpaceBeforeNewGlideDecision.CommitComposing("a "), decision)
    }

    @Test
    fun glidePenThenPunctuationCommitsWithoutSpace() {
        for (punct in listOf('.', ',', '!', '?', ';', ':', '\'', '"', ')', ']', '}')) {
            val decision = QwertyEnglishAutoSpacePolicy.resolveBeforeTapChar(
                autoSpaceAfterCommitPreference = true,
                isEligibleContext = true,
                tappedChar = punct,
                inputString = "pen",
                stringInTail = "",
                isHenkan = false,
                isBunsetsuSessionActive = false,
                currentQwertyGlideCompositionText = "pen",
                hasPendingAutoSpace = false,
            )
            assertEquals(
                "Unexpected decision for punctuation '$punct'",
                QwertyEnglishAutoSpaceBeforeTapDecision.CommitGlideComposingAndReset("pen"),
                decision,
            )
        }
    }

    @Test
    fun pendingSpaceAfterCandidateCommitInsertsBeforeLetterAndClearsBeforePunctuation() {
        assertEquals(
            QwertyEnglishAutoSpaceBeforeTapDecision.InsertPendingSpace,
            QwertyEnglishAutoSpacePolicy.resolveBeforeTapChar(
                autoSpaceAfterCommitPreference = true,
                isEligibleContext = true,
                tappedChar = 'h',
                inputString = "",
                stringInTail = "",
                isHenkan = false,
                isBunsetsuSessionActive = false,
                currentQwertyGlideCompositionText = null,
                hasPendingAutoSpace = true,
            ),
        )
        assertEquals(
            QwertyEnglishAutoSpaceBeforeNewGlideDecision.InsertPendingSpace,
            QwertyEnglishAutoSpacePolicy.resolveBeforeNewGlide(
                autoSpaceAfterCommitPreference = true,
                isEligibleContext = true,
                qwertyGlideInputPreference = true,
                qwertyGlideCommitPreviousCandidateOnNewGlidePreference = true,
                qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference = true,
                inputString = "",
                stringInTail = "",
                currentQwertyRomajiModeForSession = false,
                firstCandidate = null,
                currentQwertyGlideCompositionText = null,
                hasPendingAutoSpace = true,
            ),
        )
        assertEquals(
            QwertyEnglishAutoSpaceBeforeTapDecision.ClearPendingSpaceOnly,
            QwertyEnglishAutoSpacePolicy.resolveBeforeTapChar(
                autoSpaceAfterCommitPreference = true,
                isEligibleContext = true,
                tappedChar = '.',
                inputString = "",
                stringInTail = "",
                isHenkan = false,
                isBunsetsuSessionActive = false,
                currentQwertyGlideCompositionText = null,
                hasPendingAutoSpace = true,
            ),
        )
    }

    @Test
    fun multiTapWordDoesNotInsertSpaceBetweenCharacters() {
        val decision = QwertyEnglishAutoSpacePolicy.resolveBeforeTapChar(
            autoSpaceAfterCommitPreference = true,
            isEligibleContext = true,
            tappedChar = 'a',
            inputString = "h",
            stringInTail = "",
            isHenkan = false,
            isBunsetsuSessionActive = false,
            currentQwertyGlideCompositionText = null,
            hasPendingAutoSpace = false,
        )

        assertEquals(QwertyEnglishAutoSpaceBeforeTapDecision.None, decision)
    }

    @Test
    fun settingOffPreservesLegacyGlideOnlyBehavior() {
        assertEquals(
            QwertyEnglishAutoSpaceBeforeNewGlideDecision.Skip,
            QwertyEnglishAutoSpacePolicy.resolveBeforeNewGlide(
                autoSpaceAfterCommitPreference = false,
                isEligibleContext = false,
                qwertyGlideInputPreference = true,
                qwertyGlideCommitPreviousCandidateOnNewGlidePreference = true,
                qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference = true,
                inputString = "I",
                stringInTail = "",
                currentQwertyRomajiModeForSession = false,
                firstCandidate = candidate("I'm", type = 1, length = 1),
                currentQwertyGlideCompositionText = null,
                hasPendingAutoSpace = false,
            ),
        )
        assertEquals(
            QwertyEnglishAutoSpaceBeforeNewGlideDecision.CommitComposing("hello "),
            QwertyEnglishAutoSpacePolicy.resolveBeforeNewGlide(
                autoSpaceAfterCommitPreference = false,
                isEligibleContext = false,
                qwertyGlideInputPreference = true,
                qwertyGlideCommitPreviousCandidateOnNewGlidePreference = true,
                qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference = true,
                inputString = "hello",
                stringInTail = "",
                currentQwertyRomajiModeForSession = false,
                firstCandidate = candidate("hello", type = QWERTY_GLIDE_CANDIDATE_TYPE, length = 5),
                currentQwertyGlideCompositionText = "hello",
                hasPendingAutoSpace = false,
            ),
        )
        assertEquals(
            QwertyEnglishAutoSpaceBeforeNewGlideDecision.CommitComposing("hello"),
            QwertyEnglishAutoSpacePolicy.resolveBeforeNewGlide(
                autoSpaceAfterCommitPreference = false,
                isEligibleContext = false,
                qwertyGlideInputPreference = true,
                qwertyGlideCommitPreviousCandidateOnNewGlidePreference = true,
                qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference = false,
                inputString = "hello",
                stringInTail = "",
                currentQwertyRomajiModeForSession = false,
                firstCandidate = candidate("hello", type = QWERTY_GLIDE_CANDIDATE_TYPE, length = 5),
                currentQwertyGlideCompositionText = "hello",
                hasPendingAutoSpace = false,
            ),
        )
    }

    @Test
    fun eligibilityRejectsRomajiDirectCommitNonQwertyAndSpecialInputTypes() {
        assertTrue(
            QwertyEnglishAutoSpacePolicy.isEligibleContext(
                preferenceEnabled = true,
                qwertyMode = TenKeyQWERTYMode.TenKeyQWERTY,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                inputType = InputTypeForIME.Text,
            ),
        )
        assertTrue(
            QwertyEnglishAutoSpacePolicy.isEligibleContext(
                preferenceEnabled = true,
                qwertyMode = TenKeyQWERTYMode.AdaptiveQwerty,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                inputType = InputTypeForIME.TextMultiLine,
            ),
        )
        assertFalse(
            QwertyEnglishAutoSpacePolicy.isEligibleContext(
                preferenceEnabled = true,
                qwertyMode = TenKeyQWERTYMode.TenKeyQWERTYRomaji,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = true,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                inputType = InputTypeForIME.Text,
            ),
        )
        assertFalse(
            QwertyEnglishAutoSpacePolicy.isEligibleContext(
                preferenceEnabled = true,
                qwertyMode = TenKeyQWERTYMode.TenKeyQWERTY,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
                inputBehavior = ResolvedInputBehavior.DIRECT_COMMIT,
                inputType = InputTypeForIME.Text,
            ),
        )
        assertFalse(
            QwertyEnglishAutoSpacePolicy.isEligibleContext(
                preferenceEnabled = true,
                qwertyMode = TenKeyQWERTYMode.Default,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                inputType = InputTypeForIME.Text,
            ),
        )
        for (inputType in listOf(
            InputTypeForIME.None,
            InputTypeForIME.TypeNull,
            InputTypeForIME.TextUri,
            InputTypeForIME.TextEmailAddress,
            InputTypeForIME.TextWebEmailAddress,
            InputTypeForIME.TextPassword,
            InputTypeForIME.TextVisiblePassword,
            InputTypeForIME.TextWebPassword,
            InputTypeForIME.NumberPassword,
            InputTypeForIME.Number,
            InputTypeForIME.NumberSigned,
            InputTypeForIME.NumberDecimal,
            InputTypeForIME.Phone,
            InputTypeForIME.Datetime,
            InputTypeForIME.Date,
            InputTypeForIME.Time,
        )) {
            assertFalse(
                "Expected $inputType to be ineligible",
                QwertyEnglishAutoSpacePolicy.isEligibleContext(
                    preferenceEnabled = true,
                    qwertyMode = TenKeyQWERTYMode.TenKeyQWERTY,
                    inputMode = InputMode.ModeEnglish,
                    currentQwertyRomajiModeForSession = false,
                    inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                    inputType = inputType,
                ),
            )
        }
    }

    @Test
    fun openingBracketsAndNonEmptyTailDoNotAppendSpace() {
        assertFalse(QwertyEnglishAutoSpacePolicy.shouldInsertSpaceAfter("("))
        assertFalse(QwertyEnglishAutoSpacePolicy.shouldInsertSpaceAfter("["))
        assertFalse(QwertyEnglishAutoSpacePolicy.shouldInsertSpaceAfter("hello "))
        assertTrue(QwertyEnglishAutoSpacePolicy.shouldInsertSpaceAfter("I"))
        assertTrue(QwertyEnglishAutoSpacePolicy.shouldInsertSpaceAfter("word."))

        assertFalse(
            QwertyEnglishAutoSpacePolicy.shouldArmPendingSpaceAfterCandidateCommit(
                autoSpaceAfterCommitPreference = true,
                isEligibleContext = true,
                committedText = "hello",
                remainingTail = "tail",
                tailPromotedDuringCommit = false,
            ),
        )
        assertFalse(
            QwertyEnglishAutoSpacePolicy.shouldArmPendingSpaceAfterCandidateCommit(
                autoSpaceAfterCommitPreference = true,
                isEligibleContext = true,
                committedText = "hello",
                remainingTail = "",
                tailPromotedDuringCommit = true,
            ),
        )
        assertTrue(
            QwertyEnglishAutoSpacePolicy.shouldArmPendingSpaceAfterCandidateCommit(
                autoSpaceAfterCommitPreference = true,
                isEligibleContext = true,
                committedText = "hello",
                remainingTail = "",
                tailPromotedDuringCommit = false,
            ),
        )
    }

    @Test
    fun pendingSpaceClearsOnIneligibleContextHenkanOrTail() {
        assertEquals(
            QwertyEnglishAutoSpaceBeforeTapDecision.ClearPendingSpaceOnly,
            QwertyEnglishAutoSpacePolicy.resolveBeforeTapChar(
                autoSpaceAfterCommitPreference = false,
                isEligibleContext = false,
                tappedChar = 'a',
                inputString = "",
                stringInTail = "",
                isHenkan = false,
                isBunsetsuSessionActive = false,
                currentQwertyGlideCompositionText = null,
                hasPendingAutoSpace = true,
            ),
        )
        assertEquals(
            QwertyEnglishAutoSpaceBeforeTapDecision.ClearPendingSpaceOnly,
            QwertyEnglishAutoSpacePolicy.resolveBeforeTapChar(
                autoSpaceAfterCommitPreference = true,
                isEligibleContext = true,
                tappedChar = 'a',
                inputString = "",
                stringInTail = "",
                isHenkan = true,
                isBunsetsuSessionActive = false,
                currentQwertyGlideCompositionText = null,
                hasPendingAutoSpace = true,
            ),
        )
        assertEquals(
            QwertyEnglishAutoSpaceBeforeTapDecision.ClearPendingSpaceOnly,
            QwertyEnglishAutoSpacePolicy.resolveBeforeTapChar(
                autoSpaceAfterCommitPreference = true,
                isEligibleContext = true,
                tappedChar = 'a',
                inputString = "",
                stringInTail = "tail",
                isHenkan = false,
                isBunsetsuSessionActive = false,
                currentQwertyGlideCompositionText = null,
                hasPendingAutoSpace = true,
            ),
        )
        assertEquals(
            QwertyEnglishAutoSpaceBeforeNewGlideDecision.Skip,
            QwertyEnglishAutoSpacePolicy.resolveBeforeNewGlide(
                autoSpaceAfterCommitPreference = true,
                isEligibleContext = true,
                qwertyGlideInputPreference = true,
                qwertyGlideCommitPreviousCandidateOnNewGlidePreference = false,
                qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference = true,
                inputString = "I",
                stringInTail = "",
                currentQwertyRomajiModeForSession = false,
                firstCandidate = null,
                currentQwertyGlideCompositionText = null,
                hasPendingAutoSpace = false,
            ),
        )
    }

    private fun candidate(string: String, type: Byte, length: Int): Candidate =
        Candidate(string = string, type = type, length = length.toUByte(), score = 1000)
}
