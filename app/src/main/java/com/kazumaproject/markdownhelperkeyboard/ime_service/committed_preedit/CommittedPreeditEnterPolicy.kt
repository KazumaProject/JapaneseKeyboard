package com.kazumaproject.markdownhelperkeyboard.ime_service.committed_preedit

/** Enter key behavior when committed-preedit (underline-free) input has an open sentence. */
enum class CommittedPreeditEnterBehavior(val prefValue: String) {
    NEWLINE("newline"),
    COMMIT("commit"),
    SWIPE("swipe"),
    ;

    companion object {
        fun fromPreferenceValue(value: String?): CommittedPreeditEnterBehavior =
            entries.firstOrNull { it.prefValue == value } ?: NEWLINE
    }
}

/** Pure policy deciding Enter dispatch and presentation during committed-preedit input. */
object CommittedPreeditEnterPolicy {
    fun shouldDispatchEditorEnterAfterCommit(
        committedPreeditSessionActive: Boolean,
        behavior: CommittedPreeditEnterBehavior,
        isDownSwipe: Boolean,
        isForceNewLineAction: Boolean,
        hadRemainingTailAfterCommit: Boolean,
        isHenkanCandidateSelection: Boolean,
    ): Boolean {
        if (!committedPreeditSessionActive || hadRemainingTailAfterCommit || isHenkanCandidateSelection) {
            return false
        }
        if (isForceNewLineAction) {
            return true
        }
        return when (behavior) {
            CommittedPreeditEnterBehavior.NEWLINE -> true
            CommittedPreeditEnterBehavior.COMMIT -> false
            CommittedPreeditEnterBehavior.SWIPE -> isDownSwipe
        }
    }

    fun shouldUseEditorEnterPresentationWhileOpen(
        committedPreeditSessionActive: Boolean,
        behavior: CommittedPreeditEnterBehavior,
        hasTail: Boolean,
        isHenkan: Boolean,
    ): Boolean =
        committedPreeditSessionActive &&
            behavior == CommittedPreeditEnterBehavior.NEWLINE &&
            !hasTail &&
            !isHenkan
}
