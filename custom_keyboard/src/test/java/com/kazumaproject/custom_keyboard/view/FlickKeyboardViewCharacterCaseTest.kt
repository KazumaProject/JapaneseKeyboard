package com.kazumaproject.custom_keyboard.view

import android.content.Context
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyCharacterCase
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlickKeyboardViewCharacterCaseTest {
    @Test
    fun qwertyLabels_followCharacterCase_withoutMutatingCanonicalLayout() {
        val keyboard = createView()
        val layout = KeyboardDefaultLayouts.createQwertyTemplateLayout()
        keyboard.setKeyboard(layout)

        assertNotNull(keyboard.findButtonWithText("q"))
        keyboard.setKeyCharacterCase(KeyCharacterCase.UPPERCASE)
        assertNotNull(keyboard.findButtonWithText("Q"))
        assertNull(keyboard.findButtonWithText("q"))
        assertEquals("q", layout.keys.first { it.keyId == "qwerty_key_q" }.label)

        keyboard.setKeyCharacterCase(KeyCharacterCase.AS_DEFINED)
        assertNotNull(keyboard.findButtonWithText("q"))
        assertNull(keyboard.findButtonWithText("Q"))
    }

    @Test
    fun characterCaseSetBeforeLayout_isAppliedWhenKeysAreCreated() {
        val keyboard = createView()

        keyboard.setKeyCharacterCase(KeyCharacterCase.UPPERCASE)
        keyboard.setKeyboard(KeyboardDefaultLayouts.createQwertyTemplateLayout())

        assertNotNull(keyboard.findButtonWithText("Q"))
    }

    @Test
    fun nonInputShortcutLabel_isNotChanged() {
        val keyboard = createView()
        keyboard.setKeyboard(
            KeyboardLayout(
                keys = listOf(
                    KeyData(
                        label = "paste",
                        row = 0,
                        column = 0,
                        isFlickable = false,
                        action = KeyAction.Paste,
                        isSpecialKey = false,
                        keyId = "paste",
                        keyType = KeyType.NORMAL
                    )
                ),
                flickKeyMaps = emptyMap(),
                columnCount = 1,
                rowCount = 1
            )
        )

        keyboard.setKeyCharacterCase(KeyCharacterCase.UPPERCASE)

        assertNotNull(keyboard.findButtonWithText("paste"))
        assertNull(keyboard.findButtonWithText("PASTE"))
    }

    @Test
    fun textActionLabel_isChangedEvenWhenItUsesSpecialKeyStyling() {
        val keyboard = createView()
        keyboard.setKeyboard(
            KeyboardLayout(
                keys = listOf(
                    KeyData(
                        label = "a",
                        row = 0,
                        column = 0,
                        isFlickable = false,
                        action = KeyAction.Text("a"),
                        isSpecialKey = true,
                        keyId = "styled_text",
                        keyType = KeyType.NORMAL
                    )
                ),
                flickKeyMaps = emptyMap(),
                columnCount = 1,
                rowCount = 1
            )
        )

        keyboard.setKeyCharacterCase(KeyCharacterCase.UPPERCASE)

        assertNotNull(keyboard.findButtonWithText("A"))
    }

    @Test
    fun englishFlickGuideTapLabel_followsCharacterCase() {
        val keyboard = createView()
        keyboard.setFlickGuideEnabled(enabled = true, allowMultiCharacterLabels = true)
        keyboard.setKeyboard(
            KeyboardDefaultLayouts.createFinalLayout(
                mode = KeyboardInputMode.ENGLISH,
                dynamicKeyStates = emptyMap(),
                inputLayoutType = "flick",
                inputStyle = "default"
            )
        )
        assertNotNull(keyboard.findButtonWithText("a"))

        keyboard.setKeyCharacterCase(KeyCharacterCase.UPPERCASE)
        assertNotNull(keyboard.findButtonWithText("A"))
        assertNull(keyboard.findButtonWithText("a"))

        keyboard.setKeyCharacterCase(KeyCharacterCase.AS_DEFINED)
        assertNotNull(keyboard.findButtonWithText("a"))
    }

    @Test
    fun sumireEnglishShiftMode_usesLowercaseLabels_preservesModeSwitchABC_andSwapsShiftIcons() {
        val layoutTypes = listOf("toggle", "flick", "switch-mode-effective")
        val styles = listOf("default", "circle", "center-guide-flick", "sumire")

        layoutTypes.forEach { layoutType ->
            styles.forEach { style ->
                val layout = KeyboardDefaultLayouts.createFinalLayout(
                    mode = KeyboardInputMode.ENGLISH,
                    dynamicKeyStates = emptyMap(),
                    inputLayoutType = layoutType,
                    inputStyle = style,
                    useEnglishShiftKey = true
                )
                val shiftKey = layout.keys.firstOrNull {
                    it.keyId == KeyboardDefaultLayouts.SUMIRE_ENGLISH_SHIFT_KEY_ID
                }
                assertNotNull("Expected shift key for $layoutType/$style", shiftKey)
                assertEquals(KeyAction.ShiftKey, shiftKey!!.action)
                assertEquals(KeyAction.CapLockKey, shiftKey.doubleTapBinding?.action)
                assertEquals(
                    com.kazumaproject.custom_keyboard.data.DoubleTapPolicy.PROMOTE,
                    shiftKey.doubleTapBinding?.policy
                )
                assertEquals(
                    com.kazumaproject.custom_keyboard.data.SpecialKeyColorStyle.NORMAL,
                    shiftKey.specialKeyColorStyle
                )
                assertEquals(null, layout.keys.firstOrNull { it.action == KeyAction.ToggleCase })
            }
        }

        val keyboard = createView()
        val shiftLayout = KeyboardDefaultLayouts.createFinalLayout(
            mode = KeyboardInputMode.ENGLISH,
            dynamicKeyStates = emptyMap(),
            inputLayoutType = "flick",
            inputStyle = "default",
            useEnglishShiftKey = true
        )
        keyboard.setKeyCharacterCase(KeyCharacterCase.LOWERCASE)
        keyboard.setKeyboard(shiftLayout)

        assertEquals(true, keyboard.hasSumireEnglishShiftKey())
        assertNotNull(keyboard.findButtonWithText("abc"))
        assertNotNull(keyboard.findButtonWithText("wxyz"))
        // Mode-switch button "ABC" must not be lowercased.
        assertNotNull(keyboard.findButtonWithText("ABC"))

        val shiftImageButton = (0 until keyboard.childCount)
            .map { keyboard.getChildAt(it) }
            .filterIsInstance<androidx.appcompat.widget.AppCompatImageButton>()
            .firstOrNull { it.contentDescription?.toString() == "Shift" }
        assertNotNull(shiftImageButton)

        keyboard.setKeyCharacterCase(KeyCharacterCase.UPPERCASE)
        keyboard.updateKeyIconByAction(KeyAction.ShiftKey, com.kazumaproject.core.R.drawable.shift_fill_24px)
        assertNull(keyboard.findButtonWithText("abc"))
        assertNotNull(keyboard.findButtonWithText("WXYZ"))
        assertEquals(
            com.kazumaproject.core.R.drawable.shift_fill_24px,
            (shiftImageButton!!.drawable as? com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable)?.resourceId
                ?: org.robolectric.Shadows.shadowOf(shiftImageButton.drawable).createdFromResId
        )

        keyboard.updateKeyIconByAction(KeyAction.ShiftKey, com.kazumaproject.core.R.drawable.caps_lock)
        assertEquals(
            com.kazumaproject.core.R.drawable.caps_lock,
            (shiftImageButton.drawable as? com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable)?.resourceId
                ?: org.robolectric.Shadows.shadowOf(shiftImageButton.drawable).createdFromResId
        )

        val classicLayout = KeyboardDefaultLayouts.createFinalLayout(
            mode = KeyboardInputMode.ENGLISH,
            dynamicKeyStates = emptyMap(),
            inputLayoutType = "flick",
            inputStyle = "default",
            useEnglishShiftKey = false
        )
        keyboard.setKeyCharacterCase(KeyCharacterCase.AS_DEFINED)
        keyboard.setKeyboard(classicLayout)
        assertEquals(false, keyboard.hasSumireEnglishShiftKey())
        assertNotNull(keyboard.findButtonWithText("a/A"))
    }

    private fun createView(): FlickKeyboardView {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return FlickKeyboardView(
            ContextThemeWrapper(
                context,
                com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar
            )
        )
    }

    private fun FlickKeyboardView.findButtonWithText(text: String): AutoSizeButton? {
        for (index in 0 until childCount) {
            val button = getChildAt(index) as? AutoSizeButton ?: continue
            if (button.text.toString() == text) return button
        }
        return null
    }
}
