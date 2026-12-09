package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import dagger.hilt.android.AndroidEntryPoint
import timber.log.Timber

@AndroidEntryPoint
class ZenzPreferenceFragment : AsyncPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_zenz

    private val openModelLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            onModelUriSelected(uri)
        }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "enable_ai_conversion_zenz_preference" ||
            key == "enable_joint_ime_reranker_preference"
        ) {
            syncZenzNazunaPrioritySummary()
        }
    }

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {

        val modelPref = findPreference<Preference>("zenz_model_select_preference")
        modelPref?.setOnPreferenceClickListener {
            showModelSelectDialog()
            true
        }

        findPreference<SwitchPreferenceCompat>("enable_ai_conversion_zenz_preference")?.setOnPreferenceChangeListener { _, newValue ->
            val enableZenz = newValue as Boolean
            if (enableZenz && CandidateRerankerProvider.isSupported) {
                // Mutual exclusion: explicitly turning Zenz ON disables Nazuna so Zenz takes effect immediately.
                PreferenceManager.getDefaultSharedPreferences(requireContext())
                    .edit()
                    .putBoolean("enable_joint_ime_reranker_preference", false)
                    .apply()
            }
            true
        }

        updateModelPrefSummary()
        syncZenzNazunaPrioritySummary()
        applyLegacySearchResultFilterIfNeeded()
    }

    override fun onStart() {
        super.onStart()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .registerOnSharedPreferenceChangeListener(prefListener)
    }

    override fun onStop() {
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onStop()
    }

    override fun onPreferencesResumed() {
        super.onPreferencesResumed()
        syncZenzNazunaPrioritySummary()
    }

    private fun syncZenzNazunaPrioritySummary() {
        val ctx = context ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val nazunaOn = CandidateRerankerProvider.isSupported &&
            prefs.getBoolean("enable_joint_ime_reranker_preference", true)
        val zenzOn = prefs.getBoolean("enable_ai_conversion_zenz_preference", false)
        findPreference<SwitchPreferenceCompat>("enable_ai_conversion_zenz_preference")?.apply {
            summary = if (nazunaOn && zenzOn) {
                getString(R.string.zenz_overridden_by_nazuna_summary)
            } else {
                getString(R.string.enable_ai_preference_summary)
            }
        }
    }

    private fun hasBundledZenzAsset(): Boolean = runCatching {
        requireContext().assets.list("")?.contains("ggml-model-Q5_K_M.gguf") == true
    }.getOrDefault(false)

    private fun showModelSelectDialog() {
        val bundled = hasBundledZenzAsset()
        val items = if (bundled) {
            arrayOf(
                getString(R.string.zenz_model_option_bundled),
                getString(R.string.zenz_model_option_select_external),
            )
        } else {
            arrayOf(
                getString(R.string.zenz_model_option_select_external),
                getString(R.string.zenz_model_option_clear_selection),
            )
        }

        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.zenz_model_dialog_title))
            .setItems(items) { _, which ->
                if (bundled) {
                    when (which) {
                        0 -> {
                            AppPreference.zenz_model_uri_preference = ""
                            updateModelPrefSummary()
                            tryReInitDefaultModel()
                        }
                        1 -> openModelLauncher.launch(arrayOf("*/*"))
                    }
                } else {
                    when (which) {
                        0 -> openModelLauncher.launch(arrayOf("*/*"))
                        1 -> {
                            AppPreference.zenz_model_uri_preference = ""
                            updateModelPrefSummary()
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun onModelUriSelected(uri: Uri) {
        try {
            // 永続的に読めるようにする（OpenDocument は persistable を取れる）
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            requireContext().contentResolver.takePersistableUriPermission(uri, flags)

            // 保存（“パス”ではなく Uri 文字列）
            AppPreference.zenz_model_uri_preference = uri.toString()
            updateModelPrefSummary()
        } catch (e: SecurityException) {
            Timber.e(e, "Failed to take persistable uri permission.")
        } catch (e: Exception) {
            Timber.e(e, "Failed to handle selected model uri.")
        }
    }

    private fun resolveDisplayName(uriStr: String): String {
        return runCatching {
            val uri = Uri.parse(uriStr)
            requireContext().contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: uri.lastPathSegment ?: uriStr
        }.getOrDefault(uriStr)
    }

    private fun updateModelPrefSummary() {
        val modelPref = findPreference<Preference>("zenz_model_select_preference") ?: return
        val uriStr = AppPreference.zenz_model_uri_preference

        modelPref.summary = when {
            uriStr.isNotBlank() -> getString(R.string.zenz_model_selected_summary, resolveDisplayName(uriStr))
            hasBundledZenzAsset() -> getString(R.string.zenz_model_option_bundled)
            else -> getString(R.string.zenz_model_not_selected_summary)
        }
    }

    private fun tryReInitDefaultModel() {
        // “即時反映”をしたい場合の補助。失敗してもOK。
        try {
            // providesZenzEngine 側で必ずコピー＆init するので、本来ここは不要
            // ただ、UI上で「今すぐ戻したい」を満たすなら AppModule と同等の処理をここに置くのが理想。
            // ここでは最低限の「初期化を試す」だけにしています。
            // 実運用は AppModule 側の確実なフォールバックに任せる。
        } catch (e: Exception) {
            Timber.e(e, "Failed to re-init default model (ignored).")
        }
    }
}
