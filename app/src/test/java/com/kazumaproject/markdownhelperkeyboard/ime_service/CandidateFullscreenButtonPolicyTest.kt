package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateFullscreenButtonPolicyTest {

    @Test
    fun showsButtonWhenEnabledNotFloatingSurfaceAndCandidatesExist() {
        assertTrue(
            CandidateFullscreenButtonPolicy.shouldShow(
                buttonEnabled = true,
                floatingCandidateSurfaceActive = false,
                hasExpandableCandidates = true,
            )
        )
    }

    @Test
    fun hidesButtonWhenSettingDisabled() {
        assertFalse(
            CandidateFullscreenButtonPolicy.shouldShow(
                buttonEnabled = false,
                floatingCandidateSurfaceActive = false,
                hasExpandableCandidates = true,
            )
        )
    }

    @Test
    fun hidesButtonWhenFloatingCandidateSurfaceIsActive() {
        assertFalse(
            CandidateFullscreenButtonPolicy.shouldShow(
                buttonEnabled = true,
                floatingCandidateSurfaceActive = true,
                hasExpandableCandidates = true,
            )
        )
    }

    @Test
    fun hidesButtonWhenNoExpandableCandidatesExist() {
        assertFalse(
            CandidateFullscreenButtonPolicy.shouldShow(
                buttonEnabled = true,
                floatingCandidateSurfaceActive = false,
                hasExpandableCandidates = false,
            )
        )
    }
}
