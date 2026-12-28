package com.kazumaproject.adaptive_keyboard

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyAppearance
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyIcons
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyboardRenderer
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView
import com.kazumaproject.adaptive_keyboard.view.BaseAdaptiveKeyboardView
import com.kazumaproject.core.R
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TwoStateNumberReturnTarget
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.input_mode_witch.TenKeySpecialKeyLabelScales
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdaptiveKeyIconTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Test
    fun pressingSwitchingAndReleasingKeysReusesTheFieldAndMatchesFullShading() {
        val renderer = AdaptiveKeyboardRenderer(activity)
        val baseTheme = AdaptiveSkinBridge.resolve(activity)
        val palette = baseTheme.fieldPalette.copy(
            backgroundArgb = 0x41243951, pressedKeyArgb = 0x938212A4.toInt(), borderArgb = Color.CYAN,
        )
        val theme = baseTheme.copy(fieldPalette = palette)
        val canvas = Canvas(Bitmap.createBitmap(400, 240, Bitmap.Config.ARGB_8888))
        val density = 1.5f
        for (kind in listOf(AdaptiveLayoutKind.TENKEY, AdaptiveLayoutKind.QWERTY)) {
            val settings = AdaptiveSettings.defaultFor(kind)
            val keys = if (kind == AdaptiveLayoutKind.TENKEY) {
                AdaptivePresets.tenkeyLayout(AdaptivePresets.createTenkeyBase(), useThreeStateKeyboard = false)
            } else AdaptivePresets.createQwertyBase()
            val appearance = AdaptiveKeyAppearance(useThreeStateKeyboard = false, numberSymbolKeyGapDp = 6)
            fun draw(pressed: String?) = renderer.drawKeyboard(
                canvas, canvas.width, canvas.height, density, keys, kind, settings, theme,
                labelResolver = { it.label }, pressedKeyId = pressed, appearance = appearance,
            )
            draw(null)
            val cached = ReflectionHelpers.getField<Bitmap>(renderer, "cachedBitmap")
            val w = cached.width
            val h = cached.height
            val factor = density * (w.toFloat() / canvas.width)
            val prepared = CapsuleVoronoiField.prepare(keys, w, h, kind, settings.effectiveVisualMorphStrength())
            val reference = IntArray(w * h)
            val expected = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val sideKey = if (kind == AdaptiveLayoutKind.TENKEY) AdaptivePresets.KEY_ID_NUMBER else AdaptivePresets.KEY_ID_GLOBE
            for (pressed in listOf("a", sideKey, AdaptivePresets.KEY_ID_SYM, null, "a", null)) {
                draw(pressed)
                CapsuleVoronoiField.renderToPixels(
                    prepared, w, h, kind, palette, settings.gutterDp * factor, settings.cornerRadiusDp * factor,
                    padPx = 3f * factor, pressedKeyId = pressed, pixels = reference,
                    numberSymbolKeyGapPx = appearance.numberSymbolKeyGapDp * factor,
                )
                expected.setPixels(reference, 0, w, 0, 0, w, h)
                assertTrue("$kind pressed=$pressed", expected.sameAs(cached))
            }

            // A full bake overwrites the background corner even when the Bitmap itself is reused.
            val marker = Color.MAGENTA
            ReflectionHelpers.getField<IntArray>(renderer, "pixelBuffer")[0] = marker
            for (pressed in listOf("a", sideKey, null)) {
                draw(pressed)
                assertEquals("$kind rebaked on $pressed", marker, ReflectionHelpers.getField<IntArray>(renderer, "pixelBuffer")[0])
            }
        }
        renderer.release()
        assertEquals(0, ReflectionHelpers.getField<IntArray>(renderer, "pixelBuffer").size)
        assertEquals(0, ReflectionHelpers.getField<IntArray>(renderer, "pressedPixels").size)
        assertEquals(0, ReflectionHelpers.getField<ByteArray>(renderer, "pixelOwners").size)
        assertFalse(renderer.isBitmapAllocatedForTesting())
    }

    @Test
    fun skinArtworkFollowsTheFittedOutlineAndReturnsAfterRelease() {
        for (kind in AdaptiveLayoutKind.entries) {
            val renderer = AdaptiveKeyboardRenderer(activity)
            val keys = AdaptivePresets.createBaseKeys(kind)
            val enter = keys.indexOfFirst { it.id == AdaptivePresets.KEY_ID_ENTER }
            val theme = AdaptiveSkinBridge.resolve(activity, KeyboardSkinId.SUMIRE_BLOOM, kind)
            val canvas = Canvas(Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888))
            fun render(pressed: String? = null, night: Boolean = false): IntArray {
                val surface = if (night) AdaptiveSkinBridge.resolve(activity, KeyboardSkinId.FIREFLY_NIGHT, kind) else theme
                renderer.drawKeyboard(
                    canvas, canvas.width, canvas.height, 1f, keys, kind, AdaptiveSettings.defaultFor(kind),
                    surface, labelResolver = { it.label }, pressedKeyId = pressed,
                )
                return ReflectionHelpers.getField<IntArray>(renderer, "pixelBuffer").copyOf()
            }
            val initial = render()
            val owners = ReflectionHelpers.getField<ByteArray>(renderer, "pixelOwners")
            val actionPixels = initial.indices.filter { owners[it].toInt() == enter }
            val artwork = actionPixels.map { initial[it] }.distinct()
            assertTrue("The action key must include the skin artwork", artwork.size > 100)
            val pressed = render(AdaptivePresets.KEY_ID_ENTER)
            assertTrue(actionPixels.any { initial[it] != pressed[it] })
            assertTrue(initial.indices.all { owners[it].toInt() == enter || initial[it] == pressed[it] })
            assertTrue(initial.contentEquals(render()))

            val night = render(night = true)
            val a = keys.indexOfFirst { it.id == "a" }
            val letterPixels = night.indices.filter { owners[it].toInt() == a }
            assertTrue(letterPixels.count { night[it] == Color.TRANSPARENT } > letterPixels.size / 2)
            assertTrue(actionPixels.none { night[it] == Color.TRANSPARENT })
            assertTrue(initial.contentEquals(render()))
            renderer.release()
        }
    }

    @Test
    fun tenKeyDrawsOriginalSideKeyArtworkAtIntrinsicSize() {
        val kind = AdaptiveLayoutKind.TENKEY
        val profile = AdaptivePresets.builtInProfiles(kind).first().copy(keys = AdaptivePresets.createTenkeyBase())
        val keyboard = AdaptiveTenKeyView(activity).apply {
            val theme = AdaptiveSkinBridge.resolve(activity)
            applyTheme(theme.copy(
                fieldPalette = theme.fieldPalette.copy(
                    backgroundArgb = Color.WHITE, keyArgb = Color.WHITE, specialKeyArgb = Color.WHITE,
                    actionKeyArgb = Color.WHITE, spaceKeyArgb = Color.WHITE,
                ),
                textColor = Color.BLACK, specialTextColor = Color.BLACK, actionTextColor = Color.BLACK,
                spaceTextColor = Color.BLACK,
            ))
            applyState(profile, AdaptiveSettings.defaultFor(kind))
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

    private fun Bitmap.inkPixels(): Set<Int> {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        return pixels.indices.filterTo(mutableSetOf()) { Color.alpha(pixels[it]) > 127 }
    }

    private fun verifyLargeLabels(keyboard: BaseAdaptiveKeyboardView, vararg labels: String) {
        keyboard.layout(0, 0, 320, 220)
        val bitmap = Bitmap.createBitmap(keyboard.width, keyboard.height, Bitmap.Config.ARGB_8888)
        for (profile in AdaptivePresets.builtInProfiles(keyboard.layoutKind)) {
            keyboard.applyState(profile, AdaptiveSettings.defaultFor(keyboard.layoutKind))
            val ink = mutableMapOf<String, Set<Int>>()
            // Rasterize each label separately, retaining the View's real placement and rotation.
            keyboard.draw(object : Canvas(bitmap) {
                override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                    if (text !in labels) return
                    bitmap.eraseColor(Color.TRANSPARENT)
                    super.drawText(text, x, y, paint)
                    ink[text] = bitmap.inkPixels()
                }
            })
            val occupied = mutableSetOf<Int>()
            for (label in labels) {
                val pixels = ink.getValue(label)
                assertTrue(label, pixels.isNotEmpty())
                assertEquals("${profile.id} overlapping label $label", 0, pixels.intersect(occupied).size)
                occupied.addAll(pixels)
            }
        }
    }

    @Test
    fun largeEnglishTenkeyLabelsDoNotOverlap() {
        val keyboard = AdaptiveTenKeyView(activity)
        keyboard.inputMode = InputMode.ModeEnglish
        keyboard.keyAppearance = keyboard.keyAppearance.copy(keyTextSizeSp = 40f)
        verifyLargeLabels(keyboard, "@#/&_", "ABC", "DEF")
    }

    @Test
    fun largeEnglishQwertyLabelsDoNotOverlap() {
        val keyboard = AdaptiveQwertyView(activity)
        keyboard.romajiMode = false
        keyboard.keyAppearance = keyboard.keyAppearance.copy(specialKeyTextSizeSp = 40f, keyTextSizeSp = 40f)
        verifyLargeLabels(keyboard, "q", "w", "e", ",", "space", ".", "return")
    }

    @Test
    fun largeTenkeyFlickGuidesDoNotOverlapTheCenter() {
        val keyboard = AdaptiveTenKeyView(activity)
        keyboard.inputMode = InputMode.ModeEnglish
        keyboard.keyAppearance = keyboard.keyAppearance.copy(
            keyTextSizeSp = 40f, guideTextSizeSp = 16f, showFlickGuide = true,
        )
        verifyLargeLabels(keyboard, "#", "@", "/", "&", "_")
    }

    @Test
    fun largeQwertyModeLabelStaysWithinTheKey() {
        val icons = AdaptiveKeyIcons(activity)
        val theme = AdaptiveSkinBridge.resolve(activity)
        for (mode in listOf(InputMode.ModeEnglish, InputMode.ModeJapanese)) {
            val image = centeredBitmap {
                icons.draw(it, AdaptiveLayoutKind.QWERTY, AdaptivePresets.KEY_ID_MODE, "あa", 36, 44,
                    Color.BLACK, theme, AdaptiveKeyAppearance(inputMode = mode, specialKeyTextSizeSp = 40f))
            }
            val ink = image.inkPixels()
            assertTrue(ink.isNotEmpty())
            assertTrue(mode.toString(), ink.all {
                it % image.width in 30 until 66 && it / image.width in 26 until 70
            })
        }
    }

    private fun centeredBitmap(draw: (Canvas) -> Unit): Bitmap =
        Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.translate(48f, 48f)
            draw(canvas)
        }
}
