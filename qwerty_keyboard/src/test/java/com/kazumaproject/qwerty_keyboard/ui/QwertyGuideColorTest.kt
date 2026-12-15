package com.kazumaproject.qwerty_keyboard.ui

import android.app.Application
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.ContextThemeWrapper
import android.view.View
import androidx.core.content.ContextCompat
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.qwerty_keyboard.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "notnight")
class QwertyGuideColorTest {
    @Test
    fun builtInSkinsAndCustomThemeColorGuidesAndDefaultRestoresTheirDefaultColor() {
        val context = ContextThemeWrapper(
            RuntimeEnvironment.getApplication(),
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar
        )
        val keyboard = QWERTYKeyboardView(context).apply {
            updateNumberKeyState(true)
            updateSymbolKeymapState(true)
            setNumberKeyFlickUpChars(mapOf("1" to "#"))
            setNumberKeyFlickDownChars(mapOf("1" to "+"))
            setFlickUpDetectionEnabled(true)
            setFlickDownDetectionEnabled(true)
        }
        val defaultColor = ContextCompat.getColor(context, com.kazumaproject.core.R.color.keyboard_icon_color)
        val feverColor = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.FEVER)).palette.text
        val cupertinoDarkColor =
            requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_DARK)).palette.text
        val cupertinoLightColor =
            requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_LIGHT)).palette.text
        val cupertinoClassicColor =
            requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_CLASSIC)).palette.text
        val letter = keyboard.findViewById<QWERTYButton>(R.id.key_a)
        val number = keyboard.findViewById<QWERTYButton>(R.id.key_1)

        fun assertGuideColors(label: String, expectedColor: Int) {
            keyboard.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY)
            )
            keyboard.layout(0, 0, 1080, 500)

            assertEquals("$label should color the letter guide", expectedColor, drawnTextColors(letter)["@"])
            val numberColors = drawnTextColors(number)
            assertEquals("$label should color the flick-up guide", expectedColor, numberColors["#"])
            assertEquals("$label should color the flick-down guide", expectedColor, numberColors["+"])
        }

        for ((skin, expectedColor) in listOf(
            KeyboardSkinId.CUPERTINO_DARK to cupertinoDarkColor,
            KeyboardSkinId.CUPERTINO_LIGHT to cupertinoLightColor,
            KeyboardSkinId.CUPERTINO_CLASSIC to cupertinoClassicColor,
            KeyboardSkinId.FEVER to feverColor,
            KeyboardSkinId.DEFAULT to defaultColor
        )) {
            val palette = KeyboardSkinRegistry.find(skin)?.palette
            keyboard.applyKeyboardTheme(
                themeMode = if (palette == null) "default" else "custom",
                currentNightMode = Configuration.UI_MODE_NIGHT_NO,
                isDynamicColorEnabled = false,
                customBgColor = palette?.background ?: Color.WHITE,
                customKeyColor = palette?.key ?: Color.WHITE,
                customSpecialKeyColor = palette?.specialKey ?: Color.WHITE,
                customKeyTextColor = palette?.text ?: Color.BLACK,
                customSpecialKeyTextColor = palette?.specialText ?: Color.BLACK,
                liquidGlassEnable = false,
                customBorderEnable = false,
                customBorderColor = Color.BLACK,
                liquidGlassKeyAlphaEnable = 255,
                borderWidth = 1,
                skinId = skin
            )
            assertGuideColors(skin.name, expectedColor)
        }

        // Custom theme defaults guide text to customKeyTextColor and supports explicit overrides.
        keyboard.applyKeyboardTheme(
            themeMode = "custom",
            currentNightMode = Configuration.UI_MODE_NIGHT_NO,
            isDynamicColorEnabled = false,
            customBgColor = Color.BLACK,
            customKeyColor = Color.DKGRAY,
            customSpecialKeyColor = Color.GRAY,
            customKeyTextColor = Color.WHITE,
            customSpecialKeyTextColor = Color.LTGRAY,
            liquidGlassEnable = false,
            customBorderEnable = false,
            customBorderColor = Color.BLACK,
            liquidGlassKeyAlphaEnable = 255,
            borderWidth = 1,
            skinId = KeyboardSkinId.DEFAULT
        )
        assertGuideColors("custom theme default guide color", Color.WHITE)

        keyboard.setGuideTextColor(Color.CYAN)
        assertGuideColors("custom theme explicit guide color", Color.CYAN)

        // Switching back to Material default restores keyboard_icon_color.
        keyboard.applyKeyboardTheme(
            themeMode = "default",
            currentNightMode = Configuration.UI_MODE_NIGHT_NO,
            isDynamicColorEnabled = false,
            customBgColor = Color.WHITE,
            customKeyColor = Color.WHITE,
            customSpecialKeyColor = Color.WHITE,
            customKeyTextColor = Color.BLACK,
            customSpecialKeyTextColor = Color.BLACK,
            liquidGlassEnable = false,
            customBorderEnable = false,
            customBorderColor = Color.BLACK,
            liquidGlassKeyAlphaEnable = 255,
            borderWidth = 1,
            skinId = KeyboardSkinId.DEFAULT
        )
        assertGuideColors("default theme restored", defaultColor)
    }

    private fun drawnTextColors(button: QWERTYButton): Map<String, Int> {
        val colors = mutableMapOf<String, Int>()
        button.draw(object : Canvas() {
            override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                colors[text] = paint.color
            }
        })
        return colors
    }
}
