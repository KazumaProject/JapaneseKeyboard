package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import androidx.core.os.bundleOf
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceManager
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateReranker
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

private fun disableAutoZenzWhenNazunaEnabled(context: Context) {
    PreferenceManager.getDefaultSharedPreferences(context)
        .edit()
        .putBoolean("enable_ai_conversion_zenz_preference", false)
        .putBoolean("enable_zenz_rerank_preference", false)
        .apply()
}

internal fun syncNazunaThreadsPreference(
    preference: ListPreference?,
    preferences: SharedPreferences,
    availableProcessors: Int = Runtime.getRuntime().availableProcessors(),
) {
    preference ?: return
    val defaultValue = CandidateReranker.defaultNazunaThreads(availableProcessors).toString()
    preference.setDefaultValue(defaultValue)
    val stored = runCatching { preferences.getString(preference.key, null) }.getOrNull()
    val effective = stored ?: defaultValue
    if (preference.value != effective) {
        // Mirror the CPU-adaptive default in UI without persisting an unchosen value on screen open.
        val wasPersistent = preference.isPersistent
        preference.isPersistent = false
        preference.value = effective
        preference.isPersistent = wasPersistent
    }
}

internal fun normalizeNazunaMaxCandidatesEntryValue(raw: String?): String {
    val parsed = raw?.toIntOrNull() ?: return "16"
    return when {
        parsed <= 5 -> "5"
        parsed <= 9 -> "8"
        parsed <= 13 -> "12"
        parsed <= 19 -> "16"
        parsed <= 27 -> "24"
        else -> "32"
    }
}

internal fun syncNazunaMaxCandidatesPreference(
    preference: ListPreference?,
    preferences: SharedPreferences,
) {
    preference ?: return
    val defaultValue = "16"
    preference.setDefaultValue(defaultValue)
    val stored = runCatching { preferences.getString(preference.key, null) }.getOrNull()
    if (stored == null) {
        if (preference.value != defaultValue) {
            val wasPersistent = preference.isPersistent
            preference.isPersistent = false
            preference.value = defaultValue
            preference.isPersistent = wasPersistent
        }
        return
    }
    val validValues = preference.entryValues?.map { it.toString() }?.toSet().orEmpty()
    if (stored in validValues) {
        if (preference.value != stored) {
            val wasPersistent = preference.isPersistent
            preference.isPersistent = false
            preference.value = stored
            preference.isPersistent = wasPersistent
        }
        return
    }
    // Migrate legacy persisted values (e.g. 2, 3, 4, 6, 10 from older releases) to the nearest
    // valid option so ListPreference never displays "Not set" and AppPreference stays in sync.
    val normalized = normalizeNazunaMaxCandidatesEntryValue(stored)
    val effective = if (validValues.isEmpty() || normalized in validValues) normalized else defaultValue
    preferences.edit().putString(preference.key, effective).apply()
    if (preference.value != effective) {
        val wasPersistent = preference.isPersistent
        preference.isPersistent = false
        preference.value = effective
        preference.isPersistent = wasPersistent
    }
}

internal fun syncKeepComposingTextPrioritySummary(
    preference: SwitchPreferenceCompat?,
    preferences: SharedPreferences,
    context: Context,
) {
    preference ?: return
    val liveOn = preferences.getBoolean("live_conversion_preference", false)
    val bunsetsuOn = preferences.getBoolean("conversion_bunsetsu_separation_preference", false)
    preference.summaryOff = context.getString(R.string.conversion_keep_composing_text_summary_off)
    preference.summaryOn = when {
        liveOn && bunsetsuOn -> context.getString(R.string.conversion_keep_composing_text_summary_on_both_priority)
        liveOn -> context.getString(R.string.conversion_keep_composing_text_summary_on_live_priority)
        bunsetsuOn -> context.getString(R.string.conversion_keep_composing_text_summary_on_bunsetsu_priority)
        else -> context.getString(R.string.conversion_keep_composing_text_summary_on)
    }
}

internal fun syncConversionCursorResizeRangeSummary(
    preference: SwitchPreferenceCompat?,
    preferences: SharedPreferences,
    context: Context,
) {
    preference ?: return
    val bunsetsuCursorMoveActive =
        preferences.getBoolean("conversion_bunsetsu_separation_preference", false) &&
            preferences.getBoolean("conversion_bunsetsu_cursor_move_preference", false)
    preference.summaryOff = context.getString(R.string.conversion_cursor_resize_range_summary_off)
    preference.summaryOn = if (bunsetsuCursorMoveActive) {
        context.getString(R.string.conversion_cursor_resize_range_summary_on_bunsetsu_priority)
    } else {
        context.getString(R.string.conversion_cursor_resize_range_summary_on)
    }
}

private fun resolveNazunaRerankerSummary(context: Context): String {
    val model = CandidateRerankerProvider.findInstalledModel(context)
    if (model != null) {
        val displayName = CandidateRerankerProvider.customModelDisplayName(context) ?: model.name
        return context.getString(
            R.string.enable_joint_ime_reranker_summary_ready,
            displayName,
            model.length() / (1024.0 * 1024.0),
        )
    }
    if (CandidateRerankerProvider.hasBundledModelAsset(context)) {
        val sizeBytes = CandidateRerankerProvider.bundledModelSizeBytes(context)
        val sizeMb = if (sizeBytes > 0L) sizeBytes / (1024.0 * 1024.0) else 20.9
        return context.getString(
            R.string.enable_joint_ime_reranker_summary_ready,
            CandidateRerankerProvider.TARGET_GGUF_FILENAME,
            sizeMb,
        )
    }
    return context.getString(R.string.enable_joint_ime_reranker_summary_missing)
}

@AndroidEntryPoint
class NazunaPreferenceFragment : CommonPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_nazuna

    private var isImportingModel: Boolean = false

    private val openNazunaModelLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                importCustomNazunaModel(uri)
            }
        }

    private val nazunaListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "enable_joint_ime_reranker_preference" ||
            key == "joint_ime_reranker_style_preference" ||
            key == "nazuna_custom_model_path_preference" ||
            key == "nazuna_custom_model_name_preference"
        ) {
            syncNazunaPreferences()
        }
    }

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {
        super.onPreferencesReady(savedInstanceState, rootKey)
        findPreference<SwitchPreferenceCompat>("enable_joint_ime_reranker_preference")?.setOnPreferenceChangeListener { _, newValue ->
            if (newValue == true) {
                disableAutoZenzWhenNazunaEnabled(requireContext())
            }
            true
        }
        findPreference<Preference>("nazuna_model_select_preference")?.setOnPreferenceClickListener {
            if (!isImportingModel) {
                showNazunaModelSelectDialog()
            }
            true
        }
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

    private fun showNazunaModelSelectDialog() {
        val ctx = requireContext()
        val hasBundled = CandidateRerankerProvider.hasBundledModelAsset(ctx)
        val items = if (hasBundled) {
            arrayOf(
                getString(R.string.nazuna_model_option_bundled),
                getString(R.string.nazuna_model_option_select_external),
            )
        } else {
            arrayOf(
                getString(R.string.nazuna_model_option_select_external),
            )
        }
        AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.nazuna_model_dialog_title))
            .setItems(items) { _, which ->
                if (hasBundled && which == 0) {
                    CandidateRerankerProvider.clearCustomModelSelection(ctx)
                    Toast.makeText(
                        ctx,
                        getString(R.string.nazuna_model_reset_success),
                        Toast.LENGTH_SHORT,
                    ).show()
                    syncNazunaPreferences()
                } else {
                    openNazunaModelLauncher.launch(arrayOf("*/*"))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun importCustomNazunaModel(uri: Uri) {
        val appContext = requireContext().applicationContext
        isImportingModel = true
        findPreference<Preference>("nazuna_model_select_preference")?.apply {
            isEnabled = false
            summary = getString(R.string.nazuna_model_import_progress)
        }
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    CandidateRerankerProvider.installCustomModelFromUri(appContext, uri)
                }
            }
            isImportingModel = false
            if (!isAdded) return@launch
            result.onSuccess {
                val name = CandidateRerankerProvider.customModelDisplayName(appContext) ?: it.name
                Toast.makeText(
                    requireContext(),
                    getString(R.string.nazuna_model_import_success, name),
                    Toast.LENGTH_SHORT,
                ).show()
            }.onFailure { t ->
                Timber.e(t, "Failed to import custom Nazuna GGUF model from %s", uri)
                Toast.makeText(
                    requireContext(),
                    getString(R.string.nazuna_model_import_failed),
                    Toast.LENGTH_LONG,
                ).show()
            }
            syncNazunaPreferences()
        }
    }

    private fun syncNazunaPreferences() {
        val ctx = requireContext()
        val preferences = PreferenceManager.getDefaultSharedPreferences(ctx)
        val supported = CandidateRerankerProvider.isSupported
        val rerankOn = supported &&
            preferences.getBoolean("enable_joint_ime_reranker_preference", true)
        val model = if (supported) CandidateRerankerProvider.findInstalledModel(ctx) else null
        val customName = if (supported) CandidateRerankerProvider.customModelDisplayName(ctx) else null
        val hasBundled = supported && CandidateRerankerProvider.hasBundledModelAsset(ctx)
        val bundledMb = if (hasBundled) {
            val bytes = CandidateRerankerProvider.bundledModelSizeBytes(ctx)
            if (bytes > 0L) bytes / (1024.0 * 1024.0) else 20.9
        } else {
            0.0
        }

        findPreference<SwitchPreferenceCompat>("enable_joint_ime_reranker_preference")?.apply {
            conditionVisible = supported
            if (supported) {
                isChecked = rerankOn
                summary = resolveNazunaRerankerSummary(ctx)
            }
        }
        findPreference<Preference>("joint_ime_reranker_style_preference")?.apply {
            conditionVisible = supported
            isEnabled = rerankOn
        }
        findPreference<ListPreference>("joint_ime_reranker_threads_preference")?.apply {
            conditionVisible = supported
            isEnabled = rerankOn
            syncNazunaThreadsPreference(this, preferences)
        }
        findPreference<ListPreference>("joint_ime_reranker_max_candidates_preference")?.apply {
            conditionVisible = supported
            isEnabled = rerankOn
            syncNazunaMaxCandidatesPreference(this, preferences)
        }
        findPreference<Preference>("nazuna_model_select_preference")?.apply {
            conditionVisible = supported
            isEnabled = supported && !isImportingModel
            if (supported && !isImportingModel) {
                summary = when {
                    customName != null && model != null -> getString(
                        R.string.nazuna_model_source_external,
                        customName,
                        model.length() / (1024.0 * 1024.0),
                    )
                    model != null -> getString(
                        R.string.nazuna_model_source_bundled,
                        model.name,
                        model.length() / (1024.0 * 1024.0),
                    )
                    hasBundled -> getString(
                        R.string.nazuna_model_source_bundled,
                        CandidateRerankerProvider.TARGET_GGUF_FILENAME,
                        bundledMb,
                    )
                    else -> getString(R.string.nazuna_model_status_missing)
                }
            }
        }
        findPreference<Preference>("nazuna_model_status_preference")?.apply {
            conditionVisible = supported
            if (supported) {
                summary = when {
                    model != null -> getString(
                        R.string.nazuna_model_status_ready,
                        customName ?: model.name,
                        model.length() / (1024.0 * 1024.0),
                        if (customName != null) "custom" else (model.parentFile?.name ?: "nazuna"),
                    )
                    hasBundled -> getString(
                        R.string.nazuna_model_status_bundled_pending,
                        CandidateRerankerProvider.TARGET_GGUF_FILENAME,
                        bundledMb,
                    )
                    else -> getString(R.string.nazuna_model_status_missing)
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
        findPreference<SwitchPreferenceCompat>("enable_joint_ime_reranker_preference")?.setOnPreferenceChangeListener { _, newValue ->
            if (newValue == true) {
                disableAutoZenzWhenNazunaEnabled(requireContext())
            }
            true
        }
        bindSmartCorrectionMasterSwitch()
        syncSmartCorrectionPreferences()
    }

    override fun onPreferencesResumed() {
        super.onPreferencesResumed()
        syncSmartCorrectionPreferences()
    }

    private val optimizationListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "enable_typo_correction_japanese_flick_keyboard_preference" ||
            key == "enable_typo_correction_qwerty_romaji_keyboard_preference" ||
            key == "enable_typo_correction_qwerty_english_keyboard_preference" ||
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
                        putBoolean("enable_typo_correction_qwerty_romaji_keyboard_preference", enabled)
                        putBoolean("enable_joint_ime_reranker_preference", enabled)
                    }
                }.apply()
                findPreference<SwitchPreferenceCompat>("enable_typo_correction_japanese_flick_keyboard_preference")?.isChecked = enabled
                findPreference<SwitchPreferenceCompat>("omission_search_preference")?.isChecked = enabled
                if (CandidateRerankerProvider.isSupported) {
                    findPreference<SwitchPreferenceCompat>("enable_typo_correction_qwerty_romaji_keyboard_preference")?.isChecked = enabled
                    findPreference<SwitchPreferenceCompat>("enable_joint_ime_reranker_preference")?.isChecked = enabled
                }
                true
            }
        }
    }

    private fun syncSmartCorrectionPreferences() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val flickOn = preferences.getBoolean("enable_typo_correction_japanese_flick_keyboard_preference", true)
        val qwertyRoOn = CandidateRerankerProvider.isSupported &&
            preferences.getBoolean("enable_typo_correction_qwerty_romaji_keyboard_preference", true)
        val qwertyEnOn = preferences.getBoolean("enable_typo_correction_qwerty_english_keyboard_preference", false)
        val omissionOn = preferences.getBoolean("omission_search_preference", true)
        val rerankOn = CandidateRerankerProvider.isSupported &&
            preferences.getBoolean("enable_joint_ime_reranker_preference", true)
        findPreference<SwitchPreferenceCompat>("enable_smart_japanese_correction_preference")?.isChecked =
            flickOn || qwertyRoOn || omissionOn || rerankOn
        findPreference<SwitchPreferenceCompat>("enable_typo_correction_japanese_flick_keyboard_preference")?.isChecked = flickOn
        findPreference<SwitchPreferenceCompat>("enable_typo_correction_qwerty_romaji_keyboard_preference")?.apply {
            val supported = CandidateRerankerProvider.isSupported
            conditionVisible = supported
            if (supported) {
                isChecked = qwertyRoOn
            }
        }
        findPreference<SwitchPreferenceCompat>("enable_typo_correction_qwerty_english_keyboard_preference")?.isChecked = qwertyEnOn
        findPreference<SwitchPreferenceCompat>("omission_search_preference")?.isChecked = omissionOn
        findPreference<SwitchPreferenceCompat>("enable_joint_ime_reranker_preference")?.apply {
            val supported = CandidateRerankerProvider.isSupported
            conditionVisible = supported
            if (supported) {
                isChecked = rerankOn
                summary = resolveNazunaRerankerSummary(requireContext())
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
            "settings_engine_enable_learning_dictionary_link" to "learn_dictionary_strength_preference",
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
                        putBoolean("enable_typo_correction_qwerty_romaji_keyboard_preference", enabled)
                        putBoolean("enable_joint_ime_reranker_preference", enabled)
                    }
                }.apply()
                findPreference<SwitchPreferenceCompat>("enable_typo_correction_japanese_flick_keyboard_preference")?.isChecked = enabled
                findPreference<SwitchPreferenceCompat>("omission_search_preference")?.isChecked = enabled
                if (CandidateRerankerProvider.isSupported) {
                    findPreference<SwitchPreferenceCompat>("enable_typo_correction_qwerty_romaji_keyboard_preference")?.isChecked = enabled
                    findPreference<SwitchPreferenceCompat>("enable_joint_ime_reranker_preference")?.isChecked = enabled
                }
                true
            }
        }
        findPreference<SwitchPreferenceCompat>("enable_joint_ime_reranker_preference")?.setOnPreferenceChangeListener { _, newValue ->
            if (newValue == true) {
                disableAutoZenzWhenNazunaEnabled(requireContext())
            }
            true
        }
        syncDictionaryDependencies()
    }

    override fun onPreferencesResumed() {
        super.onPreferencesResumed()
        syncDictionaryDependencies()
    }

    private val dictionaryListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "learn_dictionary_strength_preference" ||
            key == "learn_dictionary_preference" ||
            key == "user_dictionary_preference" ||
            key == "enable_typo_correction_japanese_flick_keyboard_preference" ||
            key == "enable_typo_correction_qwerty_romaji_keyboard_preference" ||
            key == "enable_typo_correction_qwerty_english_keyboard_preference" ||
            key == "omission_search_preference" ||
            key == "enable_joint_ime_reranker_preference" ||
            key == "enable_ai_conversion_zenz_preference" ||
            key == "live_conversion_preference" ||
            key == "conversion_bunsetsu_separation_preference" ||
            key == "conversion_bunsetsu_cursor_move_preference" ||
            key == com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.CONVERSION_KEEP_COMPOSING_TEXT_KEY ||
            key == com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.CONVERSION_CURSOR_RESIZE_RANGE_KEY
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

    override fun onDestroyView() {
        findPreference<ConversionCursorRangePreviewPreference>(ConversionCursorRangePreviewPreference.KEY)
            ?.clearPreview()
        super.onDestroyView()
    }

    private fun syncDictionaryDependencies() {
        val ctx = context ?: return
        val preferences = PreferenceManager.getDefaultSharedPreferences(ctx)
        val learningEnabled = com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength.resolve(
            storedStrength = preferences.getString("learn_dictionary_strength_preference", null),
            hasLegacyEnabledKey = preferences.contains("learn_dictionary_preference"),
            legacyEnabled = preferences.getBoolean("learn_dictionary_preference", true),
        ).isEnabled
        val userEnabled = preferences.getBoolean("user_dictionary_preference", true)
        findPreference<Preference>("enable_prediction_search_learn_dictionary_preference")?.isEnabled = learningEnabled
        findPreference<Preference>("user_dictionary_prefix_match_number")?.isEnabled = userEnabled
        findPreference<Preference>("user_dictionary_prediction_candidate_limit_preference")?.isEnabled = userEnabled
        findPreference<Preference>("settings_engine_enable_learning_dictionary_link")?.conditionVisible = !learningEnabled
        findPreference<Preference>("settings_engine_enable_user_dictionary_link")?.conditionVisible = !userEnabled
        findPreference<Preference>("settings_engine_correction")?.summary = getString(
            if (CandidateRerankerProvider.isSupported) {
                R.string.settings_engine_correction_summary
            } else {
                R.string.settings_engine_correction_summary_lite
            }
        )
        findPreference<SwitchPreferenceCompat>("enable_smart_japanese_correction_preference")?.apply {
            val flickOn = preferences.getBoolean("enable_typo_correction_japanese_flick_keyboard_preference", true)
            val qwertyRoOn = CandidateRerankerProvider.isSupported &&
                preferences.getBoolean("enable_typo_correction_qwerty_romaji_keyboard_preference", true)
            val omissionOn = preferences.getBoolean("omission_search_preference", true)
            val rerankOn = CandidateRerankerProvider.isSupported &&
                preferences.getBoolean("enable_joint_ime_reranker_preference", true)
            isChecked = flickOn || qwertyRoOn || omissionOn || rerankOn
        }
        findPreference<SwitchPreferenceCompat>("enable_typo_correction_qwerty_romaji_keyboard_preference")?.apply {
            val supported = CandidateRerankerProvider.isSupported
            conditionVisible = supported
            if (supported) {
                isChecked = preferences.getBoolean("enable_typo_correction_qwerty_romaji_keyboard_preference", true)
            }
        }
        findPreference<SwitchPreferenceCompat>("enable_typo_correction_qwerty_english_keyboard_preference")?.isChecked =
            preferences.getBoolean("enable_typo_correction_qwerty_english_keyboard_preference", false)
        findPreference<Preference>("enable_joint_ime_reranker_preference")?.apply {
            val supported = CandidateRerankerProvider.isSupported
            conditionVisible = supported
            if (supported) {
                summary = resolveNazunaRerankerSummary(ctx)
            }
        }
        findPreference<Preference>("joint_ime_reranker_style_preference")?.apply {
            conditionVisible = CandidateRerankerProvider.isSupported
            isEnabled = preferences.getBoolean("enable_joint_ime_reranker_preference", true)
        }
        findPreference<ListPreference>("joint_ime_reranker_threads_preference")?.apply {
            conditionVisible = CandidateRerankerProvider.isSupported
            isEnabled = preferences.getBoolean("enable_joint_ime_reranker_preference", true)
            syncNazunaThreadsPreference(this, preferences)
        }
        findPreference<ListPreference>("joint_ime_reranker_max_candidates_preference")?.apply {
            conditionVisible = CandidateRerankerProvider.isSupported
            isEnabled = preferences.getBoolean("enable_joint_ime_reranker_preference", true)
            syncNazunaMaxCandidatesPreference(this, preferences)
        }
        findPreference<Preference>("conversion_key_long_press_ai_conversion_preference")?.apply {
            val nazunaOn = CandidateRerankerProvider.isSupported &&
                preferences.getBoolean("enable_joint_ime_reranker_preference", true)
            val zenzOn = com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig.hasZenz &&
                preferences.getBoolean("enable_ai_conversion_zenz_preference", false)
            conditionVisible = CandidateRerankerProvider.isSupported ||
                com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig.hasZenz
            summary = when {
                nazunaOn -> ctx.getString(R.string.conversion_key_long_press_ai_conversion_summary_nazuna)
                zenzOn -> ctx.getString(R.string.conversion_key_long_press_ai_conversion_summary_zenz)
                else -> ctx.getString(R.string.conversion_key_long_press_ai_conversion_summary_off)
            }
        }
        syncKeepComposingTextPrioritySummary(
            preference = findPreference(
                com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.CONVERSION_KEEP_COMPOSING_TEXT_KEY
            ),
            preferences = preferences,
            context = ctx,
        )
        syncConversionCursorResizeRangeSummary(
            preference = findPreference(
                com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.CONVERSION_CURSOR_RESIZE_RANGE_KEY
            ),
            preferences = preferences,
            context = ctx,
        )
        findPreference<ConversionCursorRangePreviewPreference>(ConversionCursorRangePreviewPreference.KEY)?.apply {
            val resizeEnabled = preferences.getBoolean(
                com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.CONVERSION_CURSOR_RESIZE_RANGE_KEY,
                false,
            )
            val keepComposing = preferences.getBoolean(
                com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.CONVERSION_KEEP_COMPOSING_TEXT_KEY,
                false,
            )
            val bunsetsuCursorPriority =
                preferences.getBoolean("conversion_bunsetsu_separation_preference", false) &&
                    preferences.getBoolean("conversion_bunsetsu_cursor_move_preference", false)
            updateOptions(
                cursorResizeRangeEnabled = resizeEnabled,
                keepComposingTextOnConversion = keepComposing,
                bunsetsuCursorMoveTakesPriority = bunsetsuCursorPriority,
            )
            if (isAdded && view != null && onTryRealKeyboard == null) {
                onTryRealKeyboard = {
                    if (isAdded && view != null) {
                        viewLifecycleOwner.lifecycleScope.launch {
                            com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardTrialDialog.show(
                                childFragmentManager,
                                com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.currentKeyboardPreviewTarget(requireContext()),
                            )
                        }
                    }
                }
            }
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
                val shortcut = if (section.key?.startsWith("setting_route_") == true) {
                    SettingDestinations.routeDestinationId(section.key) ?: return@forEach
                } else {
                    null
                }
                addPreference(Preference(context).apply {
                    key = section.key
                    title = section.title
                    summary = section.summary
                    isPersistent = false
                    isIconSpaceReserved = false
                    configureClickListener {
                        if (shortcut != null) {
                            navigateSafely(shortcut)
                        } else {
                            navigateSafely(R.id.legacyCommonSectionFragment, bundleOf(ARG_SECTION_KEY to section.key))
                        }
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
