package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SkinFlowSettingsTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("flow", Context.MODE_PRIVATE)

    @Test fun customInkColorIsScopedToOneThemeAndResetRestoresItsPalette() {
        val indigo = KeyboardSkinId.INDIGO_INK
        val pink = 0xffde2462.toInt()
        val custom = SkinFlowSettings(indigo, inside = false, motion = 2, inkColor = pink)
        custom.save(prefs)
        assertEquals(custom, SkinFlowSettings.read(prefs, indigo))
        assertEquals(null, SkinFlowSettings.read(prefs, KeyboardSkinId.NIGHT_SAKURA).inkColor)
        custom.copy(inkColor = null).save(prefs)
        assertEquals(custom.copy(inkColor = null), SkinFlowSettings.read(prefs, indigo))
    }

    @Test fun gestureThemesAreIndependentAndNeverUseTheOutsideWindow() {
        val slash = KeyboardSkinId.ISSEN
        val candy = KeyboardSkinId.HIKIAME
        prefs.edit().putBoolean(SkinFlowSettings.prefix(slash) + "outside", true).apply()
        val initial = SkinFlowSettings.read(prefs, slash)
        assertTrue(initial.enabled && initial.showMotifs)
        assertFalse(initial.outside)
        assertEquals(1, initial.strength)
        val muted = initial.copy(showMotifs = false, strength = 0)
        muted.save(prefs)
        assertFalse(muted.copy(outside = true).enabled)
        assertEquals(SkinFlowSettings(candy), SkinFlowSettings.read(prefs, candy))
        val strong = SkinFlowSettings(candy, strength = 2)
        strong.save(prefs)
        assertEquals(muted, SkinFlowSettings.read(prefs, slash))
        assertEquals(strong, SkinFlowSettings.read(prefs, candy))
    }

    @Test fun inkRegionsAreIndependentAndOutsideStartsEnabled() {
        for (id in KeyboardSkinId.entries.filter { it.isInk }) {
            val defaults = SkinFlowSettings.read(prefs, id)
            assertTrue(defaults.enabled && defaults.inside && defaults.outside)
            val changed = defaults.copy(inside = false, motion = 2, strength = 0)
            changed.save(prefs)
            assertEquals(changed, SkinFlowSettings.read(prefs, id))
            assertFalse(changed.copy(outside = false).enabled)
        }
        assertFalse(SkinFlowSettings.read(prefs, KeyboardSkinId.DEFAULT).enabled)
    }

    @Test fun legacyMotifRegionsCollapseToOneSwitchAndAreRemovedOnSave() {
        for (id in listOf(KeyboardSkinId.SUMIRE_BLOOM, KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY)) {
            val key = SkinFlowSettings.prefix(id)
            assertTrue(SkinFlowSettings.read(prefs, id).enabled)
            for (inside in listOf(false, true)) for (outside in listOf(false, true)) {
                prefs.edit().remove(key + "show_motifs")
                    .putBoolean(key + "inside", inside).putBoolean(key + "outside", outside).apply()
                val settings = SkinFlowSettings.read(prefs, id)
                assertEquals(SkinFlowSettings(id, showMotifs = inside || outside), settings)
                settings.save(prefs)
                assertFalse(prefs.contains(key + "inside"))
                assertFalse(prefs.contains(key + "outside"))
                assertEquals(settings, SkinFlowSettings.read(prefs, id))
            }
        }
    }
}
