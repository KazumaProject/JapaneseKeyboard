package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding

import androidx.lifecycle.ViewModel

/**
 * Survives configuration changes (rotation, dark/light switch) without holding any
 * View or Context references so the pre-onboarding snapshot is never lost or overwritten
 * after a live trial apply.
 */
internal class UsabilityOnboardingViewModel : ViewModel() {
    var initialSnapshot: OnboardingSnapshot? = null
    var userEditedDraft: Boolean = false
    var initialLoadCompleted: Boolean = false
}
