package com.kazumaproject.tenkey

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatImageButton
import com.google.android.material.textview.MaterialTextView
import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.tenkey.extensions.getNextInputChar
import com.kazumaproject.tenkey.extensions.getNextReturnInputChar
import com.kazumaproject.tenkey.extensions.setTextFlickLeftEnglish
import com.kazumaproject.tenkey.extensions.setTextFlickRightEnglish
import com.kazumaproject.tenkey.extensions.setTextFlickTopEnglish
import com.kazumaproject.tenkey.extensions.setTextTapEnglish
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class TenKeyEnglishShiftModeTest {

    @Test
    fun englishKeyLabelsAndShiftIcons_reflectDisabledOffOneShotAndLockedStates() {
        val tenKey = createTenKey()
        tenKey.setCurrentMode(InputMode.ModeEnglish)
        shadowOf(Looper.getMainLooper()).idle()

        val key2 = tenKey.findViewById<AppCompatButton>(R.id.key_2)
        val key9 = tenKey.findViewById<AppCompatButton>(R.id.key_9)
        val keySmall = tenKey.findViewById<AppCompatImageButton>(R.id.key_small_letter)

        // Default DISABLED: classic uppercase labels
        assertEquals("ABC", key2.text.toString())
        assertEquals("WXYZ", key9.text.toString())

        // Shift mode OFF: lowercase labels + outline shift icon
        tenKey.setEnglishShiftState(TenKeyEnglishShiftState.OFF)
        assertEquals("abc", key2.text.toString())
        assertEquals("wxyz", key9.text.toString())
        assertEquals(
            com.kazumaproject.core.R.drawable.shift_24px,
            shadowOf(keySmall.drawable).createdFromResId
        )

        // Guard against IMEService icon overwrites in Shift mode
        tenKey.setBackgroundSmallLetterKey(isLanguageEnable = true, isEnglish = true)
        assertEquals(
            com.kazumaproject.core.R.drawable.shift_24px,
            shadowOf(keySmall.drawable).createdFromResId
        )
        tenKey.setBackgroundSmallLetterKey(isLanguageEnable = false, isEnglish = true)
        assertEquals(
            com.kazumaproject.core.R.drawable.shift_24px,
            shadowOf(keySmall.drawable).createdFromResId
        )

        // ONE_SHOT: uppercase labels + filled shift icon
        tenKey.setEnglishShiftState(TenKeyEnglishShiftState.ONE_SHOT)
        assertEquals("ABC", key2.text.toString())
        assertEquals("WXYZ", key9.text.toString())
        assertEquals(
            com.kazumaproject.core.R.drawable.shift_fill_24px,
            shadowOf(keySmall.drawable).createdFromResId
        )

        // LOCKED: uppercase labels + caps_lock icon
        tenKey.setEnglishShiftState(TenKeyEnglishShiftState.LOCKED)
        assertEquals("ABC", key2.text.toString())
        assertEquals("WXYZ", key9.text.toString())
        assertEquals(
            com.kazumaproject.core.R.drawable.caps_lock,
            shadowOf(keySmall.drawable).createdFromResId
        )

        // Switching to Japanese restores non-Shift small key icon
        tenKey.setCurrentMode(InputMode.ModeJapanese)
        shadowOf(Looper.getMainLooper()).idle()
        assertNotEquals(
            com.kazumaproject.core.R.drawable.caps_lock,
            shadowOf(keySmall.drawable).createdFromResId
        )
    }

    @Test
    fun flickGuideAndResolvedOutputChar_followEnglishShiftState() {
        val tenKey = createTenKey()
        tenKey.setFlickGuideEnabled(japaneseEnabled = false, englishEnabled = true, numberEnabled = false)
        tenKey.setCurrentMode(InputMode.ModeEnglish)
        shadowOf(Looper.getMainLooper()).idle()

        val key2 = tenKey.findViewById<AppCompatButton>(R.id.key_2)

        tenKey.setEnglishShiftState(TenKeyEnglishShiftState.OFF)
        assertTrue(key2.text.toString().contains("a"))
        assertTrue(key2.text.toString().contains("b"))
        assertTrue(key2.text.toString().contains("c"))
        assertEquals("a", resolveSelectionText(tenKey, Key.KeyKA, GestureType.Tap))
        assertEquals("b", resolveSelectionText(tenKey, Key.KeyKA, GestureType.FlickLeft))
        assertEquals("2", resolveSelectionText(tenKey, Key.KeyKA, GestureType.FlickBottom))

        tenKey.setEnglishShiftState(TenKeyEnglishShiftState.ONE_SHOT)
        assertTrue(key2.text.toString().contains("A"))
        assertTrue(key2.text.toString().contains("B"))
        assertTrue(key2.text.toString().contains("C"))
        assertEquals("A", resolveSelectionText(tenKey, Key.KeyKA, GestureType.Tap))
        assertEquals("B", resolveSelectionText(tenKey, Key.KeyKA, GestureType.FlickLeft))
        assertEquals("C", resolveSelectionText(tenKey, Key.KeyKA, GestureType.FlickTop))
        assertEquals("2", resolveSelectionText(tenKey, Key.KeyKA, GestureType.FlickBottom))
    }

    @Test
    fun setEnglishShiftState_doesNotOverwriteCursorModeOrSelectMode() {
        val tenKey = createTenKey()
        tenKey.setCurrentMode(InputMode.ModeEnglish)
        shadowOf(Looper.getMainLooper()).idle()
        tenKey.setEnglishShiftState(TenKeyEnglishShiftState.OFF)

        val key2 = tenKey.findViewById<AppCompatButton>(R.id.key_2)
        val key11 = tenKey.findViewById<AppCompatButton>(R.id.key_11)

        tenKey.setTextToMoveCursorMode(true)
        assertEquals("", key2.text.toString())
        tenKey.setEnglishShiftState(TenKeyEnglishShiftState.ONE_SHOT)
        assertEquals("", key2.text.toString())

        tenKey.setTextToMoveCursorMode(false)
        assertEquals("ABC", key2.text.toString())

        tenKey.setTextToAllButtonsFromSelectMode(true)
        assertEquals(View.INVISIBLE, key11.visibility)
        assertEquals("", key2.text.toString())
        tenKey.setEnglishShiftState(TenKeyEnglishShiftState.OFF)
        assertEquals("", key2.text.toString())
    }

    @Test
    fun englishPopupTextHelpers_renderAccurateLowercaseAndUppercaseIncludingKey8AndKey9() {
        val tv = MaterialTextView(themedContext())

        tv.setTextTapEnglish(R.id.key_8, uppercase = false)
        assertEquals("t", tv.text.toString())
        tv.setTextTapEnglish(R.id.key_8, uppercase = true)
        assertEquals("T", tv.text.toString())

        tv.setTextTapEnglish(R.id.key_9, uppercase = false)
        assertEquals("w", tv.text.toString())
        tv.setTextTapEnglish(R.id.key_9, uppercase = true)
        assertEquals("W", tv.text.toString())

        tv.setTextFlickLeftEnglish(R.id.key_2, uppercase = true)
        assertEquals("B", tv.text.toString())
        tv.setTextFlickTopEnglish(R.id.key_2, uppercase = true)
        assertEquals("C", tv.text.toString())
        tv.setTextFlickRightEnglish(R.id.key_9, uppercase = true)
        assertEquals("Z", tv.text.toString())
    }

    @Test
    fun charExtension_uppercaseMultiTapCyclesWorkUnderCapsLockAndLowercaseUnchanged() {
        // CapsLock multi-tap cycles
        assertEquals('B', 'A'.getNextInputChar('A'))
        assertEquals('C', 'B'.getNextInputChar('A'))
        assertEquals('2', 'C'.getNextInputChar('A'))
        assertEquals('A', '2'.getNextInputChar('A'))

        assertEquals('E', 'D'.getNextInputChar('D'))
        assertEquals('H', 'G'.getNextInputChar('G'))
        assertEquals('K', 'J'.getNextInputChar('J'))
        assertEquals('N', 'M'.getNextInputChar('M'))
        assertEquals('S', 'R'.getNextInputChar('P'))
        assertEquals('7', 'S'.getNextInputChar('P'))
        assertEquals('P', '7'.getNextInputChar('P'))
        assertEquals('U', 'T'.getNextInputChar('T'))
        assertEquals('Z', 'Y'.getNextInputChar('W'))
        assertEquals('9', 'Z'.getNextInputChar('W'))
        assertEquals('W', '9'.getNextInputChar('W'))

        // Existing lowercase & ONE_SHOT -> lowercase continuation cycles preserved
        assertEquals('b', 'a'.getNextInputChar('a'))
        assertEquals('B', 'A'.getNextInputChar('a'))
        assertEquals('C', 'B'.getNextInputChar('a'))
    }

    @Test
    fun previousCharacter_reversesEachCapsLockCycleWithoutChangingClassicOrKanaInput() {
        for (cycle in listOf("ABC2", "DEF3", "GHI4", "JKL5", "MNO6", "PQRS7", "TUV8", "WXYZ9")) {
            for (index in cycle.indices) {
                val next = cycle[(index + 1) % cycle.length]
                assertEquals(next, cycle[index].getNextInputChar(cycle.first()))
                assertEquals(cycle[index], next.getNextReturnInputChar(capsLock = true))
            }
        }
        assertEquals('c', 'A'.getNextReturnInputChar())
        assertEquals('2', 'a'.getNextReturnInputChar())
        assertEquals('あ', 'い'.getNextReturnInputChar())
        assertEquals('_', '1'.getNextReturnInputChar(capsLock = true))
    }

    private fun resolveSelectionText(tenKey: TenKey, key: Key, gestureType: GestureType): String? {
        val selection = Reflect.callInstanceMethod<Any>(
            tenKey,
            "resolveTextSelection",
            Reflect.ClassParameter.from(Key::class.java, key),
            Reflect.ClassParameter.from(GestureType::class.java, gestureType),
        )
        return Reflect.callInstanceMethod(selection, "getText")
    }

    private fun createTenKey(): TenKey = TenKey(themedContext(), Robolectric.buildAttributeSet().build())

    private fun themedContext(): Context {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar
        )
    }
}
