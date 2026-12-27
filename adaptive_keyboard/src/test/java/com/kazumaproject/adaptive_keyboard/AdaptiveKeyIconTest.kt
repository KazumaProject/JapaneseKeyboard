package com.kazumaproject.adaptive_keyboard

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyAppearance
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyIcons
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge
import com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView
import com.kazumaproject.core.R
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TwoStateNumberReturnTarget
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.input_mode_witch.TenKeySpecialKeyLabelScales
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdaptiveKeyIconTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Test
    fun tenKeyDrawsOriginalSideKeyArtworkAtIntrinsicSize() {
        val kind = AdaptiveLayoutKind.TENKEY
        val profile = AdaptivePresets.builtInProfiles(kind).first().copy(keys = AdaptivePresets.createTenkeyBase())
        val keyboard = AdaptiveTenKeyView(activity).apply {
            applySkin(KeyboardSkinId.DEFAULT, true, Color.WHITE, Color.WHITE, Color.WHITE, Color.BLACK)
            applyState(profile, listOf(profile), AdaptiveSettings.defaultFor(kind))
            layout(0, 0, 400, 400)
        }
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        keyboard.draw(Canvas(bitmap))
        val expectedIcons = mapOf(
            AdaptivePresets.KEY_ID_CURSOR_LEFT to R.drawable.baseline_arrow_left_24,
            AdaptivePresets.KEY_ID_CURSOR_RIGHT to R.drawable.baseline_arrow_right_24,
            AdaptivePresets.KEY_ID_SYM to R.drawable.symbol,
            AdaptivePresets.KEY_ID_PREV to R.drawable.undo_24px,
            AdaptivePresets.KEY_ID_DELETE to R.drawable.baseline_backspace_24,
            AdaptivePresets.KEY_ID_SPACE to R.drawable.baseline_space_bar_24,
            AdaptivePresets.KEY_ID_DAKUTEN to R.drawable.language_24dp,
        )
        val mismatched = expectedIcons.filter { (keyId, resId) ->
            val key = requireNotNull(profile.keyById(keyId))
            val expected = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            expected.eraseColor(Color.WHITE)
            val icon = requireNotNull(KeyboardFontGlyphDrawable.create(activity, resId)).mutate()
            icon.setTint(Color.BLACK)
            val x = (expected.width - icon.intrinsicWidth) / 2
            val y = (expected.height - icon.intrinsicHeight) / 2
            icon.setBounds(x, y, x + icon.intrinsicWidth, y + icon.intrinsicHeight)
            icon.draw(Canvas(expected))
            val actual = Bitmap.createBitmap(
                bitmap, (key.x * bitmap.width).roundToInt() - 24, (key.y * bitmap.height).roundToInt() - 24,
                expected.width, expected.height,
            )
            !expected.sameAs(actual)
        }
        assertTrue("Different artwork or size on keys ${mismatched.keys}", mismatched.isEmpty())
    }

    @Test
    fun tenKeyModeIconTracksBothSwitchSettingsAndTheNumberReturnTarget() {
        val icons = AdaptiveKeyIcons(activity)
        val theme = AdaptiveSkinBridge.resolve(activity).copy(useModeLabelColors = false)
        val modes = listOf(
            Triple(InputMode.ModeJapanese, true, R.drawable.input_mode_japanese_select),
            Triple(InputMode.ModeEnglish, true, R.drawable.input_mode_english_select),
            Triple(InputMode.ModeNumber, true, R.drawable.input_mode_number_select),
            Triple(InputMode.ModeJapanese, false, R.drawable.language_japanese_kana_left_bold_24px),
            Triple(InputMode.ModeEnglish, false, R.drawable.language_japanese_kana_right_bold_24px),
        )
        for ((mode, threeState, resId) in modes) {
            val appearance = AdaptiveKeyAppearance(
                inputMode = mode, useThreeStateKeyboard = threeState,
                tenKeyScales = TenKeySpecialKeyLabelScales(threeStateModePercent = 125, twoStateModePercent = 150)
            )
            val actual = centeredBitmap {
                icons.draw(it, AdaptiveLayoutKind.TENKEY, AdaptivePresets.KEY_ID_MODE, "", 96, 96,
                    theme.specialTextColor, theme, appearance)
            }
            val expected = centeredBitmap {
                val icon = requireNotNull(activity.getDrawable(resId))
                val scale = if (threeState) 1.25f else 1.5f
                it.scale(scale, scale)
                it.translate(-icon.intrinsicWidth / 2f, -icon.intrinsicHeight / 2f)
                icon.setBounds(0, 0, icon.intrinsicWidth, icon.intrinsicHeight)
                icon.draw(it)
            }
            assertTrue("Mode $mode, three-state=$threeState", actual.sameAs(expected))
        }
        fun numberReturn(target: TwoStateNumberReturnTarget) = centeredBitmap {
            val appearance = AdaptiveKeyAppearance(
                inputMode = InputMode.ModeNumber, useThreeStateKeyboard = false, numberReturnTarget = target
            )
            icons.draw(it, AdaptiveLayoutKind.TENKEY, AdaptivePresets.KEY_ID_MODE, "", 96, 96,
                theme.specialTextColor, theme, appearance)
        }
        assertFalse(numberReturn(TwoStateNumberReturnTarget.Japanese).sameAs(numberReturn(TwoStateNumberReturnTarget.English)))
    }

    @Test
    fun qwertyUsesTheConfiguredIconSizeAndShiftArtwork() {
        val icons = AdaptiveKeyIcons(activity)
        val theme = AdaptiveSkinBridge.resolve(activity)
        val cases = listOf(
            Triple(AdaptivePresets.KEY_ID_GLOBE, "", R.drawable.language_24dp),
            Triple(AdaptivePresets.KEY_ID_DELETE, "", R.drawable.baseline_backspace_24),
            Triple(AdaptivePresets.KEY_ID_SHIFT, "⇧", R.drawable.shift_24px),
            Triple(AdaptivePresets.KEY_ID_SHIFT, "⬆", R.drawable.shift_fill_24px),
            Triple(AdaptivePresets.KEY_ID_SHIFT, "⇪", R.drawable.caps_lock),
        )
        for ((key, label, resId) in cases) for (size in listOf(12f, 18f, 30f)) {
            val actual = centeredBitmap {
                icons.draw(it, AdaptiveLayoutKind.QWERTY, key, label, 96, 96, Color.BLACK,
                    theme, AdaptiveKeyAppearance(specialIconSizeDp = size))
            }
            val expected = centeredBitmap {
                val icon = requireNotNull(activity.getDrawable(resId)).mutate()
                icon.setTint(Color.BLACK)
                val scale = size / maxOf(icon.intrinsicWidth, icon.intrinsicHeight)
                it.scale(scale, scale)
                it.translate(-icon.intrinsicWidth / 2f, -icon.intrinsicHeight / 2f)
                icon.setBounds(0, 0, icon.intrinsicWidth, icon.intrinsicHeight)
                icon.draw(it)
            }
            assertTrue("$key $label at ${size}dp", actual.sameAs(expected))
        }
    }

    @Test
    fun qwertyModeHighlightFollowsTheInputModeAndSpecialTextSize() {
        val icons = AdaptiveKeyIcons(activity)
        val theme = AdaptiveSkinBridge.resolve(activity)
        fun draw(mode: InputMode, size: Float) = centeredBitmap {
            icons.draw(it, AdaptiveLayoutKind.QWERTY, AdaptivePresets.KEY_ID_MODE, "あa", 96, 96,
                Color.BLACK, theme, AdaptiveKeyAppearance(inputMode = mode, specialKeyTextSizeSp = size))
        }
        val japanese = draw(InputMode.ModeJapanese, 12f)
        val english = draw(InputMode.ModeEnglish, 12f)
        assertFalse(japanese.sameAs(english))
        assertFalse(english.sameAs(draw(InputMode.ModeEnglish, 24f)))
        assertTrue(japanese.sameAs(draw(InputMode.ModeJapanese, 12f)))
    }

    private fun centeredBitmap(draw: (Canvas) -> Unit): Bitmap =
        Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.translate(48f, 48f)
            draw(canvas)
        }
}
