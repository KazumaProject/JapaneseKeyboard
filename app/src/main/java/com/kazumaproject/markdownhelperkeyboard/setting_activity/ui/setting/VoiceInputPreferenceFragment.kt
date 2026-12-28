package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.SwitchPreferenceCompat
import androidx.preference.Preference
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.AiVoiceInputManager
import com.kazumaproject.markdownhelperkeyboard.gemma.GemmaLoadState
import com.kazumaproject.markdownhelperkeyboard.gemma.AiModelFormat
import com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.launch
import java.io.File
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.VoiceInputLanguage
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.VoiceInputSpaceReplacement
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import java.lang.ref.WeakReference
import java.util.Locale

class VoiceInputPreferenceFragment : AsyncPreferenceFragment() {
    override val preferencesXmlRes: Int = R.xml.pref_voice_input

    @EntryPoint @InstallIn(SingletonComponent::class)
    interface Dependencies { fun voiceManager(): AiVoiceInputManager }
    private val manager by lazy { EntryPointAccessors.fromApplication(requireContext().applicationContext, Dependencies::class.java).voiceManager() }
    private var models: List<File> = emptyList()
    private var projectors: List<File> = emptyList()
    private var projector = ""
    private var state: GemmaLoadState = GemmaLoadState.Disabled
    private var importing = false
    private var quickLanguagesDialog: AlertDialog? = null
    private var supportCheckRecognizer: SpeechRecognizer? = null
    private var languageSupportLabels: Map<String, String> = emptyMap()
    private val importModel = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFile(uri, false)
    }
    private val importProjector = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFile(uri, true)
    }

    override suspend fun preparePreferenceData(context: android.content.Context) {
        if (!AppVariantConfig.hasGemma) return
        settingsIo(SettingsLoadStage.MODELS) {
            models = manager.models.installedModels().map { it.file }
            projectors = manager.models.installedProjectors()
            projector = manager.projectorPath()
        }
    }

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {
        findPreference<ListPreference>(AppPreference.VOICE_INPUT_ENGINE_KEY)?.apply {
            if (!AppVariantConfig.hasGemma) {
                entries = arrayOf(getString(R.string.voice_input_system)); entryValues = arrayOf("system"); value = "system"
            }
            setOnPreferenceChangeListener { _, value ->
                AppPreference.voice_input_engine = value as String
                if (AppVariantConfig.hasGemma) manager.cancel()
                renderModels()
                true
            }
        }
        findPreference<ListPreference>(AppPreference.VOICE_INPUT_MODEL_KEY)?.setOnPreferenceChangeListener { _, value ->
            manager.cancel()
            AppPreference.voice_input_model = value as String
            projector = manager.projectorPath()
            state = GemmaLoadState.Disabled
            renderModels()
            true
        }
        findPreference<ListPreference>(AppPreference.VOICE_INPUT_BACKEND_KEY)?.setOnPreferenceChangeListener { _, value ->
            manager.cancel()
            AppPreference.voice_input_backend = value as String
            state = GemmaLoadState.Disabled
            renderModels()
            true
        }
        findPreference<ListPreference>("voice_input_projector")?.setOnPreferenceChangeListener { _, value ->
            viewLifecycleOwner.lifecycleScope.launch {
                runCatching { manager.models.selectProjectorForModel(AppPreference.voice_input_model, value as String) }
                    .onSuccess { projector = value as String; state = GemmaLoadState.Disabled; renderModels() }
                    .onFailure { showError(it) }
            }
            false
        }
        findPreference<Preference>("voice_input_import_model")?.setOnPreferenceClickListener { importModel.launch(arrayOf("*/*")); true }
        findPreference<Preference>("voice_input_import_projector")?.setOnPreferenceClickListener { importProjector.launch(arrayOf("*/*")); true }
        findPreference<Preference>("voice_input_load_model")?.setOnPreferenceClickListener {
            state = GemmaLoadState.Loading(AppPreference.voice_input_backend)
            renderModels()
            viewLifecycleOwner.lifecycleScope.launch { manager.validate() }
            true
        }
        renderModels()
        if (AppVariantConfig.hasGemma && view != null) viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                manager.loadState.collect { state = it; renderModels() }
            }
        }
        findPreference<SwitchPreferenceCompat>(AppPreference.VOICE_INPUT_SHOW_LANGUAGE_SELECTOR_KEY)
            ?.setOnPreferenceChangeListener { _, newValue ->
                AppPreference.voice_input_show_language_selector = newValue as Boolean
                true
            }
        findPreference<ListPreference>(AppPreference.VOICE_INPUT_LANGUAGE_KEY)
            ?.setOnPreferenceChangeListener { _, newValue ->
                val normalized = VoiceInputLanguage.normalizeTag(newValue as String)
                AppPreference.voice_input_language = normalized
                renderLanguagePreferences(selectedLanguage = normalized)
                true
            }
        findPreference<Preference>(AppPreference.VOICE_INPUT_QUICK_LANGUAGES_KEY)
            ?.setOnPreferenceClickListener {
                showQuickLanguagesDialog()
                true
            }
        findPreference<ListPreference>(AppPreference.VOICE_INPUT_LANGUAGE_MODE_KEY)
            ?.setOnPreferenceChangeListener { _, newValue ->
                AppPreference.voice_input_language_mode = newValue as String
                true
            }
        findPreference<SwitchPreferenceCompat>(AppPreference.VOICE_INPUT_SPACE_REPLACEMENT_ENABLED_KEY)
            ?.setOnPreferenceChangeListener { _, newValue ->
                updateCustomTextState(enabled = newValue as Boolean)
                true
            }
        findPreference<ListPreference>(AppPreference.VOICE_INPUT_SPACE_REPLACEMENT_KEY)
            ?.setOnPreferenceChangeListener { _, newValue ->
                updateCustomTextState(replacement = newValue as String)
                true
            }
        findPreference<EditTextPreference>(AppPreference.VOICE_INPUT_SPACE_CUSTOM_TEXT_KEY)?.apply {
            setOnBindEditTextListener { editText ->
                editText.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                editText.setSingleLine(true)
            }
            summaryProvider = androidx.preference.Preference.SummaryProvider<EditTextPreference> {
                if (it.text.isNullOrEmpty()) {
                    getString(R.string.voice_input_custom_text_empty_summary)
                } else {
                    getString(R.string.voice_input_custom_text_value_summary, it.text)
                }
            }
        }
        applyLegacySearchResultFilterIfNeeded()
        renderLanguagePreferences()
        probeRecognitionSupportIfAvailable()
        updateCustomTextState()
    }

    override fun onPreferencesResumed() {
        renderLanguagePreferences()
        updateCustomTextState()
    }

    override fun onDestroyView() {
        releaseTransientLanguageUi()
        super.onDestroyView()
    }

    override fun onDestroy() {
        releaseTransientLanguageUi()
        super.onDestroy()
    }

    internal fun releaseTransientLanguageUi() {
        destroySupportCheckRecognizer()
        quickLanguagesDialog?.dismiss()
        quickLanguagesDialog = null
    }

    private fun renderModels() {
        val enabled = AppPreference.voice_input_engine == "ai"
        val busy = importing || state is GemmaLoadState.Loading
        findPreference<Preference>("voice_input_ai_options")?.apply { isVisible = AppVariantConfig.hasGemma; isEnabled = enabled }
        findPreference<Preference>("voice_input_loading")?.apply {
            isVisible = busy
            setTitle(if (importing) R.string.ai_model_importing_title else R.string.ai_model_loading_title)
        }
        for (key in listOf(AppPreference.VOICE_INPUT_ENGINE_KEY, AppPreference.VOICE_INPUT_MODEL_KEY,
            AppPreference.VOICE_INPUT_BACKEND_KEY, "voice_input_import_model", "voice_input_projector", "voice_input_import_projector", "voice_input_load_model")) {
            findPreference<Preference>(key)?.isEnabled = !busy && (key == AppPreference.VOICE_INPUT_ENGINE_KEY || enabled)
        }
        findPreference<ListPreference>(AppPreference.VOICE_INPUT_MODEL_KEY)?.apply {
            entries = models.map { it.name }.toTypedArray(); entryValues = models.map { it.absolutePath }.toTypedArray()
            value = AppPreference.voice_input_model
            summary = when (val current = state) {
                is GemmaLoadState.Ready -> "${File(current.modelPath).name} · ${current.backend}"
                is GemmaLoadState.Failed -> getString(R.string.gemma_translation_model_summary_error, current.message)
                is GemmaLoadState.Loading -> getString(R.string.gemma_translation_model_summary_loading)
                else -> value.takeIf { it.isNotBlank() }?.let { File(it).name } ?: getString(R.string.voice_input_model_missing)
            }
        }
        val gguf = AiModelFormat.fromFilename(AppPreference.voice_input_model) == AiModelFormat.GGUF
        findPreference<ListPreference>("voice_input_projector")?.apply {
            isVisible = gguf
            entries = (listOf(getString(R.string.gemma_floating_none)) + projectors.map { it.name }).toTypedArray()
            entryValues = (listOf("") + projectors.map { it.absolutePath }).toTypedArray()
            value = projector
            summary = File(projector).name.ifBlank { getString(R.string.gemma_floating_none) }
        }
        findPreference<Preference>("voice_input_import_projector")?.isVisible = gguf
    }

    private fun importFile(uri: android.net.Uri, isProjector: Boolean) {
        importing = true
        renderModels()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                if (isProjector) {
                    val path = manager.models.importProjectorFromUri(uri)
                    manager.models.selectProjectorForModel(AppPreference.voice_input_model, path)
                } else {
                    AppPreference.voice_input_model = manager.models.importModelFromUri(uri, selectForTranslation = false)
                }
                preparePreferenceData(requireContext())
                state = GemmaLoadState.Disabled
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { showError(error) }
            finally { importing = false; if (view != null) renderModels() }
        }
    }

    private fun showError(error: Throwable) {
        state = GemmaLoadState.Failed(error.message.orEmpty())
        renderModels()
    }

    private fun updateCustomTextState(
        enabled: Boolean = AppPreference.voice_input_space_replacement_enabled,
        replacement: String = AppPreference.voice_input_space_replacement,
    ) {
        findPreference<EditTextPreference>(AppPreference.VOICE_INPUT_SPACE_CUSTOM_TEXT_KEY)?.isEnabled =
            enabled && replacement == VoiceInputSpaceReplacement.CUSTOM.preferenceValue
    }

    private fun isJapaneseUiLocale(): Boolean {
        val locales = resources.configuration.locales
        val primary = if (!locales.isEmpty) locales[0] else Locale.getDefault()
        return primary.language.equals("ja", ignoreCase = true)
    }

    private fun renderLanguagePreferences(
        selectedLanguage: String = AppPreference.voice_input_language,
        quickLanguagesRaw: String = AppPreference.voice_input_quick_languages,
    ) {
        if (!isAdded) return
        val isJa = isJapaneseUiLocale()
        val normalizedSelected = VoiceInputLanguage.normalizeTag(selectedLanguage)
        findPreference<ListPreference>(AppPreference.VOICE_INPUT_LANGUAGE_KEY)?.apply {
            entries = VoiceInputLanguage.entries.map { lang ->
                val base = VoiceInputLanguage.displayNameFor(lang.bcp47Tag, isJa)
                val badge = languageSupportLabels[lang.bcp47Tag.lowercase(Locale.ROOT)]
                if (badge.isNullOrEmpty()) base else "$base ($badge)"
            }.toTypedArray()
            entryValues = VoiceInputLanguage.entries.map { it.bcp47Tag }.toTypedArray()
            value = normalizedSelected
            val selectedBase = VoiceInputLanguage.displayNameFor(normalizedSelected, isJa)
            val selectedBadge = languageSupportLabels[normalizedSelected.lowercase(Locale.ROOT)]
            summary = if (selectedBadge.isNullOrEmpty()) selectedBase else "$selectedBase ($selectedBadge)"
        }
        val quickList = VoiceInputLanguage.parseQuickLanguages(quickLanguagesRaw)
        findPreference<Preference>(AppPreference.VOICE_INPUT_QUICK_LANGUAGES_KEY)?.summary =
            quickList.joinToString(if (isJa) "・" else " · ") { VoiceInputLanguage.shortLabelFor(it) }
        findPreference<SwitchPreferenceCompat>(AppPreference.VOICE_INPUT_SHOW_LANGUAGE_SELECTOR_KEY)?.isChecked =
            AppPreference.voice_input_show_language_selector
        findPreference<ListPreference>(AppPreference.VOICE_INPUT_LANGUAGE_MODE_KEY)?.value =
            AppPreference.voice_input_language_mode
    }

    private fun showQuickLanguagesDialog() {
        val ctx = context ?: return
        quickLanguagesDialog?.dismiss()
        val isJa = isJapaneseUiLocale()
        val languages = VoiceInputLanguage.entries
        val labels = languages.map { VoiceInputLanguage.displayNameFor(it.bcp47Tag, isJa) }.toTypedArray()
        val selected = VoiceInputLanguage.parseQuickLanguages(AppPreference.voice_input_quick_languages).toMutableList()
        val checked = BooleanArray(languages.size) { index ->
            val tag = languages[index].bcp47Tag
            selected.any { it.equals(tag, ignoreCase = true) }
        }
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.voice_input_quick_languages_title)
            .setMultiChoiceItems(labels, checked) { dlg, which, isChecked ->
                val tag = languages[which].bcp47Tag
                if (isChecked) {
                    if (selected.none { it.equals(tag, ignoreCase = true) }) {
                        selected.add(tag)
                    }
                } else if (selected.size <= 1) {
                    checked[which] = true
                    (dlg as? AlertDialog)?.listView?.setItemChecked(which, true)
                    Toast.makeText(ctx.applicationContext, R.string.voice_input_quick_languages_min_one, Toast.LENGTH_SHORT).show()
                } else {
                    selected.removeAll { it.equals(tag, ignoreCase = true) }
                }
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val serialized = VoiceInputLanguage.serializeQuickLanguages(selected)
                AppPreference.voice_input_quick_languages = serialized
                renderLanguagePreferences(quickLanguagesRaw = serialized)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { dlg ->
                if (quickLanguagesDialog === dlg) {
                    quickLanguagesDialog = null
                }
            }
            .create()
        quickLanguagesDialog = dialog
        dialog.show()
    }

    private fun probeRecognitionSupportIfAvailable() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val appContext = context?.applicationContext ?: return
        val available = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
        if (!available) return
        destroySupportCheckRecognizer()
        val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull() ?: return
        supportCheckRecognizer = recognizer
        val onDeviceLabel = getString(R.string.voice_input_support_on_device)
        val onlineLabel = getString(R.string.voice_input_support_online)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        val fragmentRef = WeakReference(this)
        val started = runCatching {
            recognizer.checkRecognitionSupport(
                intent,
                ContextCompat.getMainExecutor(appContext),
                object : RecognitionSupportCallback {
                    override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                        val labels = mutableMapOf<String, String>()
                        recognitionSupport.onlineLanguages.forEach { tag ->
                            labels[VoiceInputLanguage.normalizeTag(tag).lowercase(Locale.ROOT)] = onlineLabel
                        }
                        recognitionSupport.installedOnDeviceLanguages.forEach { tag ->
                            labels[VoiceInputLanguage.normalizeTag(tag).lowercase(Locale.ROOT)] = onDeviceLabel
                        }
                        val fragment = fragmentRef.get()
                        if (fragment != null) {
                            if (fragment.supportCheckRecognizer === recognizer) {
                                fragment.destroySupportCheckRecognizer()
                            }
                            if (fragment.isAdded && fragment.view != null && labels.isNotEmpty()) {
                                fragment.languageSupportLabels = labels
                                fragment.renderLanguagePreferences()
                            }
                        } else {
                            runCatching { recognizer.destroy() }
                        }
                    }

                    override fun onError(error: Int) {
                        val fragment = fragmentRef.get()
                        if (fragment != null) {
                            if (fragment.supportCheckRecognizer === recognizer) {
                                fragment.destroySupportCheckRecognizer()
                            }
                        } else {
                            runCatching { recognizer.destroy() }
                        }
                    }
                },
            )
            true
        }.getOrDefault(false)
        if (!started) {
            destroySupportCheckRecognizer()
        }
    }

    private fun destroySupportCheckRecognizer() {
        val current = supportCheckRecognizer ?: return
        supportCheckRecognizer = null
        runCatching { current.destroy() }
    }
}
