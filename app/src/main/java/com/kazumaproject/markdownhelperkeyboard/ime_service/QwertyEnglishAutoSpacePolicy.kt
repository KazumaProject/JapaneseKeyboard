package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME

sealed class QwertyEnglishAutoSpaceBeforeNewGlideDecision {
    data class CommitComposing(val commitText: String) : QwertyEnglishAutoSpaceBeforeNewGlideDecision()
    data object InsertPendingSpace : QwertyEnglishAutoSpaceBeforeNewGlideDecision()
    data object Skip : QwertyEnglishAutoSpaceBeforeNewGlideDecision()
}

sealed class QwertyEnglishAutoSpaceBeforeTapDecision {
    data class CommitGlideComposingAndReset(val commitText: String) : QwertyEnglishAutoSpaceBeforeTapDecision()
    data object InsertPendingSpace : QwertyEnglishAutoSpaceBeforeTapDecision()
    data object ClearPendingSpaceOnly : QwertyEnglishAutoSpaceBeforeTapDecision()
    data object None : QwertyEnglishAutoSpaceBeforeTapDecision()
}

object QwertyEnglishAutoSpacePolicy {

    private val SPACE_AFTER_PUNCTUATION = setOf(
        '.', ',', '!', '?', ';', ':', ')', ']', '}', '>', '%', '…',
    )

    private val INELIGIBLE_INPUT_TYPES = setOf(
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
    )

    fun isEligibleContext(
        preferenceEnabled: Boolean,
        qwertyMode: TenKeyQWERTYMode,
        inputMode: InputMode,
        currentQwertyRomajiModeForSession: Boolean,
        inputBehavior: ResolvedInputBehavior,
        inputType: InputTypeForIME,
    ): Boolean {
        if (!preferenceEnabled) return false
        if (inputMode != InputMode.ModeEnglish) return false
        if (currentQwertyRomajiModeForSession) return false
        if (qwertyMode != TenKeyQWERTYMode.TenKeyQWERTY &&
            qwertyMode != TenKeyQWERTYMode.TenKeyQWERTYRomaji &&
            qwertyMode != TenKeyQWERTYMode.AdaptiveQwerty
        ) {
            return false
        }
        if (inputBehavior == ResolvedInputBehavior.DIRECT_COMMIT) return false
        return inputType !in INELIGIBLE_INPUT_TYPES
    }

    fun shouldInsertSpaceAfter(previousText: String): Boolean {
        if (previousText.isEmpty()) return false
        val last = previousText.last()
        if (last.isWhitespace()) return false
        return last.isLetterOrDigit() || last in SPACE_AFTER_PUNCTUATION
    }

    fun shouldInsertSpaceBeforeNextChar(nextChar: Char): Boolean {
        return nextChar.isLetterOrDigit()
    }

    fun resolveBeforeNewGlide(
        autoSpaceAfterCommitPreference: Boolean,
        isEligibleContext: Boolean,
        qwertyGlideInputPreference: Boolean,
        qwertyGlideCommitPreviousCandidateOnNewGlidePreference: Boolean,
        qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference: Boolean,
        inputString: String,
        stringInTail: String,
        currentQwertyRomajiModeForSession: Boolean,
        firstCandidate: Candidate?,
        currentQwertyGlideCompositionText: String?,
        hasPendingAutoSpace: Boolean,
    ): QwertyEnglishAutoSpaceBeforeNewGlideDecision {
        if (!autoSpaceAfterCommitPreference || !isEligibleContext) {
            val legacy = QwertyGlideCommitPolicy.resolvePreviousGlideCommitDecision(
                qwertyGlideInputPreference = qwertyGlideInputPreference,
                qwertyGlideCommitPreviousCandidateOnNewGlidePreference =
                    qwertyGlideCommitPreviousCandidateOnNewGlidePreference,
                qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference =
                    qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference,
                inputString = inputString,
                stringInTail = stringInTail,
                currentQwertyRomajiModeForSession = currentQwertyRomajiModeForSession,
                firstCandidate = firstCandidate,
                currentQwertyGlideCompositionText = currentQwertyGlideCompositionText,
            )
            return when (legacy) {
                is QwertyGlidePreviousCandidateCommitDecision.Commit ->
                    QwertyEnglishAutoSpaceBeforeNewGlideDecision.CommitComposing(legacy.commitText)
                QwertyGlidePreviousCandidateCommitDecision.Skip ->
                    QwertyEnglishAutoSpaceBeforeNewGlideDecision.Skip
            }
        }

        if (qwertyGlideInputPreference &&
            qwertyGlideCommitPreviousCandidateOnNewGlidePreference &&
            inputString.isNotEmpty() &&
            stringInTail.isEmpty() &&
            !currentQwertyRomajiModeForSession
        ) {
            val commitText = if (shouldInsertSpaceAfter(inputString)) {
                "$inputString "
            } else {
                inputString
            }
            return QwertyEnglishAutoSpaceBeforeNewGlideDecision.CommitComposing(commitText)
        }

        if (inputString.isEmpty() && stringInTail.isEmpty() && hasPendingAutoSpace) {
            return QwertyEnglishAutoSpaceBeforeNewGlideDecision.InsertPendingSpace
        }

        return QwertyEnglishAutoSpaceBeforeNewGlideDecision.Skip
    }

    fun resolveBeforeTapChar(
        autoSpaceAfterCommitPreference: Boolean,
        isEligibleContext: Boolean,
        tappedChar: Char,
        inputString: String,
        stringInTail: String,
        isHenkan: Boolean,
        isBunsetsuSessionActive: Boolean,
        currentQwertyGlideCompositionText: String?,
        hasPendingAutoSpace: Boolean,
    ): QwertyEnglishAutoSpaceBeforeTapDecision {
        if (!autoSpaceAfterCommitPreference || !isEligibleContext) {
            return if (hasPendingAutoSpace) {
                QwertyEnglishAutoSpaceBeforeTapDecision.ClearPendingSpaceOnly
            } else {
                QwertyEnglishAutoSpaceBeforeTapDecision.None
            }
        }

        if (isHenkan || isBunsetsuSessionActive || stringInTail.isNotEmpty()) {
            return if (hasPendingAutoSpace) {
                QwertyEnglishAutoSpaceBeforeTapDecision.ClearPendingSpaceOnly
            } else {
                QwertyEnglishAutoSpaceBeforeTapDecision.None
            }
        }

        if (inputString.isNotEmpty() && currentQwertyGlideCompositionText == inputString) {
            val commitText = if (
                shouldInsertSpaceBeforeNextChar(tappedChar) &&
                shouldInsertSpaceAfter(inputString)
            ) {
                "$inputString "
            } else {
                inputString
            }
            return QwertyEnglishAutoSpaceBeforeTapDecision.CommitGlideComposingAndReset(commitText)
        }

        if (inputString.isEmpty() && hasPendingAutoSpace) {
            return if (shouldInsertSpaceBeforeNextChar(tappedChar)) {
                QwertyEnglishAutoSpaceBeforeTapDecision.InsertPendingSpace
            } else {
                QwertyEnglishAutoSpaceBeforeTapDecision.ClearPendingSpaceOnly
            }
        }

        return QwertyEnglishAutoSpaceBeforeTapDecision.None
    }

    fun shouldArmPendingSpaceAfterCandidateCommit(
        autoSpaceAfterCommitPreference: Boolean,
        isEligibleContext: Boolean,
        committedText: String,
        remainingTail: String,
        tailPromotedDuringCommit: Boolean,
    ): Boolean {
        return autoSpaceAfterCommitPreference &&
            isEligibleContext &&
            remainingTail.isEmpty() &&
            !tailPromotedDuringCommit &&
            shouldInsertSpaceAfter(committedText)
    }
}
