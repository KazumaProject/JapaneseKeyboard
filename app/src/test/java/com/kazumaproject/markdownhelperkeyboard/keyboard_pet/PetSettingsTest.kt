package com.kazumaproject.markdownhelperkeyboard.keyboard_pet

import androidx.preference.PreferenceManager
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PetSettingsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)

    @Test fun independentCoatsSurviveSwitchingAndDisablingWithoutChangingTheSkin() {
        prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, KeyboardSkinId.ISSEN.preferenceValue).apply()
        val initial = PetSettings.read(context)
        assertFalse(initial.enabled)
        val cat = initial.cat.copy(pattern = PetPattern.STRIPES, color = 0xff8fbccd.toInt())
        val dog = initial.dog.copy(pattern = PetPattern.PATCHES, color = 0xfffbebcd.toInt())
        initial.withAppearance(cat).withAppearance(dog).copy(enabled = true).save(context)
        assertEquals(dog, PetSettings.read(context).appearance)
        PetSettings.read(context).copy(enabled = false, selected = PetKind.CAT).save(context)
        val saved = PetSettings.read(context)
        assertEquals(cat, saved.appearance)
        assertEquals(dog, saved.dog)
        assertFalse(saved.enabled)
        assertEquals(KeyboardSkinId.ISSEN.preferenceValue, prefs.getString(KeyboardSkinId.PREFERENCE_KEY, null))
    }

    @Test fun chameleonDefaultsAndChangesDoNotReplacePreviouslySavedCatAndDogStyles() {
        prefs.edit()
            .putBoolean("keyboard_pet_enabled", true)
            .putString("keyboard_pet_selected", "DOG")
            .putInt("keyboard_pet_CAT_color", 0xff946244.toInt())
            .putString("keyboard_pet_DOG_pattern", "PATCHES")
            .apply()

        val existing = PetSettings.read(context)
        assertEquals(PetAppearance(PetKind.DOG, pattern = PetPattern.PATCHES), existing.appearance)
        assertEquals(0xff946244.toInt(), existing.cat.color)
        assertEquals(PetAppearance(PetKind.CHAMELEON, 0xff92ca4c.toInt()), existing.chameleon)

        val lime = existing.chameleon.copy(color = 0xff729aaf.toInt(), pattern = PetPattern.SPOTS)
        val updated = existing.withAppearance(lime)
        updated.save(context)
        val saved = PetSettings.read(context)
        assertEquals(lime, saved.appearance)
        assertEquals(existing.copy(selected = PetKind.CHAMELEON, chameleon = lime), saved)
    }

    @Test fun unknownValuesInRestoredPreferencesFallBackToDefaults() {
        prefs.edit().putString("keyboard_pet_selected", "other")
            .putString("keyboard_pet_CAT_pattern", "other").apply()
        assertEquals(PetSettings(), PetSettings.read(context))
    }
}
