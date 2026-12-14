package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.AttrRes
import androidx.appcompat.R as AppCompatR
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.R as MaterialR
import com.google.android.material.card.MaterialCardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentSettingHomeBinding
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.release_notes.ReleaseNoteEntry
import com.kazumaproject.markdownhelperkeyboard.setting_activity.release_notes.ReleaseNotesRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class SettingHomeFragment : Fragment() {

    private var _binding: FragmentSettingHomeBinding? = null
    private val binding get() = _binding!!

    @Inject
    lateinit var appPreference: AppPreference

    @Inject
    lateinit var settingDataInitializer: SettingDataInitializer

    private var settingCardEditorController: SettingCardEditorController? = null
    private var frequentCandidates: List<SettingDestination>? = null
    private var frequentCandidatesJob: Job? = null
    private var releaseNotesJob: Job? = null
    private var initialDataJob: Job? = null
    private var loadingUi: SettingsLoadingUi? = null
    private var keyboardPreview: com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardPreviewCarousel? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingHomeBinding.inflate(inflater, container, false)
        binding.settingHomeProgressBar.isVisible = false
        return SettingsLoadingUi(requireContext(), ::loadInitialData).also { loadingUi = it }.wrap(binding.root)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        settingCardEditorController = SettingCardEditorController(requireContext(), appPreference)
        loadInitialData()
        loadAndRenderReleaseNotesBanner()
        renderGboardCategoryRows()
        keyboardPreview = com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardPreviewCarousel(
            requireContext(), viewLifecycleOwner, childFragmentManager, binding.settingHomePreviewSummary,
        ) {
            viewLifecycleOwner.lifecycleScope.launch {
                val target = com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.currentKeyboardPreviewTarget(requireContext())
                navigateSafely(com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.keyboardSettingsDestination(target.type))
            }
        }.also { binding.settingHomePreview.addView(it) }
        binding.settingHomeKeyboardList.setOnClickListener { navigateSafely(R.id.keyboardSelectionFragment) }

        binding.settingHomeFrequentEditButton.setOnClickListener {
            navigateSafely(R.id.frequentSettingsEditFragment)
        }

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    requireActivity().finish()
                }
            }
        )
    }

    private fun loadInitialData() {
        if (initialDataJob?.isActive == true) return
        val ui = loadingUi ?: return
        val context = requireContext().applicationContext
        initialDataJob = viewLifecycleOwner.lifecycleScope.launch {
            ui.load {
                settingsIo(SettingsLoadStage.DATABASE) { settingDataInitializer.initializeIfNeeded() }
                val enabled = settingsIo(SettingsLoadStage.KEYBOARD_STATUS) {
                    ContextCompat.getSystemService(context, InputMethodManager::class.java)
                        ?.enabledInputMethodList?.any { it.packageName == context.packageName }
                }
                if (enabled == false && isResumed) navigateSafely(R.id.enableKeyboardFragment)
            }
        }
        loadAndRenderFrequentChips()
    }

    override fun onResume() {
        super.onResume()
        loadAndRenderReleaseNotesBanner()
        keyboardPreview?.reload()
        frequentCandidates = null
        loadAndRenderFrequentChips()
        if (initialDataJob?.isActive != true) loadInitialData()
    }

    override fun onDestroyView() {
        frequentCandidatesJob?.cancel()
        frequentCandidatesJob = null
        releaseNotesJob?.cancel()
        releaseNotesJob = null
        initialDataJob?.cancel()
        initialDataJob = null
        settingCardEditorController?.dismissActiveDialog()
        settingCardEditorController = null
        keyboardPreview = null
        loadingUi = null
        super.onDestroyView()
        _binding = null
    }

    private fun loadAndRenderReleaseNotesBanner() {
        val ctx = requireContext()
        val cached = ReleaseNotesRepository.peekCached(ctx)
        if (cached != null) {
            renderReleaseNotesBanner(cached.firstOrNull())
            return
        }
        if (releaseNotesJob?.isActive == true) return
        releaseNotesJob = viewLifecycleOwner.lifecycleScope.launch {
            val latest = settingsIo(SettingsLoadStage.PREFERENCES) {
                ReleaseNotesRepository.latest(ctx)
            }
            if (_binding == null || !isAdded) return@launch
            renderReleaseNotesBanner(latest)
        }
    }

    private fun renderReleaseNotesBanner(latest: ReleaseNoteEntry?) {
        if (latest == null) {
            binding.settingHomeNoticeCard.isVisible = false
            binding.settingHomeNoticeSlim.isVisible = false
            return
        }
        val hasUnread = latest.versionCode > appPreference.last_seen_release_notes_version_code
        binding.settingHomeNoticeCard.isVisible = hasUnread
        binding.settingHomeNoticeSlim.isVisible = !hasUnread

        if (hasUnread) {
            bindUnreadNoticeCard(latest)
        } else {
            bindSlimNoticeBar(latest)
        }
        activity?.invalidateOptionsMenu()
    }

    private fun bindUnreadNoticeCard(latest: ReleaseNoteEntry) {
        binding.settingHomeNoticeHeadline.text = latest.headline
        binding.settingHomeNoticeSummary.text = latest.summary
        binding.settingHomeNoticeAction.text = "${getString(R.string.release_notes_read_more)} →"
        binding.settingHomeNoticeCard.setOnClickListener {
            navigateSafely(R.id.releaseNotesFragment)
        }
        binding.settingHomeNoticeDismiss.setOnClickListener {
            appPreference.last_seen_release_notes_version_code = latest.versionCode
            renderReleaseNotesBanner(latest)
        }
    }

    private fun bindSlimNoticeBar(latest: ReleaseNoteEntry) {
        binding.settingHomeNoticeSlimText.text =
            getString(R.string.release_notes_slim_bar_title, latest.versionName)
        binding.settingHomeNoticeSlim.setOnClickListener {
            navigateSafely(R.id.releaseNotesFragment)
        }
    }

    private fun loadAndRenderFrequentChips() {
        frequentCandidates?.let { candidates ->
            renderFrequentChips(candidates)
            return
        }
        if (frequentCandidatesJob?.isActive == true) return

        val context = requireContext()
        frequentCandidatesJob = viewLifecycleOwner.lifecycleScope.launch {
            loadingUi?.load {
                val candidates = settingsIo(SettingsLoadStage.SEARCH) {
                    SettingDestinations.frequentCandidates(context)
                }
                frequentCandidates = candidates
                if (_binding != null && isAdded) {
                    renderFrequentChips(candidates)
                }
            }
        }
    }

    private fun renderFrequentChips(candidates: List<SettingDestination>) {
        val container = binding.settingHomeFrequentGrid
        container.removeAllViews()
        val items = homeFrequentDestinations(candidates).filter {
            it.key != "fever_settings" || SettingDestinations.isFeverSelected(requireContext())
        }
        if (items.isEmpty()) {
            container.addView(createAddFrequentChip())
            return
        }
        items.forEachIndexed { index, destination ->
            container.addView(
                createFrequentChip(destination),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (index > 0) marginStart = dp(8)
                },
            )
        }
    }

    private fun createAddFrequentChip(): View {
        val ctx = requireContext()
        return MaterialCardView(ctx).apply {
            radius = dp(999).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
            setCardBackgroundColor(resolveColor(MaterialR.attr.colorSurfaceContainerLow))
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            setOnClickListener { navigateSafely(R.id.frequentSettingsEditFragment) }
            addView(
                TextView(ctx).apply {
                    text = "+ ${getString(R.string.settings_home_frequent_add_chip)}"
                    setTextColor(resolveColor(AppCompatR.attr.colorPrimary))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48)
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                }
            )
        }
    }

    private fun createFrequentChip(destination: SettingDestination): View {
        val ctx = requireContext()
        val title = destination.title
        val switchTarget = destination.destination as? SettingDestinationType.SwitchPreference
        val switchValue = switchTarget?.let { settingCardEditorController?.readSwitchPreference(it) }
        val compactValue = compactValueLabel(destination, switchValue)
        val label = if (compactValue != null) "$title $compactValue" else title
        val isActive = switchValue == true

        val bgColor = resolveColor(
            if (isActive) MaterialR.attr.colorPrimaryContainer
            else MaterialR.attr.colorSurfaceContainerHigh
        )
        val fgColor = resolveColor(
            if (isActive) MaterialR.attr.colorOnPrimaryContainer
            else MaterialR.attr.colorOnSurface
        )
        val iconColor = resolveColor(
            if (isActive) MaterialR.attr.colorOnPrimaryContainer
            else MaterialR.attr.colorOnSurfaceVariant
        )

        val card = MaterialCardView(ctx).apply {
            radius = dp(999).toFloat()
            cardElevation = 0f
            strokeWidth = if (isActive) 0 else dp(1)
            strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
            setCardBackgroundColor(bgColor)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            contentDescription = title
            compactValue?.let { ViewCompat.setStateDescription(this, it) }
            setOnClickListener { handleFrequentCardClick(destination) }
        }

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(16), dp(10))
            minimumHeight = dp(48)
        }
        row.addView(
            ImageView(ctx).apply {
                setImageResource(destination.iconRes)
                imageTintList = ColorStateList.valueOf(iconColor)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(8)
            },
        )
        row.addView(
            TextView(ctx).apply {
                text = label
                setTextColor(fgColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = if (isActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        card.addView(row)
        return card
    }

    private fun compactValueLabel(
        destination: SettingDestination,
        switchValue: Boolean?,
    ): String? {
        if (switchValue != null) {
            return getString(
                if (switchValue) R.string.setting_status_enabled
                else R.string.setting_status_disabled
            )
        }
        return when (destination.key) {
            "keyboard_screen_preference" -> "${appPreference.keyboard_height ?: 220}dp"
            "keyboard_screen_landscape_preference" -> "${appPreference.keyboard_height_landscape ?: 220}dp"
            else -> settingCardEditorController?.currentValueLabel(destination)
        }
    }

    private fun renderGboardCategoryRows() {
        val list = binding.settingHomeCategoryList
        list.removeAllViews()
        SettingDestinations.homeCategories(requireContext()).forEach { destination ->
            list.addView(createGboardCategoryRow(destination))
        }
    }

    private fun createGboardCategoryRow(destination: SettingDestination): View {
        val ctx = requireContext()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            isClickable = true
            isFocusable = true
            contentDescription = destination.title
            val outValue = TypedValue()
            if (ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)) {
                setBackgroundResource(outValue.resourceId)
            }
            setOnClickListener { navigateTo(destination) }
        }

        row.addView(
            ImageView(ctx).apply {
                setImageResource(destination.iconRes)
                imageTintList = ColorStateList.valueOf(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(24), dp(24)),
        )

        row.addView(
            TextView(ctx).apply {
                text = destination.title
                setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(20)
            },
        )

        return row
    }

    private fun navigateTo(destination: SettingDestination) {
        val destinationId = SettingDestinations.destinationId(destination.destination) ?: return
        val args = SettingDestinations.highlightPreferenceKey(destination.destination)?.let { key ->
            bundleOf(CommonPreferenceFragment.ARG_HIGHLIGHT_PREFERENCE_KEY to key)
        }
        navigateSafely(destinationId, args)
    }

    private fun handleFrequentCardClick(destination: SettingDestination) {
        val handled = settingCardEditorController?.handleClick(destination) {
            frequentCandidates?.let(::renderFrequentChips)
        } == true
        if (!handled) {
            navigateTo(destination)
        }
    }

    private fun homeFrequentDestinations(
        candidates: List<SettingDestination>,
    ): List<SettingDestination> {
        val candidatesByKey = candidates.associateBy { it.key }
        val savedKeys = appPreference.setting_home_frequent_keys
            .filter { it in candidatesByKey }
            .distinct()
        val selected = if (appPreference.has_setting_home_frequent_keys) {
            savedKeys
        } else {
            SettingDestinations.defaultFrequent(candidates).map { it.key }
        }
        val touchEffectType = appPreference.keyboard_touch_effect_type_preference
        return selected
            .mapNotNull { candidatesByKey[it] }
            .filter { destination ->
                KeyboardTouchEffectSettingVisibility.isVisibleForEffect(
                    destination = destination,
                    effectType = touchEffectType,
                )
            }
    }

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
}
