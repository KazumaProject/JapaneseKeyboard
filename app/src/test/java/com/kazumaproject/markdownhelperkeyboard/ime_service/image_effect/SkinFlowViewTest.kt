package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkinFlowViewTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val board = Rect(0, 240, 240, 400)
    private val bitmap = Bitmap.createBitmap(240, 400, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val pixels = IntArray(bitmap.width * bitmap.height)

    private fun SkinFlowView.frame(ms: Long) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        bitmap.eraseColor(Color.TRANSPARENT)
        draw(canvas)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun visible(from: Int = 0, end: Int = bitmap.height) =
        (from * bitmap.width until end * bitmap.width).any { Color.alpha(pixels[it]) > 0 }

    @Test fun inkStartsAndEndsClearAndRespectsInsideOnly() {
        for (id in KeyboardSkinId.entries.filter { it.isInk }) {
            val layer = SkinFlowView(context, SkinFlowSettings(id, outside = false))
            layer.layout(0, 0, 240, 400)
            layer.frame(1)
            assertFalse(id.name, visible())
            layer.add(120f, 270f, board, true, 3, false)
            layer.add(120f, 270f, board, false, 3, true)
            repeat(6) { layer.frame(32) }
            assertTrue(id.name, visible(board.top))
            assertFalse(id.name, visible(0, board.top))
            layer.frame(layer.lifetimeMs)
            assertFalse(id.name, visible())
        }
    }

    @Test fun motifsStartOnKeysAndTravelAboveThem() {
        for (id in listOf(KeyboardSkinId.SUMIRE_BLOOM, KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY)) {
            val layer = SkinFlowView(context, SkinFlowSettings(id))
            layer.layout(0, 0, 240, 400)
            layer.frame(1)
            assertFalse(id.name, visible())
            layer.add(120f, 300f, board, true, 0, false)
            layer.add(120f, 300f, board, false, 0, true)
            layer.frame(120)
            assertTrue(id.name, visible(board.top))
            var crossed = false
            repeat(75) {
                layer.frame(40)
                if (visible(0, board.top)) crossed = true
            }
            assertTrue(id.name, crossed)
            layer.frame(layer.lifetimeMs)
            assertFalse(id.name, visible())
        }
    }

    @Test fun motifsAndInkAvoidTheVisibleEditBarAndItsCandidateRow() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val host = FrameLayout(activity)
            val panel = FrameLayout(activity)
            val bar = View(activity)
            activity.setContentView(host)
            host.addView(panel)
            panel.addView(bar)
            host.layout(0, 0, 240, 400)
            val origin = IntArray(2)
            host.getLocationOnScreen(origin)
            bar.layout(0, 0, 240, 70)
            val bounds = Rect(0, 160, 240, 400)
            for (id in KeyboardSkinId.entries.filter { it.hasFlow }) {
                panel.layout(0, 160 - origin[1], 240, 300 - origin[1])
                bar.visibility = View.GONE
                val layer = SkinFlowView(context, SkinFlowSettings(id), bar)
                layer.layout(0, 0, 240, 400)
                for (y in listOf(195f, 265f, 355f)) {
                    layer.add(120f, y, bounds, true, 0, false)
                    layer.add(120f, y, bounds, false, 0, true)
                }
                layer.frame(120)
                assertTrue(id.name, visible(160, 230))
                assertTrue(id.name, visible(230, 300))

                bar.visibility = View.VISIBLE
                layer.frame(1)
                assertFalse(id.name, visible(160, 300))
                assertTrue(id.name, visible(300))

                panel.offsetTopAndBottom(-70)
                layer.frame(1)
                assertFalse(id.name, visible(90, 230))
                assertTrue(id.name, visible(230, 300))
                bar.visibility = View.GONE
                layer.frame(1)
                assertTrue(id.name, visible(160, 230))

                if (id.isInk) {
                    // Stand in for the hardware texture with a fully painted child.
                    val child = View(activity).apply { setBackgroundColor(Color.BLUE) }
                    layer.addView(child)
                    child.layout(0, 0, 240, 400)
                    bar.visibility = View.VISIBLE
                    layer.frame(1)
                    assertTrue(id.name, visible(0, 90))
                    assertFalse(id.name, visible(90, 230))
                    assertTrue(id.name, visible(230))
                }
            }
        }
    }

    @Test fun gummyBubblesWaitForReleaseAndTrackSeparateFingers() {
        val layer = SkinFlowView(context, SkinFlowSettings(KeyboardSkinId.RAMUNE_GUMMY))
        layer.layout(0, 0, 240, 400)
        layer.add(30f, 320f, board, true, 1, false)
        layer.add(210f, 320f, board, true, 6, false)
        layer.frame(140)
        assertFalse(visible())
        layer.add(210f, 320f, board, false, 6, true)
        layer.frame(120)
        assertTrue(pixels.indices.any { it % bitmap.width > 120 && pixels[it] != 0 })
        assertFalse(pixels.indices.any { it % bitmap.width < 120 && pixels[it] != 0 })
        layer.add(30f, 320f, board, false, 1, true)
        layer.frame(120)
        assertTrue(pixels.indices.any { it % bitmap.width < 120 && pixels[it] != 0 })
    }

    @Test fun customInkFollowsHorizontalFlicksAndKeepsTheSelectedHue() {
        for (direction in listOf(-1, 1)) {
            val layer = SkinFlowView(context, SkinFlowSettings(KeyboardSkinId.INDIGO_INK, inkColor = Color.RED))
            layer.layout(0, 0, 240, 400)
            layer.add(120f, 310f, board, true, 1, false)
            layer.frame(16)
            for (step in 1..4) {
                layer.add(120f + direction * 12f * step, 310f, board, false, 1, step == 4)
                layer.frame(24)
            }
            repeat(10) { layer.frame(24) }
            var mass = 0L
            var moment = 0L
            var red = 0L
            var blue = 0L
            for ((i, color) in pixels.withIndex()) {
                val alpha = Color.alpha(color)
                mass += alpha
                moment += alpha * (i % bitmap.width - 120)
                red += alpha * Color.red(color)
                blue += alpha * Color.blue(color)
            }
            assertTrue("Ink must move with the flick", direction * moment > 8 * mass)
            assertTrue("No residual indigo hue", red > 2 * blue)
        }
    }

    @Test fun inkTravelsBeyondTheKeyboardEvenWithInsideDisabled() {
        val layer = SkinFlowView(context, SkinFlowSettings(KeyboardSkinId.INDIGO_INK, inside = false))
        layer.layout(0, 0, 240, 400)
        layer.add(120f, 275f, board, true, 0, false)
        layer.add(180f, 260f, board, false, 0, true)
        var crossed = false
        repeat(80) {
            layer.frame(40)
            if (visible(0, board.top)) crossed = true
            assertFalse(visible(board.top))
        }
        assertTrue(crossed)
        layer.frame(layer.lifetimeMs)
        assertFalse(visible())
    }
}
