package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView
import com.kazumaproject.adaptive_keyboard.view.BaseAdaptiveKeyboardView
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.SpecialKeyColorStyle
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardVisualStyle
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.morse_keyboard.MorseControl
import com.kazumaproject.morse_keyboard.MorseKeyboardView
import com.kazumaproject.morse_keyboard.R as MorseR
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyGestureActionTest {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_MarkdownKeyboard
    ).also { AppPreference.init(it) }
    private val skins = listOf(KeyboardSkinId.ISSEN, KeyboardSkinId.HIKIAME)

    private fun render(id: KeyboardSkinId, keyboard: View, delay: Long, vararg keys: View): Bitmap {
        val host = InkTouchDispatchFrameLayout(context)
        host.addView(keyboard, 400, 280)
        host.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(280, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, 400, 280)
        val effects = KeyGestureEffects(host, SkinFlowSettings(id))
        keys.forEachIndexed { index, key ->
            if (index > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(810))
            val bounds = Rect()
            key.getDrawingRect(bounds)
            host.offsetDescendantRectToMyCoords(key, bounds)
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, now, action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
                try { effects.observe(event, null) } finally { event.recycle() }
            }
        }
        ShadowSystemClock.advanceBy(Duration.ofMillis(delay))
        val image = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        effects.draw(Canvas(image))
        effects.dispose()
        return image
    }

    private fun Bitmap.hasInk(left: Int, top: Int, width: Int, height: Int): Boolean {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, left, top, width, height)
        return pixels.any { it ushr 24 != 0 }
    }

    private fun morse(id: KeyboardSkinId) = MorseKeyboardView(context).apply {
        val style = KeyboardVisualStyle.read(context, id)
        setAppearance(id, style.background, style.key, style.text, style.special, true)
    }

    private fun MorseKeyboardView.key(label: Int) = descendants.single {
        it.contentDescription == context.getString(label)
    }

    @Test fun morseDeleteReachesBackToTheDotPadAfterTheOriginalEffectEnds() {
        for (id in skins) {
            val keyboard = morse(id)
            val frame = render(id, keyboard, 80L, keyboard.key(MorseR.string.morse_dot),
                keyboard.key(MorseControl.DELETE.labelResource))
            // The initial dot effect has expired. The delete key is in the bottom row.
            assertTrue("$id should retract from the dot pad", frame.hasInk(0, 75, 200, 130))
        }
    }

    @Test fun clearingAnInvalidMorseSignalRetractsInsteadOfFinishingAcrossTheBoard() {
        for (id in skins) {
            val keyboard = morse(id)
            keyboard.restoreSignal("........")
            assertTrue(keyboard.hasInvalidSignal)
            val clear = keyboard.key(MorseR.string.morse_clear_signal)
            val frame = render(id, keyboard, 338L, keyboard.key(MorseR.string.morse_dot), clear)
            assertTrue("$id should retract", frame.hasInk(0, 0, 270, 280))
            assertFalse("$id should not sweep across the right edge", frame.hasInk(270, 0, 130, 280))
            clear.performClick()
            assertTrue(keyboard.signal.isEmpty())
            assertFalse(MorseKeyboardView.isDeleteKey(clear))
        }
    }

    @Test fun customEnterFinishesAcrossTheBoardRegardlessOfKeyColor() {
        val base = KeyboardDefaultLayouts.createNumberLayout()
        val index = base.keys.indexOfFirst { it.keyId == "enter_key" }
        for (id in skins) for (color in SpecialKeyColorStyle.entries) {
            val keyboard = FlickKeyboardView(context)
            KeyboardVisualStyle.read(context, id).apply(keyboard)
            val keys = base.keys.toMutableList()
            keys[index] = keys[index].copy(action = KeyAction.Enter, specialKeyColorStyle = color)
            keyboard.setKeyboard(KeyboardLayout(keys, base.flickKeyMaps, base.columnCount, base.rowCount))
            val frame = render(id, keyboard, 338L, keyboard.getChildAt(index))
            // A character splash would stay by the lower-right key.
            assertTrue("$id $color should finish across the board", frame.hasInk(0, 0, 250, 280))
        }
    }

    @Test fun adaptiveFitKeyboardsProduceGestureEffectsForInputDeleteAndEnter() {
        for (id in skins) {
            for (kind in listOf(AdaptiveLayoutKind.TENKEY, AdaptiveLayoutKind.QWERTY)) {
                val keyboard: BaseAdaptiveKeyboardView = when (kind) {
                    AdaptiveLayoutKind.TENKEY -> AdaptiveTenKeyView(context)
                    AdaptiveLayoutKind.QWERTY -> AdaptiveQwertyView(context)
                }
                KeyboardVisualStyle.read(context, id).apply(keyboard)
                val host = InkTouchDispatchFrameLayout(context)
                host.addView(keyboard, 400, 280)
                host.measure(
                    View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(280, View.MeasureSpec.EXACTLY),
                )
                host.layout(0, 0, 400, 280)
                // Bake initial bitmap so rendered Voronoi bounds are populated.
                val bake = Bitmap.createBitmap(400, 280, Bitmap.Config.ARGB_8888)
                keyboard.draw(Canvas(bake))
                bake.recycle()

                val profile = AdaptivePresets.builtInProfiles(kind).first()
                val charKey = profile.keys.first { it.role == AdaptiveKeyRole.CHAR }
                val deleteKey = profile.keys.first { it.id == AdaptivePresets.KEY_ID_DELETE }
                val enterKey = profile.keys.first { it.id == AdaptivePresets.KEY_ID_ENTER }

                val effects = KeyGestureEffects(host, SkinFlowSettings(id))
                fun tap(nx: Float, ny: Float) {
                    val now = SystemClock.uptimeMillis()
                    val x = nx * host.width
                    val y = ny * host.height
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(now, now, action, x, y, 0)
                        try { effects.observe(event, null) } finally { event.recycle() }
                    }
                }

                tap(charKey.x, charKey.y)
                ShadowSystemClock.advanceBy(Duration.ofMillis(64))
                val charFrame = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
                effects.draw(Canvas(charFrame))
                assertTrue("$id $kind character tap should draw effect", charFrame.hasInk(0, 0, host.width, host.height))
                charFrame.recycle()

                ShadowSystemClock.advanceBy(Duration.ofMillis(810))
                tap(deleteKey.x, deleteKey.y)
                ShadowSystemClock.advanceBy(Duration.ofMillis(80))
                val deleteFrame = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
                effects.draw(Canvas(deleteFrame))
                assertTrue("$id $kind delete should draw retraction effect", deleteFrame.hasInk(0, 0, host.width, host.height))
                deleteFrame.recycle()

                ShadowSystemClock.advanceBy(Duration.ofMillis(810))
                tap(enterKey.x, enterKey.y)
                ShadowSystemClock.advanceBy(Duration.ofMillis(338))
                val enterFrame = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
                effects.draw(Canvas(enterFrame))
                assertTrue("$id $kind enter should sweep across the board", enterFrame.hasInk(0, 0, 250, host.height))
                enterFrame.recycle()

                effects.dispose()
                keyboard.releaseResources()
            }
        }
    }
}
