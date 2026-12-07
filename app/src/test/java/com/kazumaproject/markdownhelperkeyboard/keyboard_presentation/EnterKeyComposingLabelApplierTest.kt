package com.kazumaproject.markdownhelperkeyboard.keyboard_presentation

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingDestinationType
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingSearchIndex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EnterKeyComposingLabelApplierTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preferences get() = PreferenceManager.getDefaultSharedPreferences(context)

    @Before
    fun setUp() {
        clearPreferences()
        AppPreference.init(context)
    }

    @After
    fun clearPreferences() { preferences.edit().clear().commit() }

    private fun layout(enterState: Int): KeyboardLayout = KeyboardDefaultLayouts.createFinalLayout(
        mode = KeyboardInputMode.HIRAGANA,
        dynamicKeyStates = mapOf("enter_key" to enterState),
        inputLayoutType = "toggle",
        inputStyle = "default",
    )

    private fun KeyboardLayout.enterKey() = keys.first { it.keyId == "enter_key" }

    @Test
    fun defaultLayoutShowsKakuteiWhileComposing() {
        val state = layout(0).enterKey().dynamicStates!![EnterKeyComposingLabelApplier.COMPOSING_STATE_INDEX]
        assertEquals("確定", state.label)
        assertEquals(KeyAction.Enter, state.action)
    }

    @Test
    fun blankLabelKeepsLayoutUnchanged() {
        val base = layout(5)
        assertSame(base, EnterKeyComposingLabelApplier.apply(base, "", 5))
        assertSame(base, EnterKeyComposingLabelApplier.apply(base, "   ", 5))
    }

    @Test
    fun customLabelReplacesOnlyTheComposingState() {
        val base = layout(0)
        val applied = EnterKeyComposingLabelApplier.apply(base, " 決定 ", 0)
        val before = base.enterKey().dynamicStates!!
        val after = applied.enterKey().dynamicStates!!
        after.forEachIndexed { index, state ->
            if (index == EnterKeyComposingLabelApplier.COMPOSING_STATE_INDEX) {
                assertEquals("決定", state.label)
                assertEquals(KeyAction.Enter, state.action)
                assertNull(state.drawableResId)
            } else {
                assertEquals(before[index], state)
            }
        }
        assertEquals(base.enterKey().label, applied.enterKey().label)
        assertEquals(
            base.keys.filter { it.keyId != "enter_key" },
            applied.keys.filter { it.keyId != "enter_key" },
        )
    }

    @Test
    fun customLabelIsShownWhenLayoutIsCreatedWhileComposing() {
        val applied = EnterKeyComposingLabelApplier.apply(layout(5), "決定", 5)
        assertEquals("決定", applied.enterKey().label)
        assertEquals(KeyAction.Enter, applied.enterKey().action)
    }

    @Test
    fun preferenceDefaultsToBlankAndReachesTheImeSnapshot() {
        assertEquals("", AppPreference.sumire_enter_key_composing_label_preference)
        AppPreference.sumire_enter_key_composing_label_preference = "決定"
        assertEquals("決定", ImePreferencesSnapshot.from(AppPreference).sumireEnterKeyComposingLabel)
    }

    @Test
    fun settingIsSearchableOnTheSumireScreen() {
        val item = SettingSearchIndex.searchable(context)
            .first { it.key == AppPreference.SUMIRE_ENTER_KEY_COMPOSING_LABEL_KEY }
        val setting = item.destination as SettingDestinationType.EditTextPreference
        assertEquals(R.id.sumirePreferenceFragment, setting.destinationId)
        assertEquals("", setting.defaultValue)
    }
}
