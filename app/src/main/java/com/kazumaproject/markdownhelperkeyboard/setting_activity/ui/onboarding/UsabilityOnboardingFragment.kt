package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding

import android.Manifest
import android.animation.ValueAnimator
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.AttrRes
import androidx.annotation.StringRes
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.kazumaproject.android.flexbox.FlexDirection
import com.kazumaproject.android.flexbox.FlexWrap
import com.kazumaproject.android.flexbox.FlexboxLayout
import com.kazumaproject.core.R as CoreR
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentUsabilityOnboardingBinding
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardPreviewTarget
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardPreviewView
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardTrialDialog
import com.kazumaproject.markdownhelperkeyboard.repository.ShortcutRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.IndependentKeyboardSize
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.IndependentKeyboardSizePreferences
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.IndependentKeyboardSizeTarget
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity.FlickSensitivityStudioView
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_selection.getKeyboardDisplayName
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.ConversionCursorRangePreviewView
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.ResponsiveSettingsLayout
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingsLoadStage
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.settingsIo
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider

@AndroidEntryPoint
class UsabilityOnboardingFragment : Fragment() {

    @Inject
    lateinit var appPreference: AppPreference

    @Inject
    lateinit var dictionaryOverrideStoreProvider: Provider<DictionaryOverrideStore>

    @Inject
    lateinit var shortcuts: Provider<ShortcutRepository>

    private var originalDraft: UsabilityOnboardingDraft? = null
    private var _binding: FragmentUsabilityOnboardingBinding? = null
    private val binding get() = _binding!!
    private val onboardingViewModel: UsabilityOnboardingViewModel by viewModels(
        factoryProducer = { ViewModelProvider.NewInstanceFactory() },
    )

    private lateinit var draft: UsabilityOnboardingDraft
    private var currentStep: OnboardingStep = OnboardingStep.PRESET
    private var fromFirstRun: Boolean = false
    private var appliedForTrial: Boolean = false
    private val hasInitialDraft: Boolean
        get() = fromFirstRun || onboardingViewModel.initialLoadCompleted || onboardingViewModel.userEditedDraft

    private var initJob: Job? = null
    private var applyJob: Job? = null
    private var toggleTestJob: Job? = null
    private var toggleBarAnimator: ValueAnimator? = null
    private var conversionCursorRangePreviewView: ConversionCursorRangePreviewView? = null
    private var activePreviewView: KeyboardPreviewView? = null
    private var activePreviewContainer: FrameLayout? = null
    private var activeFlickStudioView: FlickSensitivityStudioView? = null
    private var activeQwertyFlickStudioView: FlickSensitivityStudioView? = null
    private var activeExitDialog: AlertDialog? = null
    private var pendingPillScrollRunnable: Runnable? = null

    private var miniToggleCommitted: String = ""
    private var miniTogglePending: String = ""
    private var miniToggleIndex: Int = -1
    private var miniToggleCommittedView: TextView? = null
    private var miniTogglePendingView: TextView? = null
    private var miniToggleProgressView: LinearProgressIndicator? = null

    private val voicePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        runCatching {
            appPreference.voice_audio_permission_permanently_denied =
                if (granted) {
                    false
                } else {
                    !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                }
        }
        val ctx = context ?: return@registerForActivityResult
        Toast.makeText(
            ctx,
            if (granted) R.string.voice_keyboard_permission_granted_toast
            else R.string.voice_keyboard_permission_denied_toast,
            Toast.LENGTH_SHORT,
        ).show()
    }

    private val isTablet: Boolean
        get() = resources.getBoolean(CoreR.bool.isTablet)

    private val isLandscape: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private val isNightMode: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentUsabilityOnboardingBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ResponsiveSettingsLayout.applyCenteredMaxWidth(binding.onboardingContent)
        applyOrientationChrome()
        fromFirstRun = arguments?.getBoolean(ARG_FROM_FIRST_RUN, false) ?: false

        binding.btnOnboardingBack.setOnClickListener { handleBackNavigation() }
        binding.btnOnboardingSkip.setOnClickListener { handleSkip() }

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleBackNavigation()
                }
            },
        )

        if (savedInstanceState != null) {
            currentStep = savedInstanceState.getString(STATE_STEP)
                ?.let { name -> OnboardingStep.entries.firstOrNull { it.name == name } }
                ?: OnboardingStep.PRESET
            appliedForTrial = savedInstanceState.getBoolean(STATE_APPLIED_FOR_TRIAL, false)
            if (onboardingViewModel.initialSnapshot == null) {
                onboardingViewModel.initialSnapshot = savedInstanceState.getBundle(STATE_TRIAL_SNAPSHOT)
                    ?.let(::OnboardingSnapshot)
            }
            originalDraft = savedInstanceState.getBundle(STATE_ORIGINAL_DRAFT)?.let {
                UsabilityOnboardingDraft.fromBundle(it, isTablet, isNightMode)
            }
            savedInstanceState.getBundle(STATE_DRAFT)?.let { savedDraft ->
                draft = UsabilityOnboardingDraft.fromBundle(savedDraft, isTablet, isNightMode)
                onboardingViewModel.initialLoadCompleted = true
            }
        }
        if (!::draft.isInitialized) {
            onboardingViewModel.initialLoadCompleted = false
            onboardingViewModel.userEditedDraft = false
            draft = UsabilityOnboardingDraft.preset(OnboardingPresetId.STANDARD, isTablet, isNightMode)
        }
        renderAll()
        if (originalDraft == null && !appliedForTrial) {
            if (onboardingViewModel.initialLoadCompleted) onboardingViewModel.userEditedDraft = true
            loadInitialDraftAsync()
        } else {
            captureInitialSnapshotAsyncIfNeeded()
        }
    }

    private fun applyOrientationChrome() {
        if (!isLandscape) return
        binding.onboardingTopBar.minimumHeight = dp(44)
        binding.onboardingTopBar.setPadding(dp(8), dp(2), dp(8), dp(2))
        binding.onboardingStepPillsScroll.setPadding(dp(16), dp(0), dp(16), dp(4))
        binding.onboardingContent.setPadding(dp(16), dp(10), dp(16), dp(16))
        binding.textOnboardingTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        binding.onboardingFooter.setPadding(dp(16), dp(6), dp(16), dp(6))
    }

    private fun createApplier(): UsabilityOnboardingApplier {
        val ctx = requireContext().applicationContext
        return UsabilityOnboardingApplier(
            appPreference = appPreference,
            sharedPreferences = PreferenceManager.getDefaultSharedPreferences(ctx),
            dictionaryOverrideStore = dictionaryOverrideStoreProvider.get(),
        )
    }

    private fun captureInitialSnapshotAsyncIfNeeded() {
        if (onboardingViewModel.initialSnapshot != null || appliedForTrial) return
        val applier = createApplier()
        initJob?.cancel()
        initJob = viewLifecycleOwner.lifecycleScope.launch {
            val snapshot = settingsIo(SettingsLoadStage.PREFERENCES) { applier.captureSnapshot() }
            if (_binding != null && isAdded && onboardingViewModel.initialSnapshot == null && !appliedForTrial) {
                onboardingViewModel.initialSnapshot = snapshot
            }
        }
    }

    private fun loadInitialDraftAsync() {
        val applier = createApplier()
        val tablet = isTablet
        val night = isNightMode
        val rerankerSupported = CandidateRerankerProvider.isSupported
        initJob?.cancel()
        initJob = viewLifecycleOwner.lifecycleScope.launch {
            val loaded = settingsIo(SettingsLoadStage.PREFERENCES) {
                val snapshot = applier.captureSnapshot()
                val initialDraft = applier.readCurrentDraft(
                    isTablet = tablet,
                    isNightMode = night,
                    isRerankerSupported = rerankerSupported,
                )
                snapshot to initialDraft
            }
            if (_binding == null || !isAdded) return@launch
            if (onboardingViewModel.initialSnapshot == null && !appliedForTrial) {
                onboardingViewModel.initialSnapshot = loaded.first
            }
            originalDraft = loaded.second
            onboardingViewModel.initialLoadCompleted = true
            if (!onboardingViewModel.userEditedDraft) {
                if (!fromFirstRun) draft = loaded.second
                renderAll()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBundle(STATE_ORIGINAL_DRAFT, originalDraft?.toBundle())
        outState.putString(STATE_STEP, currentStep.name)
        outState.putBoolean(STATE_APPLIED_FOR_TRIAL, appliedForTrial)
        if (appliedForTrial) {
            outState.putBundle(STATE_TRIAL_SNAPSHOT, onboardingViewModel.initialSnapshot?.state)
        }
        // The initial standard preset is only a placeholder until the settings read completes.
        if (::draft.isInitialized && hasInitialDraft) {
            outState.putBundle(STATE_DRAFT, draft.toBundle())
        }
    }

    override fun onDestroyView() {
        activeExitDialog?.dismiss()
        activeExitDialog = null
        pendingPillScrollRunnable?.let { runnable ->
            _binding?.onboardingStepPillsScroll?.removeCallbacks(runnable)
        }
        pendingPillScrollRunnable = null
        cancelToggleTester()
        activeFlickStudioView?.clearCallbacks()
        activeFlickStudioView = null
        activeQwertyFlickStudioView?.clearCallbacks()
        activeQwertyFlickStudioView = null
        releaseActivePreview()
        releaseConversionCursorRangePreview()
        initJob?.cancel()
        initJob = null
        applyJob?.cancel()
        applyJob = null
        ResponsiveSettingsLayout.detach(_binding?.onboardingContent)
        super.onDestroyView()
        _binding = null
    }

    private fun cancelToggleTester() {
        toggleTestJob?.cancel()
        toggleTestJob = null
        toggleBarAnimator?.cancel()
        toggleBarAnimator?.removeAllUpdateListeners()
        toggleBarAnimator = null
        if (miniTogglePending.isNotEmpty()) {
            miniToggleCommitted = (miniToggleCommitted + miniTogglePending).takeLast(8)
            miniTogglePending = ""
            miniToggleIndex = -1
        }
        miniToggleCommittedView = null
        miniTogglePendingView = null
        miniToggleProgressView = null
    }

    private fun releaseActivePreview() {
        activePreviewView?.release()
        activePreviewView = null
        activePreviewContainer?.removeAllViews()
        activePreviewContainer = null
    }

    private fun releaseConversionCursorRangePreview() {
        conversionCursorRangePreviewView?.clearCallbacks()
        conversionCursorRangePreviewView = null
    }

    private fun handleBackNavigation() {
        if (currentStep.ordinal > 0) {
            goToStep(OnboardingStep.entries[currentStep.ordinal - 1])
            return
        }
        handleCancelOrExit()
    }

    private fun handleSkip() {
        handleCancelOrExit()
    }

    private fun handleCancelOrExit() {
        if (applyJob?.isActive == true) return
        if (!fromFirstRun && appliedForTrial && onboardingViewModel.initialSnapshot != null) {
            showTrialExitDialog()
            return
        }
        if (fromFirstRun) {
            completeAndLeave(applySettings = false)
        } else {
            leaveOnboarding()
        }
    }

    private fun showTrialExitDialog() {
        activeExitDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.onboarding_exit_trial_title)
            .setMessage(R.string.onboarding_exit_trial_message)
            .setPositiveButton(R.string.onboarding_exit_trial_restore) { _, _ ->
                restoreInitialSnapshot(leaveAfterRestore = true)
            }
            .setNegativeButton(R.string.onboarding_exit_trial_keep) { _, _ ->
                leaveOnboarding()
            }
            .setNeutralButton(R.string.onboarding_exit_trial_cancel, null)
            .create()
        dialog.setOnDismissListener {
            if (activeExitDialog === dialog) {
                activeExitDialog = null
            }
        }
        activeExitDialog = dialog
        dialog.show()
    }

    private fun goToStep(step: OnboardingStep) {
        if (currentStep != step) {
            if (currentStep == OnboardingStep.INPUT_FEEL) cancelToggleTester()
            if (currentStep == OnboardingStep.CONVERSION) releaseConversionCursorRangePreview()
            if (currentStep == OnboardingStep.FINISH_AND_TRY) releaseActivePreview()
            currentStep = step
        }
        renderAll()
        binding.onboardingScroll.scrollTo(0, 0)
    }

    private fun updateDraft(
        option: OnboardingOption? = null,
        transform: (UsabilityOnboardingDraft) -> UsabilityOnboardingDraft,
    ) {
        onboardingViewModel.userEditedDraft = true
        draft = transform(if (option != null) draft.editing(option) else draft).normalized(
            isTablet = isTablet,
            isNightMode = isNightMode,
            isRerankerSupported = CandidateRerankerProvider.isSupported,
        )
        renderAll()
    }

    private fun selectPreset(presetId: OnboardingPresetId) {
        // Partial styles need the values that will remain untouched, even after another trial.
        if (presetId in OnboardingPresetId.inputStyles && originalDraft == null) {
            viewLifecycleOwner.lifecycleScope.launch {
                initJob?.join()
                if (originalDraft != null && currentStep == OnboardingStep.PRESET) selectPreset(presetId)
            }
            return
        }
        onboardingViewModel.userEditedDraft = true
        draft = UsabilityOnboardingDraft.preset(
            id = presetId,
            current = originalDraft,
            isTablet = isTablet,
            isNightMode = isNightMode,
        )
        renderAll()
    }

    private fun setActionButtonsEnabled(enabled: Boolean) {
        val currentBinding = _binding ?: return
        currentBinding.btnOnboardingPrimary.isEnabled = enabled
        currentBinding.btnOnboardingSecondary.isEnabled = enabled
        currentBinding.btnOnboardingSkip.isEnabled = enabled
    }

    private fun UsabilityOnboardingDraft.previewTarget(): KeyboardPreviewTarget {
        val type = primaryKeyboardType()
        val japanese = type == KeyboardType.SUMIRE || type == KeyboardType.TENKEY ||
            type == KeyboardType.ADAPTIVE_TENKEY || type == KeyboardType.ROMAJI
        return KeyboardPreviewTarget(type, inputMode = if (japanese) InputMode.ModeJapanese else null)
    }

    private val OnboardingSnapshot.savedShortcuts: List<ShortcutType>?
        get() = state.getStringArrayList(STATE_SHORTCUTS)?.mapNotNull(ShortcutType::fromId)

    private suspend fun applySelection(
        applier: UsabilityOnboardingApplier,
        selection: UsabilityOnboardingDraft,
        tablet: Boolean,
        rerankerSupported: Boolean,
        completed: Boolean,
    ) {
        val snapshot = onboardingViewModel.initialSnapshot
        val replaceTrial = appliedForTrial
        if (selection.shortcutPrefix.isNotEmpty() && snapshot != null &&
            !snapshot.state.containsKey(STATE_SHORTCUTS)
        ) {
            val saved = shortcuts.get().getShortcutsForBackup()
            snapshot.state.putStringArrayList(STATE_SHORTCUTS, ArrayList(saved.map { it.id }))
        }
        if (!completed) appliedForTrial = true
        settingsIo(SettingsLoadStage.PREFERENCES) {
            // Partial presets must not inherit writes from an earlier, wider trial.
            if (replaceTrial && snapshot != null) applier.restoreSnapshot(snapshot)
            val original = snapshot?.savedShortcuts
            if (original != null) {
                val order = (selection.shortcutPrefix + original).distinct()
                shortcuts.get().updateShortcuts(order)
            }
            applier.applyDraft(selection, tablet, rerankerSupported, completed)
        }
    }

    private fun applyForTrialAndLaunch() {
        if (applyJob?.isActive == true) return
        val applier = createApplier()
        val tablet = isTablet
        val rerankerSupported = CandidateRerankerProvider.isSupported
        setActionButtonsEnabled(false)
        applyJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                // Finish capturing the original values before making any trial writes. Saving
                // state while the IO is in flight must also preserve the option to roll back.
                initJob?.join()
                val snapshotDraft = draft
                applySelection(applier, snapshotDraft, tablet, rerankerSupported, completed = false)
                if (_binding == null || !isAdded) return@launch
                renderFooter()
                renderStepContent()
                val owner = viewLifecycleOwner
                owner.lifecycleScope.launch {
                    owner.lifecycle.withResumed {
                        if (childFragmentManager.isStateSaved) return@withResumed
                        Toast.makeText(
                            requireContext(),
                            R.string.onboarding_applied_for_trial_toast,
                            Toast.LENGTH_SHORT,
                        ).show()
                        KeyboardTrialDialog.show(
                            childFragmentManager,
                            snapshotDraft.previewTarget(),
                        )
                    }
                }
            } finally {
                setActionButtonsEnabled(true)
            }
        }
    }

    private fun restoreInitialSnapshot(leaveAfterRestore: Boolean = false) {
        val snapshot = onboardingViewModel.initialSnapshot ?: return
        if (applyJob?.isActive == true) return
        initJob?.cancel()
        initJob = null
        val applier = createApplier()
        val tablet = isTablet
        val night = isNightMode
        val rerankerSupported = CandidateRerankerProvider.isSupported
        setActionButtonsEnabled(false)
        applyJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val restoredDraft = settingsIo(SettingsLoadStage.PREFERENCES) {
                    applier.restoreSnapshot(snapshot)
                    snapshot.savedShortcuts?.let { shortcuts.get().updateShortcuts(it) }
                    applier.readCurrentDraft(
                        isTablet = tablet,
                        isNightMode = night,
                        isRerankerSupported = rerankerSupported,
                    )
                }
                if (_binding == null || !isAdded) return@launch
                appliedForTrial = false
                draft = restoredDraft
                Toast.makeText(
                    requireContext(),
                    R.string.onboarding_restored_toast,
                    Toast.LENGTH_SHORT,
                ).show()
                if (leaveAfterRestore) {
                    leaveOnboarding()
                } else {
                    renderAll()
                }
            } finally {
                setActionButtonsEnabled(true)
            }
        }
    }

    private fun completeAndLeave(applySettings: Boolean) {
        if (applyJob?.isActive == true) return
        val applier = createApplier()
        val tablet = isTablet
        val rerankerSupported = CandidateRerankerProvider.isSupported
        setActionButtonsEnabled(false)
        applyJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                if (applySettings) initJob?.join()
                val snapshotDraft = draft
                if (applySettings) {
                    applySelection(applier, snapshotDraft, tablet, rerankerSupported, completed = true)
                } else {
                    settingsIo(SettingsLoadStage.PREFERENCES) {
                        appPreference.usability_onboarding_completed_preference = true
                    }
                }
                if (_binding == null || !isAdded) return@launch
                leaveOnboarding()
            } finally {
                setActionButtonsEnabled(true)
            }
        }
    }

    private fun leaveOnboarding() {
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (!fromFirstRun && navController.previousBackStackEntry != null) {
            navController.popBackStack()
            return
        }
        val homeId = if (appPreference.setting_use_new_home_screen_preference) {
            R.id.navigation_setting
        } else {
            R.id.settingMainFragment
        }
        val options = NavOptions.Builder()
            .setLaunchSingleTop(true)
            .setPopUpTo(R.id.usabilityOnboardingFragment, true)
            .build()
        runCatching { navController.navigate(homeId, null, options) }
    }

    private fun renderAll() {
        if (_binding == null) return
        renderHeader()
        renderStepPills()
        renderStepContent()
        renderFooter()
    }

    private fun renderHeader() {
        val isComplete = currentStep == OnboardingStep.COMPLETE
        binding.textOnboardingStepCounter.text = if (isComplete) {
            getString(R.string.onboarding_step_complete_counter)
        } else {
            getString(
                R.string.onboarding_step_counter,
                currentStep.ordinal + 1,
                OnboardingStep.configurableCount,
            )
        }
        val progress = (((currentStep.ordinal + 1).toFloat() / OnboardingStep.entries.size) * 100f)
            .toInt()
            .coerceIn(0, 100)
        binding.progressOnboarding.setProgressCompat(progress, true)

        binding.btnOnboardingBack.text = if (currentStep == OnboardingStep.PRESET) {
            getString(R.string.onboarding_close)
        } else {
            getString(R.string.onboarding_back)
        }
        binding.btnOnboardingBack.visibility =
            if (currentStep == OnboardingStep.PRESET && fromFirstRun) View.INVISIBLE else View.VISIBLE
        binding.btnOnboardingSkip.visibility =
            if (isComplete) View.INVISIBLE else View.VISIBLE

        binding.textOnboardingTitle.setText(currentStep.titleRes)
        binding.textOnboardingSubtitle.setText(currentStep.subtitleRes)
    }

    private fun renderStepPills() {
        val container = binding.onboardingStepPills
        container.removeAllViews()
        var activePill: View? = null
        OnboardingStep.entries.forEachIndexed { index, step ->
            val selected = step == currentStep
            val pill = MaterialCardView(requireContext()).apply {
                radius = dp(999).toFloat()
                cardElevation = 0f
                strokeWidth = if (selected) 0 else dp(1).coerceAtLeast(1)
                strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
                setCardBackgroundColor(
                    resolveColor(
                        if (selected) AppCompatR.attr.colorPrimary
                        else MaterialR.attr.colorSurfaceContainerLow,
                    ),
                )
                minimumHeight = dp(36)
                isClickable = true
                isFocusable = true
                setOnClickListener { goToStep(step) }
                addView(
                    TextView(context).apply {
                        text = if (step == OnboardingStep.COMPLETE) {
                            getString(step.shortTitleRes)
                        } else {
                            "${index + 1}. ${getString(step.shortTitleRes)}"
                        }
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        setTextColor(
                            resolveColor(
                                if (selected) MaterialR.attr.colorOnPrimary
                                else MaterialR.attr.colorOnSurfaceVariant,
                            ),
                        )
                        setPadding(dp(12), dp(8), dp(12), dp(8))
                    },
                )
            }
            if (selected) activePill = pill
            container.addView(
                pill,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (index > 0) marginStart = dp(6)
                },
            )
        }
        pendingPillScrollRunnable?.let { runnable ->
            binding.onboardingStepPillsScroll.removeCallbacks(runnable)
        }
        pendingPillScrollRunnable = null
        activePill?.let { target ->
            val runnable = Runnable {
                pendingPillScrollRunnable = null
                val currentBinding = _binding ?: return@Runnable
                val scrollX = (target.left - dp(16)).coerceAtLeast(0)
                currentBinding.onboardingStepPillsScroll.smoothScrollTo(scrollX, 0)
            }
            pendingPillScrollRunnable = runnable
            binding.onboardingStepPillsScroll.post(runnable)
        }
    }

    private fun renderFooter() {
        when (currentStep) {
            OnboardingStep.PRESET -> {
                binding.btnOnboardingSecondary.isVisible = true
                binding.btnOnboardingSecondary.setText(R.string.onboarding_action_quick_try)
                binding.btnOnboardingSecondary.setOnClickListener {
                    goToStep(OnboardingStep.FINISH_AND_TRY)
                }
                binding.btnOnboardingPrimary.setText(R.string.onboarding_action_customize_from_preset)
                binding.btnOnboardingPrimary.setOnClickListener {
                    goToStep(OnboardingStep.KEYBOARDS)
                }
            }

            OnboardingStep.COMPLETE -> {
                binding.btnOnboardingSecondary.isVisible = true
                binding.btnOnboardingSecondary.setText(R.string.onboarding_action_reedit)
                binding.btnOnboardingSecondary.setOnClickListener {
                    goToStep(OnboardingStep.PRESET)
                }
                binding.btnOnboardingPrimary.setText(R.string.onboarding_action_finish)
                binding.btnOnboardingPrimary.setOnClickListener {
                    completeAndLeave(applySettings = true)
                }
            }

            else -> {
                binding.btnOnboardingSecondary.isVisible = true
                binding.btnOnboardingSecondary.setText(R.string.onboarding_prev)
                binding.btnOnboardingSecondary.setOnClickListener {
                    goToStep(OnboardingStep.entries[currentStep.ordinal - 1])
                }
                binding.btnOnboardingPrimary.setText(
                    if (currentStep == OnboardingStep.FINISH_AND_TRY) {
                        R.string.onboarding_action_review_summary
                    } else {
                        R.string.onboarding_next
                    },
                )
                binding.btnOnboardingPrimary.setOnClickListener {
                    goToStep(OnboardingStep.entries[currentStep.ordinal + 1])
                }
            }
        }
    }

    private fun renderStepContent() {
        cancelToggleTester()
        activeFlickStudioView?.clearCallbacks()
        activeFlickStudioView = null
        activeQwertyFlickStudioView?.clearCallbacks()
        activeQwertyFlickStudioView = null
        releaseActivePreview()
        releaseConversionCursorRangePreview()
        val container = binding.onboardingStepContainer
        // Changing an option rebuilds the step. Keep the guides' selection and one-shot demos.
        val guideCard = container.findViewById<View>(R.id.bunsetsu_cursor_guide)?.parent as? MaterialCardView
        val editBarGuideCard = container.findViewById<View>(R.id.bunsetsu_edit_bar_guide)?.parent as? MaterialCardView
        val committedGuideCard = container.findViewById<View>(R.id.committed_preedit_guide)?.parent as? MaterialCardView
        container.removeAllViews()

        // Choosing a preset is explicit. Other edits need the user's actual settings as a base.
        if (!hasInitialDraft && currentStep != OnboardingStep.PRESET) {
            container.addView(createInfoBanner(getString(R.string.settings_loading)))
            return
        }
        when (currentStep) {
            OnboardingStep.PRESET -> buildPresetStep(container)
            OnboardingStep.KEYBOARDS -> buildKeyboardsStep(container)
            OnboardingStep.INPUT_FEEL -> buildInputFeelStep(container)
            OnboardingStep.CONVERSION -> buildConversionStep(container, guideCard, editBarGuideCard, committedGuideCard)
            OnboardingStep.CANDIDATE_BAR -> buildCandidateBarStep(container)
            OnboardingStep.DICTIONARIES -> buildDictionariesStep(container)
            OnboardingStep.FINISH_AND_TRY -> buildFinishAndTryStep(container)
            OnboardingStep.COMPLETE -> buildCompleteStep(container)
        }
    }

    // -------------------------------------------------------------------------
    // Step 0: Preset Selection
    // -------------------------------------------------------------------------
    private fun buildPresetStep(container: LinearLayout) {
        val ctx = requireContext()
        var firstCard = true
        if (draft.selectedPreset == OnboardingPresetId.CUSTOM) {
            container.addView(
                createInfoBanner(getString(R.string.onboarding_preset_custom_desc)),
                verticalCardParams(topDp = 0),
            )
            firstCard = false
        }
        OnboardingPresetId.selectable.forEach { presetId ->
            if (presetId == OnboardingPresetId.gestureStyles.first()) {
                container.addView(createSectionHeader(getString(R.string.onboarding_input_styles_heading)), verticalCardParams(20))
                container.addView(createInfoBanner(getString(R.string.onboarding_input_styles_note)), verticalCardParams(8))
            }
            val selected = hasInitialDraft && draft.selectedPreset == presetId
            val titleColor = resolveColor(
                if (selected) MaterialR.attr.colorOnPrimaryContainer
                else MaterialR.attr.colorOnSurface,
            )
            val subtitleColor = resolveColor(
                if (selected) MaterialR.attr.colorOnPrimaryContainer
                else MaterialR.attr.colorOnSurfaceVariant,
            )
            val card = createSelectableCard(selected = selected) {
                selectPreset(presetId)
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                setPadding(dp(14), dp(14), dp(14), dp(14))
            }
            row.addView(
                OnboardingPresetThumbnailView(ctx, presetId),
                LinearLayout.LayoutParams(dp(64), dp(58)).apply {
                    marginEnd = dp(12)
                    topMargin = dp(2)
                },
            )
            val details = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }
            val titleRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(
                TextView(ctx).apply {
                    setText(presetId.titleRes)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(titleColor)
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            titleRow.addView(
                createTagBadge(getString(presetId.tagRes), highlighted = selected),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(8) },
            )
            details.addView(titleRow)

            details.addView(
                TextView(ctx).apply {
                    setText(presetId.descriptionRes)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(subtitleColor)
                    if (selected) alpha = 0.88f
                    setPadding(0, dp(4), 0, 0)
                },
            )

            val chipRow = createHighlightGrid(presetId.highlightResIds.map { getString(it) })
            details.addView(
                chipRow,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) },
            )

            row.addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(row)
            card.contentDescription = "${getString(presetId.titleRes)} ${getString(presetId.descriptionRes)}"
            ViewCompat.setStateDescription(card, if (selected) getString(R.string.keyboard_skin_selected) else null)
            container.addView(card, verticalCardParams(topDp = if (firstCard) 0 else 10))
            firstCard = false
        }
    }

    // -------------------------------------------------------------------------
    // Step 1: Keyboard Layouts
    // -------------------------------------------------------------------------
    private fun buildKeyboardsStep(container: LinearLayout) {
        val ctx = requireContext()
        if (isTablet) {
            val bannerCard = createOutlinedCard(highlighted = true)
            val bannerRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }
            bannerRow.addView(
                TextView(ctx).apply {
                    setText(R.string.onboarding_tablet_recommend_text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(resolveColor(MaterialR.attr.colorOnPrimaryContainer))
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                },
            )
            bannerRow.addView(
                MaterialButton(ctx).apply {
                    setText(R.string.onboarding_tablet_recommend_action)
                    minHeight = dp(40)
                    setOnClickListener {
                        updateDraft(OnboardingOption.KEYBOARDS) {
                            it.copy(keyboards = (it.keyboards + listOf(KeyboardType.GOJUON, KeyboardType.SPLIT)).distinct())
                        }
                    }
                },
            )
            bannerCard.addView(bannerRow)
            container.addView(bannerCard, verticalCardParams(topDp = 0))
        }

        UsabilityOnboardingDraft.selectableKeyboards.forEachIndexed { idx, kbType ->
            val enabled = kbType in draft.keyboards
            val card = createSelectableCard(selected = enabled) {
                toggleKeyboardType(kbType)
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(60)
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }
            val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(
                TextView(ctx).apply {
                    text = ctx.getKeyboardDisplayName(kbType)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(
                        resolveColor(
                            if (enabled) MaterialR.attr.colorOnPrimaryContainer
                            else MaterialR.attr.colorOnSurface,
                        ),
                    )
                },
            )
            texts.addView(
                TextView(ctx).apply {
                    setText(keyboardDescriptionRes(kbType))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(
                        resolveColor(
                            if (enabled) MaterialR.attr.colorOnPrimaryContainer
                            else MaterialR.attr.colorOnSurfaceVariant,
                        ),
                    )
                    if (enabled) alpha = 0.88f
                    setPadding(0, dp(2), 0, 0)
                },
            )
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(createCheckBadge(checked = enabled))
            card.addView(row)
            ViewCompat.setStateDescription(card, if (enabled) getString(R.string.setting_status_enabled) else getString(R.string.setting_status_disabled))
            container.addView(
                card,
                verticalCardParams(topDp = if (idx == 0 && !isTablet) 0 else 8),
            )
        }

        if (draft.hasTenkey()) {
            container.addView(
                createSwitchCard(
                    title = getString(R.string.onboarding_tenkey_english_qwerty_title),
                    summary = getString(R.string.onboarding_tenkey_english_qwerty_desc),
                    checked = draft.tenkeyEnglishQwerty,
                ) { checked ->
                    updateDraft(OnboardingOption.TENKEY_ENGLISH_QWERTY) { it.copy(tenkeyEnglishQwerty = checked) }
                },
                verticalCardParams(topDp = 14),
            )
        }

        if (draft.keyboards.any { it !in UsabilityOnboardingDraft.selectableKeyboards }) {
            container.addView(
                createInfoBanner(getString(R.string.onboarding_extra_keyboards_preserved_note)),
                verticalCardParams(topDp = 10),
            )
        }
    }

    private fun toggleKeyboardType(type: KeyboardType) {
        val current = draft.keyboards
        if (type in current) {
            if (current.size <= 1) {
                Toast.makeText(requireContext(), R.string.settings_keyboard_last_required, Toast.LENGTH_SHORT).show()
                return
            }
            val next = current.filter { it != type }
            if (next.singleOrNull() == KeyboardType.VOICE) {
                Toast.makeText(requireContext(), R.string.voice_keyboard_only_voice_warning, Toast.LENGTH_LONG).show()
            }
            updateDraft(OnboardingOption.KEYBOARDS) { it.copy(keyboards = next) }
        } else {
            if (type == KeyboardType.VOICE) {
                requestVoicePermissionIfNeeded()
            }
            updateDraft(OnboardingOption.KEYBOARDS) { it.copy(keyboards = (current + type).distinct()) }
        }
    }

    private fun requestVoicePermissionIfNeeded() {
        val ctx = context ?: return
        val granted = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            runCatching { appPreference.voice_audio_permission_requested_once = true }
            voicePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            runCatching { appPreference.voice_audio_permission_permanently_denied = false }
        }
    }

    @StringRes
    private fun keyboardDescriptionRes(type: KeyboardType): Int = when (type) {
        KeyboardType.TENKEY -> R.string.onboarding_kb_tenkey_desc
        KeyboardType.ADAPTIVE_TENKEY -> R.string.onboarding_kb_fit_tenkey_desc
        KeyboardType.QWERTY -> R.string.onboarding_kb_qwerty_desc
        KeyboardType.ROMAJI -> R.string.onboarding_kb_romaji_desc
        KeyboardType.QWERTY_MODELESS -> R.string.onboarding_kb_qwerty_modeless_desc
        KeyboardType.ADAPTIVE_QWERTY -> R.string.onboarding_kb_fit_qwerty_desc
        KeyboardType.SUMIRE -> R.string.onboarding_kb_sumire_desc
        KeyboardType.GOJUON -> R.string.onboarding_kb_gojuon_desc
        KeyboardType.SPLIT -> R.string.onboarding_kb_split_desc
        KeyboardType.VOICE -> R.string.onboarding_kb_voice_desc
        else -> R.string.onboarding_kb_tenkey_desc
    }

    // -------------------------------------------------------------------------
    // Step 2: Input Mode & Touch Feel
    // -------------------------------------------------------------------------
    private fun buildInputFeelStep(container: LinearLayout) {
        val ctx = requireContext()

        if (draft.hasTenkeyFamily()) {
            container.addView(createSectionHeader(getString(R.string.onboarding_section_kana_input)), verticalCardParams(topDp = 0))

            // 2-card Flick-only vs Toggle choice
            val modeRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            modeRow.addView(
                createChoiceTileCard(
                    title = getString(R.string.onboarding_mode_flick_only_title),
                    subtitle = getString(R.string.onboarding_mode_flick_only_desc),
                    selected = draft.flickOnly,
                ) { updateDraft(OnboardingOption.FLICK_ONLY) { it.copy(flickOnly = true) } },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(5) },
            )
            modeRow.addView(
                createChoiceTileCard(
                    title = getString(R.string.onboarding_mode_toggle_title),
                    subtitle = getString(R.string.onboarding_mode_toggle_desc),
                    selected = !draft.flickOnly,
                ) { updateDraft(OnboardingOption.FLICK_ONLY) { it.copy(flickOnly = false) } },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(5) },
            )
            container.addView(modeRow, verticalCardParams(topDp = 8))

            // Conditional: Toggle timeout slider + live interactive tester
            if (!draft.flickOnly) {
                container.addView(buildToggleTimeoutCard(), verticalCardParams(topDp = 10))
            }

            // Flick sensitivity studio (Plan A live radar + brand-free presets + collapsible Plan C)
            container.addView(buildFlickSensitivityCard(), verticalCardParams(topDp = 10))

            // Keymap guide
            container.addView(
                createSwitchCard(
                    title = getString(R.string.onboarding_keymap_guide_title),
                    summary = getString(R.string.onboarding_keymap_guide_desc),
                    checked = draft.keymapGuide,
                ) { checked -> updateDraft(OnboardingOption.KEYMAP_GUIDE) { it.copy(keymapGuide = checked) } },
                verticalCardParams(topDp = 10),
            )
        }

        if (KeyboardType.SUMIRE in draft.keyboards) {
            container.addView(createSectionHeader(getString(R.string.onboarding_section_sumire_input)), verticalCardParams(topDp = 14))
            val methods = listOf(
                "toggle" to R.string.onboarding_sumire_method_toggle,
                "flick" to R.string.onboarding_sumire_method_flick,
                "switch-mode-effective" to R.string.onboarding_sumire_method_cursor,
            )
            container.addView(
                createSegmentCard(
                    title = getString(R.string.sumire_input_method_title),
                    options = methods.map { getString(it.second) },
                    selectedIndex = methods.indexOfFirst { it.first == draft.sumireInputMethod }.coerceAtLeast(0),
                ) { index ->
                    updateDraft(OnboardingOption.SUMIRE_INPUT_METHOD) { it.copy(sumireInputMethod = methods[index].first) }
                },
                verticalCardParams(topDp = 8),
            )
        }

        if (draft.hasQwertyFamily()) {
            container.addView(createSectionHeader(getString(R.string.onboarding_section_qwerty_input)), verticalCardParams(topDp = 14))
            container.addView(
                createSwitchCard(
                    title = getString(R.string.onboarding_qwerty_glide_title),
                    summary = getString(R.string.onboarding_qwerty_glide_desc),
                    checked = draft.qwertyGlide,
                ) { checked -> updateDraft(OnboardingOption.QWERTY_GLIDE) { it.copy(qwertyGlide = checked) } },
                verticalCardParams(topDp = 8),
            )
            container.addView(
                createSwitchCard(
                    title = getString(R.string.onboarding_qwerty_number_row_title),
                    summary = getString(R.string.onboarding_qwerty_number_row_desc),
                    checked = draft.qwertyNumberRow,
                ) { checked -> updateDraft(OnboardingOption.QWERTY_NUMBER_ROW) { it.copy(qwertyNumberRow = checked) } },
                verticalCardParams(topDp = 8),
            )
            container.addView(buildQwertyFlickSensitivityCard(), verticalCardParams(topDp = 10))
        }

        container.addView(createSectionHeader(getString(R.string.onboarding_section_editing)), verticalCardParams(topDp = 14))
        container.addView(
            createSwitchCard(
                title = getString(R.string.onboarding_space_cursor_title),
                summary = getString(R.string.onboarding_space_cursor_desc),
                checked = draft.spaceSwipeCursor,
            ) { checked -> updateDraft(OnboardingOption.SPACE_SWIPE_CURSOR) { it.copy(spaceSwipeCursor = checked) } },
            verticalCardParams(topDp = 8),
        )
        container.addView(
            createSwitchCard(
                title = getString(R.string.onboarding_delete_flick_title),
                summary = getString(R.string.onboarding_delete_flick_desc),
                checked = draft.deleteLeftFlick,
            ) { checked -> updateDraft(OnboardingOption.DELETE_LEFT_FLICK) { it.copy(deleteLeftFlick = checked) } },
            verticalCardParams(topDp = 8),
        )
    }

    private fun buildFlickSensitivityCard(): View {
        val ctx = requireContext()
        activeFlickStudioView?.clearCallbacks()
        val card = MaterialCardView(ctx).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1).coerceAtLeast(1)
            strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
            setCardBackgroundColor(resolveColor(MaterialR.attr.colorSurfaceContainerLow))
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        box.addView(
            TextView(ctx).apply {
                setText(R.string.onboarding_flick_sensitivity_title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) },
        )
        val studio = FlickSensitivityStudioView(
            context = ctx,
            compactForOnboarding = true,
            availableSurfaces = listOf(
                com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity.FlickPreviewSurface.TENKEY,
                com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity.FlickPreviewSurface.SUMIRE_CUSTOM,
                com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity.FlickPreviewSurface.GOJUON,
            ),
        ).apply {
            bindState(
                sensitivity = draft.effectiveFlickSensitivity(),
                shape = draft.flickThresholdShape,
                profile = draft.flickGestureProfile,
            )
            onStateChanged = { next ->
                onboardingViewModel.userEditedDraft = true
                draft = draft
                    .editing(OnboardingOption.FLICK_SENSITIVITY)
                    .editing(OnboardingOption.FLICK_CUSTOMIZATION)
                    .copy(
                        flickSensitivity = OnboardingFlickSensitivity.fromPreferenceValue(next.sensitivity),
                        flickSensitivityValue = next.sensitivity,
                        flickThresholdShape = next.shape,
                        flickGestureProfile = next.profile,
                    )
                    .normalized(
                        isTablet = isTablet,
                        isNightMode = isNightMode,
                        isRerankerSupported = CandidateRerankerProvider.isSupported,
                    )
            }
        }
        activeFlickStudioView = studio
        box.addView(
            studio,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        card.addView(box)
        return card
    }

    private fun buildQwertyFlickSensitivityCard(): View {
        val ctx = requireContext()
        activeQwertyFlickStudioView?.clearCallbacks()
        val card = MaterialCardView(ctx).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1).coerceAtLeast(1)
            strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
            setCardBackgroundColor(resolveColor(MaterialR.attr.colorSurfaceContainerLow))
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        box.addView(
            TextView(ctx).apply {
                setText(R.string.onboarding_qwerty_flick_sensitivity_title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) },
        )
        val studio = FlickSensitivityStudioView(
            context = ctx,
            compactForOnboarding = true,
            availableSurfaces = listOf(
                com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity.FlickPreviewSurface.QWERTY,
            ),
        ).apply {
            bindState(
                sensitivity = draft.qwertyFlickSettings.sensitivity,
                shape = draft.qwertyFlickSettings.thresholdShape,
                profile = draft.qwertyFlickSettings.profile,
            )
            onStateChanged = { next ->
                onboardingViewModel.userEditedDraft = true
                draft = draft
                    .editing(OnboardingOption.QWERTY_FLICK_SENSITIVITY)
                    .copy(
                        qwertyFlickSettings = com.kazumaproject.core.domain.flick.FlickSurfaceSettings(
                            sensitivity = next.sensitivity,
                            thresholdShape = next.shape,
                            profile = next.profile,
                        ).normalized(),
                    )
                    .normalized(
                        isTablet = isTablet,
                        isNightMode = isNightMode,
                        isRerankerSupported = CandidateRerankerProvider.isSupported,
                    )
            }
        }
        activeQwertyFlickStudioView = studio
        box.addView(
            studio,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        card.addView(box)
        return card
    }

    private fun buildToggleTimeoutCard(): View {
        val ctx = requireContext()
        val card = createOutlinedCard(highlighted = false).apply {
            strokeColor = resolveColor(AppCompatR.attr.colorPrimary)
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(ctx).apply {
                setText(R.string.onboarding_toggle_timeout_title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val msReadout = TextView(ctx).apply {
            text = getString(R.string.settings_value_ms, draft.toggleTimeMs)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(resolveColor(AppCompatR.attr.colorPrimary))
        }
        header.addView(msReadout)
        box.addView(header)

        // Preset buttons
        val presets = listOf(
            400 to R.string.onboarding_toggle_fast,
            700 to R.string.onboarding_toggle_standard,
            1000 to R.string.onboarding_toggle_slow,
        )
        val presetButtons = mutableListOf<Pair<Int, MaterialButton>>()
        val presetRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val slider = Slider(ctx).apply {
            valueFrom = UsabilityOnboardingDraft.MIN_TOGGLE_MS.toFloat()
            valueTo = UsabilityOnboardingDraft.MAX_TOGGLE_MS.toFloat()
            stepSize = UsabilityOnboardingDraft.TOGGLE_STEP_MS.toFloat()
            value = draft.snappedToggleTimeMs().toFloat()
        }

        fun stylePresetButtons(selectedMs: Int) {
            presetButtons.forEach { (ms, button) ->
                val active = ms == selectedMs
                button.backgroundTintList = ColorStateList.valueOf(
                    resolveColor(
                        if (active) AppCompatR.attr.colorPrimary
                        else MaterialR.attr.colorSurfaceContainerHigh,
                    ),
                )
                button.setTextColor(
                    resolveColor(
                        if (active) MaterialR.attr.colorOnPrimary
                        else MaterialR.attr.colorOnSurface,
                    ),
                )
            }
        }

        presets.forEachIndexed { idx, (ms, labelRes) ->
            val btn = MaterialButton(ctx, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
                setText(labelRes)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                insetTop = 0
                insetBottom = 0
                setPadding(dp(6), dp(6), dp(6), dp(6))
                minHeight = dp(40)
                setOnClickListener {
                    onboardingViewModel.userEditedDraft = true
                    draft = draft.editing(OnboardingOption.TOGGLE_TIME).copy(toggleTimeMs = ms).normalized(
                        isTablet = isTablet,
                        isNightMode = isNightMode,
                        isRerankerSupported = CandidateRerankerProvider.isSupported,
                    )
                    msReadout.text = getString(R.string.settings_value_ms, ms)
                    slider.value = ms.toFloat()
                    stylePresetButtons(ms)
                }
            }
            presetButtons.add(ms to btn)
            presetRow.addView(
                btn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                },
            )
        }
        stylePresetButtons(draft.toggleTimeMs)
        box.addView(
            presetRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) },
        )

        slider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                val ms = value.toInt()
                onboardingViewModel.userEditedDraft = true
                draft = draft.editing(OnboardingOption.TOGGLE_TIME).copy(toggleTimeMs = ms).normalized(
                    isTablet = isTablet,
                    isNightMode = isNightMode,
                    isRerankerSupported = CandidateRerankerProvider.isSupported,
                )
                msReadout.text = getString(R.string.settings_value_ms, ms)
                stylePresetButtons(ms)
            }
        }
        box.addView(
            slider,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )

        // Divider + Interactive Mini Toggle Tester
        box.addView(
            View(ctx).apply { setBackgroundColor(resolveColor(MaterialR.attr.colorOutlineVariant)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1)).apply {
                topMargin = dp(8)
                bottomMargin = dp(10)
            },
        )

        val testerHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        testerHeader.addView(
            TextView(ctx).apply {
                setText(R.string.onboarding_toggle_tester_hint)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        testerHeader.addView(
            MaterialButton(ctx, null, AppCompatR.attr.borderlessButtonStyle).apply {
                setText(R.string.onboarding_toggle_tester_clear)
                minWidth = dp(48)
                minHeight = dp(36)
                insetTop = 0
                insetBottom = 0
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setOnClickListener { clearMiniToggleTester() }
            },
        )
        box.addView(testerHeader)

        val testerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tapBtn = MaterialButton(ctx).apply {
            setText(R.string.onboarding_toggle_tester_button)
            minHeight = dp(48)
            setOnClickListener { triggerMiniToggleTap(it) }
        }
        testerRow.addView(
            tapBtn,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(12) },
        )

        val testerRight = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val committedTv = TextView(ctx).apply {
            text = miniToggleCommitted
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
            maxLines = 1
        }
        val pendingTv = TextView(ctx).apply {
            text = miniTogglePending.ifEmpty {
                if (miniToggleCommitted.isEmpty()) getString(R.string.onboarding_toggle_tester_placeholder) else ""
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(
                resolveColor(
                    if (miniTogglePending.isNotEmpty()) AppCompatR.attr.colorPrimary
                    else MaterialR.attr.colorOnSurfaceVariant,
                ),
            )
        }
        miniToggleCommittedView = committedTv
        miniTogglePendingView = pendingTv
        val readoutBox = MaterialCardView(ctx).apply {
            radius = dp(10).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1).coerceAtLeast(1)
            strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
            setCardBackgroundColor(resolveColor(MaterialR.attr.colorSurface))
            addView(
                LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(38)
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    addView(committedTv)
                    addView(pendingTv)
                },
            )
        }
        testerRight.addView(
            readoutBox,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        val progress = LinearProgressIndicator(ctx).apply {
            max = 1000
            progress = 0
            trackThickness = dp(4)
            trackCornerRadius = dp(4)
        }
        miniToggleProgressView = progress
        testerRight.addView(
            progress,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) },
        )

        testerRow.addView(testerRight, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(
            testerRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )

        card.addView(box)
        return card
    }

    private fun triggerMiniToggleTap(view: View) {
        if (draft.vibration) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (draft.keySound) view.playSoundEffect(SoundEffectConstants.CLICK)

        val chars = MINI_TOGGLE_CHARS
        miniToggleIndex = (miniToggleIndex + 1) % chars.size
        miniTogglePending = chars[miniToggleIndex]
        updateMiniToggleReadout()

        toggleTestJob?.cancel()
        toggleBarAnimator?.cancel()
        toggleBarAnimator?.removeAllUpdateListeners()

        val timeoutMs = draft.toggleTimeMs.toLong()
        toggleBarAnimator = ValueAnimator.ofInt(1000, 0).apply {
            duration = timeoutMs
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                miniToggleProgressView?.progress = anim.animatedValue as Int
            }
            start()
        }

        toggleTestJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(timeoutMs)
            if (_binding == null || !isAdded) return@launch
            miniToggleCommitted = (miniToggleCommitted + miniTogglePending).takeLast(8)
            miniTogglePending = ""
            miniToggleIndex = -1
            miniToggleProgressView?.progress = 0
            updateMiniToggleReadout()
        }
    }

    private fun clearMiniToggleTester() {
        toggleTestJob?.cancel()
        toggleTestJob = null
        toggleBarAnimator?.cancel()
        toggleBarAnimator?.removeAllUpdateListeners()
        toggleBarAnimator = null
        miniToggleCommitted = ""
        miniTogglePending = ""
        miniToggleIndex = -1
        miniToggleProgressView?.progress = 0
        updateMiniToggleReadout()
    }

    private fun updateMiniToggleReadout() {
        val committedTv = miniToggleCommittedView ?: return
        val pendingTv = miniTogglePendingView ?: return
        committedTv.text = miniToggleCommitted
        if (miniTogglePending.isNotEmpty()) {
            pendingTv.text = miniTogglePending
            pendingTv.setTextColor(resolveColor(AppCompatR.attr.colorPrimary))
        } else if (miniToggleCommitted.isEmpty()) {
            pendingTv.text = getString(R.string.onboarding_toggle_tester_placeholder)
            pendingTv.setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
        } else {
            pendingTv.text = ""
        }
    }

    // -------------------------------------------------------------------------
    // Step 3: Conversion Style
    // -------------------------------------------------------------------------
    private fun buildConversionStep(
        container: LinearLayout,
        guideCard: MaterialCardView?,
        editBarGuideCard: MaterialCardView?,
        committedGuideCard: MaterialCardView?,
    ) {
        val ctx = requireContext()

        // Highlighted Live Conversion Card
        val liveTitleColor = resolveColor(
            if (draft.liveConversion) MaterialR.attr.colorOnPrimaryContainer
            else MaterialR.attr.colorOnSurface,
        )
        val liveSubColor = resolveColor(
            if (draft.liveConversion) MaterialR.attr.colorOnPrimaryContainer
            else MaterialR.attr.colorOnSurfaceVariant,
        )
        val liveCard = createOutlinedCard(highlighted = draft.liveConversion)
        val liveBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleStack = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titleStack.addView(
            TextView(ctx).apply {
                setText(R.string.onboarding_live_conversion_title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(liveTitleColor)
            },
        )
        titleStack.addView(
            TextView(ctx).apply {
                setText(R.string.onboarding_live_conversion_desc)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(liveSubColor)
                if (draft.liveConversion) alpha = 0.88f
                setPadding(0, dp(2), 0, 0)
            },
        )
        val liveSwitch = MaterialSwitch(ctx).apply {
            isChecked = draft.liveConversion
            setOnCheckedChangeListener { _, checked ->
                updateDraft(OnboardingOption.LIVE_CONVERSION) { it.copy(liveConversion = checked) }
            }
        }
        topRow.setOnClickListener { liveSwitch.toggle() }
        topRow.addView(titleStack, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })
        topRow.addView(liveSwitch)
        liveBox.addView(topRow)

        val demoBox = MaterialCardView(ctx).apply {
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1).coerceAtLeast(1)
            strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
            setCardBackgroundColor(resolveColor(MaterialR.attr.colorSurface))
            addView(
                TextView(ctx).apply {
                    setText(if (draft.liveConversion) R.string.onboarding_live_demo_on else R.string.onboarding_live_demo_off)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = if (draft.liveConversion) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(
                        resolveColor(
                            if (draft.liveConversion) AppCompatR.attr.colorPrimary
                            else MaterialR.attr.colorOnSurfaceVariant,
                        ),
                    )
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                },
            )
        }
        liveBox.addView(
            demoBox,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) },
        )

        if (draft.liveConversion) {
            val lenHeader = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            lenHeader.addView(
                TextView(ctx).apply {
                    setText(R.string.onboarding_live_start_length_title)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(liveTitleColor)
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            val lenValue = TextView(ctx).apply {
                text = getString(R.string.onboarding_live_start_length_value, draft.liveStartLength)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(liveTitleColor)
            }
            lenHeader.addView(lenValue)
            liveBox.addView(
                lenHeader,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(12) },
            )
            liveBox.addView(
                Slider(ctx).apply {
                    valueFrom = UsabilityOnboardingDraft.MIN_LIVE_START_LEN.toFloat()
                    valueTo = UsabilityOnboardingDraft.MAX_LIVE_START_LEN.toFloat()
                    stepSize = 1f
                    value = draft.liveStartLength.toFloat()
                    trackInactiveTintList = ColorStateList.valueOf(resolveColor(MaterialR.attr.colorSurface))
                    addOnChangeListener { _, value, fromUser ->
                        if (fromUser) {
                            val len = value.toInt()
                            onboardingViewModel.userEditedDraft = true
                            draft = draft.editing(OnboardingOption.LIVE_START_LENGTH).copy(liveStartLength = len).normalized(
                                isTablet = isTablet,
                                isNightMode = isNightMode,
                                isRerankerSupported = CandidateRerankerProvider.isSupported,
                            )
                            lenValue.text = getString(R.string.onboarding_live_start_length_value, len)
                        }
                    }
                },
            )
            val yomiRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, 0)
            }
            val yomiTexts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            yomiTexts.addView(
                TextView(ctx).apply {
                    setText(R.string.onboarding_live_show_yomi_title)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(liveTitleColor)
                },
            )
            yomiTexts.addView(
                TextView(ctx).apply {
                    setText(R.string.onboarding_live_show_yomi_desc)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(liveSubColor)
                    alpha = 0.88f
                },
            )
            yomiRow.addView(yomiTexts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            })
            yomiRow.addView(
                MaterialSwitch(ctx).apply {
                    isChecked = draft.liveShowYomi
                    setOnCheckedChangeListener { _, checked ->
                        updateDraft(OnboardingOption.LIVE_SHOW_YOMI) { it.copy(liveShowYomi = checked) }
                    }
                },
            )
            liveBox.addView(yomiRow)
        }

        liveCard.addView(liveBox)
        container.addView(liveCard, verticalCardParams(topDp = 0))

        val bunsetsuCard = guideCard ?: createOutlinedCard(highlighted = false).apply {
            layoutInflater.inflate(R.layout.view_bunsetsu_cursor_guide, this, true)
        }
        container.addView(bunsetsuCard, verticalCardParams(topDp = 10))

        // Conversion cursor range resize card with interactive preview
        releaseConversionCursorRangePreview()
        val cursorResizeCard = createOutlinedCard(highlighted = false).apply {
            if (draft.conversionCursorResizeRange) {
                strokeColor = resolveColor(AppCompatR.attr.colorPrimary)
            }
        }
        val cursorResizeBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val cursorTopRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cursorTitleStack = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        cursorTitleStack.addView(
            TextView(ctx).apply {
                setText(R.string.onboarding_conversion_cursor_resize_title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
            },
        )
        cursorTitleStack.addView(
            TextView(ctx).apply {
                setText(R.string.onboarding_conversion_cursor_resize_desc)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
                setPadding(0, dp(2), 0, 0)
            },
        )
        val cursorResizeSwitch = MaterialSwitch(ctx).apply {
            isChecked = draft.conversionCursorResizeRange
            setOnCheckedChangeListener { _, checked ->
                updateDraft(OnboardingOption.CONVERSION_CURSOR_RESIZE_RANGE) {
                    it.copy(conversionCursorResizeRange = checked)
                }
            }
        }
        cursorTopRow.setOnClickListener { cursorResizeSwitch.toggle() }
        cursorTopRow.addView(
            cursorTitleStack,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            },
        )
        cursorTopRow.addView(cursorResizeSwitch)
        cursorResizeBox.addView(cursorTopRow)

        val previewView = ConversionCursorRangePreviewView(ctx).apply {
            showTryRealKeyboardButton = false
            updateOptions(
                cursorResizeRangeEnabled = draft.conversionCursorResizeRange,
                keepComposingTextOnConversion = draft.keepReading && !draft.liveConversion && !draft.bunsetsu,
                bunsetsuCursorMoveTakesPriority = draft.bunsetsu,
            )
        }
        conversionCursorRangePreviewView = previewView
        cursorResizeBox.addView(
            previewView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) },
        )
        cursorResizeCard.addView(cursorResizeBox)
        container.addView(cursorResizeCard, verticalCardParams(topDp = 10))

        container.addView(
            createSwitchCard(
                title = getString(R.string.onboarding_bunsetsu_edit_bar_title),
                summary = getString(R.string.onboarding_bunsetsu_edit_bar_desc),
                checked = draft.bunsetsuEditBar,
            ) { checked -> updateDraft(OnboardingOption.BUNSETSU_EDIT_BAR) { it.copy(bunsetsuEditBar = checked) } },
            verticalCardParams(topDp = 10),
        )

        val bunsetsuEditBarDemoCard = editBarGuideCard ?: createOutlinedCard(highlighted = false).apply {
            layoutInflater.inflate(R.layout.view_bunsetsu_edit_bar_guide, this, true)
        }
        container.addView(bunsetsuEditBarDemoCard, verticalCardParams(topDp = 10))

        container.addView(
            createSwitchCard(
                title = getString(R.string.onboarding_committed_preedit_title),
                summary = getString(R.string.onboarding_committed_preedit_desc),
                checked = draft.committedPreeditInput,
            ) { checked ->
                updateDraft(OnboardingOption.COMMITTED_PREEDIT_INPUT) { it.copy(committedPreeditInput = checked) }
            },
            verticalCardParams(topDp = 10),
        )

        val committedPreeditDemoCard = committedGuideCard ?: createOutlinedCard(highlighted = false).apply {
            layoutInflater.inflate(R.layout.view_committed_preedit_guide, this, true)
        }
        container.addView(committedPreeditDemoCard, verticalCardParams(topDp = 10))

        container.addView(
            createSwitchCard(
                title = getString(R.string.onboarding_zero_query_title),
                summary = getString(R.string.onboarding_zero_query_desc),
                checked = draft.zeroQuery,
            ) { checked -> updateDraft(OnboardingOption.ZERO_QUERY) { it.copy(zeroQuery = checked) } },
            verticalCardParams(topDp = 10),
        )

        container.addView(
            createSwitchCard(
                title = getString(R.string.onboarding_smart_correction_title),
                summary = getString(R.string.onboarding_smart_correction_desc),
                checked = draft.smartCorrection,
            ) { checked -> updateDraft(OnboardingOption.SMART_CORRECTION) { it.copy(smartCorrection = checked) } },
            verticalCardParams(topDp = 10),
        )

        if (CandidateRerankerProvider.isSupported && draft.smartCorrection) {
            val styles = listOf(
                "standard" to R.string.onboarding_reranker_standard,
                "formal" to R.string.onboarding_reranker_formal,
                "kana" to R.string.onboarding_reranker_kana,
            )
            container.addView(
                createSegmentCard(
                    title = getString(R.string.onboarding_reranker_style_title),
                    options = styles.map { getString(it.second) },
                    selectedIndex = styles.indexOfFirst { it.first == draft.rerankerStyle }.coerceAtLeast(0),
                ) { index ->
                    updateDraft(OnboardingOption.RERANKER_STYLE) { it.copy(rerankerStyle = styles[index].first) }
                },
                verticalCardParams(topDp = 10),
            )
        }
    }

    // -------------------------------------------------------------------------
    // Step 4: Candidate Bar & Toolbar
    // -------------------------------------------------------------------------
    private fun buildCandidateBarStep(container: LinearLayout) {
        val ctx = requireContext()
        container.addView(createSectionHeader(getString(R.string.onboarding_candidate_columns_title)), verticalCardParams(topDp = 0))

        val colChoices = listOf(
            Triple(1, R.string.onboarding_col_1_title, R.string.onboarding_col_1_sub),
            Triple(2, R.string.onboarding_col_2_title, R.string.onboarding_col_2_sub),
            Triple(3, R.string.onboarding_col_3_title, R.string.onboarding_col_3_sub),
        )
        val colRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
        }
        colChoices.forEachIndexed { idx, (cols, titleRes, subRes) ->
            val selected = draft.candidateColumns == cols
            val card = createSelectableCard(selected = selected) {
                updateDraft(OnboardingOption.CANDIDATE_COLUMNS) { it.copy(candidateColumns = cols) }
            }
            val inner = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(10), dp(12), dp(10), dp(12))
            }
            inner.addView(
                OnboardingCandidateColumnsGraphicView(ctx, cols),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)).apply {
                    bottomMargin = dp(8)
                },
            )
            inner.addView(
                TextView(ctx).apply {
                    setText(titleRes)
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(
                        resolveColor(
                            if (selected) MaterialR.attr.colorOnPrimaryContainer
                            else MaterialR.attr.colorOnSurface,
                        ),
                    )
                },
            )
            inner.addView(
                TextView(ctx).apply {
                    setText(subRes)
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(
                        resolveColor(
                            if (selected) MaterialR.attr.colorOnPrimaryContainer
                            else MaterialR.attr.colorOnSurfaceVariant,
                        ),
                    )
                    if (selected) alpha = 0.88f
                },
            )
            card.addView(
                inner,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            colRow.addView(
                card,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (idx > 0) marginStart = dp(8)
                },
            )
        }
        container.addView(colRow, verticalCardParams(topDp = 8))

        container.addView(
            createSwitchCard(
                title = getString(R.string.onboarding_candidate_tabs_title),
                summary = getString(R.string.onboarding_candidate_tabs_desc),
                checked = draft.candidateTabs,
            ) { checked -> updateDraft(OnboardingOption.CANDIDATE_TABS) { it.copy(candidateTabs = checked) } },
            verticalCardParams(topDp = 12),
        )

        container.addView(
            createSwitchCard(
                title = getString(R.string.onboarding_toolbar_title),
                summary = getString(R.string.onboarding_toolbar_desc),
                checked = draft.shortcutToolbar,
            ) { checked -> updateDraft(OnboardingOption.SHORTCUT_TOOLBAR) { it.copy(shortcutToolbar = checked) } },
            verticalCardParams(topDp = 10),
        )

        if (draft.shortcutToolbar) {
            container.addView(createSectionHeader(getString(R.string.onboarding_toolbar_style_title)), verticalCardParams(topDp = 12))
            val styleRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            styleRow.addView(
                createChoiceTileCard(
                    title = getString(R.string.onboarding_toolbar_integrated_title),
                    subtitle = getString(R.string.onboarding_toolbar_integrated_desc),
                    selected = draft.toolbarIntegrated,
                ) { updateDraft(OnboardingOption.TOOLBAR_INTEGRATED) { it.copy(toolbarIntegrated = true) } },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(5) },
            )
            styleRow.addView(
                createChoiceTileCard(
                    title = getString(R.string.onboarding_toolbar_separate_title),
                    subtitle = getString(R.string.onboarding_toolbar_separate_desc),
                    selected = !draft.toolbarIntegrated,
                ) { updateDraft(OnboardingOption.TOOLBAR_INTEGRATED) { it.copy(toolbarIntegrated = false) } },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(5) },
            )
            container.addView(styleRow, verticalCardParams(topDp = 8))
        }
    }

    // -------------------------------------------------------------------------
    // Step 5: Topic Dictionary Packs
    // -------------------------------------------------------------------------
    private fun buildDictionariesStep(container: LinearLayout) {
        val ctx = requireContext()
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(
            TextView(ctx).apply {
                text = getString(
                    R.string.onboarding_dict_selected_count,
                    draft.selectedDictionaryPacks.size,
                    OnboardingDictionaryPack.entries.size,
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        headerRow.addView(
            MaterialButton(ctx, null, AppCompatR.attr.borderlessButtonStyle).apply {
                setText(R.string.onboarding_dict_all_on)
                minHeight = dp(40)
                setOnClickListener {
                    updateDraft {
                        it.copy(
                            selectedDictionaryPacks = OnboardingDictionaryPack.entries.toSet(),
                            packsToApply = OnboardingDictionaryPack.entries.toSet(),
                        )
                    }
                }
            },
        )
        headerRow.addView(
            MaterialButton(ctx, null, AppCompatR.attr.borderlessButtonStyle).apply {
                setText(R.string.onboarding_dict_all_off)
                minHeight = dp(40)
                setOnClickListener {
                    updateDraft {
                        it.copy(
                            selectedDictionaryPacks = emptySet(),
                            packsToApply = OnboardingDictionaryPack.entries.toSet(),
                        )
                    }
                }
            },
        )
        container.addView(headerRow, verticalCardParams(topDp = 0))

        OnboardingDictionaryPack.entries.forEach { pack ->
            val enabled = pack in draft.selectedDictionaryPacks
            val card = createSelectableCard(selected = enabled) {
                updateDraft { it.togglePack(pack) }
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(60)
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }
            val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(
                TextView(ctx).apply {
                    setText(pack.titleRes)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(
                        resolveColor(
                            if (enabled) MaterialR.attr.colorOnPrimaryContainer
                            else MaterialR.attr.colorOnSurface,
                        ),
                    )
                },
            )
            texts.addView(
                TextView(ctx).apply {
                    setText(pack.examplesRes)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(
                        resolveColor(
                            if (enabled) MaterialR.attr.colorOnPrimaryContainer
                            else MaterialR.attr.colorOnSurfaceVariant,
                        ),
                    )
                    if (enabled) alpha = 0.88f
                    setPadding(0, dp(2), 0, 0)
                },
            )
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(createCheckBadge(checked = enabled))
            card.addView(row)
            container.addView(card, verticalCardParams(topDp = 8))
        }

        container.addView(
            createSwitchCard(
                title = getString(R.string.onboarding_dict_emoji_title),
                summary = getString(R.string.onboarding_dict_emoji_desc),
                checked = draft.candidateEmojiEmoticon,
            ) { checked -> updateDraft(OnboardingOption.EMOJI_EMOTICON) { it.copy(candidateEmojiEmoticon = checked) } },
            verticalCardParams(topDp = 12),
        )

        container.addView(
            TextView(ctx).apply {
                setText(R.string.onboarding_dict_footer_note)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
                setPadding(dp(4), dp(8), dp(4), 0)
            },
        )
    }

    // -------------------------------------------------------------------------
    // Step 6: Feedback, Height, Skin & Real Keyboard Preview / Trial
    // -------------------------------------------------------------------------
    private fun buildFinishAndTryStep(container: LinearLayout) {
        val ctx = requireContext()

        // Vibration & Key Sound side-by-side cards (update in-place without flashing KeyboardPreviewView)
        val feedbackRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
        }
        fun buildFeedbackTiles() {
            feedbackRow.removeAllViews()
            feedbackRow.addView(
                createChoiceTileCard(
                    title = getString(R.string.onboarding_vibration_title),
                    subtitle = getString(if (draft.vibration) R.string.onboarding_vibration_on else R.string.onboarding_vibration_off),
                    selected = draft.vibration,
                ) { tile ->
                    val next = !draft.vibration
                    if (next) tile.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onboardingViewModel.userEditedDraft = true
                    draft = draft.editing(OnboardingOption.VIBRATION).copy(vibration = next).normalized(
                        isTablet = isTablet,
                        isNightMode = isNightMode,
                        isRerankerSupported = CandidateRerankerProvider.isSupported,
                    )
                    buildFeedbackTiles()
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(5) },
            )
            feedbackRow.addView(
                createChoiceTileCard(
                    title = getString(R.string.onboarding_key_sound_title),
                    subtitle = getString(if (draft.keySound) R.string.onboarding_key_sound_on else R.string.onboarding_key_sound_off),
                    selected = draft.keySound,
                ) { tile ->
                    val next = !draft.keySound
                    if (next) tile.playSoundEffect(SoundEffectConstants.CLICK)
                    onboardingViewModel.userEditedDraft = true
                    draft = draft.editing(OnboardingOption.KEY_SOUND).copy(keySound = next).normalized(
                        isTablet = isTablet,
                        isNightMode = isNightMode,
                        isRerankerSupported = CandidateRerankerProvider.isSupported,
                    )
                    buildFeedbackTiles()
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(5) },
            )
        }
        buildFeedbackTiles()
        container.addView(feedbackRow, verticalCardParams(topDp = 0))

        // Height preset
        val previewSize = resolvePreviewSize()
        container.addView(
            createSegmentCard(
                title = getString(R.string.onboarding_height_title),
                options = OnboardingHeightPreset.entries.map { getString(it.labelRes) },
                selectedIndex = OnboardingHeightPreset.fromHeightDp(previewSize.heightDp).ordinal,
            ) { index ->
                updateDraft(OnboardingOption.HEIGHT) {
                    it.copy(heightPreset = OnboardingHeightPreset.entries[index])
                }
            },
            verticalCardParams(topDp = 10),
        )

        // Skin 2-column grid
        container.addView(createSectionHeader(getString(R.string.onboarding_skin_title)), verticalCardParams(topDp = 12))
        val skins = OnboardingSkinChoice.entries
        for (rowStart in skins.indices step 2) {
            val skinRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            for (col in 0 until 2) {
                val choice = skins.getOrNull(rowStart + col)
                if (choice != null) {
                    val selected = draft.skinId == choice.skinId
                    val card = createSelectableCard(selected = selected) {
                        updateDraft(OnboardingOption.SKIN) { it.copy(skinId = choice.skinId) }
                    }
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(50)
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                    }
                    row.addView(
                        OnboardingSkinSwatchView(ctx, choice),
                        LinearLayout.LayoutParams(dp(36), dp(26)).apply { marginEnd = dp(10) },
                    )
                    row.addView(
                        TextView(ctx).apply {
                            setText(choice.labelRes)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                            setTextColor(
                                resolveColor(
                                    if (selected) MaterialR.attr.colorOnPrimaryContainer
                                    else MaterialR.attr.colorOnSurface,
                                ),
                            )
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    card.addView(row)
                    skinRow.addView(
                        card,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                            if (col == 0) marginEnd = dp(5) else marginStart = dp(5)
                        },
                    )
                } else {
                    skinRow.addView(View(ctx), LinearLayout.LayoutParams(0, 0, 1f))
                }
            }
            container.addView(skinRow, verticalCardParams(topDp = 8))
        }
        if (OnboardingSkinChoice.fromSkinId(draft.skinId) == null) {
            container.addView(
                createInfoBanner(getString(R.string.onboarding_skin_current_other_note)),
                verticalCardParams(topDp = 8),
            )
        }

        // Live Native Keyboard Preview + Real Trial Input Launcher Card
        val previewCard = createOutlinedCard(highlighted = false)
        val previewBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        previewBox.addView(
            TextView(ctx).apply {
                setText(R.string.onboarding_live_preview_title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(resolveColor(AppCompatR.attr.colorPrimary))
            },
        )
        val host = FrameLayout(ctx).apply {
            minimumHeight = dp(120)
        }
        activePreviewContainer = host
        previewBox.addView(
            host,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )
        reloadStepPreview(previewSize)

        previewBox.addView(
            TextView(ctx).apply {
                text = when (val type = draft.primaryKeyboardType()) {
                    KeyboardType.ADAPTIVE_TENKEY, KeyboardType.ADAPTIVE_QWERTY -> getString(
                        R.string.onboarding_fit_trial_note,
                        ctx.getKeyboardDisplayName(type),
                        getString(R.string.fit_settings_start_calibration),
                    )
                    else -> getString(R.string.onboarding_live_preview_note)
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
                setPadding(0, dp(8), 0, dp(8))
            },
        )
        previewBox.addView(
            MaterialButton(ctx).apply {
                setText(R.string.onboarding_action_apply_and_try)
                minHeight = dp(48)
                setOnClickListener { applyForTrialAndLaunch() }
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        if (!fromFirstRun && appliedForTrial && onboardingViewModel.initialSnapshot != null) {
            previewBox.addView(
                MaterialButton(ctx, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
                    setText(R.string.onboarding_action_restore_previous)
                    minHeight = dp(44)
                    setOnClickListener { restoreInitialSnapshot() }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) },
            )
        }
        previewCard.addView(previewBox)
        container.addView(previewCard, verticalCardParams(topDp = 14))
    }

    private fun resolvePreviewSize(): IndependentKeyboardSize {
        val target = when (draft.primaryKeyboardType()) {
            KeyboardType.ADAPTIVE_TENKEY -> IndependentKeyboardSizeTarget.ADAPTIVE_TENKEY
            KeyboardType.ADAPTIVE_QWERTY -> IndependentKeyboardSizeTarget.ADAPTIVE_QWERTY
            else -> return IndependentKeyboardSize(heightDp = draft.heightPreset.heightDp)
        }
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext().applicationContext)
        val size = IndependentKeyboardSizePreferences(prefs).read(target, landscape = false)
        // Applying another trial restores the original height before writing explicit edits.
        val height = if (OnboardingOption.HEIGHT in draft.optionsToApply) {
            draft.heightPreset.heightDp
        } else {
            val key = IndependentKeyboardSizePreferences.heightKey(target, landscape = false)
            onboardingViewModel.initialSnapshot?.state?.getInt(key, size.heightDp) ?: size.heightDp
        }
        return size.copy(heightDp = height)
    }

    private fun reloadStepPreview(previewSize: IndependentKeyboardSize) {
        val host = activePreviewContainer ?: return
        val ctx = context ?: return
        activePreviewView?.release()
        activePreviewView = null
        host.removeAllViews()

        val target = draft.previewTarget()
        val preview = KeyboardPreviewView(ctx, target, skinOverride = draft.skinId).apply {
            respectOrientationOverride = false
            sumireInputMethodOverride = draft.sumireInputMethod
            sumireKeyboardStyleOverride = draft.sumireStyle
            shortcutsOverride = onboardingViewModel.initialSnapshot?.savedShortcuts
            shortcutPrefix = draft.shortcutPrefix
            qwertyNumberRowOverride = draft.qwertyNumberRow
            fitTenkeyJapaneseGuideOverride = draft.keymapGuide
            shortcutToolbarVisibleOverride = draft.shortcutToolbar
            shortcutToolbarIntegratedOverride = draft.toolbarIntegrated
            landscape = false
            sizeOverride = previewSize
        }
        activePreviewView = preview
        host.addView(
            preview,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    // -------------------------------------------------------------------------
    // Step 7: Complete Summary
    // -------------------------------------------------------------------------
    private fun buildCompleteStep(container: LinearLayout) {
        val ctx = requireContext()

        val keyboardsLabel = buildList {
            add(draft.keyboards.joinToString(" / ") { ctx.getKeyboardDisplayName(it) })
            if (draft.hasTenkey() && draft.tenkeyEnglishQwerty) {
                add(getString(R.string.onboarding_summary_english_qwerty_part))
            }
        }.joinToString(" · ")

        val inputLabel = when {
            draft.primaryKeyboardType() == KeyboardType.ADAPTIVE_QWERTY ->
                getString(R.string.onboarding_summary_qwerty_glide_off)
            !draft.hasTenkeyFamily() -> getString(
                if (draft.qwertyGlide) R.string.onboarding_summary_qwerty_glide_on
                else R.string.onboarding_summary_qwerty_glide_off,
            )
            draft.flickOnly -> getString(R.string.onboarding_summary_flick_only)
            else -> getString(R.string.onboarding_summary_toggle_ms, draft.toggleTimeMs)
        }

        val conversionLabel = buildList {
            add(
                if (draft.liveConversion) {
                    getString(R.string.onboarding_summary_live_on, draft.liveStartLength)
                } else {
                    getString(R.string.onboarding_summary_live_off)
                },
            )
            if (draft.conversionCursorResizeRange) {
                add(getString(R.string.onboarding_summary_cursor_resize_part))
            }
            if (draft.keepReading && !draft.liveConversion && !draft.bunsetsu) {
                add(getString(R.string.conversion_keep_composing_text_title))
            }
            if (draft.bunsetsuEditBar) {
                add(getString(R.string.bunsetsu_edit_bar_title))
            }
            if (draft.committedPreeditInput) {
                add(getString(R.string.committed_preedit_input_title))
            }
            if (draft.zeroQuery) add(getString(R.string.onboarding_summary_zero_query_part))
        }.joinToString(" / ")

        val candidateLabel = buildList {
            add(getString(R.string.onboarding_summary_cols, draft.candidateColumns))
            if (draft.candidateTabs) add(getString(R.string.onboarding_summary_tabs_part))
            if (draft.shortcutPrefix.isNotEmpty()) add(getString(R.string.onboarding_shortcuts_first))
            add(
                when {
                    !draft.shortcutToolbar -> getString(R.string.onboarding_summary_toolbar_off)
                    draft.toolbarIntegrated -> getString(R.string.onboarding_summary_toolbar_integrated)
                    else -> getString(R.string.onboarding_summary_toolbar_separate)
                },
            )
        }.joinToString(" / ")

        val dictLabel = if (draft.selectedDictionaryPacks.isEmpty()) {
            getString(R.string.onboarding_summary_basic_dict_only)
        } else {
            draft.selectedDictionaryPacks.joinToString("・") { getString(it.titleRes) }
        }

        val skinLabel = OnboardingSkinChoice.fromSkinId(draft.skinId)
            ?.let { getString(it.labelRes) }
            ?: if (draft.skinId == KeyboardSkinId.DEFAULT) {
                getString(R.string.onboarding_skin_default)
            } else {
                getString(R.string.onboarding_skin_current_other)
            }

        val feedbackLabel = getString(
            R.string.onboarding_summary_feedback_value,
            getString(if (draft.vibration) R.string.onboarding_state_on else R.string.onboarding_state_off),
            getString(if (draft.keySound) R.string.onboarding_state_on else R.string.onboarding_state_off),
            skinLabel,
        )

        val summaryRows = listOf(
            R.string.onboarding_summary_preset to getString(draft.selectedPreset.titleRes),
            R.string.onboarding_summary_keyboards to keyboardsLabel,
            R.string.onboarding_summary_input to inputLabel,
            R.string.onboarding_summary_conversion to conversionLabel,
            R.string.onboarding_summary_candidate to candidateLabel,
            R.string.onboarding_summary_dictionaries to dictLabel,
            R.string.onboarding_summary_feedback to feedbackLabel,
        )

        val summaryCard = createOutlinedCard(highlighted = false)
        val summaryList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        summaryRows.forEachIndexed { idx, (labelRes, value) ->
            if (idx > 0) {
                summaryList.addView(
                    View(ctx).apply { setBackgroundColor(resolveColor(MaterialR.attr.colorOutlineVariant)) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1)),
                )
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                setPadding(dp(14), dp(11), dp(14), dp(11))
            }
            row.addView(
                TextView(ctx).apply {
                    setText(labelRes)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(12)
                },
            )
            row.addView(
                TextView(ctx).apply {
                    text = value
                    gravity = Gravity.END
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            summaryList.addView(row)
        }
        summaryCard.addView(summaryList)
        container.addView(summaryCard, verticalCardParams(topDp = 0))

        val moreCard = createOutlinedCard(highlighted = false)
        val moreBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        moreBox.addView(
            TextView(ctx).apply {
                setText(R.string.onboarding_summary_more_title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
            },
        )
        moreBox.addView(
            TextView(ctx).apply {
                setText(
                    if (AppVariantConfig.hasZenz || AppVariantConfig.hasGemma) {
                        R.string.onboarding_summary_more_desc_full
                    } else {
                        R.string.onboarding_summary_more_desc_lite
                    },
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
                setPadding(0, dp(4), 0, 0)
            },
        )
        moreCard.addView(moreBox)
        container.addView(moreCard, verticalCardParams(topDp = 12))
    }

    // -------------------------------------------------------------------------
    // Reusable Material 3 Card / Control Builders
    // -------------------------------------------------------------------------
    private fun createSelectableCard(
        selected: Boolean,
        onClick: (View) -> Unit,
    ): MaterialCardView {
        val ctx = requireContext()
        return MaterialCardView(ctx).apply {
            radius = dp(18).toFloat()
            cardElevation = 0f
            strokeWidth = dp(if (selected) 2 else 1).coerceAtLeast(1)
            strokeColor = resolveColor(
                if (selected) AppCompatR.attr.colorPrimary
                else MaterialR.attr.colorOutlineVariant,
            )
            setCardBackgroundColor(
                resolveColor(
                    if (selected) MaterialR.attr.colorPrimaryContainer
                    else MaterialR.attr.colorSurfaceContainerLow,
                ),
            )
            isClickable = true
            isFocusable = true
            isSelected = selected
            setOnClickListener { onClick(it) }
        }
    }

    private fun createOutlinedCard(highlighted: Boolean): MaterialCardView {
        val ctx = requireContext()
        return MaterialCardView(ctx).apply {
            radius = dp(18).toFloat()
            cardElevation = 0f
            strokeWidth = dp(if (highlighted) 2 else 1).coerceAtLeast(1)
            strokeColor = resolveColor(
                if (highlighted) AppCompatR.attr.colorPrimary
                else MaterialR.attr.colorOutlineVariant,
            )
            setCardBackgroundColor(
                resolveColor(
                    if (highlighted) MaterialR.attr.colorPrimaryContainer
                    else MaterialR.attr.colorSurfaceContainerLow,
                ),
            )
        }
    }

    private fun createChoiceTileCard(
        title: String,
        subtitle: String,
        selected: Boolean,
        onClick: (View) -> Unit,
    ): MaterialCardView {
        val ctx = requireContext()
        return createSelectableCard(selected = selected, onClick = onClick).apply {
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(12), dp(12), dp(12))
                minimumHeight = dp(74)
            }
            box.addView(
                TextView(ctx).apply {
                    text = title
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(
                        resolveColor(
                            if (selected) MaterialR.attr.colorOnPrimaryContainer
                            else MaterialR.attr.colorOnSurface,
                        ),
                    )
                },
            )
            box.addView(
                TextView(ctx).apply {
                    text = subtitle
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(
                        resolveColor(
                            if (selected) MaterialR.attr.colorOnPrimaryContainer
                            else MaterialR.attr.colorOnSurfaceVariant,
                        ),
                    )
                    if (selected) alpha = 0.88f
                    setPadding(0, dp(3), 0, 0)
                },
            )
            addView(
                box,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
    }

    private fun createSwitchCard(
        title: String,
        summary: String,
        checked: Boolean,
        onChanged: (Boolean) -> Unit,
    ): MaterialCardView {
        val ctx = requireContext()
        val card = createOutlinedCard(highlighted = false).apply {
            isClickable = true
            isFocusable = true
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(
            TextView(ctx).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
            },
        )
        texts.addView(
            TextView(ctx).apply {
                text = summary
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
                setPadding(0, dp(2), 0, 0)
            },
        )
        val sw = MaterialSwitch(ctx).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
        }
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(10)
        })
        row.addView(sw)
        card.addView(row)
        card.setOnClickListener { sw.toggle() }
        return card
    }

    private fun createSegmentCard(
        title: String,
        options: List<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit,
    ): MaterialCardView {
        val ctx = requireContext()
        val card = createOutlinedCard(highlighted = false)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        box.addView(
            TextView(ctx).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
            },
        )
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        options.forEachIndexed { idx, label ->
            val active = idx == selectedIndex
            val btn = MaterialButton(ctx, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                insetTop = 0
                insetBottom = 0
                minHeight = dp(42)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                backgroundTintList = ColorStateList.valueOf(
                    resolveColor(
                        if (active) AppCompatR.attr.colorPrimary
                        else MaterialR.attr.colorSurface,
                    ),
                )
                setTextColor(
                    resolveColor(
                        if (active) MaterialR.attr.colorOnPrimary
                        else MaterialR.attr.colorOnSurface,
                    ),
                )
                setOnClickListener { onSelected(idx) }
            }
            row.addView(
                btn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                },
            )
        }
        box.addView(
            row,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )
        card.addView(box)
        return card
    }

    private fun createHighlightGrid(items: List<String>): View {
        val ctx = requireContext()
        val flex = FlexboxLayout(ctx).apply {
            flexDirection = FlexDirection.ROW
            flexWrap = FlexWrap.WRAP
        }
        items.forEach { label ->
            val chip = MaterialCardView(ctx).apply {
                radius = dp(8).toFloat()
                cardElevation = 0f
                strokeWidth = dp(1).coerceAtLeast(1)
                strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
                setCardBackgroundColor(resolveColor(MaterialR.attr.colorSurface))
                addView(
                    TextView(ctx).apply {
                        text = label
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(8), dp(4), dp(8), dp(4))
                    },
                )
            }
            flex.addView(
                chip,
                FlexboxLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginEnd = dp(6)
                    bottomMargin = dp(5)
                },
            )
        }
        return flex
    }

    private fun createTagBadge(text: String, highlighted: Boolean): View {
        val ctx = requireContext()
        return MaterialCardView(ctx).apply {
            radius = dp(999).toFloat()
            cardElevation = 0f
            strokeWidth = if (highlighted) 0 else dp(1).coerceAtLeast(1)
            strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
            setCardBackgroundColor(
                resolveColor(
                    if (highlighted) AppCompatR.attr.colorPrimary
                    else MaterialR.attr.colorSurface,
                ),
            )
            addView(
                TextView(ctx).apply {
                    this.text = text
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(
                        resolveColor(
                            if (highlighted) MaterialR.attr.colorOnPrimary
                            else MaterialR.attr.colorOnSurfaceVariant,
                        ),
                    )
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                },
            )
        }
    }

    private fun createCheckBadge(checked: Boolean): View {
        val ctx = requireContext()
        return MaterialCardView(ctx).apply {
            radius = dp(999).toFloat()
            cardElevation = 0f
            strokeWidth = if (checked) 0 else dp(1).coerceAtLeast(1)
            strokeColor = resolveColor(MaterialR.attr.colorOutline)
            setCardBackgroundColor(
                resolveColor(
                    if (checked) AppCompatR.attr.colorPrimary
                    else MaterialR.attr.colorSurface,
                ),
            )
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(10) }
            addView(
                TextView(ctx).apply {
                    text = if (checked) "✓" else ""
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(resolveColor(MaterialR.attr.colorOnPrimary))
                },
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
    }

    private fun createInfoBanner(message: String): View {
        val ctx = requireContext()
        return createOutlinedCard(highlighted = false).apply {
            addView(
                TextView(ctx).apply {
                    text = message
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                },
            )
        }
    }

    private fun createSectionHeader(title: String): TextView =
        TextView(requireContext()).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(resolveColor(AppCompatR.attr.colorPrimary))
        }

    private fun verticalCardParams(topDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(topDp) }

    private fun resolveColor(@AttrRes attr: Int): Int {
        val value = TypedValue()
        requireContext().theme.resolveAttribute(attr, value, true)
        return if (value.resourceId != 0) {
            ContextCompat.getColor(requireContext(), value.resourceId)
        } else {
            value.data
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        const val ARG_FROM_FIRST_RUN = "onboarding.fromFirstRun"
        private const val STATE_STEP = "onboarding.step"
        private const val STATE_ORIGINAL_DRAFT = "onboarding.originalDraft"
        private const val STATE_SHORTCUTS = "onboarding.originalShortcuts"
        private const val STATE_DRAFT = "onboarding.draft"
        private const val STATE_APPLIED_FOR_TRIAL = "onboarding.appliedForTrial"
        private const val STATE_TRIAL_SNAPSHOT = "onboarding.trialSnapshot"
        private val MINI_TOGGLE_CHARS = listOf("あ", "い", "う", "え", "お")
    }
}
