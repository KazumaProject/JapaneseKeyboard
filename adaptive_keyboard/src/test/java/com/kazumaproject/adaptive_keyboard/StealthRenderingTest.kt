package com.kazumaproject.adaptive_keyboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge
import com.kazumaproject.adaptive_keyboard.view.AdaptiveHabitReportView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveLayoutEditorView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView
import com.kazumaproject.adaptive_keyboard.view.BaseAdaptiveKeyboardView
import com.kazumaproject.core.domain.listener.QWERTYKeyListener
import com.kazumaproject.core.domain.qwerty.QWERTYKey
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StealthRenderingTest {
    private val context = RuntimeEnvironment.getApplication()
    private val stealth = AdaptiveSettings(visualStyle = AdaptiveVisualStyle.STEALTH)

    private fun BaseAdaptiveKeyboardView.profile(grip: AdaptiveGripTag) =
        AdaptivePresets.builtInProfiles(layoutKind).single { it.gripTag == grip }

    private fun BaseAdaptiveKeyboardView.render(profile: AdaptiveProfile, settings: AdaptiveSettings = stealth): Bitmap {
        layout(0, 0, 600, 320)
        applyState(profile, settings)
        return snapshot()
    }

    private fun View.snapshot() =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    private fun View.touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x * width, y * height, 0)
        try {
            assertTrue(dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
    }

    private fun BaseAdaptiveKeyboardView.press(x: Float, y: Float): Bitmap {
        touch(MotionEvent.ACTION_DOWN, x, y)
        val pressed = snapshot()
        touch(MotionEvent.ACTION_UP, x, y)
        return pressed
    }

    @Test
    fun stealthHasStraightRowGapsEvenWithStaggeredKeysOrSplitNumberAndSymbol() {
        val theme = AdaptiveSkinBridge.resolve(context)
        for (view in listOf(AdaptiveQwertyView(context), AdaptiveTenKeyView(context))) {
            view.keyAppearance = view.keyAppearance.copy(useThreeStateKeyboard = false)
            view.applyTheme(theme.copy(fieldPalette = theme.fieldPalette.copy(
                keyArgb = Color.WHITE, specialKeyArgb = Color.WHITE, backgroundArgb = Color.BLACK,
            )))
            val image = view.render(view.profile(AdaptiveGripTag.RIGHT))
            fun whitePixels(y: Int) = (0 until image.width).count { image.getPixel(it, y) == Color.WHITE }
            assertTrue(whitePixels(24) > image.width / 2)
            for (row in 1..3) {
                assertEquals("${view.layoutKind} row $row", 0, whitePixels(image.height * row / 4))
            }
        }
    }

    @Test
    fun zeroStrengthOrganicAndSoftStillUseTheFittedRendererWhenSwitchingStyles() {
        val view = AdaptiveQwertyView(context)
        val profile = view.profile(AdaptiveGripTag.RIGHT)
        val zero = stealth.copy(morphStrengthPercent = 0)
        val organic = zero.copy(visualStyle = AdaptiveVisualStyle.ORGANIC_FULL)
        val curved = view.render(profile, organic)
        val grid = view.render(profile, zero)
        assertFalse(curved.sameAs(grid))
        assertTrue(curved.sameAs(view.render(profile, zero.copy(visualStyle = AdaptiveVisualStyle.SOFT))))
        assertTrue(grid.sameAs(view.render(profile, zero)))
        assertTrue(curved.sameAs(view.render(profile, organic)))
    }

    @Test
    fun editorAndHabitReportKeepShowingTheFittedTargets() {
        val profile = AdaptiveTenKeyView(context).profile(AdaptiveGripTag.RIGHT)
        val full = stealth.copy(visualStyle = AdaptiveVisualStyle.ORGANIC_FULL)
        val editor = AdaptiveLayoutEditorView(context)
        val report = AdaptiveHabitReportView(context)
        editor.layout(0, 0, 600, 320)
        report.layout(0, 0, 600, 320)
        editor.bind(profile, full)
        report.bind(profile, full)
        val editorFull = editor.snapshot()
        val reportFull = report.snapshot()
        editor.bind(profile, stealth)
        report.bind(profile, stealth)
        assertTrue(editorFull.sameAs(editor.snapshot()))
        assertTrue(reportFull.sameAs(report.snapshot()))
    }

    @Test
    fun gridUpdatesTheSkinAndRestoresItAfterRelease() {
        val view = AdaptiveQwertyView(context)
        view.showKeyPreview = false
        val original = view.render(view.profile(AdaptiveGripTag.RIGHT))
        val skin = AdaptiveSkinBridge.resolve(context, KeyboardSkinId.SUMIRE_BLOOM, view.layoutKind)
        view.applyTheme(skin)
        val day = view.snapshot()
        assertFalse(original.sameAs(day))
        assertFalse(day.sameAs(view.press(.055f, .14f)))
        assertTrue(day.sameAs(view.snapshot()))
        view.applyTheme(AdaptiveSkinBridge.resolve(context, KeyboardSkinId.FIREFLY_NIGHT, view.layoutKind))
        assertFalse(day.sameAs(view.snapshot()))
        view.applyTheme(skin)
        assertTrue(day.sameAs(view.snapshot()))
    }

    @Test
    fun movingNaDoesNotMoveItsVisibleKeyOrTapPreview() {
        val view = AdaptiveTenKeyView(context)
        val standard = view.profile(AdaptiveGripTag.STANDARD)
        val moved = standard.copy(keys = standard.keys.map {
            if (it.id == "na") it.copy(baseX = .554f, x = .554f, baseY = .432f, y = .432f) else it
        })
        val grid = view.render(standard)
        val pressed = view.press(.5f, .38f)
        assertTrue(grid.sameAs(view.render(moved)))
        assertTrue(pressed.sameAs(view.press(.5f, .38f)))
    }

    private fun AdaptiveProfile.swap(first: String, second: String) = copy(keys = keys.map { key ->
        val target = when (key.id) {
            first -> requireNotNull(keyById(second))
            second -> requireNotNull(keyById(first))
            else -> return@map key
        }
        key.copy(baseX = target.x, baseY = target.y, x = target.x, y = target.y)
    })

    @Test
    fun swappingKeysKeepsTheVisibleLabelAndItsPressedHighlightAtTheNewSlot() {
        val view = AdaptiveQwertyView(context)
        view.showKeyPreview = false
        val standard = view.profile(AdaptiveGripTag.STANDARD)
        val q = requireNotNull(standard.keyById("q"))
        val original = view.render(standard)
        val grid = view.render(standard.swap("q", "w"))
        assertFalse(original.sameAs(grid))
        var tap: Char? = null
        view.setOnSpatialTouchListener { tap = it.committedChar }
        val pressed = view.press(q.x, q.y)
        assertEquals('w', tap)
        val sampleX = (q.x * view.width).toInt()
        assertNotEquals(grid.getPixel(sampleX, 20), pressed.getPixel(sampleX, 20))
    }

    private fun BaseAdaptiveKeyboardView.labelCenter(profile: AdaptiveProfile, label: String): FloatArray {
        applyState(profile, stealth)
        // The software canvas is translated to each visible key center before drawing its label.
        val center = FloatArray(2)
        draw(object : Canvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)) {
            @Suppress("DEPRECATION")
            override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                if (text == label) matrix.mapPoints(center)
                super.drawText(text, x, y, paint)
            }
        })
        assertTrue("Missing label $label", center[0] > 0f && center[1] > 0f)
        return center
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-420dpi")
    fun freelyDroppingTaOnMaKeepsMaCenteredAndTappableWithAndWithoutGuides() {
        val view = AdaptiveTenKeyView(context)
        view.layout(0, 0, 1080, 578)
        val profile = view.profile(AdaptiveGripTag.RIGHT)
        val editor = AdaptiveLayoutEditorView(context).apply {
            layout(0, 0, view.width, view.height)
            swapOnDropEnabled = false
            bind(profile, stealth)
            snapshot()
        }
        val ta = requireNotNull(profile.keyById("ta"))
        val ma = requireNotNull(profile.keyById("ma"))
        editor.touch(MotionEvent.ACTION_DOWN, ta.x, ta.y)
        editor.touch(MotionEvent.ACTION_MOVE, ma.x, ma.y)
        editor.touch(MotionEvent.ACTION_UP, ma.x, ma.y)
        val edited = editor.currentProfile()
        val taps = StringBuilder()
        view.setOnSpatialTouchListener { taps.append(it.committedChar) }
        for (guide in listOf(false, true)) {
            view.keyAppearance = view.keyAppearance.copy(showFlickGuide = guide)
            val slot = view.labelCenter(profile, "た")
            val center = view.labelCenter(edited, "ま")
            assertArrayEquals("ま should occupy the former た slot", slot, center, 0.01f)
            view.press(center[0] / view.width, center[1] / view.height)
        }
        assertEquals("まま", taps.toString())
    }

    private fun AdaptiveQwertyView.assertTapAtLabel(swapped: AdaptiveProfile, label: String) {
        romajiMode = false
        layout(0, 0, 1080, 578)
        val original = labelCenter(profile(swapped.gripTag), label)
        val center = labelCenter(swapped, label)
        assertArrayEquals("Swapping Space moved $label", original, center, 0.01f)
        val released = mutableListOf<QWERTYKey>()
        setOnQWERTYKeyListener(object : QWERTYKeyListener {
            override fun onPressedQWERTYKey(qwertyKey: QWERTYKey) = Unit
            override fun onLongPressQWERTYKey(qwertyKey: QWERTYKey) = Unit
            override fun onFlickUPQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) = Unit
            override fun onFlickDownQWERTYKey(qwertyKey: QWERTYKey, character: Char) = Unit
            override fun onReleasedQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) {
                released += qwertyKey
            }
        })
        press(center[0] / width, center[1] / height)
        assertEquals(listOf(AdaptivePresets.qwertyCoreKeyForId(label)), released)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-420dpi")
    fun swappingSpaceIntoALetterRowDoesNotStealNeighbouringLabels() {
        val view = AdaptiveQwertyView(context)
        view.assertTapAtLabel(view.profile(AdaptiveGripTag.RIGHT).swap("space", "g"), "f")
        view.assertTapAtLabel(view.profile(AdaptiveGripTag.LEFT).swap("space", "n"), "b")
        view.assertTapAtLabel(view.profile(AdaptiveGripTag.RIGHT).swap("space", "a"), "s")
    }

    @Test
    @Config(qualifiers = "w914dp-h411dp-land-420dpi")
    fun shortLandscapeKeyboardKeepsTheHomeRowLabelsTappable() {
        val view = AdaptiveQwertyView(context)
        view.romajiMode = false
        view.layout(0, 0, 2400, 315)
        val taps = StringBuilder()
        view.setOnSpatialTouchListener { taps.append(it.committedChar) }
        for ((grip, label) in listOf(AdaptiveGripTag.RIGHT to "a", AdaptiveGripTag.LEFT to "l")) {
            val center = view.labelCenter(view.profile(grip), label)
            view.press(center[0] / view.width, center[1] / view.height)
        }
        assertEquals("al", taps.toString())
    }

    @Test
    fun theSameGridKeepsProfileSpecificBoundaryTapsAndReleasesTheHighlight() {
        fun check(view: BaseAdaptiveKeyboardView, x: Float, expected: String) {
            val tapped = StringBuilder()
            view.setOnSpatialTouchListener { tapped.append(it.committedChar) }
            view.showKeyPreview = false
            val grid = view.render(view.profile(AdaptiveGripTag.STANDARD))
            for (grip in listOf(AdaptiveGripTag.RIGHT, AdaptiveGripTag.STANDARD)) {
                assertTrue(grid.sameAs(view.render(view.profile(grip))))
                assertFalse(grid.sameAs(view.press(x, .14f)))
                assertTrue(grid.sameAs(view.snapshot()))
            }
            assertEquals(expected, tapped.toString())
        }
        check(AdaptiveQwertyView(context), .12f, "qw")
        check(AdaptiveTenKeyView(context), .406f, "あか")
    }
}
