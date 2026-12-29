package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import androidx.preference.ListPreference
import androidx.preference.PreferenceManager
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind.QWERTY
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind.TENKEY
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSurfaceKey
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle
import com.kazumaproject.adaptive_keyboard.view.AdaptiveLayoutEditorView
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.adaptive.AdaptivePreferences.Companion.KEY_INPUT_METHOD
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingCardEditorController
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingSearchIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FitInputMethodTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    private fun screen() = PreferenceManager(context).apply {
        preferenceDataStore = AdaptivePreferences(context).tenkeyPreferenceStore()
    }.inflateFromResource(context, R.xml.pref_fit_tenkey, null)

    @Test
    fun selectorPreservesExistingKanaAndQwertySettingsAndScopesAllFitControlTypes() {
        val storage = PreferenceManager.getDefaultSharedPreferences(context)
        storage.edit().putInt("fit_tenkey_morph_strength", 50)
            .putInt("fit_qwerty_morph_strength", 30)
            .putString("sumire_input_method_preference", "flick").apply()
        val original = screen()
        val selector = requireNotNull(original.findPreference<ListPreference>(KEY_INPUT_METHOD))
        assertEquals("tenkey", selector.value)
        selector.value = "sumire"

        val sumire = screen()
        assertEquals("sumire", sumire.findPreference<ListPreference>(KEY_INPUT_METHOD)?.value)
        val strength = requireNotNull(sumire.findPreference<SeekBarPreference>("fit_tenkey_morph_strength"))
        assertEquals(100, strength.value)
        strength.value = 75
        sumire.findPreference<ListPreference>("fit_tenkey_visual_style")!!.value = "soft"
        sumire.findPreference<SwitchPreferenceCompat>("fit_tenkey_rotate_labels")!!.isChecked = false
        val prefs = AdaptivePreferences(context)
        assertTrue(prefs.isFitSumire)
        assertEquals(75, prefs.settings(TENKEY).morphStrengthPercent)
        assertEquals(AdaptiveVisualStyle.SOFT, prefs.settings(TENKEY).visualStyle)
        assertFalse(prefs.settings(TENKEY).rotateLabels)
        assertEquals(30, prefs.settings(QWERTY).morphStrengthPercent)

        sumire.findPreference<ListPreference>(KEY_INPUT_METHOD)!!.value = "tenkey"
        val restored = AdaptivePreferences(context).settings(TENKEY)
        assertEquals(50, restored.morphStrengthPercent)
        assertEquals(AdaptiveVisualStyle.ORGANIC_FULL, restored.visualStyle)
        assertTrue(restored.rotateLabels)
        assertEquals("flick", storage.getString("sumire_input_method_preference", null))
    }

    @Test
    fun activeProfilesEditsAndResetsStayWithTheMethodThatOpenedThem() {
        val kana = AdaptivePreferences(context)
        val profile = kana.createCustomProfile(TENKEY, "Kana")
        AdaptiveSurfaceKey.entries.forEach { kana.setActiveProfileId(TENKEY, it, profile.id) }
        screen().findPreference<ListPreference>(KEY_INPUT_METHOD)!!.value = "sumire"
        val sumire = AdaptivePreferences(context)
        assertTrue(sumire.allProfiles(TENKEY).none { it.id == profile.id })
        val other = sumire.createCustomProfile(TENKEY, "Sumire")
        sumire.setActiveProfileId(TENKEY, AdaptiveSurfaceKey.FLOATING, other.id)
        kana.saveProfile(profile.copy(locked = true))
        assertEquals(other.id, sumire.activeProfile(TENKEY, AdaptiveSurfaceKey.FLOATING).id)
        assertTrue(sumire.allProfiles(TENKEY).none { it.id == profile.id })
        sumire.resetAllLearningData(TENKEY)
        assertTrue(sumire.allProfiles(TENKEY).none { it.id == other.id })
        screen().findPreference<ListPreference>(KEY_INPUT_METHOD)!!.value = "tenkey"
        val restored = AdaptivePreferences(context)
        AdaptiveSurfaceKey.entries.forEach {
            val active = restored.activeProfile(TENKEY, it)
            assertEquals(profile.id, active.id)
            assertTrue(active.locked)
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun sumireFreeDropKeepsTheKeyFrameAfterReloadUntilTheKeyIsResized() {
        screen().findPreference<ListPreference>(KEY_INPUT_METHOD)!!.value = "sumire"
        val prefs = AdaptivePreferences(context)
        val layout = KeyboardDefaultLayouts.createFinalLayout(
            KeyboardInputMode.HIRAGANA, emptyMap(), "toggle", "default",
        )
        val guide = FitSumireGuide(layout, emptyMap())
        val editor = AdaptiveLayoutEditorView(context).apply {
            layout(0, 0, 600, 320)
            keyAppearance = fitSumireAppearance()
            iconResolver = guide::icon
            swapOnDropEnabled = false
        }
        fun reopen() {
            val profile = prefs.allProfiles(TENKEY).single { it.gripTag == AdaptiveGripTag.STANDARD }
            val displayed = guide.display(profile)
            editor.onProfileChanged = { prefs.saveProfile(profile.withSumireEdits(displayed.keys, it)) }
            editor.bind(displayed, prefs.settings(TENKEY))
            editor.draw(Canvas())
        }
        val downTime = SystemClock.uptimeMillis()
        fun touch(action: Int, key: AdaptiveKeySpec, offsetX: Float = 0f) {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(
                downTime, now, action, key.x * editor.width + offsetX, key.y * editor.height, 0,
            )
            try {
                assertTrue(editor.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }

        reopen()
        val ta = requireNotNull(editor.currentProfile().keyById("ta"))
        val na = requireNotNull(editor.currentProfile().keyById("na"))
        touch(MotionEvent.ACTION_DOWN, ta)
        touch(MotionEvent.ACTION_MOVE, na)
        touch(MotionEvent.ACTION_UP, na, 10f)
        val frame = requireNotNull(editor.currentProfile().keyById("ta")?.manualFrame)
        reopen()
        assertEquals(frame, editor.currentProfile().keyById("ta")?.manualFrame)

        editor.updateSelectedKey { it.copy(sizeWeight = 1.15f) }
        reopen()
        assertNull(editor.currentProfile().keyById("ta")?.manualFrame)
    }

    @Test
    fun cachedSearchShortcutUsesTheCurrentFitMethod() {
        val editor = SettingCardEditorController(context)
        val toggle = SettingSearchIndex.searchable(context).single { it.key == "fit_tenkey_rotate_labels" }
        val initial = editor.currentValueLabel(toggle)
        screen().findPreference<ListPreference>(KEY_INPUT_METHOD)!!.value = "sumire"
        assertTrue(editor.handleClick(toggle) {})
        assertFalse(AdaptivePreferences(context).settings(TENKEY).rotateLabels)
        screen().findPreference<ListPreference>(KEY_INPUT_METHOD)!!.value = "tenkey"
        assertTrue(AdaptivePreferences(context).settings(TENKEY).rotateLabels)
        assertEquals(initial, editor.currentValueLabel(toggle))
    }
}
