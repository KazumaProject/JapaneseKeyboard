package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.AsyncPreferenceFragment
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.applyLegacySearchResultFilterIfNeeded
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.navigateSafely
import dagger.hilt.android.AndroidEntryPoint

abstract class BaseFitPreferenceFragment : AsyncPreferenceFragment() {

    protected abstract val layoutKind: AdaptiveLayoutKind
    protected abstract val keyPrefix: String
    private var activeDialog: AlertDialog? = null

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {
        refreshProfileSummary()

        findPreference<Preference>("${keyPrefix}_active_profile")?.setOnPreferenceClickListener {
            showProfilePickerDialog()
            true
        }
        findPreference<Preference>("${keyPrefix}_start_calibration")?.setOnPreferenceClickListener {
            navigateSafely(R.id.fitCalibrationFragment, bundleOf(ARG_LAYOUT_KIND to layoutKind.name))
            true
        }
        findPreference<Preference>("${keyPrefix}_open_editor")?.setOnPreferenceClickListener {
            navigateSafely(R.id.fitLayoutEditorFragment, bundleOf(ARG_LAYOUT_KIND to layoutKind.name))
            true
        }
        findPreference<Preference>("${keyPrefix}_open_report")?.setOnPreferenceClickListener {
            navigateSafely(R.id.fitHabitReportFragment, bundleOf(ARG_LAYOUT_KIND to layoutKind.name))
            true
        }
        findPreference<Preference>("${keyPrefix}_export_json")?.setOnPreferenceClickListener {
            val ctx = context ?: return@setOnPreferenceClickListener true
            val json = AdaptivePreferences(ctx).exportProfilesJson(layoutKind)
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("fit_profiles_json", json))
            Toast.makeText(ctx, getString(R.string.fit_toast_exported_json), Toast.LENGTH_SHORT).show()
            true
        }
        findPreference<Preference>("${keyPrefix}_import_json")?.setOnPreferenceClickListener {
            showImportDialog()
            true
        }
        findPreference<Preference>("${keyPrefix}_reset_all")?.setOnPreferenceClickListener {
            showResetAllDialog()
            true
        }
        applyLegacySearchResultFilterIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        if (preferenceScreen != null) {
            refreshProfileSummary()
        }
    }

    override fun onDestroyView() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroyView()
    }

    private fun refreshProfileSummary() {
        val ctx = context ?: return
        val prefs = AdaptivePreferences(ctx)
        val surface = AdaptivePreferences.currentOrientationSurface(ctx)
        val active = prefs.activeProfile(layoutKind, surface)
        findPreference<Preference>("${keyPrefix}_active_profile")?.summary = active.name
    }

    private fun showProfilePickerDialog() {
        val ctx = context ?: return
        val prefs = AdaptivePreferences(ctx)
        val surface = AdaptivePreferences.currentOrientationSurface(ctx)
        val profiles = prefs.allProfiles(layoutKind)
        val active = prefs.activeProfile(layoutKind, surface)
        val names = profiles.map { it.name }.toTypedArray()
        val checked = profiles.indexOfFirst { it.id == active.id }.coerceAtLeast(0)
        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.fit_settings_active_profile)
            .setSingleChoiceItems(names, checked) { dialog, which ->
                val chosen = profiles.getOrNull(which) ?: return@setSingleChoiceItems
                prefs.setActiveProfileId(layoutKind, surface, chosen.id)
                refreshProfileSummary()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { activeDialog = null }
            .show()
    }

    private fun showImportDialog() {
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            hint = "{ ... } / [ ... ]"
            minLines = 3
            maxLines = 6
        }
        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.fit_settings_import_json)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val count = AdaptivePreferences(ctx).importProfilesJson(layoutKind, input.text.toString())
                val msg = when (count) {
                    AdaptivePreferences.IMPORT_CAPACITY_EXCEEDED ->
                        getString(R.string.fit_toast_import_capacity, AdaptivePreferences.MAX_CUSTOM_PROFILES)
                    0 -> getString(R.string.fit_toast_import_invalid)
                    else -> getString(R.string.fit_toast_imported_count, count)
                }
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                refreshProfileSummary()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { activeDialog = null }
            .show()
    }

    private fun showResetAllDialog() {
        val ctx = context ?: return
        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.fit_settings_reset_all)
            .setMessage(R.string.fit_settings_reset_all_summary)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                AdaptivePreferences(ctx).resetAllLearningData(layoutKind)
                Toast.makeText(ctx, getString(R.string.fit_toast_reset_done), Toast.LENGTH_SHORT).show()
                refreshProfileSummary()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { activeDialog = null }
            .show()
    }

    companion object {
        const val ARG_LAYOUT_KIND = "fit_layout_kind"
    }
}

@AndroidEntryPoint
class FitTenkeyPreferenceFragment : BaseFitPreferenceFragment() {
    override val preferencesXmlRes = R.xml.pref_fit_tenkey
    override val layoutKind = AdaptiveLayoutKind.TENKEY
    override val keyPrefix = "fit_tenkey"
}

@AndroidEntryPoint
class FitQwertyPreferenceFragment : BaseFitPreferenceFragment() {
    override val preferencesXmlRes = R.xml.pref_fit_qwerty
    override val layoutKind = AdaptiveLayoutKind.QWERTY
    override val keyPrefix = "fit_qwerty"
}
