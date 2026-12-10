package com.kazumaproject.markdownhelperkeyboard.ime_service

object CandidateFullscreenButtonPolicy {
    fun shouldShow(
        buttonEnabled: Boolean,
        floatingCandidateSurfaceActive: Boolean,
        hasExpandableCandidates: Boolean,
    ): Boolean = buttonEnabled && !floatingCandidateSurfaceActive && hasExpandableCandidates
}
