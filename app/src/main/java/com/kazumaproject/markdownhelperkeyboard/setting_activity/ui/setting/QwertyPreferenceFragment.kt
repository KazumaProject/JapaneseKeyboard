package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.SeekBarPreference
import com.kazumaproject.markdownhelperkeyboard.R
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale

@AndroidEntryPoint
open class QwertyPreferenceFragment : AsyncPreferenceFragment() {
    protected open val preferenceResource: Int = R.xml.pref_qwerty
    override val preferencesXmlRes: Int get() = preferenceResource

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {

        findPreference<Preference>("qwerty_gap_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.qwertyGapFragment, Bundle().apply { putBoolean("romaji", this@QwertyPreferenceFragment is QwertyRomajiPreferenceFragment) })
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
