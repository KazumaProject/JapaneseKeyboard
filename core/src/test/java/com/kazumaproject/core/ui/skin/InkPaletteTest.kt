package com.kazumaproject.core.ui.skin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkPaletteTest {
    private val resources = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun previewDoesNotMutateTheAppliedSkinOrItsPreset() {
        val id = KeyboardSkinId.JADE_INK
        val preset = requireNotNull(KeyboardSkinRegistry.find(id))
        val colors = InkPalette.fromPreset(id)
        assertEquals(preset.palette.background, colors.background)
        assertEquals(preset.palette.specialKey, colors.specialKey)
        KeyboardSkinRegistry.setCustomInk(colors)
        try {
            val applied = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.INK_CUSTOM))
            val edits = colors.copy(key = Color.MAGENTA, keyOpacity = 0)
            val draft = KeyboardSkinRegistry.previewInk(edits)
            assertEquals(edits.key, draft.palette.key)
            assertEquals(edits.text, draft.palette.selection)
            assertEquals(edits.key, draft.palette.selectionText)
            KeyboardSkinRegistry.setCustomInk(colors.copy())
            assertSame(applied, KeyboardSkinRegistry.find(KeyboardSkinId.INK_CUSTOM))
            KeyboardSkinRegistry.setCustomInk(edits)
            assertEquals(draft.palette, KeyboardSkinRegistry.find(KeyboardSkinId.INK_CUSTOM)?.palette)
            assertEquals(preset.palette.key, applied.palette.key)
            assertEquals(colors, InkPalette.fromPreset(id))
        } finally {
            KeyboardSkinRegistry.setCustomInk(InkPalette.fromPreset())
        }
    }

    @Test
    fun keyOpacityOnlyFadesTheCapEvenAfterCloningAndApplyingViewAlpha() {
        val colors = InkPalette.fromPreset(KeyboardSkinId.NIGHT_SAKURA)
        for ((percent, alpha) in listOf(0 to 0, 50 to 128, 100 to 255)) {
            val skin = KeyboardSkinRegistry.previewInk(colors.copy(keyOpacity = percent))
            assertEquals(colors.text, skin.palette.text)
            assertEquals(colors.key, skin.palette.key)
            assertEquals(255, centerAlpha(skin.keyboardDrawable(resources)))
            for (role in SkinKeyRole.entries) {
                val key = skin.keyDrawable(resources, qwerty = true, role = role)
                val clone = requireNotNull(key.constantState).newDrawable(resources)
                clone.alpha = 255
                assertEquals(alpha, centerAlpha(clone))
                clone.alpha = 128
                assertEquals((alpha * 128 + 127) / 255, centerAlpha(clone))
                assertEquals(alpha, centerAlpha(key))
            }
        }
    }

    private fun centerAlpha(drawable: Drawable): Int {
        val bitmap = Bitmap.createBitmap(128, 96, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, bitmap.width, bitmap.height)
        drawable.draw(Canvas(bitmap))
        return Color.alpha(bitmap.getPixel(64, 48))
    }
}
