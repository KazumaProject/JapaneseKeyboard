package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.SharedPreferences
import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SeekBarPreference
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity.FlickSensitivityPreviewPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity.FlickSensitivityStudioFragment
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
open class QwertyPreferenceFragment : AsyncPreferenceFragment() {
    @Inject
    lateinit var appPreference: AppPreference

    private var qwertyFlickPrefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var qwertyFlickObservedPrefs: SharedPreferences? = null

    protected open val preferenceResource: Int = R.xml.pref_qwerty
    override val preferencesXmlRes: Int get() = preferenceResource

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {

        findPreference<Preference>("qwerty_gap_preference")?.setOnPreferenceClickListener {
            navigateSafely(
                R.id.qwertyGapFragment,
                Bundle().apply {
                    putBoolean(
                        "romaji",
                        this@QwertyPreferenceFragment is QwertyRomajiPreferenceFragment ||
                            this@QwertyPreferenceFragment is QwertyModelessPreferenceFragment,
                    )
                },
            )
            true
        }

        findPreference<Preference>("qwerty_geometry_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.keyboardGeometrySettingsFragment, Bundle().apply { putString("geometryKeyboard", "QWERTY") })
            true
        }

        val qwertyButtonMarginPreference =
            findPreference<Preference>("qwerty_button_size_preference")
        qwertyButtonMarginPreference?.apply {
            setOnPreferenceClickListener {
                navigateSafely(R.id.qwertyMarginSettingFragment)
                true
            }
        }

        findPreference<Preference>("qwerty_popup_view_style_preference")?.apply {
            setOnPreferenceClickListener {
                navigateSafely(R.id.qwertyPopupStyleSettingFragment)
                true
            }
        }

        findPreference<Preference>(QWERTY_NUMBER_KEY_FLICK_SETTING_PREFERENCE)?.apply {
            setOnPreferenceClickListener {
                navigateSafely(
                    R.id.qwertyNumberKeyFlickSettingFragment
                )
                true
            }
        }

        findPreference<FlickSensitivityPreviewPreference>(
            FlickSensitivityStudioFragment.KEY_QWERTY_STUDIO_PREFERENCE
        )?.apply {
            onOpenStudio = {
                navigateSafely(
                    R.id.flickSensitivityStudioFragment,
                    Bundle().apply {
                        putString(
                            FlickSensitivityStudioFragment.ARG_INITIAL_SURFACE,
                            FlickSensitivityStudioFragment.SURFACE_QWERTY,
                        )
                    },
                )
            }
            setOnPreferenceClickListener {
                navigateSafely(
                    R.id.flickSensitivityStudioFragment,
                    Bundle().apply {
                        putString(
                            FlickSensitivityStudioFragment.ARG_INITIAL_SURFACE,
                            FlickSensitivityStudioFragment.SURFACE_QWERTY,
                        )
                    },
                )
                true
            }
        }

        findPreference<SeekBarPreference>(AppPreference.QWERTY_FLICK_SENSITIVITY_KEY)?.apply {
            syncQwertyFlickSensitivitySummary(this)
            setOnPreferenceChangeListener { pref, newValue ->
                (newValue as? Int)?.let { value ->
                    syncQwertyFlickSensitivitySummary(pref as? SeekBarPreference, value)
                }
                true
            }
        }

        findPreference<ListPreference>(AppPreference.QWERTY_FLICK_THRESHOLD_SHAPE_KEY)?.apply {
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        }

        registerQwertyFlickPreferenceListener()

        findPreference<SeekBarPreference>(QWERTY_GLIDE_TRAIL_FADE_MS_PREFERENCE)?.apply {
            summaryProvider = Preference.SummaryProvider<SeekBarPreference> { pref ->
                "${pref.value} ms"
            }
        }

        findPreference<SeekBarPreference>(QWERTY_GLIDE_TRAIL_WIDTH_TENTHS_DP_PREFERENCE)?.apply {
            summaryProvider = Preference.SummaryProvider<SeekBarPreference> { pref ->
                String.format(Locale.US, "%.1f dp", pref.value / 10f)
            }
        }

        applyLegacySearchResultFilterIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        syncQwertyFlickPreferencesFromStorage()
    }

    override fun onDestroyView() {
        qwertyFlickPrefListener?.let { listener ->
            qwertyFlickObservedPrefs?.unregisterOnSharedPreferenceChangeListener(listener)
        }
        qwertyFlickPrefListener = null
        qwertyFlickObservedPrefs = null
        findPreference<FlickSensitivityPreviewPreference>(
            FlickSensitivityStudioFragment.KEY_QWERTY_STUDIO_PREFERENCE
        )?.apply {
            onOpenStudio = null
            clearPreview()
        }
        super.onDestroyView()
    }

    private fun syncQwertyFlickSensitivitySummary(
        preference: SeekBarPreference?,
        valueOverride: Int? = null,
    ) {
        preference ?: return
        if (!isAdded || context == null) return
        val targetValue = valueOverride ?: preference.value
        preference.summary = when (targetValue) {
            in 0..50 -> getString(R.string.sensitivity_very_high)
            in 51..90 -> getString(R.string.sensitivity_high)
            in 91..110 -> getString(R.string.sensitivity_normal)
            in 111..150 -> getString(R.string.sensitivity_less)
            in 151..200 -> getString(R.string.sensitivity_low)
            else -> ""
        }
    }

    private fun syncQwertyFlickPreferencesFromStorage() {
        if (!isAdded || context == null || !::appPreference.isInitialized) return
        val storedSensitivity = appPreference.qwerty_flick_sensitivity_preference.coerceIn(1, 200)
        findPreference<SeekBarPreference>(AppPreference.QWERTY_FLICK_SENSITIVITY_KEY)?.apply {
            if (value != storedSensitivity) value = storedSensitivity
            syncQwertyFlickSensitivitySummary(this, storedSensitivity)
        }
        val storedShape = FlickThresholdShape.fromPreferenceValue(
            appPreference.qwerty_flick_threshold_shape_preference
        ).preferenceValue
        findPreference<ListPreference>(AppPreference.QWERTY_FLICK_THRESHOLD_SHAPE_KEY)?.apply {
            if (value != storedShape) value = storedShape
        }
        findPreference<FlickSensitivityPreviewPreference>(
            FlickSensitivityStudioFragment.KEY_QWERTY_STUDIO_PREFERENCE
        )?.refreshFromPreferences()
    }

    private fun registerQwertyFlickPreferenceListener() {
        qwertyFlickPrefListener?.let { listener ->
            qwertyFlickObservedPrefs?.unregisterOnSharedPreferenceChangeListener(listener)
        }
        qwertyFlickPrefListener = null
        qwertyFlickObservedPrefs = null
        val hasQwertyFlickControls =
            findPreference<Preference>(FlickSensitivityStudioFragment.KEY_QWERTY_STUDIO_PREFERENCE) != null ||
                findPreference<Preference>(AppPreference.QWERTY_FLICK_SENSITIVITY_KEY) != null
        if (!hasQwertyFlickControls) return
        val prefs = preferenceManager?.sharedPreferences ?: return
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (!isAdded || context == null || view == null) return@OnSharedPreferenceChangeListener
            if (key == null || key.startsWith("qwerty_flick_")) {
                syncQwertyFlickPreferencesFromStorage()
            }
        }
        qwertyFlickObservedPrefs = prefs
        qwertyFlickPrefListener = listener
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        private const val QWERTY_NUMBER_KEY_FLICK_SETTING_PREFERENCE =
            "qwerty_number_key_flick_setting_preference"
        private const val QWERTY_GLIDE_TRAIL_FADE_MS_PREFERENCE =
            "qwerty_glide_trail_fade_ms_preference"
        private const val QWERTY_GLIDE_TRAIL_WIDTH_TENTHS_DP_PREFERENCE =
            "qwerty_glide_trail_width_tenths_dp_preference"
    }
}

@AndroidEntryPoint
class QwertyEnglishPreferenceFragment : QwertyPreferenceFragment() {
    override val preferenceResource: Int = R.xml.pref_qwerty_english
}

@AndroidEntryPoint
class QwertyRomajiPreferenceFragment : QwertyPreferenceFragment() {
    override val preferenceResource: Int = R.xml.pref_qwerty_romaji
}

@AndroidEntryPoint
class QwertyModelessPreferenceFragment : QwertyPreferenceFragment() {
    override val preferenceResource: Int = R.xml.pref_qwerty_modeless

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {
        super.onPreferencesReady(savedInstanceState, rootKey)
        findPreference<Preference>("romaji_english_boundary_rules_preference")
            ?.setOnPreferenceClickListener {
                navigateSafely(R.id.romajiEnglishBoundaryRuleFragment)
                true
            }
    }
}
