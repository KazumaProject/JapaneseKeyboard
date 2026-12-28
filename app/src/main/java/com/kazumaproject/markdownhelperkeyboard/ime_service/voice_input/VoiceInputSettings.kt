package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

enum class VoiceInputSpaceReplacement(val preferenceValue: String, val text: String) {
    REMOVE("remove", ""),
    COMMA("comma", "、"),
    PERIOD("period", "。"),
    NEWLINE("newline", "\n"),
    FULL_WIDTH_SPACE("full_width_space", "　"),
    CUSTOM("custom", "");

    companion object {
        fun fromPreference(value: String?): VoiceInputSpaceReplacement =
            entries.firstOrNull { it.preferenceValue == value } ?: REMOVE
    }
}

enum class VoiceInputUiStyle(val preferenceValue: String) {
    BAR("bar"),
    OVERLAY("overlay");

    companion object {
        fun fromPreference(value: String?): VoiceInputUiStyle =
            entries.firstOrNull { it.preferenceValue == value } ?: BAR
    }
}

data class VoiceInputSettings(
    val enabled: Boolean = false,
    val replacement: VoiceInputSpaceReplacement = VoiceInputSpaceReplacement.REMOVE,
    val customText: String = "",
    val engine: String = "system",
    val modelPath: String = "",
    val backend: String = "cpu",
    val uiStyle: VoiceInputUiStyle = VoiceInputUiStyle.BAR,
    val continuousListening: Boolean = true,
    val readingCandidatesEnabled: Boolean = true,
    val voiceKeyboardAutoStart: Boolean = true,
    val switchLanguageOnDifferentKeyPress: Boolean = true,
    val showLanguageSelector: Boolean = true,
    val preferredLanguage: String = VoiceInputLanguage.DEFAULT_TAG,
    val quickLanguages: List<String> = VoiceInputLanguage.DEFAULT_QUICK_TAGS,
    val languageMode: VoiceInputLanguageMode = VoiceInputLanguageMode.FOLLOW_KEYBOARD_MODE,
) {
    fun isJapanese(recognitionLanguage: String): Boolean =
        recognitionLanguage.substringBefore('-').equals("ja", ignoreCase = true)

    fun transform(text: String, recognitionLanguage: String): String {
        if (!enabled || !isJapanese(recognitionLanguage)) {
            return text
        }
        val separator = if (replacement == VoiceInputSpaceReplacement.CUSTOM) {
            customText
        } else {
            replacement.text
        }
        return text.replace(" ", separator)
    }

    fun segmentSeparator(recognitionLanguage: String): String {
        if (!isJapanese(recognitionLanguage)) {
            return if (VoiceInputLanguage.usesSpaceBetweenSegments(recognitionLanguage)) " " else ""
        }
        if (!enabled) {
            return ""
        }
        return if (replacement == VoiceInputSpaceReplacement.CUSTOM) {
            customText
        } else {
            replacement.text
        }
    }
}
