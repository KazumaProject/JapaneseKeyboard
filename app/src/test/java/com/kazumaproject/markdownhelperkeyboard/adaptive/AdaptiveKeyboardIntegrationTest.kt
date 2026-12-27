package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfileCodec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSurfaceKey
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateCorrectionPolicy
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.QwertyEnglishDirectInputPolicy
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditTarget
import com.kazumaproject.markdownhelperkeyboard.ime_service.resolveKeyboardDisplay
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.isTenKeyFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdaptiveKeyboardIntegrationTest {

    @Test
    fun keyboardTypesAndPoliciesWireTenkeyAndQwertySeparately() {
        assertTrue(KeyboardType.ADAPTIVE_TENKEY.isTenKeyFamily)
        assertFalse(KeyboardType.ADAPTIVE_QWERTY.isTenKeyFamily)

        assertEquals(
            KeyboardLayoutEditTarget.AdaptiveTenKey,
            KeyboardLayoutEditTarget.from(TenKeyQWERTYMode.AdaptiveTenKey),
        )
        assertEquals(
            KeyboardLayoutEditTarget.AdaptiveQwerty,
            KeyboardLayoutEditTarget.from(TenKeyQWERTYMode.AdaptiveQwerty),
        )

        val tenkeyOrder = listOf(KeyboardType.TENKEY, KeyboardType.ADAPTIVE_TENKEY, KeyboardType.ADAPTIVE_QWERTY)
        val res1 = resolveKeyboardDisplay(KeyboardType.ADAPTIVE_TENKEY, tenkeyOrder)
        assertEquals(KeyboardType.ADAPTIVE_TENKEY, res1.resolvedKeyboard)
        val res2 = resolveKeyboardDisplay(KeyboardType.ADAPTIVE_QWERTY, tenkeyOrder)
        assertEquals(KeyboardType.ADAPTIVE_QWERTY, res2.resolvedKeyboard)

        val tkCorr = CandidateCorrectionPolicy.resolve(
            queryMode = CandidateQueryMode.PREDICTION,
            keyboardMode = TenKeyQWERTYMode.AdaptiveTenKey,
            omissionEnabled = true,
            japaneseFlickEnabled = true,
            englishQwertyEnabled = true,
            qwertyRomajiMode = false,
        )
        assertTrue(tkCorr.japaneseFlickEnabled)
        assertFalse(tkCorr.englishQwertyEnabled)

        val qwEnCorr = CandidateCorrectionPolicy.resolve(
            queryMode = CandidateQueryMode.PREDICTION,
            keyboardMode = TenKeyQWERTYMode.AdaptiveQwerty,
            omissionEnabled = true,
            japaneseFlickEnabled = true,
            englishQwertyEnabled = true,
            qwertyRomajiMode = false,
        )
        assertFalse(qwEnCorr.japaneseFlickEnabled)
        assertTrue(qwEnCorr.englishQwertyEnabled)

        assertTrue(
            QwertyEnglishDirectInputPolicy.shouldForceDirectCommit(
                preferenceEnabled = true,
                qwertyMode = TenKeyQWERTYMode.AdaptiveQwerty,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
            ),
        )
        assertFalse(
            QwertyEnglishDirectInputPolicy.shouldForceDirectCommit(
                preferenceEnabled = true,
                qwertyMode = TenKeyQWERTYMode.AdaptiveQwerty,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = true,
            ),
        )
    }

    @Test
    fun exportImportRetainsEditedPresetsAndAllCustomProfilesAtCapacity() {
        val prefs = AdaptivePreferences(ApplicationProvider.getApplicationContext())
        val kind = AdaptiveLayoutKind.QWERTY
        prefs.resetAllLearningData(kind)
        val edited = prefs.allProfiles(kind).first().copy(locked = true)
        prefs.saveProfile(edited)
        repeat(AdaptivePreferences.MAX_CUSTOM_PROFILES) { prefs.createCustomProfile(kind, "Custom $it") }
        val expected = prefs.allProfiles(kind).associate { it.id to it.locked }
        val json = prefs.exportProfilesJson(kind)

        prefs.resetAllLearningData(kind)
        val count = prefs.importProfilesJson(kind, json)

        assertEquals(expected.size, count)
        assertEquals(expected, prefs.allProfiles(kind).associate { it.id to it.locked })
    }

    @Test
    fun importAtCapacityUpdatesMatchingIdsAndRejectsOverflowWithoutChangingLocalLayouts() {
        val prefs = AdaptivePreferences(ApplicationProvider.getApplicationContext())
        val kind = AdaptiveLayoutKind.QWERTY
        prefs.resetAllLearningData(kind)
        val local = List(AdaptivePreferences.MAX_CUSTOM_PROFILES) { prefs.createCustomProfile(kind, "Custom $it") }
        val active = local.first()
        prefs.setActiveProfileId(kind, AdaptiveSurfaceKey.PORTRAIT, active.id)
        val update = active.copy(locked = true)
        val overflow = AdaptiveProfileCodec.encodeProfiles(listOf(update, active.copy(id = "new_layout")))
        val before = prefs.allProfiles(kind)

        assertEquals(AdaptivePreferences.IMPORT_CAPACITY_EXCEEDED, prefs.importProfilesJson(kind, overflow))
        assertEquals(before, prefs.allProfiles(kind))
        assertEquals(active.id, prefs.activeProfile(kind, AdaptiveSurfaceKey.PORTRAIT).id)
        assertEquals(1, prefs.importProfilesJson(kind, AdaptiveProfileCodec.encodeProfile(update)))
        assertTrue(prefs.activeProfile(kind, AdaptiveSurfaceKey.PORTRAIT).locked)
        assertEquals(before.map { it.id }.toSet(), prefs.allProfiles(kind).map { it.id }.toSet())
    }

    @Test
    fun adaptivePreferencesIsolateTenkeyAndQwertySettingsAndSurfaces() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AdaptivePreferences(ctx)
        prefs.resetAllLearningData(AdaptiveLayoutKind.TENKEY)
        prefs.resetAllLearningData(AdaptiveLayoutKind.QWERTY)

        // Independent settings between Fit (12-Key) and Fit (QWERTY)
        val tkSettings = prefs.settings(AdaptiveLayoutKind.TENKEY).copy(
            visualStyle = AdaptiveVisualStyle.ORGANIC_FULL,
            learnRatePercent = 6,
        )
        val qwSettings = prefs.settings(AdaptiveLayoutKind.QWERTY).copy(
            visualStyle = AdaptiveVisualStyle.STEALTH,
            learnRatePercent = 2,
            qwertyDefaultRomaji = false,
        )
        prefs.saveSettings(AdaptiveLayoutKind.TENKEY, tkSettings)
        prefs.saveSettings(AdaptiveLayoutKind.QWERTY, qwSettings)

        assertEquals(AdaptiveVisualStyle.ORGANIC_FULL, prefs.settings(AdaptiveLayoutKind.TENKEY).visualStyle)
        assertEquals(6, prefs.settings(AdaptiveLayoutKind.TENKEY).learnRatePercent)
        assertEquals(AdaptiveVisualStyle.STEALTH, prefs.settings(AdaptiveLayoutKind.QWERTY).visualStyle)
        assertEquals(2, prefs.settings(AdaptiveLayoutKind.QWERTY).learnRatePercent)
        assertFalse(prefs.settings(AdaptiveLayoutKind.QWERTY).qwertyDefaultRomaji)

        // Separate active profile per surface (portrait vs landscape vs floating)
        val tkProfiles = prefs.allProfiles(AdaptiveLayoutKind.TENKEY)
        assertTrue(tkProfiles.size >= 4)
        prefs.setActiveProfileId(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.PORTRAIT, tkProfiles[0].id)
        prefs.setActiveProfileId(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.LANDSCAPE, tkProfiles[2].id)
        assertEquals(tkProfiles[0].id, prefs.activeProfile(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.PORTRAIT).id)
        assertEquals(tkProfiles[2].id, prefs.activeProfile(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.LANDSCAPE).id)
        assertNotEquals(
            prefs.activeProfile(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.PORTRAIT).id,
            prefs.activeProfile(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.LANDSCAPE).id,
        )

        // Export & import JSON round-trip
        val json = prefs.exportProfilesJson(AdaptiveLayoutKind.TENKEY)
        val importedCount = prefs.importProfilesJson(AdaptiveLayoutKind.TENKEY, json)
        assertTrue(importedCount >= 4)

        // Learned geometry must survive while stale legacy-key-set profiles are safely filtered
        val learned = tkProfiles[0].copy(
            habitSummary = tkProfiles[0].habitSummary.copy(totalSamples = 42),
        )
        prefs.saveProfile(learned)
        val reloaded = prefs.allProfiles(AdaptiveLayoutKind.TENKEY).first { it.id == learned.id }
        assertEquals(42, reloaded.habitSummary.totalSamples)

        // Repeated custom profile imports must stay bounded by MAX_CUSTOM_PROFILES
        repeat(AdaptivePreferences.MAX_CUSTOM_PROFILES + 4) { idx ->
            prefs.createCustomProfile(AdaptiveLayoutKind.TENKEY, "Custom $idx")
        }
        val customCount = prefs.allProfiles(AdaptiveLayoutKind.TENKEY).count { !it.builtIn }
        assertTrue("Custom profile count ($customCount) must stay <= ${AdaptivePreferences.MAX_CUSTOM_PROFILES}", customCount <= AdaptivePreferences.MAX_CUSTOM_PROFILES)

        // Corrupt JSON import must return 0 safely
        assertEquals(0, prefs.importProfilesJson(AdaptiveLayoutKind.TENKEY, "{not valid json"))
    }
}
