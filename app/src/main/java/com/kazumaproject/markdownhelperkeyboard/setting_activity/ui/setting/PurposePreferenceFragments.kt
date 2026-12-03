package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.core.os.bundleOf
import androidx.preference.Preference
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceManager
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class KeyboardDisplayPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_keyboard_display
}

@AndroidEntryPoint
class InputMethodPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_input_method
}

@AndroidEntryPoint
class CandidateConversionPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_candidate_conversion
}

@AndroidEntryPoint
class NazunaPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_nazuna

    private val nazunaListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "enable_joint_ime_reranker_preference" ||
            key == "joint_ime_reranker_style_preference"
        ) {
            syncNazunaPreferences()
        }
    }

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {
        super.onPreferencesReady(savedInstanceState, rootKey)
        syncNazunaPreferences()
    }

    override fun onPreferencesResumed() {
        super.onPreferencesResumed()
        syncNazunaPreferences()
    }

    override fun onStart() {
        super.onStart()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .registerOnSharedPreferenceChangeListener(nazunaListener)
    }

    override fun onStop() {
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .unregisterOnSharedPreferenceChangeListener(nazunaListener)
        super.onStop()
    }

    private fun syncNazunaPreferences() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val supported = CandidateRerankerProvider.isSupported
        val rerankOn = supported &&
            preferences.getBoolean("enable_joint_ime_reranker_preference", true)
        val model = if (supported) CandidateRerankerProvider.findInstalledModel(requireContext()) else null

        findPreference<SwitchPreferenceCompat>("enable_joint_ime_reranker_preference")?.apply {
            conditionVisible = supported
            if (supported) {
                isChecked = rerankOn
                summary = if (model != null) {
                    getString(
                        R.string.enable_joint_ime_reranker_summary_ready,
                        model.name,
                        model.length() / (1024.0 * 1024.0),
                    )
                } else {
                    getString(R.string.enable_joint_ime_reranker_summary_missing)
                }
            }
        }
        findPreference<Preference>("joint_ime_reranker_style_preference")?.apply {
            conditionVisible = supported
            isEnabled = rerankOn
        }
        findPreference<Preference>("nazuna_model_status_preference")?.apply {
            conditionVisible = supported
            if (supported) {
                summary = if (model != null) {
                    getString(
                        R.string.nazuna_model_status_ready,
                        model.name,
                        model.length() / (1024.0 * 1024.0),
                        model.parentFile?.name ?: "nazuna",
                    )
                } else {
                    getString(R.string.nazuna_model_status_missing)
                }
            }
        }
    }
}

@AndroidEntryPoint
class OptimizationPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_optimization

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {
        super.onPreferencesReady(savedInstanceState, rootKey)
        bindSmartCorrectionMasterSwitch()
        syncSmartCorrectionPreferences()
    }

    override fun onPreferencesResumed() {
        super.onPreferencesResumed()
        syncSmartCorrectionPreferences()
    }

    private val optimizationListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "enable_typo_correction_japanese_flick_keyboard_preference" ||
            key == "omission_search_preference" ||
            key == "enable_joint_ime_reranker_preference"
        ) {
            syncSmartCorrectionPreferences()
        }
    }

    override fun onStart() {
        super.onStart()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .registerOnSharedPreferenceChangeListener(optimizationListener)
    }

    override fun onStop() {
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .unregisterOnSharedPreferenceChangeListener(optimizationListener)
        super.onStop()
    }

    private fun bindSmartCorrectionMasterSwitch() {
        findPreference<SwitchPreferenceCompat>("enable_smart_japanese_correction_preference")?.apply {
            summary = getString(
                if (CandidateRerankerProvider.isSupported) {
                    R.string.enable_smart_japanese_correction_preference_summary
                } else {
                    R.string.enable_smart_japanese_correction_preference_summary_lite
                }
            )
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as Boolean
                val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
                prefs.edit().apply {
                    putBoolean("enable_typo_correction_japanese_flick_keyboard_preference", enabled)
                    putBoolean("omission_search_preference", enabled)
                    if (CandidateRerankerProvider.isSupported) {
                        putBoolean("enable_joint_ime_reranker_preference", enabled)
                    }
                }.apply()
                findPreference<SwitchPreferenceCompat>("enable_typo_correction_japanese_flick_keyboard_preference")?.isChecked = enabled
                findPreference<SwitchPreferenceCompat>("omission_search_preference")?.isChecked = enabled
                if (CandidateRerankerProvider.isSupported) {
                    findPreference<SwitchPreferenceCompat>("enable_joint_ime_reranker_preference")?.isChecked = enabled
                }
                true
            }
        }
    }

    private fun syncSmartCorrectionPreferences() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val flickOn = preferences.getBoolean("enable_typo_correction_japanese_flick_keyboard_preference", true)
        val omissionOn = preferences.getBoolean("omission_search_preference", true)
        val rerankOn = CandidateRerankerProvider.isSupported &&
            preferences.getBoolean("enable_joint_ime_reranker_preference", true)
        findPreference<SwitchPreferenceCompat>("enable_smart_japanese_correction_preference")?.isChecked =
            flickOn || omissionOn || rerankOn
        findPreference<SwitchPreferenceCompat>("enable_typo_correction_japanese_flick_keyboard_preference")?.isChecked = flickOn
        findPreference<SwitchPreferenceCompat>("omission_search_preference")?.isChecked = omissionOn
        findPreference<SwitchPreferenceCompat>("enable_joint_ime_reranker_preference")?.apply {
            val supported = CandidateRerankerProvider.isSupported
            conditionVisible = supported
            if (supported) {
                isChecked = rerankOn
                val model = CandidateRerankerProvider.findInstalledModel(requireContext())
                summary = if (model != null) {
                    getString(
                        R.string.enable_joint_ime_reranker_summary_ready,
                        model.name,
                        model.length() / (1024.0 * 1024.0),
                    )
                } else {
                    getString(R.string.enable_joint_ime_reranker_summary_missing)
                }
            }
        }
        findPreference<Preference>("joint_ime_reranker_style_preference")?.apply {
            conditionVisible = CandidateRerankerProvider.isSupported
            isEnabled = rerankOn
        }
    }
}

@AndroidEntryPoint
class ConversionEnginePreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_conversion_engine

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {
        super.onPreferencesReady(savedInstanceState, rootKey)
        listOf(
            "learn_prediction_preference" to R.string.learn_dictionary_prefix_match_summary,
            "user_dictionary_prefix_match_number" to R.string.user_dictionary_prefix_match_summary,
        ).forEach { (key, summaryResource) ->
            findPreference<SeekBarPreference>(key)?.apply {
                summary = getString(summaryResource, value)
                setOnPreferenceChangeListener { _, newValue ->
                    summary = getString(summaryResource, newValue as Int)
                    true
                }
            }
        }
        listOf(
            "settings_engine_enable_learning_dictionary_link" to "learn_dictionary_preference",
            "settings_engine_enable_user_dictionary_link" to "user_dictionary_preference",
        ).forEach { (link, parent) ->
            findPreference<Preference>(link)?.setOnPreferenceClickListener {
                navigateSafely(R.id.dictionaryPreferenceFragment, bundleOf(ARG_HIGHLIGHT_PREFERENCE_KEY to parent))
                true
            }
        }
        findPreference<SwitchPreferenceCompat>("enable_smart_japanese_correction_preference")?.apply {
            summary = getString(
                if (CandidateRerankerProvider.isSupported) {
                    R.string.enable_smart_japanese_correction_preference_summary
                } else {
                    R.string.enable_smart_japanese_correction_preference_summary_lite
                }
            )
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as Boolean
                val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
                prefs.edit().apply {
                    putBoolean("enable_typo_correction_japanese_flick_keyboard_preference", enabled)
                    putBoolean("omission_search_preference", enabled)
                    if (CandidateRerankerProvider.isSupported) {
                        putBoolean("enable_joint_ime_reranker_preference", enabled)
                    }
                }.apply()
                findPreference<SwitchPreferenceCompat>("enable_typo_correction_japanese_flick_keyboard_preference")?.isChecked = enabled
                findPreference<SwitchPreferenceCompat>("omission_search_preference")?.isChecked = enabled
                if (CandidateRerankerProvider.isSupported) {
                    findPreference<SwitchPreferenceCompat>("enable_joint_ime_reranker_preference")?.isChecked = enabled
                }
                true
            }
        }
        syncDictionaryDependencies()
    }

    override fun onPreferencesResumed() {
        super.onPreferencesResumed()
        syncDictionaryDependencies()
    }

    private val dictionaryListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "learn_dictionary_preference" ||
            key == "user_dictionary_preference" ||
            key == "enable_typo_correction_japanese_flick_keyboard_preference" ||
            key == "omission_search_preference" ||
            key == "enable_joint_ime_reranker_preference"
        ) {
            syncDictionaryDependencies()
        }
    }

    override fun onStart() {
        super.onStart()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .registerOnSharedPreferenceChangeListener(dictionaryListener)
    }

    override fun onStop() {
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .unregisterOnSharedPreferenceChangeListener(dictionaryListener)
        super.onStop()
    }

    private fun syncDictionaryDependencies() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val learningEnabled = preferences.getBoolean("learn_dictionary_preference", true)
        val userEnabled = preferences.getBoolean("user_dictionary_preference", true)
        findPreference<Preference>("enable_prediction_search_learn_dictionary_preference")?.isEnabled = learningEnabled
        findPreference<Preference>("user_dictionary_prefix_match_number")?.isEnabled = userEnabled
        findPreference<Preference>("user_dictionary_prediction_candidate_limit_preference")?.isEnabled = userEnabled
        findPreference<Preference>("settings_engine_enable_learning_dictionary_link")?.conditionVisible = !learningEnabled
        findPreference<Preference>("settings_engine_enable_user_dictionary_link")?.conditionVisible = !userEnabled
        findPreference<SwitchPreferenceCompat>("enable_smart_japanese_correction_preference")?.apply {
            val flickOn = preferences.getBoolean("enable_typo_correction_japanese_flick_keyboard_preference", true)
            val omissionOn = preferences.getBoolean("omission_search_preference", true)
            val rerankOn = CandidateRerankerProvider.isSupported &&
                preferences.getBoolean("enable_joint_ime_reranker_preference", true)
            isChecked = flickOn || omissionOn || rerankOn
        }
        findPreference<Preference>("enable_joint_ime_reranker_preference")?.apply {
            val supported = CandidateRerankerProvider.isSupported
            conditionVisible = supported
            if (supported) {
                val model = CandidateRerankerProvider.findInstalledModel(requireContext())
                summary = if (model != null) {
                    getString(
                        R.string.enable_joint_ime_reranker_summary_ready,
                        model.name,
                        model.length() / (1024.0 * 1024.0),
                    )
                } else {
                    getString(R.string.enable_joint_ime_reranker_summary_missing)
                }
            }
        }
        findPreference<Preference>("joint_ime_reranker_style_preference")?.apply {
            conditionVisible = CandidateRerankerProvider.isSupported
            isEnabled = preferences.getBoolean("enable_joint_ime_reranker_preference", true)
        }
    }
}

@AndroidEntryPoint
class AiConversionPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_ai_conversion
}

@AndroidEntryPoint
class OperationFeedbackPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_operation_feedback
}

@AndroidEntryPoint
class ClipboardShortcutPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_clipboard_shortcut
}

@AndroidEntryPoint
class GeneralInfoPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_general_info
}

@AndroidEntryPoint
class AdvancedPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_advanced
}

@AndroidEntryPoint
class LegacyCommonPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_common_legacy
    private var sectionTitle: CharSequence? = null
    private var isSection = false

    override fun createPreferenceHierarchy(context: Context): PreferenceScreen {
        val original = super.createPreferenceHierarchy(context)
        val sections = (0 until original.preferenceCount).map { original.getPreference(it) }
        val target = arguments?.getString(ARG_SECTION_KEY)
            ?: arguments?.getString(ARG_HIGHLIGHT_PREFERENCE_KEY)
            ?: arguments?.getString(LegacyPreferenceResultFilter.ARG_LEGACY_SEARCH_TARGET_KEY)
        val selected = target?.let { key ->
            sections.firstOrNull { it.key == key || (it as? PreferenceGroup)?.findPreference<Preference>(key) != null }
        }
        isSection = selected != null
        sectionTitle = selected?.title
        if (selected != null) {
            // PreferenceGroup removal schedules AndroidX callbacks on main as well.
            configureHierarchyOnMain {
                sections.filter { it !== selected }.forEach(original::removePreference)
            }
            return original
        }
        // Reuse the existing titles, summaries and XML-owned keys without changing saved values.
        return preferenceManager.createPreferenceScreen(context).apply {
            sections.forEach { section ->
                addPreference(Preference(context).apply {
                    key = section.key
                    title = section.title
                    summary = section.summary
                    isPersistent = false
                    isIconSpaceReserved = false
                    configureClickListener {
                        navigateSafely(R.id.legacyCommonSectionFragment, bundleOf(ARG_SECTION_KEY to section.key))
                        true
                    }
                })
            }
        }
    }

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {
        if (isSection) super.onPreferencesReady(savedInstanceState, rootKey)
    }

    override fun onPreferencesResumed() {
        if (isSection) {
            super.onPreferencesResumed()
            (activity as? AppCompatActivity)?.supportActionBar?.title = sectionTitle
        }
    }

    companion object {
        const val ARG_SECTION_KEY = "legacy_common_section_key"
    }
}


@AndroidEntryPoint
class InputFlickPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_input_flick

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {
        super.onPreferencesReady(savedInstanceState, rootKey)
        findPreference<SeekBarPreference>("long_press_timeout_preference")?.apply {
            setOnPreferenceClickListener(null)
            setOnPreferenceChangeListener { _, next ->
                summary = getString(R.string.settings_value_ms, next as Int)
                true
            }
        }
        findPreference<Preference>("settings_input_trial")?.setOnPreferenceClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardTrialDialog.show(childFragmentManager,
                    com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.currentKeyboardPreviewTarget(requireContext()))
            }
            true
        }
    }
}

@AndroidEntryPoint
class AiVoicePreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_ai_voice
    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {
        super.onPreferencesReady(savedInstanceState, rootKey)
        findPreference<Preference>("setting_route_ai_conversion")?.isVisible =
            com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig.hasZenz ||
                com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig.hasGemma
    }
}

@AndroidEntryPoint
class ExternalKeyboardPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_external_keyboard
}
