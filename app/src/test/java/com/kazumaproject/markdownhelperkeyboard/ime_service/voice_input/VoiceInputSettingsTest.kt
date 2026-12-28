package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceInputSettingsTest {
    @Test
    fun defaultsAndEnglishRecognitionPreserveText() {
        val text = " 日本語 hello world　\t\n "
        assertEquals(text, VoiceInputSettings().transform(text, "ja-JP"))
        assertEquals(text, VoiceInputSettings(enabled = true).transform(text, "en-CA"))
        assertEquals(text, VoiceInputSettings(enabled = true).transform(text, ""))
    }

    @Test
    fun enabledDefaultRemovesOnlyAsciiSpacesIncludingMixedEnglishWords() {
        assertEquals(
            "日本語helloworld　\t\n",
            VoiceInputSettings(enabled = true).transform(" 日本語 hello  world　\t\n ", "ja-JP"),
        )
    }

    @Test
    fun eachPresetReplacesEachSpaceWithoutCollapsingRuns() {
        val separators = mapOf(
            VoiceInputSpaceReplacement.REMOVE to "",
            VoiceInputSpaceReplacement.COMMA to "、",
            VoiceInputSpaceReplacement.PERIOD to "。",
            VoiceInputSpaceReplacement.NEWLINE to "\n",
            VoiceInputSpaceReplacement.FULL_WIDTH_SPACE to "　",
        )
        for ((replacement, separator) in separators) {
            val settings = VoiceInputSettings(enabled = true, replacement = replacement)
            assertEquals(
                "${separator}あ${separator}${separator}い${separator}",
                settings.transform(" あ  い ", "ja-JP"),
            )
            assertEquals("あ　い\tう\nえ", settings.transform("あ　い\tう\nえ", "ja-JP"))
            assertEquals("", settings.transform("", "ja-JP"))
        }
    }

    @Test
    fun customTextKeepsWhitespaceAndTreatsReplacementLiterally() {
        val settings = VoiceInputSettings(
            enabled = true,
            replacement = VoiceInputSpaceReplacement.CUSTOM,
            customText = " \$1\\・🙂 ",
        )
        assertEquals("あ \$1\\・🙂 い", settings.transform("あ い", "ja-JP"))
        assertEquals("あい", settings.copy(customText = "").transform("あ い", "ja-JP"))
        assertEquals("あ い", settings.copy(enabled = false).transform("あ い", "ja-JP"))
    }

    @Test
    fun savedValuesResolveAndUnknownValueDefaultsToRemoval() {
        for (replacement in VoiceInputSpaceReplacement.entries) {
            assertEquals(replacement, VoiceInputSpaceReplacement.fromPreference(replacement.preferenceValue))
        }
        assertEquals(VoiceInputSpaceReplacement.REMOVE, VoiceInputSpaceReplacement.fromPreference("unknown"))
        assertEquals(VoiceInputSpaceReplacement.REMOVE, VoiceInputSpaceReplacement.fromPreference(null))
    }

    @Test
    fun uiStyleAndSegmentSeparatorDefaultsResolveCorrectly() {
        assertEquals(VoiceInputUiStyle.BAR, VoiceInputUiStyle.fromPreference("bar"))
        assertEquals(VoiceInputUiStyle.OVERLAY, VoiceInputUiStyle.fromPreference("overlay"))
        assertEquals(VoiceInputUiStyle.BAR, VoiceInputUiStyle.fromPreference("invalid"))
        assertEquals(VoiceInputUiStyle.BAR, VoiceInputUiStyle.fromPreference(null))

        val defaultSettings = VoiceInputSettings()
        assertEquals(VoiceInputUiStyle.BAR, defaultSettings.uiStyle)
        assertEquals(true, defaultSettings.continuousListening)
        assertEquals(true, defaultSettings.readingCandidatesEnabled)
        assertEquals(true, defaultSettings.switchLanguageOnDifferentKeyPress)
        assertEquals(true, defaultSettings.showLanguageSelector)
        assertEquals("ja-JP", defaultSettings.preferredLanguage)
        assertEquals(listOf("ja-JP", "en-US"), defaultSettings.quickLanguages)
        assertEquals(VoiceInputLanguageMode.FOLLOW_KEYBOARD_MODE, defaultSettings.languageMode)
        assertEquals("", defaultSettings.segmentSeparator("ja-JP"))
        assertEquals("", defaultSettings.segmentSeparator("zh-CN"))
        assertEquals("", defaultSettings.segmentSeparator("th-TH"))
        assertEquals(" ", defaultSettings.segmentSeparator("en-CA"))
        assertEquals(" ", defaultSettings.segmentSeparator("ko-KR"))

        val commaSettings = VoiceInputSettings(enabled = true, replacement = VoiceInputSpaceReplacement.COMMA)
        assertEquals("、", commaSettings.segmentSeparator("ja-JP"))
        assertEquals(" ", commaSettings.segmentSeparator("en-US"))
    }
}
