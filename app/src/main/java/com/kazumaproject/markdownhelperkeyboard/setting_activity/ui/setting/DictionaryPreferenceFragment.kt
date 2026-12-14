package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.learning.SpecialCandidateKind
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.ClassifiedDictionaries
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCompatibilityProblem
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCompatibilityResult
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCompatibilityValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileSpecs
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class DictionaryPreferenceFragment : AsyncPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_dictionary

    @Inject
    lateinit var appPreference: AppPreference

    @Inject
    lateinit var storeProvider: javax.inject.Provider<DictionaryOverrideStore>
    @Inject
    lateinit var validatorProvider: javax.inject.Provider<DictionaryCompatibilityValidator>
    private lateinit var store: DictionaryOverrideStore
    private var preparedRevision: Long = Long.MIN_VALUE
    private var categoryProblems: Map<DictionaryCategory, List<DictionaryCompatibilityProblem>> = emptyMap()

    override suspend fun preparePreferenceData(context: Context) {
        settingsIo(SettingsLoadStage.DATABASE) {
            store = storeProvider.get()
            val validator = validatorProvider.get()
            categoryProblems = ClassifiedDictionaries.all.associate { spec ->
                val files = DictionaryFileSpecs.forCategory(spec.category)
                val result = if (files.all { store.isValidOverride(it.key) }) {
                    validator.validateCategoryReplacement(spec.category)
                } else DictionaryCompatibilityResult.Compatible
                spec.category to ((result as? DictionaryCompatibilityResult.Incompatible)?.problems.orEmpty())
            }
            preparedRevision = store.currentRevision
        }
    }

    private var categoryActions: DictionaryCategoryActions? = null

    override fun onPreferencesResumed() {
        if (store.currentRevision != preparedRevision) {
            reloadPreferences()
            return
        }
        refreshDictionarySelections()
        syncLearningStrengthPreference()
    }

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {

        // Keep legacy keys available for saved highlight links, but give browsing its own screen.
        val highlight = arguments?.getString(CommonPreferenceFragment.ARG_HIGHLIGHT_PREFERENCE_KEY)
        findPreference<Preference>("classified_dictionaries")?.isVisible =
            highlight == "classified_dictionaries" ||
                highlight?.startsWith("optional_bundled_enabled_CLASSIFIED_") == true ||
                highlight?.startsWith("classified_group_") == true
        val manager = findPreference<Preference>("classified_dictionary_manager")
            ?: Preference(requireContext()).apply {
                key = "classified_dictionary_manager"
                setTitle(R.string.classified_dictionary_settings_title)
                order = -100
                isIconSpaceReserved = false
                preferenceScreen.addPreference(this)
            }
        manager.setOnPreferenceClickListener { navigateSafely(R.id.classifiedDictionarySettingsFragment); true }

        ClassifiedDictionaries.all.forEach { spec ->
            findPreference<SwitchPreferenceCompat>(spec.preferenceKey)?.apply {
                isPersistent = false
                isChecked = store.isOptionalBundledEnabled(spec.category)
                setOnPreferenceChangeListener { _, value ->
                    updateDictionarySelections(listOf(spec.category), value == true)
                    true
                }
            }
        }

        categoryActions = DictionaryCategoryActions(
            preferenceScreen,
            store::isOptionalBundledEnabled,
            ::updateDictionarySelections,
        ).also { it.bind() }
        refreshDictionarySelections()

        val ngWordSwitchPreference =
            findPreference<SwitchPreferenceCompat>("ng_word_enable_preference")
        ngWordSwitchPreference?.apply {
            title = if (isChecked) {
                getString(R.string.ng_word_enable_title_on)
            } else {
                getString(R.string.ng_word_enable_title_off)
            }
            setOnPreferenceChangeListener { _, newValue ->
                title = if (newValue == true) {
                    getString(R.string.ng_word_enable_title_on)
                } else {
                    getString(R.string.ng_word_enable_title_off)
                }
                true
            }
        }

        findPreference<Preference>("ng_word_preference")?.setOnPreferenceClickListener {
            navigateSafely(
                R.id.ngWordFragment
            )
            true
        }

        findPreference<Preference>("system_user_dictionary_builder_preference")?.setOnPreferenceClickListener {
            navigateSafely(
                R.id.systemUserDictionaryBuilderFragment
            )
            true
        }

        findPreference<Preference>("n_gram_rule_preference")?.setOnPreferenceClickListener {
            navigateSafely(
                R.id.ngramRuleFragment
            )
            true
        }

        findPreference<Preference>("candidate_order_override_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.candidateOrderOverrideFragment)
            true
        }

        findPreference<Preference>("custom_zero_query_dictionary_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.customZeroQueryDictionaryFragment)
            true
        }

        findPreference<Preference>("dictionary_browser_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.dictionaryBrowserFragment)
            true
        }

        findPreference<Preference>("setting_management_learn_dictionary")?.setOnPreferenceClickListener {
            navigateSafely(R.id.navigation_learn_dictionary)
            true
        }

        findPreference<Preference>("setting_management_user_dictionary")?.setOnPreferenceClickListener {
            navigateSafely(R.id.navigation_user_dictionary)
            true
        }

        findPreference<Preference>("setting_management_user_template")?.setOnPreferenceClickListener {
            navigateSafely(R.id.userTemplateFragment)
            true
        }

        findPreference<Preference>("setting_management_text_macro")?.setOnPreferenceClickListener {
            navigateSafely(R.id.textMacroFragment)
            true
        }

        findPreference<Preference>("external_dictionary_settings_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.externalDictionarySettingsFragment)
            true
        }

        findPreference<Preference>("setting_route_candidate_display")?.setOnPreferenceClickListener {
            navigateSafely(R.id.candidateDisplayPreferenceFragment)
            true
        }
        bindLearningStrengthPreference()
        bindCanonicalSettingLinks()
        applyLegacySearchResultFilterIfNeeded()
        val rawTargetKey = arguments?.getString(CommonPreferenceFragment.ARG_HIGHLIGHT_PREFERENCE_KEY)
            ?.takeIf { it.isNotBlank() }
            ?: arguments?.getString(LegacyPreferenceResultFilter.ARG_LEGACY_SEARCH_TARGET_KEY)
        val targetKey = if (rawTargetKey == "learn_dictionary_preference") {
            "learn_dictionary_strength_preference"
        } else {
            rawTargetKey
        }
        targetKey?.let { key ->
            var parent = findPreference<Preference>(key)?.parent
            while (parent != null) {
                if (parent is CollapsiblePreferenceCategory) parent.setExpanded(true, persist = false)
                parent = parent.parent
            }
        }
    }

    private fun bindLearningStrengthPreference() {
        findPreference<ListPreference>("learn_dictionary_strength_preference")?.apply {
            setOnPreferenceChangeListener { _, newValue ->
                val selected = LearningStrength.fromPreference(newValue as? String)
                appPreference.learn_dictionary_strength_preference = selected.preferenceValue
                value = selected.preferenceValue
                applyLearningStrengthUi(this, selected)
                false
            }
        }
        syncLearningStrengthPreference()
    }

    private fun syncLearningStrengthPreference() {
        val current = appPreference.learningStrength
        val listPreference = findPreference<ListPreference>("learn_dictionary_strength_preference")
        if (listPreference != null) {
            listPreference.value = current.preferenceValue
            applyLearningStrengthUi(listPreference, current)
        } else {
            updateLearningDependentPreferences(current.isEnabled)
        }
    }

    private fun applyLearningStrengthUi(
        preference: ListPreference,
        strength: LearningStrength,
    ) {
        preference.summary = getString(
            when (strength) {
                LearningStrength.HIGH -> R.string.learn_dictionary_strength_summary_high
                LearningStrength.MEDIUM -> R.string.learn_dictionary_strength_summary_medium
                LearningStrength.LOW -> R.string.learn_dictionary_strength_summary_low
                LearningStrength.OFF -> R.string.learn_dictionary_strength_summary_off
            }
        )
        updateLearningDependentPreferences(strength.isEnabled)
    }

    private fun updateLearningDependentPreferences(enabled: Boolean) {
        findPreference<Preference>("learn_first_candidate_dictionary_preference")?.isEnabled = enabled
        findPreference<Preference>("learn_dictionary_allow_mixed_symbols_numbers_preference")?.isEnabled = enabled
        SpecialCandidateKind.entries.forEach { kind ->
            findPreference<Preference>(kind.enabledKey)?.isEnabled = enabled
        }
    }

    private fun refreshDictionarySelections() {
        findPreference<Preference>("classified_dictionary_manager")?.summary = getString(
            R.string.classified_group_enabled_count,
            ClassifiedDictionaries.all.count { store.isOptionalBundledEnabled(it.category) },
            ClassifiedDictionaries.all.size,
        )
        ClassifiedDictionaries.all.forEach { spec ->
            findPreference<SwitchPreferenceCompat>(spec.preferenceKey)?.isChecked =
                store.isOptionalBundledEnabled(spec.category)
        }
        categoryActions?.refresh()
    }

    private fun updateDictionarySelections(categories: List<DictionaryCategory>, enabled: Boolean) {
        categories.forEach { category ->
            store.setDisableableCategoryEnabled(category, enabled, categoryProblems[category].isNullOrEmpty())
        }
        preparedRevision = store.currentRevision
        refreshDictionarySelections()
        val problems = categories.flatMap { categoryProblems[it].orEmpty() }.distinct()
        if (enabled && problems.isNotEmpty()) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.external_dictionary_compat_dialog_title)
                .setMessage((listOf(getString(R.string.external_dictionary_compat_imported_but_not_usable),
                    getString(R.string.external_dictionary_compat_import_matching_common_files)) +
                    problems.map { getString(it.messageResId, *it.messageArgs.toTypedArray()) }).joinToString("\n"))
                .setPositiveButton(android.R.string.ok, null).show()
        }
    }

}
