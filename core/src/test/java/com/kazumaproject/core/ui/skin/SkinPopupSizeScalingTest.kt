package com.kazumaproject.core.ui.skin

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.PopupWindow
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.key_window.KeyWindowLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1080dp-h1920dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkinPopupSizeScalingTest {

    @Test
    fun geometryResolvePreservesBaselineAt100AndScalesCenteredAroundAnchor() {
        val w = 100
        val h = 60
        for (flick in listOf(false, true)) {
            for (direction in PopupDirection.entries) {
                val base = SkinPopupGeometry.resolve(w, h, direction, flick)
                assertEquals(base, SkinPopupGeometry.resolve(w, h, direction, flick, 100))

                val large = SkinPopupGeometry.resolve(w, h, direction, flick, 150)
                assertEquals((base.bounds.width() * 1.5f).toInt(), large.bounds.width(), 2)
                assertEquals((base.bounds.height() * 1.5f).toInt(), large.bounds.height(), 2)

                val small = SkinPopupGeometry.resolve(w, h, direction, flick, 70)
                assertEquals((base.bounds.width() * 0.7f).toInt(), small.bounds.width(), 2)
                assertEquals((base.bounds.height() * 0.7f).toInt(), small.bounds.height(), 2)
            }
            // CENTER stays centered on anchor (w/2, h/2) at all scales.
            for (scale in listOf(50, 75, 100, 150, 200)) {
                val center = SkinPopupGeometry.resolve(w, h, PopupDirection.CENTER, flick, scale).bounds
                assertEquals("scale=$scale centerX", w / 2, center.centerX(), 1)
                assertEquals("scale=$scale centerY", h / 2, center.centerY(), 1)
            }
        }
        // Adjacent non-flick cross cells remain edge-to-edge touching without gaps or overlap.
        for (scale in listOf(50, 150, 200)) {
            val center = SkinPopupGeometry.resolve(w, h, PopupDirection.CENTER, false, scale).bounds
            val left = SkinPopupGeometry.resolve(w, h, PopupDirection.LEFT, false, scale).bounds
            val right = SkinPopupGeometry.resolve(w, h, PopupDirection.RIGHT, false, scale).bounds
            val top = SkinPopupGeometry.resolve(w, h, PopupDirection.TOP, false, scale).bounds
            val bottom = SkinPopupGeometry.resolve(w, h, PopupDirection.BOTTOM, false, scale).bounds
            assertEquals(center.left, left.right)
            assertEquals(center.right, right.left)
            assertEquals(center.top, top.bottom)
            assertEquals(center.bottom, bottom.top)
        }
        // Clamping beyond [50, 200] stays bounded.
        assertEquals(
            SkinPopupGeometry.resolve(w, h, PopupDirection.TOP, true, 50),
            SkinPopupGeometry.resolve(w, h, PopupDirection.TOP, true, 10),
        )
        assertEquals(
            SkinPopupGeometry.resolve(w, h, PopupDirection.TOP, true, 200),
            SkinPopupGeometry.resolve(w, h, PopupDirection.TOP, true, 300),
        )
    }

    @Test
    fun skinGuidePopupScalesInOverlayAndOverflowWindowAndCleansUpOnDismiss() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        try {
            val root = FrameLayout(activity)
            val anchor = View(activity)
            root.addView(anchor, FrameLayout.LayoutParams(100, 60))
            activity.setContentView(root)
            activity.window.decorView.layout(0, 0, 1080, 1920)
            root.layout(0, 0, 1080, 1920)
            anchor.layout(400, 800, 500, 860)

            val labels = mapOf(
                PopupDirection.CENTER to "か",
                PopupDirection.LEFT to "き",
                PopupDirection.TOP to "く",
                PopupDirection.RIGHT to "け",
                PopupDirection.BOTTOM to "こ",
            )
            val guide = SkinGuidePopup(activity)
            for (skinId in listOf(
                KeyboardSkinId.FEVER,
                KeyboardSkinId.CUPERTINO_LIGHT,
                KeyboardSkinId.CUPERTINO_DARK,
                KeyboardSkinId.CUPERTINO_CLASSIC,
            )) {
                val skin = requireNotNull(KeyboardSkinRegistry.find(skinId))
                val content100 = guide.show(anchor, skin, labels, sizeScalePercent = 100) as FrameLayout
                assertEquals(300, content100.width)
                assertEquals(180, content100.height)

                val content150 = guide.show(anchor, skin, labels, sizeScalePercent = 150) as FrameLayout
                assertEquals(450, content150.width)
                assertEquals(270, content150.height)
                val centerCell = (0 until content150.childCount)
                    .map { content150.getChildAt(it) as KeyWindowLayout }
                    .single { it.skinDirection == PopupDirection.CENTER }
                assertEquals(150, centerCell.width)
                assertEquals(90, centerCell.height)
                assertEquals(anchor.left + anchor.width / 2, content150.left + content150.width / 2)
                assertEquals(anchor.top + anchor.height / 2, content150.top + content150.height / 2)

                guide.dismiss()
                assertFalse(guide.isShowing)
                val owner = SkinGuidePopup::class.java.getDeclaredField("owner").apply { isAccessible = true }.get(guide)
                assertNull("Dismiss must release root overlay owner", owner)
            }

            // Overflow path (small root window) also scales PopupWindow dimensions.
            activity.window.decorView.layout(0, 0, 200, 200)
            root.layout(0, 0, 200, 200)
            anchor.layout(50, 50, 150, 110)
            val skin = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_DARK))
            guide.show(anchor, skin, labels, sizeScalePercent = 150)
            assertTrue(guide.isShowing)
            val overflow = SkinGuidePopup::class.java.getDeclaredField("overflowWindow")
                .apply { isAccessible = true }.get(guide) as PopupWindow
            assertEquals(450, overflow.width)
            assertEquals(270, overflow.height)
            guide.dismiss()
            assertFalse(guide.isShowing)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun enlargedNumberGuideKeepsTheRightFlickChoiceOnScreen() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val root = FrameLayout(activity)
            val key = View(activity)
            root.addView(key, FrameLayout.LayoutParams(259, 156))
            activity.setContentView(root)
            activity.window.decorView.layout(0, 0, 1080, 1920)
            root.layout(0, 0, 1080, 1920)
            key.layout(6, 1600, 265, 1756)
            val guide = SkinGuidePopup(activity)
            val labels = mapOf(
                PopupDirection.CENTER to ",", PopupDirection.LEFT to "+",
                PopupDirection.TOP to "-", PopupDirection.RIGHT to "*", PopupDirection.BOTTOM to "/",
            )
            val skin = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_LIGHT))
            try {
                for (scale in listOf(150, 180, 200)) {
                    val content = guide.show(key, skin, labels, sizeScalePercent = scale) as FrameLayout
                    val right = (0 until content.childCount).map { content.getChildAt(it) as KeyWindowLayout }
                        .single { it.skinDirection == PopupDirection.RIGHT }
                    val viewport = SkinPopupViewport.bounds(key)
                    assertEquals(View.VISIBLE, right.visibility)
                    assertTrue("scale=$scale", content.left + right.right <= viewport.right)
                    assertTrue(right.width > key.width)
                }
            } finally {
                guide.dismiss()
            }
        }
    }

    @Test
    fun scaledCupertinoAndClassicPreviewDrawablesPreserveEdgeContours() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val resources = controller.get().resources
        try {
            // Right-edge key 'P' on Cupertino must keep its right-edge silhouette when scaled to 150%.
            val cupertino = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_LIGHT))
            val rightPreview = requireNotNull(cupertino.keyPreview(resources, 90, 120, 990, 1080, false))
            val scaledW = (rightPreview.width * 1.5f).toInt()
            val scaledH = (rightPreview.height * 1.5f).toInt()
            val bitmap = Bitmap.createBitmap(scaledW, scaledH, Bitmap.Config.ARGB_8888).also {
                rightPreview.background.setBounds(0, 0, scaledW, scaledH)
                rightPreview.background.draw(Canvas(it))
            }
            // Right-edge stem occupies the right side at the bottom; bottom-left corner stays transparent.
            assertEquals(0, Color.alpha(bitmap.getPixel(scaledW / 8, scaledH - 8)))
            assertTrue(Color.alpha(bitmap.getPixel(scaledW * 3 / 4, scaledH - 8)) > 200)

            // Classic right-edge preview stem must scale proportionally to the right edge at 150%.
            val classic = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_CLASSIC))
            val classicRight = requireNotNull(classic.keyPreview(resources, 90, 120, 990, 1080, false))
            val classicW = (classicRight.width * 1.5f).toInt()
            val classicH = (classicRight.height * 1.5f).toInt()
            val classicBmp = Bitmap.createBitmap(classicW, classicH, Bitmap.Config.ARGB_8888).also {
                classicRight.background.setBounds(0, 0, classicW, classicH)
                classicRight.background.draw(Canvas(it))
            }
            assertEquals(0, Color.alpha(classicBmp.getPixel(classicW / 8, classicH - 12)))
            assertTrue(Color.alpha(classicBmp.getPixel(classicW - 16, classicH - 12)) > 200)

            // Compact 50% landscape Classic preview must draw cleanly without radius inversion.
            val classicCompact = requireNotNull(classic.keyPreview(resources, 70, 52, 10, 1080, false))
            val compactW = (classicCompact.width * 0.5f).toInt().coerceAtLeast(1)
            val compactH = (classicCompact.height * 0.5f).toInt().coerceAtLeast(1)
            val compactBmp = Bitmap.createBitmap(compactW, compactH, Bitmap.Config.ARGB_8888).also {
                classicCompact.background.setBounds(0, 0, compactW, compactH)
                classicCompact.background.draw(Canvas(it))
            }
            assertTrue(Color.alpha(compactBmp.getPixel(compactW / 2, compactH / 3)) > 200)

            // Cupertino left-edge key 'Q' at 50% keeps its left-edge silhouette (stem flush left).
            val leftPreview = requireNotNull(cupertino.keyPreview(resources, 90, 120, 4, 1080, false))
            val leftW = (leftPreview.width * 0.5f).toInt().coerceAtLeast(1)
            val leftH = (leftPreview.height * 0.5f).toInt().coerceAtLeast(1)
            val leftBmp = Bitmap.createBitmap(leftW, leftH, Bitmap.Config.ARGB_8888).also {
                leftPreview.background.setBounds(0, 0, leftW, leftH)
                leftPreview.background.draw(Canvas(it))
            }
            assertTrue(Color.alpha(leftBmp.getPixel(leftW / 4, leftH - 6)) > 200)
            assertEquals(0, Color.alpha(leftBmp.getPixel(leftW - leftW / 8, leftH - 6)))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun assertEquals(expected: Int, actual: Int, delta: Int) {
        assertTrue("expected=$expected actual=$actual (delta=$delta)", kotlin.math.abs(expected - actual) <= delta)
    }

    private fun assertEquals(message: String, expected: Int, actual: Int, delta: Int) {
        assertTrue("$message: expected=$expected actual=$actual (delta=$delta)", kotlin.math.abs(expected - actual) <= delta)
    }
}
