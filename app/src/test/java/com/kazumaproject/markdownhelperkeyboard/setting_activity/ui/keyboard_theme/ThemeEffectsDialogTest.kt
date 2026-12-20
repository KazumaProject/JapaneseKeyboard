package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme

import android.app.Activity
import android.content.DialogInterface
import android.os.Looper
import android.view.ViewGroup
import android.widget.Spinner
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import androidx.preference.PreferenceManager
import com.google.android.material.materialswitch.MaterialSwitch
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.SkinFlowSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThemeEffectsDialogTest {
    private val owner = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = owner.get().apply { setTheme(R.style.Theme_MarkdownKeyboard) }
    private val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
    private val AlertDialog.views get() = (requireNotNull(window).decorView as ViewGroup).descendants
    private val AlertDialog.toggle get() = views.filterIsInstance<MaterialSwitch>().single()
    private fun open(id: KeyboardSkinId) = showFlowSettings(activity, KeyboardThemeCatalog.find(id))
    private fun AlertDialog.clickButton(button: Int) {
        getButton(button).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After fun tearDown() = owner.close()

    @Test fun oneSwitchPerThemeKeepsMotionAndStrengthWhenReopened() {
        for ((id, label) in mapOf(
            KeyboardSkinId.SUMIRE_BLOOM to R.string.flow_show_petals,
            KeyboardSkinId.FIREFLY_NIGHT to R.string.flow_show_fireflies,
            KeyboardSkinId.RAMUNE_GUMMY to R.string.flow_show_bubbles,
        )) {
            val original = SkinFlowSettings(id, motion = 2, strength = 0)
            original.save(prefs)
            with(open(id)) {
                assertEquals(activity.getString(label), toggle.text.toString())
                assertTrue(toggle.isChecked)
                toggle.performClick()
                val (motion, strength) = views.filterIsInstance<Spinner>().toList()
                assertFalse(motion.isEnabled)
                assertEquals(id == KeyboardSkinId.RAMUNE_GUMMY, strength.isEnabled)
                clickButton(DialogInterface.BUTTON_POSITIVE)
            }
            assertEquals(original.copy(showMotifs = false), SkinFlowSettings.read(prefs, id))
            with(open(id)) {
                assertFalse(toggle.isChecked)
                toggle.performClick()
                assertTrue(views.filterIsInstance<Spinner>().all { it.isEnabled })
                clickButton(DialogInterface.BUTTON_POSITIVE)
            }
            assertEquals(original, SkinFlowSettings.read(prefs, id))
        }
    }

    @Test fun gesturesHaveOneSwitchAndOnlyCandyStrengthStaysAdjustableWithEffectsOff() {
        for ((id, label) in mapOf(
            KeyboardSkinId.ISSEN to R.string.flow_show_slashes,
            KeyboardSkinId.HIKIAME to R.string.flow_show_candy,
        )) {
            val original = SkinFlowSettings(id, strength = 2)
            original.save(prefs)
            with(open(id)) {
                assertEquals(activity.getString(label), toggle.text.toString())
                assertTrue(toggle.isChecked)
                toggle.performClick()
                assertEquals(id == KeyboardSkinId.HIKIAME, views.filterIsInstance<Spinner>().single().isEnabled)
                clickButton(DialogInterface.BUTTON_POSITIVE)
            }
            assertEquals(original.copy(showMotifs = false), SkinFlowSettings.read(prefs, id))
            with(open(id)) {
                assertFalse(toggle.isChecked)
                toggle.performClick()
                assertTrue(views.filterIsInstance<Spinner>().single().isEnabled)
                clickButton(DialogInterface.BUTTON_POSITIVE)
            }
            assertEquals(original, SkinFlowSettings.read(prefs, id))
        }
    }

    @Test fun oldBothOffStaysOffUntilExplicitlyReenabled() {
        val id = KeyboardSkinId.RAMUNE_GUMMY
        val key = SkinFlowSettings.prefix(id)
        prefs.edit().putBoolean(key + "inside", false).putBoolean(key + "outside", false).apply()
        with(open(id)) {
            assertFalse(toggle.isChecked)
            toggle.performClick()
            clickButton(DialogInterface.BUTTON_NEGATIVE)
        }
        assertFalse(SkinFlowSettings.read(prefs, id).enabled)
        with(open(id)) {
            toggle.performClick()
            clickButton(DialogInterface.BUTTON_POSITIVE)
        }
        assertEquals(SkinFlowSettings(id), SkinFlowSettings.read(prefs, id))
    }
}
